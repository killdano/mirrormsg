package com.dano.mirrormsg

import android.os.SystemClock

/**
 * Diagnostic logs (test builds): each network's connection, as `conn` events,
 * which move on to the next uploaded window when theirs is dropped as idle
 * (MsgDiagSink), so an hour with no messages still shows what the connection
 * did.
 *
 * - `what=net_state`, `svc`, `state` connected/disconnected/reconnecting,
 *   `silentMs` (since that network's last data; -1 unknown): when a bridge
 *   reports a change. A whatsmeow drop also carries the time since the
 *   bridge reported login (elapsed and awake), ping counts, and a numeric
 *   close code or a fixed error category. Messenger's encrypted socket is
 *   independent of its main connection.
 * - Google only: `what=google_alert`, `type` (libgm's alert name), and
 *   `what=google_listen`, `state` (libgm's error or recovery event, its Go type
 *   name only, never its detail text).
 *
 * [lastDataMs] adds to an `incoming`: how long the network had been silent
 * before it.
 *
 * Every value is a code word from [WORDS], a network id, a count or a time.
 * Like [Diag], nothing is kept or sent unless the diagnostic logs are
 * recording, and nothing here throws.
 */
object ConnDiag {

    const val CONNECTED = "connected"
    const val DISCONNECTED = "disconnected"
    const val RECONNECTING = "reconnecting"

    /** A gap shorter than this is the same burst (a message's stages, a list refresh). */
    private const val GAP_MIN_MS = 5_000L

    /** A silence counts for an `incoming` when it ended this recently. */
    private const val GAP_RECENT_MS = 60_000L

    /**
     * libgm's alert names (gmproto.AlertType), for the word check: they reach
     * events and log lines as values, so the build's scan of log literals
     * doesn't see them, and they'd be shaped.
     */
    val GOOGLE_ALERTS: List<String> = listOf(
        "ALERT_TYPE_UNKNOWN", "BROWSER_INACTIVE", "BROWSER_ACTIVE", "MOBILE_DATA_CONNECTION",
        "MOBILE_WIFI_CONNECTION", "MOBILE_BATTERY_LOW", "MOBILE_BATTERY_RESTORED",
        "BROWSER_INACTIVE_FROM_TIMEOUT", "BROWSER_INACTIVE_FROM_INACTIVITY", "RCS_CONNECTION",
        "OBSERVER_REGISTERED", "MOBILE_DATABASE_SYNCING", "MOBILE_DATABASE_SYNC_COMPLETE",
        "MOBILE_DATABASE_SYNC_STARTED", "MOBILE_DATABASE_PARTIAL_SYNC_COMPLETED",
        "MOBILE_DATABASE_PARTIAL_SYNC_STARTED", "CONTACTS_REFRESH_STARTED", "CONTACTS_REFRESH_COMPLETED",
        "DISCONNECTED_FROM_SATELLITE", "BR_MESSAGE_RESTORING", "BR_MESSAGE_RESTORE_COMPLETED",
        "BR_MESSAGE_RESTORE_STARTED", "PUSH_THROTTLING", "PUSH_THROTTLE_STARTED", "PUSH_THROTTLE_ENDED",
        "PUSH_THROTTLE_STARTED_IN_DARK_LAUNCH", "PUSH_THROTTLE_ENDED_IN_DARK_LAUNCH",
        "PUSH_THROTTLING_IN_DARK_LAUNCH",
    )

    /** libgm's connection events (Go type names) and what each says about the long-poll. */
    private val GOOGLE_LISTEN: Map<String, String?> = linkedMapOf(
        "ClientReady" to CONNECTED,
        "ListenRecovered" to CONNECTED,
        "ListenTemporaryError" to RECONNECTING,
        "PingFailed" to RECONNECTING,
        "ListenFatalError" to DISCONNECTED,
        // The connection to Google is up; the phone (or the data) is what's missing.
        "NoDataReceived" to null,
        "PhoneNotResponding" to null,
        "PhoneRespondingAgain" to null,
        "HackySetActiveMayFail" to null,
    )

    private const val FB_E2EE = "facebook_e2ee"
    private val READ_ERRORS = setOf("connect", "eof", "reset", "timeout", "canceled", "other", "unknown")

    /** whatsmeow's connection events on WhatsApp and Messenger's encrypted socket. */
    private val WHATSAPP_EVENTS: Map<String, String> = mapOf(
        "Disconnected" to RECONNECTING,      // whatsmeow redials by itself
        "KeepAliveTimeout" to RECONNECTING,
        "StreamReplaced" to DISCONNECTED,
        "KeepAliveRestored" to CONNECTED,
    )

    /** Bridge event types that are the bridge's own log text, not data from the network. */
    private val NOT_DATA = setOf(
        "DIAG", "XDIAG", "IGDIAG", "XLOG", "IGLOG", "MXLOG", "TABLEDUMP", "PAIR_LOG", "PAIR_STEP",
        "PAIR_FAILED", "PAIR_ERROR", "PAIR_TIMEOUT", "LOGGED_OUT", "DISCONNECTED",
    )

    /** Every code word this file puts in an event as a value, for the diagnostic logs' word list. */
    val WORDS: List<String> =
        listOf(CONNECTED, DISCONNECTED, RECONNECTING, "SOCKET_ERROR", "RECONNECTED", "lastDataMs") +
            GOOGLE_ALERTS + GOOGLE_LISTEN.keys + WHATSAPP_EVENTS.keys + FB_E2EE + READ_ERRORS

    private class Net {
        var state: String? = null
        var loginMs: Long? = null
        var loginUptime = 0L
        var lastData = 0L      // elapsedRealtime of the last data; 0 none yet
        var gap = 0L           // the last silence of GAP_MIN_MS or more
        var gapEnd = 0L        // when it ended
    }

    private val nets = HashMap<String, Net>()

    /** The clock (elapsedRealtime); tests replace it. */
    @Volatile
    internal var clock: () -> Long = { SystemClock.elapsedRealtime() }

    /** Unlike elapsedRealtime, uptimeMillis stops in deep sleep. */
    @Volatile
    internal var uptime: () -> Long = { SystemClock.uptimeMillis() }

    private fun net(svc: String): Net = nets.getOrPut(svc) { Net() }

    /**
     * One event from [svc]'s bridge sink, before the sink handles it. Notes
     * data, and reports the connection changes the bridges announce: Google's
     * alerts and libgm events, `CONNECTED`, `READY`, `DISCONNECTED`,
     * `LOGGED_OUT`, Messenger's socket alerts and whatsmeow's keep-alive events.
     */
    fun bridgeEvent(svc: String, eventType: String, payload: String?) {
        if (!Diag.active) return
        try {
            if (svc == "facebook" && eventType == "FBE2EE") {
                when (optString(payload, "step")) {
                    "event" -> socketEvent(FB_E2EE, optString(payload, "type").substringAfterLast('.'), payload)
                    "MESSAGE" -> heard(FB_E2EE)
                    "teardown", "FAIL" -> state(FB_E2EE, DISCONNECTED)
                }
                return // Socket diagnostics are not data on the main Messenger connection.
            }
            if (svc == "whatsapp" && eventType == "CONNECTED") {
                socketEvent(svc, "Connected", payload)
                return
            }
            var state: String? = null
            var data = eventType !in NOT_DATA
            when (eventType) {
                "CONNECTED", "READY" -> state = CONNECTED
                "LOGGED_OUT" -> state = DISCONNECTED
                // Signal: a clean shutdown or a fatal error stays down; anything else redials.
                "DISCONNECTED" -> {
                    val err = optString(payload, "error")
                    state = if (err == "shutdown" || err.startsWith("fatal")) DISCONNECTED else RECONNECTING
                }
                "USER_ALERT" -> {
                    val type = optString(payload, "alertType")
                    if (svc == "google") {
                        Diag.event("conn", "what" to "google_alert", "svc" to svc,
                            "type" to type.takeIf { it in GOOGLE_ALERTS })
                    }
                    when (type) {
                        "SOCKET_ERROR" -> { state = RECONNECTING; data = false }
                        "RECONNECTED" -> state = CONNECTED
                    }
                }
                "EVENT" -> {
                    val type = goType(payload)
                    if (svc == "google" && GOOGLE_LISTEN.containsKey(type)) {
                        Diag.event("conn", "what" to "google_listen", "svc" to svc, "state" to type)
                        state = GOOGLE_LISTEN[type]
                        data = state == CONNECTED
                    } else if (svc == "whatsapp" && WHATSAPP_EVENTS.containsKey(type)) {
                        socketEvent(svc, type, payload)
                        return
                    }
                }
            }
            if (state != null) state(svc, state)
            if (data) heard(svc)
        } catch (_: Throwable) {
        }
    }

    private fun socketEvent(svc: String, type: String, payload: String?) {
        val state = when (type) {
            "Connected" -> CONNECTED
            "LoggedOut" -> DISCONNECTED
            else -> WHATSAPP_EVENTS[type] ?: return
        }
        transition(svc, state, login = type == "Connected", drop = payload.takeIf { type == "Disconnected" })
        if (state == CONNECTED) heard(svc)
    }

    fun state(svc: String, state: String) = transition(svc, state)

    private fun transition(svc: String, state: String, login: Boolean = false, drop: String? = null) {
        if (!Diag.active) return
        val silentMs: Long
        var loginMs = -1L
        var awakeMs = -1L
        synchronized(nets) {
            val n = net(svc)
            val now = clock()
            if (login) {
                n.loginMs = now
                n.loginUptime = uptime()
            }
            if (drop != null) {
                n.loginMs?.let {
                    loginMs = now - it
                    awakeMs = uptime() - n.loginUptime
                }
            }
            if (state == DISCONNECTED || drop != null) n.loginMs = null
            // A timeout may already have set reconnecting. The actual socket
            // close still matters, and a restored ping is not a new login.
            if (n.state == state && drop == null) return
            n.state = state
            silentMs = if (n.lastData == 0L) -1 else now - n.lastData
        }
        val details = if (drop == null) emptyArray() else {
            val code = count(drop, "closeCode").takeIf { it in 1000..4999 }
            arrayOf(
                "sinceLoginMs" to loginMs, "awakeMs" to awakeMs,
                "pingsSent" to count(drop, "pingsSent"), "pingsAnswered" to count(drop, "pingsAnswered"),
                if (code != null) "closeCode" to code
                else "readError" to (optString(drop, "readError").takeIf { it in READ_ERRORS } ?: "unknown"),
            )
        }
        Diag.event("conn", "what" to "net_state", "svc" to svc, "state" to state, "silentMs" to silentMs, *details)
    }

    /** Only nonnegative numbers from the bridge's flat JSON, never raw error or reason text. */
    private fun count(payload: String, key: String): Long =
        Regex(""""$key"\s*:\s*([0-9]{1,10})\s*[,}]""").find(payload)?.groupValues?.get(1)?.toLongOrNull() ?: -1L

    /** Data arrived on [svc]'s connection (any event from its bridge, a message). */
    fun heard(svc: String) {
        if (!Diag.active) return
        val now = clock()
        synchronized(nets) {
            val n = net(svc)
            if (n.lastData != 0L && now - n.lastData >= GAP_MIN_MS) {
                n.gap = now - n.lastData
                n.gapEnd = now
            }
            n.lastData = now
        }
    }

    /**
     * For an `incoming` on [svc]: how long its connection had been silent
     * before the burst this message came in (the last silence of 5 s or more,
     * when it ended within the last minute), else since its last data (0 when
     * data is flowing). -1: nothing heard from it since recording started.
     */
    fun lastDataMs(svc: String): Long {
        val now = clock()
        synchronized(nets) {
            val n = nets[svc] ?: return -1
            if (n.lastData == 0L) return -1
            if (n.gapEnd != 0L && now - n.gapEnd <= GAP_RECENT_MS) return n.gap
            return now - n.lastData
        }
    }

    /** `{"goType":"*events.PingFailed",...}` → `PingFailed`. */
    private fun goType(payload: String?): String {
        val t = optString(payload, "goType")
        return t.substringAfterLast('.').trimStart('*')
    }

    /**
     * A top-level string field of a bridge's JSON payload, by pattern: the
     * payloads here are small and flat, and protojson spaces them at random.
     */
    private fun optString(payload: String?, key: String): String {
        if (payload.isNullOrEmpty()) return ""
        return Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\"([^\"\\\\]*)\"").find(payload)?.groupValues?.get(1) ?: ""
    }
}
