package com.dano.mirrormsg

import android.os.SystemClock

/**
 * Diagnostic logs (test builds): why the watchapp opened and how long it
 * stayed open, for the `conn` events (which move on to the next upload when
 * their window is dropped as idle).
 *
 * - `what=watch_launch`, `reason` (the watch's launch reason, a number),
 *   `ovl` ok/FAIL (its overlay self-test), `ms` (that test's time): from the
 *   watch's own `LAUNCH` line, once per launch.
 * - `what=app_closed` gains `openMs` (how long this open lasted; -1 when the
 *   phone didn't see it open) and `forced` (the phone had just asked the watch
 *   to start the app).
 *
 * Numbers and code words only. Nothing here throws.
 */
object WatchOpens {

    /** An open this soon after the phone asked for a launch counts as the phone's. */
    const val FORCED_WITHIN_MS = 20_000L

    internal var clock: () -> Long = { SystemClock.elapsedRealtime() }

    @Volatile private var askedAt = 0L
    @Volatile private var openedAt = 0L
    @Volatile private var forced = false

    /**
     * The phone is about to call startAppOnTheWatch. [open]: the watchapp is
     * open already (the call starts nothing new then).
     */
    fun phoneAsked(open: Boolean = Mirror.watchAppOpen) {
        if (!open) askedAt = clock()
    }

    /** The watchapp opened. */
    fun opened() {
        val now = clock()
        val asked = askedAt
        forced = asked != 0L && now - asked in 0..FORCED_WITHIN_MS
        askedAt = 0L
        openedAt = now
    }

    /** How one open ended: its length (-1 unknown) and whether the phone asked for it. */
    class Close(val openMs: Long, val forced: Boolean)

    /** The watchapp closed: what the open that ended was. */
    fun closed(): Close {
        val at = openedAt
        val c = Close(if (at != 0L) (clock() - at).coerceAtLeast(0L) else -1L, at != 0L && forced)
        openedAt = 0L
        forced = false
        return c
    }

    /** The watch's launch line, as numbers: launch reason, overlay test ok, its time. */
    class Launch(val reason: Int, val ovlOk: Boolean, val ms: Int)

    private val LAUNCH = Regex("""^LAUNCH reason=(-?\d{1,6}) ovl=(\w{1,8}) (-?\d{1,9})ms""")

    /** [line] when it's the watch's `LAUNCH reason=N ovl=ok|FAIL Mms` line, else null. */
    fun launch(line: String): Launch? {
        val m = LAUNCH.find(line) ?: return null
        val reason = m.groupValues[1].toIntOrNull() ?: return null
        val ms = m.groupValues[3].toIntOrNull() ?: return null
        return Launch(reason, m.groupValues[2] == "ok", ms)
    }
}
