package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The diagnostic logs' account of the watchapp's opens (`watch_launch`, `app_closed`). */
class WatchOpensTest {

    private var now = 1_000_000L

    @Before
    fun clock() {
        WatchOpens.clock = { now }
        WatchOpens.closed()  // no open left from another test
    }

    @Test
    fun readsTheWatchsLaunchLine() {
        val l = WatchOpens.launch("LAUNCH reason=2 ovl=ok 14ms")!!
        assertEquals(2, l.reason)
        assertTrue(l.ovlOk)
        assertEquals(14, l.ms)
        val f = WatchOpens.launch("LAUNCH reason=1 ovl=FAIL 0ms")!!
        assertEquals(1, f.reason)
        assertFalse(f.ovlOk)
    }

    @Test
    fun otherDiagLinesAreNotLaunches() {
        assertNull(WatchOpens.launch("HEAP free=1234 ovl=0 ovf=0"))
        assertNull(WatchOpens.launch("OVL ok ld=3"))
        assertNull(WatchOpens.launch("LAUNCH reason=x ovl=ok 1ms"))
    }

    @Test
    fun aCloseSaysHowLongTheOpenLasted() {
        WatchOpens.opened()
        now += 48_600
        val c = WatchOpens.closed()
        assertEquals(48_600L, c.openMs)
        assertFalse(c.forced)
    }

    @Test
    fun aCloseWithoutASeenOpenIsUnknown() {
        assertEquals(-1L, WatchOpens.closed().openMs)
    }

    @Test
    fun anOpenRightAfterThePhoneAskedIsForced() {
        WatchOpens.phoneAsked(open = false)
        now += 1_500
        WatchOpens.opened()
        now += 60_000
        assertTrue(WatchOpens.closed().forced)
        // The next open, by hand, isn't.
        now += 4_500
        WatchOpens.opened()
        assertFalse(WatchOpens.closed().forced)
    }

    @Test
    fun anAskLongBeforeTheOpenIsNotItsCause() {
        WatchOpens.phoneAsked(open = false)
        now += WatchOpens.FORCED_WITHIN_MS + 1
        WatchOpens.opened()
        assertFalse(WatchOpens.closed().forced)
    }

    @Test
    fun anAskWhileOpenStartsNothing() {
        WatchOpens.phoneAsked(open = true)
        now += 1_000
        WatchOpens.opened()
        assertFalse(WatchOpens.closed().forced)
    }
}
