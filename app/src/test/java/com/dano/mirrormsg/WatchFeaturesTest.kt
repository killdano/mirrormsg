package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Test

class WatchFeaturesTest {
    private val saved = WatchFeatures("watch-a", caps = 7, fullRoom = 2048, animated = true)

    @Test fun openingTheSameWatchKeepsItsLastReport() {
        assertEquals(saved, saved.reported("watch-a", null, null, null))
    }

    @Test fun anotherWatchStartsWithoutFeatures() {
        assertEquals(WatchFeatures("watch-b"), saved.reported("watch-b", null, null, null))
    }

    @Test fun aLegacyReportClearsPreviouslyAdvertisedFeatures() {
        assertEquals(WatchFeatures("watch-a"), saved.reported("watch-a", 0, 0, false))
    }

    @Test fun animationOnlyReportKeepsTheImageBudget() {
        assertEquals(saved.copy(animated = false), saved.reported("watch-a", null, null, false))
    }
}
