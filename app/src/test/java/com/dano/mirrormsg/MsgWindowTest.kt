package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Test

/** The watch's message window: stated on thread-open, never taken from a top-up. */
class MsgWindowTest {

    @Test
    fun fallbackFollowsTheScreenUntilTheWatchStatesItsWindow() {
        assertEquals(24, MsgWindow.rows(stated = 0, displayW = 200))
        assertEquals(24, MsgWindow.rows(stated = 0, displayW = 260))
        assertEquals(16, MsgWindow.rows(stated = 0, displayW = 144))
        assertEquals(16, MsgWindow.rows(stated = 0, displayW = 0))
        assertEquals(24, MsgWindow.rows(stated = 24, displayW = 0))
        assertEquals(16, MsgWindow.rows(stated = 16, displayW = 200))
    }

    @Test
    fun aTopUpRequestNeverShrinksTheWindow() {
        // A 24-row push trimmed to 20 for size: the watch asks for the 4 cut off.
        assertEquals(24, MsgWindow.afterSpanRequest(stated = 24, displayW = 200, asked = 4))
        // Scroll steps and holes ask for a few rows each.
        assertEquals(24, MsgWindow.afterSpanRequest(stated = 24, displayW = 200, asked = 8))
        assertEquals(24, MsgWindow.afterSpanRequest(stated = 24, displayW = 200, asked = 20))
        assertEquals(16, MsgWindow.afterSpanRequest(stated = 16, displayW = 144, asked = 5))
        // A whole-window jump asks for the window itself.
        assertEquals(24, MsgWindow.afterSpanRequest(stated = 24, displayW = 200, asked = 24))
    }

    @Test
    fun aTopUpBeforeAnyThreadOpenLeavesTheFallbackInUse() {
        assertEquals(0, MsgWindow.afterSpanRequest(stated = 0, displayW = 200, asked = 4))
        assertEquals(24, MsgWindow.rows(MsgWindow.afterSpanRequest(0, 200, 4), 200))
        assertEquals(0, MsgWindow.afterSpanRequest(stated = 0, displayW = 0, asked = 16))
        assertEquals(0, MsgWindow.afterSpanRequest(stated = 0, displayW = 144, asked = 0))
    }

    @Test
    fun aRequestForMoreRowsThanTheWindowInUseRaisesIt() {
        // Screen width not known yet, so 16 is in use; the watch asks for 24.
        assertEquals(24, MsgWindow.afterSpanRequest(stated = 0, displayW = 0, asked = 24))
        assertEquals(24, MsgWindow.afterSpanRequest(stated = 16, displayW = 200, asked = 24))
    }

    @Test
    fun pushSizeStaysAtTheWindowThroughADayOfTopUps() {
        // The counts a watch sent after pushes of 4, 20, 8 and 16 rows.
        var stated = 24
        for (asked in intArrayOf(4, 20, 4, 20, 16, 8, 16, 8)) {
            stated = MsgWindow.afterSpanRequest(stated, 200, asked)
            assertEquals(24, MsgWindow.rows(stated, 200))
        }
    }
}
