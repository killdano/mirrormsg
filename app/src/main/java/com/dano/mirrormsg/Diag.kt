package com.dano.mirrormsg

/**
 * The app's side of "Diagnostic logs": what happened, for the reviewer
 * (session app `mirrormsg` in the backend's trip-review/SPEC.md). The code
 * that records and uploads is in the feedback module, which only test builds
 * have: it sets [sink]. Without a sink (release builds, or before the
 * Feedback kit is set up) every call here is one volatile read and nothing
 * else.
 *
 * Message content never goes in an event as itself: text goes in as [Text]
 * and names as [Name], which the sink turns into their shapes and lengths
 * before anything is recorded. Every other value is a count, a time, a flag,
 * a network id or a code word, and the upload check shapes any word in it
 * that isn't one of the app's own log words anyway.
 *
 * Every call is safe from any thread and never throws.
 */
object Diag {

    /** Text from a message (body, caption, reply): recorded as its shape. */
    class Text(val value: CharSequence?)

    /** A sender, contact, chat or group name: recorded as its length. */
    class Name(val value: CharSequence?)

    /** Where events and log lines go. Set by the feedback module (test builds). */
    interface Sink {
        /** True while recording: callers skip building events otherwise. */
        val active: Boolean

        /** One log line, as LogStore wrote it (scrubbed, tags still in). Must not log. */
        fun log(t: Long, level: String, tag: String, msg: String)

        /**
         * One event. [worthy]: something the reviewer should see happened (a
         * message arrived or went to the watch), so its window is uploaded.
         * [carry]: not worth an upload by itself, but the reviewer still
         * counts it (a silenced or muted message), so when its window is
         * dropped as idle it moves on to the next window that is uploaded.
         * [at]: when it happened (System.currentTimeMillis).
         */
        fun event(kind: String, fields: Map<String, Any?>, worthy: Boolean, carry: Boolean, at: Long)
    }

    @Volatile
    var sink: Sink? = null

    /** True while the diagnostic logs are recording. */
    val active: Boolean
        get() = try {
            sink?.active == true
        } catch (_: Throwable) {
            false
        }

    /** LogStore's hook: every line it writes. */
    fun log(t: Long, level: String, tag: String, msg: String) {
        val s = sink ?: return
        try {
            if (s.active) s.log(t, level, tag, msg)
        } catch (_: Throwable) {
        }
    }

    /** An event; see [Sink.event]. [at]: when it happened, for one told later; now without it. */
    fun event(kind: String, vararg fields: Pair<String, Any?>, worthy: Boolean = false, carry: Boolean = false,
              at: Long? = null) {
        val s = sink ?: return
        try {
            if (s.active) s.event(kind, linkedMapOf(*fields), worthy, carry, at ?: System.currentTimeMillis())
        } catch (_: Throwable) {
        }
    }

    // ---- Message timing ---------------------------------------------------------

    /** A chat's newest incoming message: when it arrived, and the ways that already reported it. */
    private class Arrival(val t: Long) {
        val reported = HashSet<String>(4)
        /** The watch has it already, by a way that timed it (a card): no other way counts from it. */
        var settled = false
    }

    /** The newest incoming message of each chat, for the time to the watch. */
    private val arrived = object : LinkedHashMap<String, Arrival>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Arrival>?): Boolean = size > 64
    }

    /** A new incoming message in chat [convoId] is on its way to the watch. */
    fun arrivedNow(convoId: String) {
        if (!active) return
        synchronized(arrived) { arrived[convoId] = Arrival(System.currentTimeMillis()) }
    }

    /**
     * Milliseconds since the newest incoming message of [convoId] arrived, for
     * the first `forward` by way of [via] after it; -1 when none arrived, or when
     * that way already reported it. A later push that no new message caused (the
     * user's own reply, a re-sync, a repaint) would otherwise count from an
     * arrival the watch had long had. Each way (notification, force-open, thread,
     * coalesced) reports it once: one message can go to the watch by more than one.
     */
    fun sinceArrival(convoId: String, via: String): Long {
        val t = synchronized(arrived) {
            val a = arrived[convoId] ?: return -1
            if (!a.reported.add(via) || a.settled) return -1
            a.t
        }
        return System.currentTimeMillis() - t
    }

    /**
     * The newest incoming message of [convoId] as it is now, for a way whose
     * answer comes later ([sinceArrival] with it): a message card, whose chat
     * may get a newer message before Dash answers. Null: none, or not recording.
     */
    fun arrival(convoId: String): Any? {
        if (!active) return null
        return synchronized(arrived) { arrived[convoId] }
    }

    /**
     * [sinceArrival] for the message [arrival] was taken for ([Diag.arrival]).
     * [settle]: that message is on the watch now, so every other way that reports
     * it later (a force-open from the card's tap, the thread push after it)
     * reports -1: the wait for the tap isn't a delivery time.
     */
    fun sinceArrival(arrival: Any?, via: String, settle: Boolean): Long {
        val a = arrival as? Arrival ?: return -1
        val t = synchronized(arrived) {
            if (!a.reported.add(via) || a.settled) return -1
            if (settle) a.settled = true
            a.t
        }
        return System.currentTimeMillis() - t
    }
}
