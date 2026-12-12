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
 *   reports a change.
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

    /** whatsmeow's connection events (Go type names) that arrive as `EVENT`. */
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
            GOOGLE_ALERTS + GOOGLE_LISTEN.keys + WHATSAPP_EVENTS.keys

    private class Net {
        var state: String? = null
        var lastData = 0L      // elapsedRealtime of the last data; 0 none yet
        var gap = 0L           // the last silence of GAP_MIN_MS or more
        var gapEnd = 0L        // when it ended
    }

    private val nets = HashMap<String, Net>()

    /** The clock (elapsedRealtime); tests replace it. */
    @Volatile
    internal var clock: () -> Long = { SystemClock.elapsedRealtime() }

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
                        state = WHATSAPP_EVENTS[type]
                        data = state == CONNECTED
                    }
                }
            }
            if (state != null) state(svc, state)
            if (data) heard(svc)
        } catch (_: Throwable) {
        }
    }

    /** [svc]'s connection is now [state]: a `net_state` event when that's a change. */
    fun state(svc: String, state: String) {
        if (!Diag.active) return
        val silentMs: Long
        synchronized(nets) {
            val n = net(svc)
            if (n.state == state) return
            n.state = state
            silentMs = if (n.lastData == 0L) -1 else clock() - n.lastData
        }
        Diag.event("conn", "what" to "net_state", "svc" to svc, "state" to state, "silentMs" to silentMs)
    }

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
