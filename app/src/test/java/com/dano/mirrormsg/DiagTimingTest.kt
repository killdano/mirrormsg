package com.dano.mirrormsg

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** `forward.ms`: each way to the watch reports a chat's newest arrival once. */
class DiagTimingTest {

    private val recording = object : Diag.Sink {
        override val active = true
        override fun log(t: Long, level: String, tag: String, msg: String) {}
        override fun event(kind: String, fields: Map<String, Any?>, worthy: Boolean, carry: Boolean) {}
    }

    @Before
    fun record() {
        Diag.sink = recording
    }

    @After
    fun stop() {
        Diag.sink = null
    }

    @Test
    fun noArrivalIsMinusOne() {
        assertEquals(-1L, Diag.sinceArrival("timing-none", "thread"))
    }

    @Test
    fun aLaterPushWithNoNewArrivalIsMinusOne() {
        Diag.arrivedNow("timing-a")
        assertTrue(Diag.sinceArrival("timing-a", "thread") >= 0)
        // The user's own reply, a re-sync or a repaint pushes the thread again.
        assertEquals(-1L, Diag.sinceArrival("timing-a", "thread"))
        assertEquals(-1L, Diag.sinceArrival("timing-a", "thread"))
    }

    @Test
    fun eachWayReportsTheArrivalOnce() {
        // A force-open pushes the thread, then logs the open itself.
        Diag.arrivedNow("timing-b")
        assertTrue(Diag.sinceArrival("timing-b", "thread") >= 0)
        assertTrue(Diag.sinceArrival("timing-b", "ian") >= 0)
        assertTrue(Diag.sinceArrival("timing-b", "notification") >= 0)
        assertEquals(-1L, Diag.sinceArrival("timing-b", "ian"))
    }

    @Test
    fun aNewArrivalIsReportedAgain() {
        Diag.arrivedNow("timing-c")
        assertTrue(Diag.sinceArrival("timing-c", "thread") >= 0)
        Diag.arrivedNow("timing-c")
        assertTrue(Diag.sinceArrival("timing-c", "thread") >= 0)
        assertEquals(-1L, Diag.sinceArrival("timing-c", "thread"))
    }

    @Test
    fun chatsAreSeparate() {
        Diag.arrivedNow("timing-d")
        Diag.arrivedNow("timing-e")
        assertTrue(Diag.sinceArrival("timing-d", "thread") >= 0)
        assertTrue(Diag.sinceArrival("timing-e", "thread") >= 0)
    }

    @Test
    fun notRecordingRecordsNoArrival() {
        Diag.sink = null
        Diag.arrivedNow("timing-f")
        Diag.sink = recording
        assertEquals(-1L, Diag.sinceArrival("timing-f", "thread"))
    }
}
