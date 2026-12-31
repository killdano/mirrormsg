package com.dano.mirrormsg

import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A thread push counts as delivered only when a watch took it. */
class ThreadPushTest {

    private val frame = ThreadSize.Sent(blobBytes = 2695, rows = 16, threadRows = 86)

    private fun answered(r: TransmissionResult) = ThreadPush.of(mapOf(WatchIdentifier("watch-1") to r), frame)

    @Test
    fun aTakenPushSaysWhatItCarried() {
        val p = answered(TransmissionResult.Success)
        assertSame(frame, p.sent)
        assertNull(p.err)
    }

    @Test
    fun aRefusedOrUnansweredPushSentNothingAndSaysWhy() {
        val none = listOf(
            answered(TransmissionResult.FailedDifferentAppOpen) to "different_app",
            answered(TransmissionResult.FailedTimeout) to "timeout",
            answered(TransmissionResult.Unknown("some text")) to "unknown",
            ThreadPush.of(emptyMap(), frame) to "no_watch",
            ThreadPush.of(null, frame) to "unreachable",
            ThreadPush.NOT_SENT to "NotSent",
        )
        for ((p, why) in none) {
            assertNull(why, p.sent)
            assertEquals(why, p.err)
        }
    }

    @Test
    fun onlyATakenPushCountsAsWhatTheWatchHas() {
        val sent = ThreadsSent()
        assertFalse(sent.has("a", "2:m2"))
        sent.note("a", "2:m2", answered(TransmissionResult.FailedDifferentAppOpen))
        assertFalse(sent.has("a", "2:m2"))                      // still to go
        sent.note("a", "2:m2", answered(TransmissionResult.Success))
        assertTrue(sent.has("a", "2:m2"))
        sent.note("a", "3:m3", ThreadPush.of(emptyMap(), frame))
        assertFalse(sent.has("a", "3:m3"))
        assertTrue(sent.has("a", "2:m2"))                       // what it took before stands
        assertFalse(sent.has("b", "2:m2"))
    }
}
