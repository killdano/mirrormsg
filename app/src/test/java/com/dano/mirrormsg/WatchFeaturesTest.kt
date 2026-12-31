package com.dano.mirrormsg

import org.junit.Assert.assertEquals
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

    @Test fun theSavedWidthSizesTheFirstPushAfterARestart() {
        assertEquals(24, MsgWindow.rows(stated = 0, displayW = saved.reported("watch-a").displayW))
        assertEquals(16, MsgWindow.rows(stated = 0, displayW = saved.reported("watch-b").displayW))
    }
}
