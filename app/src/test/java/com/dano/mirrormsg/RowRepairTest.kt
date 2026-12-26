package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Test

/** RowRepair.next: how a chat whose rows are behind on the watch is pushed again. */
class RowRepairTest {
    @Test fun firstTimeIsAnOrdinaryPush() = assertEquals(RowRepair.PUSH, RowRepair.next(null, 1_000, true))

    @Test fun firstTimeSoonAfterThePhoneStarted() =
        assertEquals("the clock's own start isn't a push", RowRepair.PUSH, RowRepair.next(null, 200, true))

    @Test fun requestsSentBeforeThePushLandedWait() =
        assertEquals(RowRepair.WAIT, RowRepair.next(10_000, 14_999, true))

    @Test fun stillBehindAfterAPushLandsOnTheMessage() =
        assertEquals(RowRepair.LAND, RowRepair.next(10_000, 15_000, true))

    @Test fun anOpenMessageIsNeverLandedOver() =
        assertEquals(RowRepair.PUSH, RowRepair.next(10_000, 15_000, false))

    @Test fun behindAgainMuchLaterStartsOver() =
        assertEquals(RowRepair.PUSH, RowRepair.next(10_000, 70_000, true))

    @Test fun aRunOfRequestsPushesTwiceNotSevenTimes() {
        // A watch that drops the ordinary push and takes the landing one: a picture is
        // asked for every second, under an old number until the rows are right again.
        var last: Long? = null
        var behind = true
        val sent = ArrayList<Int>()
        for (t in 0L..90_000L step 1_000L) {
            if (!behind) break
            val next = RowRepair.next(last, t, true)
            if (next == RowRepair.WAIT) continue
            sent.add(next)
            last = t
            if (next == RowRepair.LAND) behind = false
        }
        assertEquals(listOf(RowRepair.PUSH, RowRepair.LAND), sent)
    }
}
