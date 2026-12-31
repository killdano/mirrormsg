package com.dano.mirrormsg

import android.os.SystemClock

/**
 * The one message a force-open is for, by its [id]: a tapped card's, opened quietly, or a
 * new one ([isNew]) that alerts as any new message does. Without one the watch opens the
 * chat's newest.
 */
data class OpenMsg(val id: String, val isNew: Boolean = false)

/** What became of a force-open's push to the watch: [err] is the diagnostic word, null when it went. */
enum class ForceOpenResult(val err: String?) {
    SENT(null),
    /** The watchapp closed before it had the message; [KeptForceOpen] may still have it. */
    CLOSED("closed"),
    /** The watchapp's service isn't running here. */
    NO_SERVICE("no_service"),
    /** No account to show the chat in. */
    NO_ACCOUNT("no_account"),
    /** The open watchapp didn't get the message (the `forward via=thread` event says why). */
    NOT_SENT("NotSent"),
    FAILED("failed"),
}

/**
 * The force-open whose watchapp closed before its message went.
 *
 * A close right after a launch is often followed by an open a few seconds later, and
 * mostly isn't the app quitting. Nothing goes to a closed app, so the message is kept
 * here for [KEEP_MS]: when the app opens in that time, the force-open runs again
 * without a launch. No open in that time: it's dropped, and nothing pops up on someone
 * who closed the app on purpose.
 *
 * Only the newest force-open's message is kept. [start] gives each one its ticket and
 * drops what an earlier one left; [keep] takes nothing from one that's no longer the
 * newest, whose chat would otherwise come up over the newer one's.
 */
internal class KeptForceOpen(private val clock: () -> Long = { SystemClock.elapsedRealtime() }) {

    class Kept(val convoId: String, val openView: Int, val serviceId: String,
               val openMsg: OpenMsg?, val ticket: Int)

    private var newest = 0
    private var kept: Kept? = null
    // When the newest force-open's time is up (-1: it hasn't been dropped). Counted from
    // its first drop, so an app that keeps closing and opening doesn't stretch it.
    private var until = -1L

    /** A new force-open begins: its ticket. */
    @Synchronized
    fun start(): Int {
        kept = null
        until = -1L
        return ++newest
    }

    /** The watchapp is about to be launched for what's kept, or for something newer. */
    @Synchronized
    fun forget() { kept = null }

    /** The app closed before [k] went. True when it's kept for the next open. */
    @Synchronized
    fun keep(k: Kept): Boolean {
        if (k.ticket != newest) return false
        val now = clock()
        if (until < 0) until = now + KEEP_MS
        if (now > until) return false
        kept = k
        return true
    }

    /** The watchapp opened: the force-open to run again, once, or null. */
    @Synchronized
    fun take(): Kept? {
        val k = kept
        kept = null
        return k?.takeIf { clock() <= until }
    }

    companion object {
        /** Most reopens come about 3 s after the close, some up to 12 s. */
        const val KEEP_MS = 10_000L

        /**
         * Whether a message the watch didn't take is one for the next open: the watchapp has
         * closed since the launch ([closes] so far, [closesAtLaunch] then), even if it's open
         * again by now, or isn't open at all. One that stayed open ([open]) just missed it.
         */
        fun gone(closes: Int, closesAtLaunch: Int, open: Boolean): Boolean =
            closes != closesAtLaunch || !open
    }
}
