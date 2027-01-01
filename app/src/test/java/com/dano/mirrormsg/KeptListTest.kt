package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list the watchapp still has after a close that was only another app in front. */
class KeptListTest {

    private var now = 1_000_000L
    private val kept = KeptList { now }

    @Test
    fun aWatchThatSaysItsChatIsStillUpHasItsListToo() {
        kept.closed("list", chatUp = true)
        now += 10_000
        assertNull(kept.opened())                        // not known yet
        assertEquals("list", kept.back())
        assertNull(kept.back())                          // and only once
    }

    @Test
    fun itsWordCanComeBeforeTheNewsOfItsOpen() {
        kept.closed("list", chatUp = true)
        now += 3_000
        assertNull(kept.back())
        assertEquals("list", kept.opened())
    }

    @Test
    fun anAppThatSaysNothingGetsTheList() {
        kept.closed("list", chatUp = true)
        now += 3_000
        assertNull(kept.opened())
        kept.forget()                                    // the list goes to it
        assertNull(kept.back())
    }

    @Test
    fun itsWordBeforeTheCloseSaysNothingOfTheNextOpen() {
        assertNull(kept.back())
        kept.closed("list", chatUp = true)
        now += 3_000
        assertNull(kept.opened())
    }

    @Test
    fun aLongCloseKeepsNothing() {
        kept.closed("list", chatUp = true)
        now += KeptList.KEEP_MS + 1
        assertNull(kept.opened())
        assertNull(kept.back())
    }

    @Test
    fun aShortOpenThatGotNoListChangesNothing() {
        kept.closed("list", chatUp = true)
        now += 3_000
        assertNull(kept.opened())
        now += 500
        kept.closed(null, chatUp = false)
        now += 2_900
        assertNull(kept.opened())
        assertEquals("list", kept.back())
    }

    @Test
    fun aListSentWhileItWasAwayReplacesIt() {
        kept.closed("list", chatUp = true)
        kept.forget()
        assertNull(kept.back())
        assertNull(kept.opened())
    }

    @Test
    fun onlyAWatchThatMaySaySoIsWaitedFor() {
        kept.closed("list", chatUp = true)
        assertFalse(kept.mayComeBack())                  // closed
        kept.opened()
        assertFalse(kept.mayComeBack())                  // it never has so far
        kept.back()
        kept.closed("list", chatUp = false)
        kept.opened()
        assertFalse(kept.mayComeBack())                  // at its list: it has no way to
        kept.closed("list", chatUp = true)
        kept.opened()
        assertTrue(kept.mayComeBack())
        kept.back()
        assertFalse(kept.mayComeBack())                  // it has said so
    }
}
