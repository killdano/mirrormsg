package com.dano.mirrormsg

import android.app.Notification
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Is the Google session still hearing anything?
 *
 * 1. Every change of the Google connection's state (the libgm events that say
 *    the long-poll or the phone stopped or came back) is logged at info level,
 *    with how long the bridge had been silent before it. (The diagnostic
 *    logs' `conn` events for the same changes come from ConnDiag.)
 * 2. The phone's own Messages app is the alarm: when it posts a message
 *    notification and the bridge hasn't delivered a message within
 *    [GRACE_MS], the session is woken ([fi.mirrormsg.mirrorbridge.Bridge.wake])
 *    and the newest chats are fetched, so a message the session missed still
 *    reaches the watch. Only a notification that brings a new message counts
 *    ([NotifJudge]): category `msg`, and a new key or a newer or extra message
 *    in it, not a re-post of one already seen. Only its timing, message count,
 *    channel id, category and flags are read, never what it says or who from.
 * 3. A wake that finds nothing makes the next one wait longer ([wakeGapMs]),
 *    and a chat already fetched at its current last-message time isn't
 *    fetched again ([fetchNewest]).
 *
 * Every call is safe from any thread and never throws.
 */
object GoogleLiveness {
    private const val TAG = "GoogleLive"
    private const val MESSAGES_PKG = "com.google.android.apps.messaging"

    /** How long after the phone's notification the bridge has to deliver. */
    private const val GRACE_MS = 10_000L
    /** A message from the bridge this long before the notification still counts. */
    private const val EARLY_MS = 30_000L
    /** At most one wake this often (a notification is re-posted on every update). */
    private const val WAKE_GAP_MS = 60_000L
    /** The longest the gap grows to after wakes in a row that found nothing. */
    private const val MAX_WAKE_GAP_MS = 60 * 60_000L
    /** After a wake, how long the bridge gets before the newest chats are fetched. */
    private const val AFTER_WAKE_MS = 4_000L
    /** How many of the newest chats are checked after a wake. */
    private const val FETCH_CHATS = 3
    private const val FETCH_MESSAGES = 5L

    /** Code words the `gwake` event carries, for the diagnostic logs' word list. */
    val WORDS: List<String> = listOf("gwake", "reconnect", "active", "failed", "waitedMs",
        "silentMs", "wakeMs", "delivered", "fetched", "added", "skipped", "unstored", "gapMs",
        "empty", "gnotif", "why", "channel", "category", "flags", "update", "msgs", "ageS",
        "none")

    @Volatile private var lastEventAt = 0L     // elapsedRealtime of the bridge's last event
    @Volatile private var lastMessageAt = 0L   // ... of its last MESSAGE
    @Volatile private var lastWakeAt = 0L
    @Volatile private var checkPending = false
    @Volatile private var waking = false
    /** Wakes in a row that found nothing (no bridge message, nothing fetched). */
    @Volatile private var emptyWakes = 0

    private val judge = NotifJudge()
    /** Per chat, the list's last-message time already fetched by a wake. */
    private val fetchedAt = ConcurrentHashMap<String, Long>()

    private val handler by lazy { Handler(Looper.getMainLooper()) }

    // libgm events (forwarded as EVENT with their Go type) that are state changes.
    private val STATES = setOf(
        "ClientReady", "AuthTokenRefreshed", "ListenFatalError", "ListenTemporaryError",
        "ListenRecovered", "PhoneNotResponding", "PhoneRespondingAgain", "PingFailed",
        "NoDataReceived", "HackySetActiveMayFail")

    /** Every event the Google bridge's sink gets (headless or MainActivity's). */
    fun onBridgeEvent(eventType: String, jsonPayload: String) {
        try {
            val now = SystemClock.elapsedRealtime()
            val silentMs = if (lastEventAt == 0L) -1L else now - lastEventAt
            lastEventAt = now
            if (eventType == "MESSAGE") lastMessageAt = now
            val state = stateOf(eventType, jsonPayload) ?: return
            LogStore.i(TAG, "Google state $state (bridge silent ${silentMs / 1000} s before)")
        } catch (_: Throwable) {
        }
    }

    private fun stateOf(eventType: String, jsonPayload: String): String? = when (eventType) {
        "LOGGED_OUT" -> "LoggedOut"
        "USER_ALERT" -> try {
            "Alert_" + JSONObject(jsonPayload).optString("alertType").ifEmpty { "none" }
        } catch (_: Exception) {
            "Alert"
        }
        "EVENT" -> try {
            val t = JSONObject(jsonPayload).optString("goType").substringAfterLast('.')
            t.takeIf { it in STATES }
        } catch (_: Exception) {
            null
        }
        else -> null
    }

    /** Every notification the listener sees; only Google Messages' own new-message ones count. */
    fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            if (sbn.packageName != MESSAGES_PKG) return
            val n = sbn.notification ?: return
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
            if (Mirror.bridge == null) return          // no Google session here
            val f = factsOf(sbn, n)
            val what = judge.verdict(f, System.currentTimeMillis())
            if (what != null) {
                // Not a new text: said once per notification, so the next review names it.
                val channelId = f.channelId
                val kind = f.category ?: "none"
                LogStore.i(TAG, "Messages notification not counted ($what): channel $channelId, " +
                    "category $kind, flags 0x${Integer.toHexString(f.flags)}, update=${f.isUpdate}, " +
                    "messages ${f.msgCount}, newest ${f.ageMs / 1000} s old")
                Diag.event("gnotif", "why" to what, *f.fields())
                return
            }
            if (checkPending || waking) return
            val postedAt = SystemClock.elapsedRealtime()
            checkPending = true
            handler.postDelayed({ check(postedAt, f) }, GRACE_MS)
        } catch (_: Throwable) {
        }
    }

    /** The facts of one Messages notification: never its text or who it's from. */
    private fun factsOf(sbn: StatusBarNotification, n: Notification): NotifFacts {
        val msgs = try {
            n.extras?.getParcelableArray(Notification.EXTRA_MESSAGES)
        } catch (_: Throwable) {
            null
        }
        var newest = 0L
        msgs?.forEach { m ->
            val t = (m as? android.os.Bundle)?.getLong("time") ?: 0L   // MessagingStyle.Message's time
            if (t > newest) newest = t
        }
        if (newest == 0L) newest = n.`when`
        return NotifFacts(
            key = sbn.key ?: "",
            channelId = NotifFacts.maskDigits(n.channelId ?: ""),
            category = n.category,
            flags = n.flags,
            msgCount = msgs?.size ?: -1,
            newestAt = newest,
        )
    }

    /** The gap a wake keeps from the last one: doubles with each wake in a row that found nothing. */
    internal fun wakeGapMs(empty: Int): Long =
        minOf(WAKE_GAP_MS shl minOf(empty, 10), MAX_WAKE_GAP_MS)

    private fun check(postedAt: Long, f: NotifFacts) {
        checkPending = false
        val now = SystemClock.elapsedRealtime()
        val msgAt = lastMessageAt
        val waitedMs = now - postedAt
        if (msgAt != 0L && msgAt >= postedAt - EARLY_MS) {
            // The bridge delivered: nothing to do, and the alarm was a real text.
            // Logged so a review can see the check ran.
            emptyWakes = 0
            LogStore.i(TAG, "Messages notification: bridge delivered (checked after ${waitedMs / 1000} s)")
            return
        }
        val silentMs = if (lastEventAt == 0L) -1L else now - lastEventAt
        val gapMs = wakeGapMs(emptyWakes)
        if (lastWakeAt != 0L && now - lastWakeAt < gapMs) {
            LogStore.i(TAG, "Messages notification with no bridge message; woke ${(now - lastWakeAt) / 1000} s ago, " +
                "not again before ${gapMs / 1000} s")
            return
        }
        val b = Mirror.bridge ?: return
        lastWakeAt = now
        waking = true
        thread(name = "google-wake") {
            try {
                wake(b, postedAt, waitedMs, silentMs, gapMs, f)
            } catch (e: Throwable) {
                LogStore.e(TAG, "Google wake failed", e)
            } finally {
                waking = false
            }
        }
    }

    private fun wake(
        b: fi.mirrormsg.mirrorbridge.Bridge, postedAt: Long, waitedMs: Long, silentMs: Long,
        gapMs: Long, f: NotifFacts,
    ) {
        val channelId = f.channelId
        val kind = f.category ?: "none"
        LogStore.w(TAG, "Messages notification but no Google message in ${waitedMs / 1000} s " +
            "(bridge silent ${silentMs / 1000} s): waking the session (channel $channelId, category $kind, " +
            "flags 0x${Integer.toHexString(f.flags)}, update=${f.isUpdate}, messages ${f.msgCount}, " +
            "newest ${f.ageMs / 1000} s old)")
        val t0 = SystemClock.elapsedRealtime()
        val how = try {
            b.wake()
        } catch (e: Exception) {
            LogStore.w(TAG, "Google wake: ${Pii.err(e.message)}")
            "failed"
        }
        val wakeMs = SystemClock.elapsedRealtime() - t0
        try { Thread.sleep(AFTER_WAKE_MS) } catch (_: InterruptedException) {}
        val wasDelivered = lastMessageAt >= postedAt - EARLY_MS && lastMessageAt != 0L
        var r = Fetch()
        if (!wasDelivered) r = fetchNewest(b)
        val fetchedCount = r.fetched
        val added = r.added
        val skippedCount = r.skipped
        val unstoredCount = r.unstored
        emptyWakes = if (wasDelivered || added > 0) 0 else emptyWakes + 1
        val emptyCount = emptyWakes
        LogStore.i(TAG, "Google wake: $how in $wakeMs ms; delivered after wake=$wasDelivered, " +
            "chats fetched=$fetchedCount, messages new=$added, chats already fetched=$skippedCount, " +
            "last item not kept=$unstoredCount; empty wakes in a row=$emptyCount, " +
            "next gap ${wakeGapMs(emptyCount) / 1000} s")
        Diag.event("gwake", "how" to how, "waitedMs" to waitedMs, "silentMs" to silentMs,
            "wakeMs" to wakeMs, "delivered" to wasDelivered, "fetched" to fetchedCount,
            "added" to added, "skipped" to r.skipped, "unstored" to r.unstored,
            "gapMs" to gapMs, "empty" to emptyCount, *f.fields(), worthy = true)
    }

    /** What a wake's fetch did. */
    private class Fetch(
        val fetched: Int = 0,     // chats whose newest messages were fetched
        val added: Int = 0,       // messages newer than the stored newest
        val skipped: Int = 0,     // chats skipped: already fetched at this last-message time
        val unstored: Int = 0,    // chats whose last item the store still doesn't have after the fetch
    )

    /**
     * The newest chats whose last message is newer than the stored one: fetch
     * their newest messages and hand each to the live path, oldest first. The
     * store skips messages it already has, so nothing alerts twice.
     *
     * Both times are libgm's microseconds. A chat's last item may be one the
     * store never keeps (no message info: a status or a reaction-only update, or
     * a re-sync the live path skips), so its stored newest can stay older than
     * the list's last-message time for good: a chat already fetched at that same
     * time is skipped until the time changes, and counted as `unstored` once.
     */
    private fun fetchNewest(b: fi.mirrormsg.mirrorbridge.Bridge): Fetch {
        val ctx: Context = Mirror.appContext ?: return Fetch()
        val convos = try {
            JSONObject(b.listConversations(FETCH_CHATS.toLong())).optJSONArray("conversations")
        } catch (e: Exception) {
            LogStore.w(TAG, "Google wake: list failed: ${Pii.err(e.message)}")
            null
        } ?: return Fetch()
        var fetched = 0
        var added = 0
        var skipped = 0
        var unstored = 0
        for (i in 0 until minOf(convos.length(), FETCH_CHATS)) {
            val c = convos.optJSONObject(i) ?: continue
            val id = c.optString("conversationID")
            if (id.isEmpty()) continue
            val last = c.optString("lastMessageTimestamp").toLongOrNull() ?: 0L
            val stored = MessageStore.newestTimestamp(ctx, id)
            if (last != 0L && last <= stored) continue
            if (last != 0L && fetchedAt[id] == last) {
                skipped++
                continue
            }
            val msgs = try {
                JSONObject(b.fetchMessages(id, FETCH_MESSAGES, "")).optJSONArray("messages")
            } catch (e: Exception) {
                LogStore.w(TAG, "Google wake: fetch failed: ${Pii.err(e.message)}")
                null
            } ?: continue
            fetched++
            val list = (0 until msgs.length()).mapNotNull { msgs.optJSONObject(it) }
                .sortedBy { it.optString("timestamp").toLongOrNull() ?: 0L }
            for (m in list) {
                if ((m.optString("timestamp").toLongOrNull() ?: 0L) > stored) added++
                LiveRouter.ingestLiveMessage("google", m.toString())
            }
            if (last != 0L) {
                fetchedAt[id] = last
                if (MessageStore.newestTimestamp(ctx, id) < last) unstored++
            }
        }
        if (fetchedAt.size > 64) fetchedAt.clear()   // only the newest few chats matter
        return Fetch(fetched, added, skipped, unstored)
    }
}

/** One Google Messages notification, as far as the wake needs it: never its text or sender. */
internal class NotifFacts(
    val key: String,
    /** The notification channel's id, digits masked. */
    val channelId: String,
    val category: String?,
    val flags: Int,
    /** MessagingStyle messages in it, or -1 if it has none. */
    val msgCount: Int,
    /** Wall-clock ms of its newest message (MessagingStyle), else its `when`. */
    val newestAt: Long,
) {
    /** Set by [NotifJudge]: the key was already seen (a re-post). */
    var isUpdate = false
    /** Set by [NotifJudge]: how old its newest message was when posted, ms (-1 unknown). */
    var ageMs = -1L

    fun fields(): Array<Pair<String, Any?>> = arrayOf(
        "channel" to channelId, "category" to (category ?: "none"), "flags" to flags,
        "update" to isUpdate, "msgs" to msgCount, "ageS" to if (ageMs < 0) -1L else ageMs / 1000)

    companion object {
        fun maskDigits(s: String): String =
            s.take(48).map { if (it.isDigit()) '#' else it }.joinToString("")
    }
}

/**
 * Does a Messages notification say a new message came? Only category `msg`
 * counts, and only a new key, or a known key whose newest message is newer or
 * whose message count went up; never a re-post of one already seen.
 * Remembers each key it saw. The newest message's age is only noted
 * ([NotifFacts.ageMs]): a text the phone got late (Doze) can carry its send
 * time, and that's the one the wake is for.
 */
internal class NotifJudge(private val cap: Int = 32) {
    private val seen = LinkedHashMap<String, LongArray>()   // key -> [newestAt, msgCount]

    /** Why [f] isn't a new text ("category", "update"), or null when it is. */
    @Synchronized
    fun verdict(f: NotifFacts, nowWall: Long): String? {
        f.ageMs = if (f.newestAt > 0L) maxOf(0L, nowWall - f.newestAt) else -1L
        if (f.category != MSG_CATEGORY) return "category"
        val prev = if (f.key.isEmpty()) null else seen.remove(f.key)
        f.isUpdate = prev != null
        if (f.key.isNotEmpty()) {
            seen[f.key] = longArrayOf(maxOf(f.newestAt, prev?.get(0) ?: 0L), f.msgCount.toLong())
            while (seen.size > cap) seen.remove(seen.keys.first())
        }
        if (prev != null && f.newestAt <= prev[0] && f.msgCount <= prev[1]) return "update"
        return null
    }

    companion object {
        /** Notification.CATEGORY_MESSAGE. */
        const val MSG_CATEGORY = "msg"
    }
}
