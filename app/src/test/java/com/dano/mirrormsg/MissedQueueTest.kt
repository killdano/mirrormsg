package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Messages no watch took: the order they wait in, and which ones stop waiting. */
class MissedQueueTest {

    private var now = 1_000_000L
    private val queue = MissedQueue { now }

    private fun came(convo: String, afterMs: Long = 1_000L): MissedQueue.Message {
        now += afterMs
        return queue.message(convo) {}
    }

    private fun drain(): List<MissedQueue.Message> = generateSequence { queue.next() }.toList()

    @Test
    fun theyGoInTheOrderTheyCame() {
        val a = came("a")
        val b = came("b")
        val c = came("a")
        queue.add(b)   // its launch gave up first
        queue.add(c)
        queue.add(a)
        assertEquals(listOf(a, b, c), drain())
        assertNull(queue.next())
    }

    @Test
    fun oneThatFailsAgainGoesBackToItsPlace() {
        val a = came("a")
        val b = came("b")
        queue.add(a)
        queue.add(b)
        assertEquals(a, queue.next())
        queue.add(a)
        queue.add(a)   // once only
        assertEquals(listOf(a, b), drain())
    }

    @Test
    fun aChatOnTheWatchHasNothingLeftWaiting() {
        val a = came("a")
        val b = came("b")
        val a2 = came("a")
        listOf(a, b, a2).forEach(queue::add)
        assertTrue(queue.holds("a"))
        assertEquals(2, queue.forget("a"))
        assertFalse(queue.holds("a"))
        assertEquals(listOf(b), drain())
    }

    @Test
    fun oneThatCameAfterTheAnswerStillWaits() {
        val before = came("a")
        val answered = now + 500
        val after = came("a")
        queue.add(before)
        queue.add(after)
        assertEquals(1, queue.forget("a", upTo = answered))
        assertEquals(listOf(after), drain())
    }

    @Test
    fun oldOnesAreDropped() {
        val old = came("a")
        queue.add(old)
        val recent = came("b", afterMs = MissedQueue.MAX_AGE_MS + 1)
        queue.add(recent)
        assertEquals(1, queue.size())
        assertEquals(listOf(recent), drain())
    }

    @Test
    fun aBigPileAllWaits() {
        val all = (0 until 60).map { came("c$it") }
        all.forEach(queue::add)
        assertEquals(all, drain())
    }
}
