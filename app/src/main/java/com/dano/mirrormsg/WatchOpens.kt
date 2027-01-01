package com.dano.mirrormsg

import android.os.SystemClock

/**
 * Diagnostic logs (test builds): the watchapp's opens and closes, why it opened and how
 * long it stayed open, as `conn` events (which move on to the next upload when their
 * window is dropped as idle).
 *
 * - `what=watch_launch`, `reason` (the watch's launch reason, a number),
 *   `ovl` ok/FAIL (its overlay self-test), `ms` (that test's time): from the
 *   watch's own `LAUNCH` line, once per launch.
 * - `what=app_open`, `back` (the watch said that a chat of before is still up, so it's the
 *   same run of the app, back from behind another one).
 * - `what=app_closed`, `openMs` (how long this open lasted; -1 when the phone didn't see
 *   it open) and `forced` (the phone had just asked the watch to start the app).
 * - `what=short_opens`: opens of under [SHORT_MS], [SHORT_GAP_MS] apart at most, as one
 *   event in place of their `app_open`s and `app_closed`s. `count` of them, `spanMs` from
 *   the first open to the last close, `openMs` open in all, `forced` and `back` how many
 *   of them were. A watch that switches apps all day would fill the upload's allowance for
 *   `conn` events with pairs of them.
 * - `what=chat_back`, `wasOpen` (the phone had the app as open): the watch said that its
 *   chat is still up at any other time than just after an open.
 *
 * So an open is told once it has lasted [SHORT_MS] and short ones once they're over
 * ([settle]), each with the time it happened.
 *
 * Numbers and code words only. Nothing here throws.
 */
object WatchOpens {

    /** An open this soon after the phone asked for a launch counts as the phone's. */
    const val FORCED_WITHIN_MS = 20_000L

    /** An open shorter than this is one of `short_opens`. */
    const val SHORT_MS = 2_000L

    /** A short open this long after the last one starts a new event. */
    const val SHORT_GAP_MS = 30_000L

    internal var clock: () -> Long = { SystemClock.elapsedRealtime() }
    internal var wall: () -> Long = { System.currentTimeMillis() }

    private class Open(val at: Long, val forced: Boolean) {
        var back = false
        var told = false
    }

    private class Shorts(val from: Long) {
        var to = from
        var count = 0
        var openMs = 0L
        var forced = 0
        var back = 0
    }

    @Volatile private var askedAt = 0L
    private var open: Open? = null
    private var shorts: Shorts? = null

    /**
     * The phone is about to call startAppOnTheWatch. [open]: the watchapp is
     * open already (the call starts nothing new then).
     */
    fun phoneAsked(open: Boolean = Mirror.watchAppOpen) {
        if (!open) askedAt = clock()
    }

    /** The watchapp opened. Call [settle] after [SHORT_MS]. */
    @Synchronized
    fun opened() {
        val now = clock()
        open?.let { tell(it) }   // (its close was never heard of)
        shorts?.let { if (now - it.to >= SHORT_GAP_MS) tellShorts() }
        val asked = askedAt
        askedAt = 0L
        open = Open(now, asked != 0L && now - asked in 0..FORCED_WITHIN_MS)
    }

    /** The watchapp closed. Call [settle] after [SHORT_GAP_MS]. */
    @Synchronized
    fun closed() {
        val now = clock()
        val o = open
        open = null
        if (o != null && !o.told && now - o.at < SHORT_MS) {
            val s = shorts ?: Shorts(o.at).also { shorts = it }
            s.to = now
            s.count++
            s.openMs += now - o.at
            if (o.forced) s.forced++
            if (o.back) s.back++
            return
        }
        if (o != null) tell(o) else tellShorts()
        Diag.event("conn", "what" to "app_closed", "openMs" to (if (o != null) now - o.at else -1L),
            "forced" to (o?.forced == true), at = wallAt(now))
    }

    /** The watch said that its chat is still up. [wasOpen]: the phone has the app as open. */
    @Synchronized
    fun chatBack(wasOpen: Boolean) {
        val o = open
        if (o != null && !o.told) o.back = true
        else Diag.event("conn", "what" to "chat_back", "wasOpen" to wasOpen)
    }

    /** Tells what was held back and is settled by now. */
    @Synchronized
    fun settle() {
        val now = clock()
        val o = open
        val s = shorts
        if (o != null) {
            if (now - o.at >= SHORT_MS) tell(o)
        } else if (s != null && now - s.to >= SHORT_GAP_MS) {
            tellShorts()
        }
    }

    private fun tell(o: Open) {
        if (o.told) return
        o.told = true
        tellShorts()   // they came before it
        Diag.event("conn", "what" to "app_open", "back" to o.back, at = wallAt(o.at))
    }

    private fun tellShorts() {
        val s = shorts ?: return
        shorts = null
        Diag.event("conn", "what" to "short_opens", "count" to s.count, "spanMs" to s.to - s.from,
            "openMs" to s.openMs, "forced" to s.forced, "back" to s.back, at = wallAt(s.from))
    }

    /** The time of day [at] was. */
    private fun wallAt(at: Long): Long = wall() - (clock() - at)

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

    /** For the tests: nothing seen yet. */
    @Synchronized
    internal fun reset() {
        askedAt = 0L
        open = null
        shorts = null
    }
}
