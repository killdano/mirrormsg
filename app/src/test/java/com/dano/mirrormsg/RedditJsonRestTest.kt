package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Test

/** How often Reddit's JSON is asked for while it's refused. */
class RedditJsonRestTest {

    private val now = 1_800_000_000_000L
    private val min = 60_000L
    private val all = listOf(0, 1, 2, 3)
    private val none = emptyList<Int>()

    /** One link at [at] whose every try is refused: the ways it tried. */
    private fun RedditJsonRest.refusedLink(at: Long): List<Int> {
        val t = turn(at)
        if (t.ways.isNotEmpty()) refused(t, at)
        return t.ways
    }

    @Test
    fun everyWayIsTriedInOrderAtFirst() {
        val r = RedditJsonRest(4)
        assertEquals(all, r.turn(now).ways)
        // Not refused (no reply, or not a post): the next link tries them all too.
        assertEquals(all, r.turn(now).ways)
    }

    @Test
    fun aRefusedRoundRests15MinutesThenOneWayIsTried() {
        val r = RedditJsonRest(4)
        val t = r.turn(now)
        assertEquals(15 * min, r.refused(t, now))
        assertEquals(none, r.turn(now + 15 * min - 1).ways)
        assertEquals(listOf(0), r.turn(now + 15 * min).ways)
    }

    @Test
    fun aRefusedTryRestsAnHourEachTimeAndTakesTheNextWay() {
        val r = RedditJsonRest(4)
        r.refusedLink(now)
        var at = now + 15 * min
        for (way in listOf(0, 1, 2, 3, 0)) {
            val t = r.turn(at)
            assertEquals(listOf(way), t.ways)
            assertEquals(60 * min, r.refused(t, at))
            assertEquals(none, r.turn(at + 60 * min - 1).ways)
            at += 60 * min
        }
    }

    @Test
    fun aTryWithNoReplyDoesNotRest() {
        val r = RedditJsonRest(4)
        r.refusedLink(now)
        val at = now + 15 * min
        assertEquals(listOf(0), r.turn(at).ways)
        // Nothing reported: the next link tries at once, still one way.
        assertEquals(listOf(1), r.turn(at + 1).ways)
    }

    @Test
    fun aPostBringsEveryWayBack() {
        val r = RedditJsonRest(4)
        r.refusedLink(now)
        r.refusedLink(now + 15 * min)
        val at = now + 75 * min
        assertEquals(listOf(1), r.turn(at).ways)
        r.answered()
        val t = r.turn(at)
        assertEquals(all, t.ways)
        // And a round refused after that starts from the short rest.
        assertEquals(15 * min, r.refused(t, at))
    }

    @Test
    fun linksLookedUpTogetherCountOnce() {
        val r = RedditJsonRest(4)
        val a = r.turn(now)
        val b = r.turn(now)
        assertEquals(15 * min, r.refused(a, now))
        assertEquals(0L, r.refused(b, now + 1_000))
        assertEquals(listOf(0), r.turn(now + 15 * min).ways)
    }

    @Test
    fun aRefusalFromBeforeAPostWasReadIsDropped() {
        val r = RedditJsonRest(4)
        r.refusedLink(now)
        val at = now + 15 * min
        val slow = r.turn(at)
        r.turn(at)
        r.answered()
        assertEquals(0L, r.refused(slow, at + 1_000))
        assertEquals(all, r.turn(at + 1_000).ways)
    }

    @Test
    fun fiveLinksInADayAskSixTimes() {
        // The minutes between five real links, every request refused (12 before).
        val r = RedditJsonRest(4)
        val asked = listOf(0L, 64L, 65L, 67L, 248L).map { r.refusedLink(now + it * min).size }
        assertEquals(listOf(4, 1, 0, 0, 1), asked)
    }
}
