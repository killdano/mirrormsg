package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchFeaturesTest {
    private val saved = WatchFeatures("watch-a", caps = 7, fullRoom = 2048, animated = true, displayW = 200)

    @Test fun openingTheSameWatchKeepsItsLastReport() {
        assertEquals(saved, saved.reported("watch-a"))
    }

    @Test fun anotherWatchStartsWithoutFeatures() {
        assertEquals(WatchFeatures("watch-b"), saved.reported("watch-b"))
    }

    @Test fun aLegacyReportClearsPreviouslyAdvertisedFeatures() {
        assertEquals(WatchFeatures("watch-a", displayW = 200),
            saved.reported("watch-a", caps = 0, fullRoom = 0, animated = false))
    }

    @Test fun animationOnlyReportKeepsTheImageBudget() {
        assertEquals(saved.copy(animated = false), saved.reported("watch-a", animated = false))
    }

    @Test fun aReportSavedWithoutItsWatchGoesToTheFirstOneSeen() {
        assertEquals(saved, saved.copy(watch = null).reported("watch-a"))
    }

    @Test fun anyMessageWithItsAbilitiesIsTheWatchsReport() {
        assertTrue(WatchFeatures.isReport(caps = true, open = false, image = false, reply = false))   // at launch
        assertTrue(WatchFeatures.isReport(caps = true, open = true, image = false, reply = false))
        assertTrue(WatchFeatures.isReport(caps = true, open = false, image = true, reply = false))
    }

    @Test fun anOlderWatchsOpenOrImageRequestSaysItHasNone() {
        assertTrue(WatchFeatures.isReport(caps = false, open = true, image = false, reply = false))
        assertTrue(WatchFeatures.isReport(caps = false, open = false, image = true, reply = false))
    }

    @Test fun aReplyOrAnyOtherMessageSaysNothingAboutTheWatch() {
        assertFalse(WatchFeatures.isReport(caps = false, open = true, image = false, reply = true))
        assertFalse(WatchFeatures.isReport(caps = false, open = false, image = false, reply = false))
    }

    @Test fun theSavedWidthSizesTheFirstPushAfterARestart() {
        assertEquals(24, MsgWindow.rows(stated = 0, displayW = saved.reported("watch-a").displayW))
        assertEquals(16, MsgWindow.rows(stated = 0, displayW = saved.reported("watch-b").displayW))
    }
}
