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
 *    notification and the bridge hasn't delivered that message within the
 *    grace ([graceMs]: [GRACE_MS], [FAST_MS] just after a check found missed
 *    texts, none while Google throttles its pushes), the newest chats are
 *    fetched, so a message the session missed still reaches the watch. The
 *    session is woken ([fi.mirrormsg.mirrorbridge.Bridge.wake]) first only
 *    when it is really quiet: the long-poll is down, or nothing came from it
 *    for [QUIET_MS]. Only a notification that brings a new message counts
 *    ([NotifJudge]): category `msg`, and a new key or a newer or extra message
 *    in it, not a re-post of one already seen. Only its timing, message count,
 *    channel id, category and flags are read, never what it says or who from.
 * 3. "Delivered" means the bridge brought an incoming message at least as new
 *    as the notification's newest one ([delivered]), never just any message
 *    shortly before it.
 * 4. A counted notification is never dropped: one that comes while a check is
 *    waiting or running is folded into the next check, and one inside the
 *    back-off gap is checked when the gap ends. Only checks that found nothing
 *    keep a gap from the last one ([gapMs]); one that found messages keeps none,
 *    and neither does one whose notification was for a chat's newest item that
 *    isn't a text (a reaction, [explained]).
 *    A chat already fetched at its current last-message time isn't fetched
 *    again ([fetchNewest]).
 * 5. While Google throttles its pushes, "stopped typing" still comes at once,
 *    seconds before the phone's notification. It names the chat, so that chat
 *    alone is fetched ([ChatChecks], [fetchChat]). The notification's check
 *    still runs after it, for the chats that send no typing events and for a
 *    text that wasn't there yet. The two never wait for each other: a request
 *    the phone doesn't answer takes a minute to give up.
 *
 * Every call is safe from any thread and never throws.
 */
object GoogleLiveness {
    private const val TAG = "GoogleLive"
    private const val MESSAGES_PKG = "com.google.android.apps.messaging"

    /** How long after the phone's notification the bridge has to deliver. */
    private const val GRACE_MS = 10_000L
    /** The same just after a check found missed texts. While Google throttles there is none. */
    internal const val FAST_MS = 2_000L
    /** How long after a check that found missed texts the grace stays short. */
    private const val HOT_MS = 5 * 60_000L
    /** A throttle with no `PUSH_THROTTLE_ENDED` is taken as over after this long. */
    private const val THROTTLE_MAX_MS = 15 * 60_000L
    /** A bridge message this much older than the notification's newest still matches it (clocks). */
    internal const val MATCH_MS = 2_000L
    /** The session is woken before the fetch only when it was silent this long (or is down). */
    private const val QUIET_MS = 60_000L
    /** The gap after the first check in a row that found nothing (it doubles after each). */
    private const val WAKE_GAP_MS = 60_000L
    /** The longest the gap grows to after checks in a row that found nothing. */
    private const val MAX_WAKE_GAP_MS = 60 * 60_000L
    /** A fetched message older than this isn't alerted (LiveRouter's recency gate). */
    private const val FOUND_LATE_MS = 2 * 60 * 60_000L
    /** How many of the newest chats are checked. */
    private const val FETCH_CHATS = 3
    private const val FETCH_MESSAGES = 5L

    /** The status of a picture the phone hasn't finished downloading. */
    private const val DOWNLOADING = "INCOMING_AUTO_DOWNLOADING"

    /** Code words the `gwake` event carries, for the diagnostic logs' word list. */
    val WORDS: List<String> = listOf("gwake", "reconnect", "active", "failed", "waitedMs",
        "silentMs", "wakeMs", "delivered", "fetched", "added", "skipped", "unstored", "gapMs",
        "empty", "gnotif", "why", "channel", "category", "flags", "update", "msgs", "ageS",
        "none", "throttled", "had", "lagMs", "foundLate", "glate", "ageMs", "texts",
        "notif", "fetchMs", "waiting", ChatChecks.TYPING, ChatChecks.PICTURE)

    @Volatile private var lastEventAt = 0L     // elapsedRealtime of the bridge's last event
    /** Wall-clock ms of the newest incoming message the bridge delivered. */
    @Volatile private var newestInAt = 0L
    @Volatile private var lastWakeAt = 0L      // ... of the last check that fetched
    @Volatile private var waking = false
    /** Checks in a row that found nothing (no bridge message, nothing fetched). */
    @Volatile private var emptyWakes = 0
    /** elapsedRealtime until which Google is taken as throttling its pushes. */
    @Volatile private var throttledUntil = 0L
    /** elapsedRealtime until which the grace stays short after a check found missed texts. */
    @Volatile private var hotUntil = 0L
    /** Did the long-poll last say it was down? */
    @Volatile private var listenDown = false

    // Counted notifications not checked yet (guarded by `this`).
    private var checkPending = false
    private var pendingPostedAt = 0L   // elapsedRealtime of the first one
    private var pendingNewestAt = 0L   // wall-clock ms of the newest message in any of them
    private var pendingCount = 0
    private var pendingFacts: NotifFacts? = null

    private val judge = NotifJudge()
    /** Per chat, the list's last-message time already fetched by a check. */
    private val fetchedAt = ConcurrentHashMap<String, Long>()

    /** The chats to fetch by name; [fetchingChats] while a thread does it (guarded by `this`). */
    private val chats = ChatChecks()
    private var fetchingChats = false

    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val checkRun = Runnable { check() }
    private val chatsRun = Runnable { fetchDueChats() }

    // libgm events (forwarded as EVENT with their Go type) that are state changes.
    private val STATES = setOf(
        "ClientReady", "AuthTokenRefreshed", "ListenFatalError", "ListenTemporaryError",
        "ListenRecovered", "PhoneNotResponding", "PhoneRespondingAgain", "PingFailed",
        "NoDataReceived", "HackySetActiveMayFail")
    private val DOWN = setOf("ListenFatalError", "ListenTemporaryError", "LoggedOut")
    private val UP = setOf("ClientReady", "ListenRecovered")

    /** Every event the Google bridge's sink gets (headless or MainActivity's). */
    fun onBridgeEvent(eventType: String, jsonPayload: String) {
        try {
            val now = SystemClock.elapsedRealtime()
            val silentMs = if (lastEventAt == 0L) -1L else now - lastEventAt
            lastEventAt = now
            if (eventType == "MESSAGE") {
                noteMessage(jsonPayload)
                return
            }
            if (eventType == "TYPING") {
                noteTyping(jsonPayload, now)
                return
            }
            val state = stateOf(eventType, jsonPayload) ?: return
            when (state) {
                "Alert_PUSH_THROTTLE_STARTED" -> {
                    if (!throttled(now)) chats.unpause()
                    throttledUntil = now + THROTTLE_MAX_MS
                }
                "Alert_PUSH_THROTTLE_ENDED" -> throttledUntil = 0L
                in DOWN -> listenDown = true
                in UP -> listenDown = false
            }
            LogStore.i(TAG, "Google state $state (bridge silent ${silentMs / 1000} s before)")
        } catch (_: Throwable) {
        }
    }

    /** An incoming message from the bridge: note its time (wall-clock ms). Outgoing ones don't count. */
    private fun noteMessage(jsonPayload: String) {
        val m = JSONObject(jsonPayload)
        if (isMine(m)) return
        val at = toMs(m.optString("timestamp").toLongOrNull() ?: 0L)
        if (at > newestInAt) {
            newestInAt = at
            chats.unpause()
        }
    }

    /** Someone started or stopped typing. Only "stopped" during a throttle does anything. */
    private fun noteTyping(jsonPayload: String, now: Long) {
        if (!throttled(now)) return
        val t = JSONObject(jsonPayload)
        if (chats.typing(t.optString("conversationID"), t.optBoolean("started"), true, now)) armChats()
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
            val nowWall = System.currentTimeMillis()
            val what = judge.verdict(f, nowWall)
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
            val now = SystemClock.elapsedRealtime()
            val newestAt = if (f.newestAt > 0L) f.newestAt else nowWall
            synchronized(this) {
                if (pendingCount == 0) pendingPostedAt = now
                pendingCount++
                if (newestAt > pendingNewestAt) pendingNewestAt = newestAt
                pendingFacts = f
                // A check already waiting covers this one too; a check running
                // now schedules the next one when it ends.
                if (checkPending || waking) return
                checkPending = true
            }
            handler.postDelayed(checkRun, graceMs(throttled(now), now < hotUntil))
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

    private fun throttled(now: Long) = now < throttledUntil

    /** How long the bridge gets after a notification before the check. */
    internal fun graceMs(throttled: Boolean, hot: Boolean): Long =
        if (throttled) 0L else if (hot) FAST_MS else GRACE_MS

    /** The gap a wake keeps from the last one: doubles with each wake in a row that found nothing. */
    internal fun wakeGapMs(empty: Int): Long =
        minOf(WAKE_GAP_MS shl minOf(empty, 10), MAX_WAKE_GAP_MS)

    /** The gap a check keeps from the last fetch: none after one that found something. */
    internal fun gapMs(empty: Int): Long = if (empty <= 0) 0L else wakeGapMs(empty)

    /**
     * Did the bridge deliver the notification's text? Only if an incoming
     * message at least as new as the notification's newest one came (within
     * [MATCH_MS], for clocks). Both wall-clock ms.
     */
    internal fun delivered(newestIn: Long, notifNewestAt: Long): Boolean =
        newestIn > 0L && newestIn >= notifNewestAt - MATCH_MS

    /**
     * Was the notification for a chat's last item that the store doesn't keep?
     * A reaction posts a notification like a text's and moves the chat's
     * last-message time, but brings no new message. Only an item as new as the
     * notification counts ([delivered]). [last] (the chat list's) and [stored]
     * (the store's newest, after the chat was fetched at [last]) are libgm's times.
     */
    internal fun explained(last: Long, stored: Long, notifNewestAt: Long): Boolean =
        last > stored && delivered(toMs(last), notifNewestAt)

    /** Checks in a row that found nothing, after one more check. */
    internal fun emptyAfter(before: Int, found: Boolean): Int = if (found) 0 else before + 1

    /** libgm's microseconds (or ms) to ms. */
    internal fun toMs(ts: Long): Long = if (ts > 1_000_000_000_000_000L) ts / 1000 else ts

    private fun check() {
        val now = SystemClock.elapsedRealtime()
        val p = synchronized(this) {
            checkPending = false
            val pf = pendingFacts
            if (pendingCount == 0 || pf == null) null
            else Pending(pendingPostedAt, pendingNewestAt, pendingCount, pf)
        } ?: return
        val postedAt = p.postedAt
        val newestAt = p.newestAt
        val count = p.count
        val f = p.facts
        val waitedMs = now - postedAt
        val newestIn = newestInAt
        val lagMs = newestAt - newestIn
        if (delivered(newestIn, newestAt)) {
            // The bridge delivered: nothing to do, and the alarm was a real text.
            // Logged so a review can see the check ran.
            clearPending()
            emptyWakes = 0
            LogStore.i(TAG, "Messages notification: bridge delivered (checked after ${waitedMs / 1000} s, " +
                "notifications $count)")
            return
        }
        val gapMs = gapMs(emptyWakes)
        val sinceWake = now - lastWakeAt
        if (lastWakeAt != 0L && sinceWake < gapMs) {
            // Never dropped: checked again when the gap ends.
            val left = gapMs - sinceWake
            synchronized(this) {
                if (checkPending) return
                checkPending = true
            }
            LogStore.i(TAG, "Messages notification with no bridge message; checked ${sinceWake / 1000} s ago, " +
                "checking again in ${(left + 999) / 1000} s")
            handler.postDelayed(checkRun, left)
            return
        }
        val b = Mirror.bridge ?: run { clearPending(); return }
        synchronized(this) {
            clearPending()
            waking = true
        }
        val silentMs = if (lastEventAt == 0L) -1L else now - lastEventAt
        lastWakeAt = now
        thread(name = "google-wake") {
            try {
                wake(b, waitedMs, silentMs, gapMs, newestAt, lagMs, count, f)
            } catch (e: Throwable) {
                LogStore.e(TAG, "Google wake failed", e)
            } finally {
                synchronized(this) { waking = false }
                afterWake()
            }
        }
    }

    /** The counted notifications one check covers. */
    private class Pending(val postedAt: Long, val newestAt: Long, val count: Int, val facts: NotifFacts)

    private fun clearPending() = synchronized(this) {
        pendingCount = 0
        pendingNewestAt = 0L
        pendingFacts = null
    }

    /** A notification that came while the check ran gets its own check now. */
    private fun afterWake() {
        val now = SystemClock.elapsedRealtime()
        val waited = synchronized(this) {
            if (pendingCount == 0 || checkPending || waking) null
            else {
                checkPending = true
                now - pendingPostedAt
            }
        } ?: return
        val grace = graceMs(throttled(now), now < hotUntil)
        handler.postDelayed(checkRun, maxOf(0L, grace - waited))
    }

    private fun wake(
        b: fi.mirrormsg.mirrorbridge.Bridge, waitedMs: Long, silentMs: Long, gapMs: Long,
        newestAt: Long, lagMs: Long, count: Int, f: NotifFacts,
    ) {
        val channelId = f.channelId
        val kind = f.category ?: "none"
        val isThrottled = throttled(SystemClock.elapsedRealtime())
        val connected = try { b.isConnected() } catch (_: Throwable) { true }
        // Woken first only when the session is really quiet; a fetch is what
        // brings the messages either way.
        val quiet = !connected || listenDown || silentMs < 0 || silentMs >= QUIET_MS
        val what = if (quiet) "waking the session and fetching" else "fetching"
        LogStore.w(TAG, "Messages notification but no Google message in ${waitedMs / 1000} s " +
            "(bridge silent ${silentMs / 1000} s, throttled=$isThrottled, newest bridge text " +
            "${lagMs / 1000} s older): $what " +
            "(notifications $count, channel $channelId, category $kind, " +
            "flags 0x${Integer.toHexString(f.flags)}, update=${f.isUpdate}, messages ${f.msgCount}, " +
            "newest ${f.ageMs / 1000} s old)")
        val t0 = SystemClock.elapsedRealtime()
        val how = if (!quiet) "none" else try {
            b.wake()
        } catch (e: Exception) {
            LogStore.w(TAG, "Google wake: ${Pii.err(e.message)}")
            "failed"
        }
        val wakeMs = SystemClock.elapsedRealtime() - t0
        var r = Fetch()
        val deliveredFirst = delivered(newestInAt, newestAt)
        if (!deliveredFirst) r = fetchNewest(b, newestAt)
        // Delivered while the fetch ran also counts as found.
        val wasDelivered = deliveredFirst || delivered(newestInAt, newestAt)
        val fetchedCount = r.fetched
        val added = r.added
        // A notification the fetch accounts for (a reaction) starts no back-off:
        // the next text would wait for it.
        val found = wasDelivered || r.wasStored || added > 0 || r.wasExplained
        emptyWakes = emptyAfter(emptyWakes, found)
        if (added > 0) {
            hotUntil = SystemClock.elapsedRealtime() + HOT_MS
            chats.unpause()
        }
        val emptyCount = emptyWakes
        LogStore.i(TAG, "Google wake: $how in $wakeMs ms; delivered meanwhile=$wasDelivered, " +
            "chats fetched=$fetchedCount, messages new=$added, already had it=${r.wasStored}, " +
            "chats already fetched=${r.skippedCount}, last item not kept=${r.unstoredCount}, " +
            "notification was for it=${r.wasExplained}, " +
            "found late=${r.lateCount}; empty checks in a row=$emptyCount, " +
            "next gap ${gapMs(emptyCount) / 1000} s")
        Diag.event("gwake", "why" to "notif", "how" to how, "waitedMs" to waitedMs, "silentMs" to silentMs,
            "wakeMs" to wakeMs, "delivered" to wasDelivered, "fetched" to fetchedCount,
            "added" to added, "skipped" to r.skippedCount, "unstored" to r.unstoredCount,
            "gapMs" to gapMs, "empty" to emptyCount, "throttled" to isThrottled, "had" to r.wasStored,
            "lagMs" to lagMs, "texts" to count, "foundLate" to r.lateCount, *f.fields(),
            worthy = true)
    }

    /** Runs [fetchDueChats] when the next chat is due. */
    private fun armChats() {
        synchronized(this) {
            if (fetchingChats) return      // armed again when that ends
            val at = chats.nextAt() ?: return
            handler.removeCallbacks(chatsRun)
            handler.postDelayed(chatsRun, maxOf(0L, at - SystemClock.elapsedRealtime()))
        }
    }

    private fun fetchDueChats() {
        val due = synchronized(this) {
            if (fetchingChats) return
            chats.take(SystemClock.elapsedRealtime()).also { fetchingChats = it.isNotEmpty() }
        }
        if (due.isEmpty()) {
            armChats()
            return
        }
        thread(name = "google-chats") {
            try {
                for (d in due) fetchChat(d)
            } catch (e: Throwable) {
                LogStore.e(TAG, "Google chat check failed", e)
            } finally {
                synchronized(this) { fetchingChats = false }
                armChats()
            }
        }
    }

    /**
     * One chat's newest messages, for [d]'s reason. One that finds nothing leaves
     * the notification checks' back-off as it is; one that finds a text ends it.
     */
    private fun fetchChat(d: ChatChecks.Due) {
        val ctx: Context = Mirror.appContext ?: return
        val b = Mirror.bridge ?: return
        val kind = d.why
        val stored = MessageStore.newestTimestamp(ctx, d.chat)
        // Nothing stored to compare with: older texts would alert as new ones.
        // The notification's check fetches the chat once a text really came.
        if (stored == 0L) return
        val isThrottled = throttled(SystemClock.elapsedRealtime())
        val t0 = SystemClock.elapsedRealtime()
        val got = try {
            ingest(d.chat, stored, b.fetchMessages(d.chat, FETCH_MESSAGES, ""))
        } catch (e: Exception) {
            LogStore.w(TAG, "Google $kind check: fetch failed: ${Pii.err(e.message)}")
            null
        }
        val waitedMs = t0 - d.askedAt
        val fetchMs = SystemClock.elapsedRealtime() - t0
        val added = got?.added ?: 0
        val ageMs = got?.newestAgeMs ?: -1L
        val isWaiting = got?.waiting ?: false
        // By what the store kept: an item it never keeps is "new" in every fetch.
        val wasFound = got != null && MessageStore.newestTimestamp(ctx, d.chat) > stored
        if (wasFound) {
            chats.unpause()
            synchronized(this) {
                emptyWakes = 0
                hotUntil = SystemClock.elapsedRealtime() + HOT_MS
                // A notification's check the back-off put off doesn't wait for it now.
                if (checkPending) {
                    checkPending = false
                    handler.removeCallbacks(checkRun)
                }
            }
            afterWake()
        } else if (kind == ChatChecks.TYPING) {
            chats.typingFoundNothing()
        }
        LogStore.i(TAG, "Google $kind check: fetched after $waitedMs ms in $fetchMs ms " +
            "(throttled=$isThrottled); messages new=$added, stored=$wasFound, " +
            "newest $ageMs ms old, picture still downloading=$isWaiting")
        Diag.event("gwake", "why" to kind, "waitedMs" to waitedMs, "fetchMs" to fetchMs,
            "fetched" to if (got == null) 0 else 1, "added" to added, "ageMs" to ageMs,
            "waiting" to isWaiting, "foundLate" to (got?.lateCount ?: 0), "throttled" to isThrottled,
            worthy = wasFound, carry = !wasFound)
    }

    /** What a check's fetch did. */
    private class Fetch(
        val fetched: Int = 0,     // chats whose newest messages were fetched
        val added: Int = 0,       // messages newer than the stored newest
        val skippedCount: Int = 0,   // chats skipped: already fetched at this last-message time
        val unstoredCount: Int = 0,  // chats whose last item the store still doesn't have after the fetch
        val wasStored: Boolean = false, // the newest chat was already stored up to the notification's text
        val wasExplained: Boolean = false, // the notification was for a last item the store doesn't keep
        val lateCount: Int = 0,      // incoming messages new to the store but too old to alert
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
     * When such an item is as new as the notification, it's what the
     * notification was for ([explained]).
     *
     * A fetched incoming message new to the store but older than LiveRouter's
     * recency gate (a text the session missed for hours) doesn't alert; it is
     * logged as found late, with its own `glate` event, so a review counts it.
     */
    private fun fetchNewest(b: fi.mirrormsg.mirrorbridge.Bridge, notifNewestAt: Long): Fetch {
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
        var had = false
        var forLastItem = false
        var foundLate = 0
        for (i in 0 until minOf(convos.length(), FETCH_CHATS)) {
            val c = convos.optJSONObject(i) ?: continue
            val id = c.optString("conversationID")
            if (id.isEmpty()) continue
            val last = c.optString("lastMessageTimestamp").toLongOrNull() ?: 0L
            val stored = MessageStore.newestTimestamp(ctx, id)
            if (last != 0L && last <= stored) {
                // The newest chat already holds the notification's text: the app had it.
                if (i == 0 && delivered(toMs(last), notifNewestAt)) had = true
                // Unless what it holds is a picture's first stage: look again now.
                if (!chats.takePicture(id)) continue
            } else if (last != 0L && fetchedAt[id] == last) {
                skipped++
                if (explained(last, stored, notifNewestAt)) forLastItem = true
                continue
            }
            val got = try {
                ingest(id, stored, b.fetchMessages(id, FETCH_MESSAGES, ""))
            } catch (e: Exception) {
                LogStore.w(TAG, "Google wake: fetch failed: ${Pii.err(e.message)}")
                null
            } ?: continue
            fetched++
            added += got.added
            foundLate += got.lateCount
            if (last != 0L) {
                fetchedAt[id] = last
                val kept = MessageStore.newestTimestamp(ctx, id)
                if (kept < last) unstored++
                if (explained(last, kept, notifNewestAt)) forLastItem = true
            }
        }
        if (fetchedAt.size > 64) fetchedAt.clear()   // only the newest few chats matter
        return Fetch(fetched, added, skipped, unstored, had, forLastItem, foundLate)
    }

    /** What a chat's fetched messages held. */
    private class Got(
        val added: Int,          // messages newer than the stored newest
        val lateCount: Int,      // incoming ones among them too old to alert
        val newestAgeMs: Long,   // how old the newest incoming one among them was; -1 none
        val waiting: Boolean,    // a picture is still downloading: the chat is fetched again
    )

    /**
     * Hands a chat's fetched messages ([json], libgm's answer) to the live path,
     * oldest first. [stored] is the chat's newest stored time before the fetch.
     * Null when the answer has no messages.
     */
    private fun ingest(chat: String, stored: Long, json: String): Got? {
        val msgs = JSONObject(json).optJSONArray("messages") ?: return null
        val list = (0 until msgs.length()).mapNotNull { msgs.optJSONObject(it) }
            .sortedBy { it.optString("timestamp").toLongOrNull() ?: 0L }
        val nowWall = System.currentTimeMillis()
        var added = 0
        var late = 0
        var newestAgeMs = -1L
        var waiting = false
        for (m in list) {
            val ts = m.optString("timestamp").toLongOrNull() ?: 0L
            if (ts > stored) {
                added++
                val ageMs = nowWall - toMs(ts)
                if (!isMine(m)) {
                    newestAgeMs = maxOf(0L, ageMs)
                    if (ageMs > FOUND_LATE_MS) {
                        late++
                        LogStore.w(TAG, "Google wake: missed, found late: a text ${ageMs / 60_000} min " +
                            "old that the session never delivered (too old to alert)")
                        Diag.event("glate", "ageMs" to ageMs, worthy = true)
                    }
                }
            }
            LiveRouter.ingestLiveMessage("google", m.toString())
            if (m.optJSONObject("messageStatus")?.optString("status") == DOWNLOADING &&
                chats.pictureWaiting(chat, m.optString("messageID"), SystemClock.elapsedRealtime())) {
                waiting = true
            }
        }
        if (waiting) armChats()
        return Got(added, late, newestAgeMs, waiting)
    }

    /** LiveRouter's tolerant read of a message's direction. */
    private fun isMine(m: JSONObject): Boolean {
        val sp = m.optJSONObject("senderParticipant")
        val status = m.optJSONObject("messageStatus")?.optString("status") ?: ""
        return (sp?.optBoolean("isMe", false) ?: false) || m.optBoolean("isMe", false) ||
            m.optBoolean("fromMe", false) || status.startsWith("OUTGOING")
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
