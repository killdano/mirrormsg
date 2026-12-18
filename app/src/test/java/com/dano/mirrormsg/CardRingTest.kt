package com.dano.mirrormsg

import org.junit.Assert.*
import org.junit.Test

class CardRingTest {
    private val ring = CardRing()
    private fun token(frame: ByteArray?) = frame!![1].toInt() and 255 or ((frame[2].toInt() and 255) shl 8)

    @Test fun pagesWrapThroughMusicAndKeepTheOwningNetwork() {
        val a = ring.add("google", "same", "A", "1", null)
        val b = ring.add("discord", "same", "B", "2", null)
        assertEquals(a.token, token(ring.page(b.token, true)))
        assertEquals(b.token, token(ring.page(a.token, false)))
        assertArrayEquals(byteArrayOf(4,1,0), ring.page(a.token, true))
        assertArrayEquals(byteArrayOf(4,2,0), ring.page(b.token, false))
        assertEquals(b.token, token(ring.page(0, true)))
        assertEquals(a.token, token(ring.page(0, false)))
        assertEquals("discord", ring.find(b.token)?.service)
        assertEquals("google", ring.find(a.token)?.service)
        assertEquals(0, ring.page(0, true)!![6].toInt())
    }

    @Test fun byteLimitsRespectScalarBoundariesAndFrameSize() {
        val ph = ByteArray(41 * 41) { it.toByte() }
        val msg = ring.add("google", "a", "x".repeat(31) + "😆", "あ".repeat(44), ph)
        val frame = ring.frame(msg, 11)
        assertEquals(10 + 31 + 120 + ph.size, frame.size)
        assertEquals(31, frame[8].toInt())
        assertEquals(120, frame[9].toInt())
        assertEquals(11, frame[6].toInt())
        assertEquals("あ".repeat(40), String(frame, 41, 120, Charsets.UTF_8))
        assertArrayEquals(ph, frame.copyOfRange(161, frame.size))
    }

    @Test fun staleTapCannotOpenAnotherThread() {
        assertNull(ring.page(0, true))
        repeat(300) { ring.add("a", it.toString(), "x", "y", byteArrayOf(1)) }
        assertNull(ring.find(1))
        assertNull(ring.page(1, true))
        assertEquals(300, token(ring.page(0, true)))
        assertEquals(12, ring.page(0, true)!!.size)
        assertEquals(MapCardRules.MAX_TOKENS, ring.page(0, true)!![7].toInt())
    }
}
