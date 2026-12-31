package com.dano.mirrormsg

/**
 * What the Messenger bridge's events put in the log.
 *
 * The bridge reports every event it receives (`EVT`) and every table of
 * changes that comes with one (`TABLEDUMP`). Most carry nothing the app acts
 * on, and a line each was two of every three Messenger lines in a day's log.
 * They are counted here instead ([count]), and the service logs the counts as
 * one line when a message or a chat update follows ([endsBurst], [take]) or
 * [SUMMARY_MS] after the first one ([timerFired]). Every other event keeps
 * its own line.
 *
 * An event's type is one of the bridge's fixed names ([KNOWN]), never text
 * from the network, so it is logged as it is ([word]); the names are also
 * handed to the diagnostic logs' word list ([WORDS]).
 *
 * Pure Kotlin: [arm] starts the service's timer, so `FbEventLogTest` needs
 * no clock.
 */
class FbEventLog(private val arm: () -> Unit) {

    /** The events counted since the last summary line. */
    class Summary(val eventCount: Int, val tableCount: Int)

    private var eventCount = 0
    private var tableCount = 0
    private var armed = false

    /**
     * Counts [eventType] when it is one of the two table-update events, and
     * starts the timer for the first one. False: any other event, which is
     * logged as its own line.
     */
    @Synchronized
    fun count(eventType: String): Boolean {
        when (eventType) {
            EVT -> eventCount++
            TABLEDUMP -> tableCount++
            else -> return false
        }
        if (!armed) {
            armed = true
            arm()
        }
        return true
    }

    /** The counts since the last summary, or null when nothing was counted. */
    @Synchronized
    fun take(): Summary? {
        if (eventCount == 0 && tableCount == 0) return null
        val s = Summary(eventCount, tableCount)
        eventCount = 0
        tableCount = 0
        return s
    }

    /**
     * The timer [arm] started has run out: the counts to log, if any. The
     * next counted event starts a new timer. (A summary taken meanwhile
     * leaves the timer running, so one is always pending while a count is.)
     */
    @Synchronized
    fun timerFired(): Summary? {
        armed = false
        return take()
    }

    companion object {
        /** How long counted events wait for a message or chat update before their summary line. */
        const val SUMMARY_MS = 60_000L

        private const val EVT = "EVT"
        private const val TABLEDUMP = "TABLEDUMP"

        /**
         * Every event type the bridge sends (the `emit` calls of
         * `combined-go/fbmessagebridge`; `FbEventLogTest` compares).
         */
        val KNOWN: Set<String> = setOf(
            EVT, TABLEDUMP, "READY", "MESSAGE", "CONVERSATION", "THREADNAME", "UNSEND", "REACTION",
            "DIAG", "MXLOG", "USER_ALERT", "LOGGED_OUT", "UNKNOWN", "FBIMG", "FBVID", "FBAUD", "FBSTK",
            "FBE2EE", "FBRECON",
        )

        /** The event types, for the diagnostic logs' word list. */
        val WORDS: Collection<String> get() = KNOWN

        /** An event type as a log line shows it: a known one as it is, any other tagged as bridge text. */
        fun word(eventType: String): String = if (eventType in KNOWN) eventType else Pii.err(eventType)

        /** True for the events a pending summary is logged ahead of. */
        fun endsBurst(eventType: String): Boolean = eventType == "MESSAGE" || eventType == "CONVERSATION"
    }
}
