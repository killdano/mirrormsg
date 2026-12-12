package com.dano.mirrormsg

import android.app.Notification
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import org.json.JSONObject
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
 *    reaches the watch. Only the fact that a notification posted is used,
 *    never what it says.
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
    /** After a wake, how long the bridge gets before the newest chats are fetched. */
    private const val AFTER_WAKE_MS = 4_000L
    /** How many of the newest chats are checked after a wake. */
    private const val FETCH_CHATS = 3
    private const val FETCH_MESSAGES = 5L

    /** Code words the `gwake` event carries, for the diagnostic logs' word list. */
    val WORDS: List<String> = listOf("gwake", "reconnect", "active", "failed", "waitedMs",
        "silentMs", "wakeMs", "delivered", "fetched", "added")

    @Volatile private var lastEventAt = 0L     // elapsedRealtime of the bridge's last event
    @Volatile private var lastMessageAt = 0L   // ... of its last MESSAGE
    @Volatile private var lastWakeAt = 0L
    @Volatile private var checkPending = false
    @Volatile private var waking = false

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

    /** Every notification the listener sees; only Google Messages' own message ones count. */
    fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            if (sbn.packageName != MESSAGES_PKG) return
            val n = sbn.notification ?: return
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
            if (n.category != null && n.category != Notification.CATEGORY_MESSAGE) return
            if (Mirror.bridge == null) return          // no Google session here
            if (checkPending || waking) return
            val postedAt = SystemClock.elapsedRealtime()
            checkPending = true
            handler.postDelayed({ check(postedAt) }, GRACE_MS)
        } catch (_: Throwable) {
        }
    }

    private fun check(postedAt: Long) {
        checkPending = false
        val now = SystemClock.elapsedRealtime()
        val msgAt = lastMessageAt
        val waitedMs = now - postedAt
        if (msgAt != 0L && msgAt >= postedAt - EARLY_MS) {
            // The bridge delivered: nothing to do. Logged so a review can see the check ran.
            LogStore.i(TAG, "Messages notification: bridge delivered (checked after ${waitedMs / 1000} s)")
            return
        }
        val silentMs = if (lastEventAt == 0L) -1L else now - lastEventAt
        if (lastWakeAt != 0L && now - lastWakeAt < WAKE_GAP_MS) {
            LogStore.i(TAG, "Messages notification with no bridge message; woke ${(now - lastWakeAt) / 1000} s ago, not again")
            return
        }
        val b = Mirror.bridge ?: return
        lastWakeAt = now
        waking = true
        thread(name = "google-wake") {
            try {
                wake(b, postedAt, waitedMs, silentMs)
            } catch (e: Throwable) {
                LogStore.e(TAG, "Google wake failed", e)
            } finally {
                waking = false
            }
        }
    }

    private fun wake(b: fi.mirrormsg.mirrorbridge.Bridge, postedAt: Long, waitedMs: Long, silentMs: Long) {
        LogStore.w(TAG, "Messages notification but no Google message in ${waitedMs / 1000} s " +
            "(bridge silent ${silentMs / 1000} s): waking the session")
        val t0 = SystemClock.elapsedRealtime()
        val how = try {
            b.wake()
        } catch (e: Exception) {
            LogStore.w(TAG, "Google wake: ${Pii.err(e.message)}")
            "failed"
        }
        val wakeMs = SystemClock.elapsedRealtime() - t0
        try { Thread.sleep(AFTER_WAKE_MS) } catch (_: InterruptedException) {}
        val delivered = lastMessageAt >= postedAt - EARLY_MS && lastMessageAt != 0L
        var fetched = 0
        var added = 0
        if (!delivered) {
            val r = fetchNewest(b)
            fetched = r.first
            added = r.second
        }
        LogStore.i(TAG, "Google wake: $how in $wakeMs ms; delivered after wake=$delivered, " +
            "chats fetched=$fetched, messages new=$added")
        Diag.event("gwake", "how" to how, "waitedMs" to waitedMs, "silentMs" to silentMs,
            "wakeMs" to wakeMs, "delivered" to delivered, "fetched" to fetched,
            "added" to added, worthy = true)
    }

    /**
     * The newest chats whose last message is newer than the stored one: fetch
     * their newest messages and hand each to the live path, oldest first. The
     * store skips messages it already has, so nothing alerts twice.
     * Returns (chats fetched, messages newer than the stored newest).
     */
    private fun fetchNewest(b: fi.mirrormsg.mirrorbridge.Bridge): Pair<Int, Int> {
        val ctx: Context = Mirror.appContext ?: return 0 to 0
        val convos = try {
            JSONObject(b.listConversations(FETCH_CHATS.toLong())).optJSONArray("conversations")
        } catch (e: Exception) {
            LogStore.w(TAG, "Google wake: list failed: ${Pii.err(e.message)}")
            null
        } ?: return 0 to 0
        var fetched = 0
        var added = 0
        for (i in 0 until minOf(convos.length(), FETCH_CHATS)) {
            val c = convos.optJSONObject(i) ?: continue
            val id = c.optString("conversationID")
            if (id.isEmpty()) continue
            val last = c.optString("lastMessageTimestamp").toLongOrNull() ?: 0L
            val stored = MessageStore.newestTimestamp(ctx, id)
            if (last != 0L && last <= stored) continue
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
        }
        return fetched to added
    }
}
