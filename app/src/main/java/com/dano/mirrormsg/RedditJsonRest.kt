package com.dano.mirrormsg

/**
 * When Reddit is asked for a post's JSON, and by which of the [ways] in.
 *
 * Normally a link may try every way, in order. When all of them are refused it's
 * the network that's refused, so the JSON rests for [FIRST_REST_MS]. After that a
 * link tries one way only, the next in turn, so a way that opens again is found.
 * Refused as well, the JSON rests for [LONG_REST_MS], and so on. A post read from
 * any way brings every way back.
 *
 * No reply (offline) or an answer that isn't a post is neither: nothing changes.
 */
internal class RedditJsonRest(private val ways: Int) {

    /** The [ways] one link may try, in order. None while the JSON rests. */
    class Turn(val ways: List<Int>, internal val round: Int)

    private var restUntil = 0L
    private var refusing = false    // every way was refused, and no post read since
    private var next = 0            // the way the next single try takes
    private var round = 0           // goes up when the state changes: links are looked up side by side

    @Synchronized
    fun turn(now: Long): Turn {
        if (now < restUntil) return Turn(emptyList(), round)
        if (!refusing) return Turn((0 until ways).toList(), round)
        val way = next
        next = (next + 1) % ways
        return Turn(listOf(way), round)
    }

    /**
     * Every way of [turn] was refused. How long the JSON rests now, or 0 when
     * another link's answer has settled that since [turn] was handed out.
     */
    @Synchronized
    fun refused(turn: Turn, now: Long): Long {
        if (turn.ways.isEmpty() || turn.round != round) return 0L
        val restMs = if (refusing) LONG_REST_MS else FIRST_REST_MS
        refusing = true
        restUntil = now + restMs
        round++
        return restMs
    }

    /** A post was read: every way is open to the next link. */
    @Synchronized
    fun answered() {
        if (!refusing) return
        refusing = false
        restUntil = 0L
        round++
    }

    companion object {
        const val FIRST_REST_MS = 15 * 60_000L
        const val LONG_REST_MS = 60 * 60_000L
    }
}
