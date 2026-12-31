package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeOptionsTest {
    @Test fun detailsOnlyNeedBackWhenTheyReplaceTheList() {
        for (detail in listOf("discord", "whatsapp", HomeOptions.BEEPER, HomeOptions.ADD,
                HomeOptions.IMAGES, HomeOptions.SOUND)) {
            assertFalse(HomeOptions.hasDetailBack(wide = true, detail = detail))
            assertTrue(HomeOptions.hasDetailBack(wide = false, detail = detail))
        }
        for (wide in listOf(true, false)) assertFalse(HomeOptions.hasDetailBack(wide, ""))
    }

    @Test fun eyeUsesTheExistingStoredValues() {
        assertEquals(1, HomeOptions.next(0))
        assertEquals(2, HomeOptions.next(1))
        assertEquals(0, HomeOptions.next(2))
    }

    @Test fun beeperViewsKeepDetectionSeparateFromConnection() {
        for (present in listOf(true, false)) for (enabled in listOf(true, false)) {
            assertEquals(present && enabled, HomeOptions.showBeeper(0, present, enabled))
            assertTrue(HomeOptions.showBeeper(1, present, enabled))
            assertEquals(present, HomeOptions.showBeeper(2, present, enabled))
        }
    }

    @Test fun statusDistinguishesMuteDirectAndDisconnected() {
        assertEquals("Not detected in Beeper", HomeOptions.beeperStatus(false, true, false, true))
        assertEquals("Disconnected", HomeOptions.beeperStatus(true, false, false, true))
        assertEquals("Connected", HomeOptions.beeperStatus(true, true, false, false))
        assertEquals("Connected · Muted", HomeOptions.beeperStatus(true, true, false, true))
        assertEquals("Already connected directly", HomeOptions.beeperStatus(true, false, true, false))
    }

    @Test fun groupsCanStillCollapseOrShowOnlyEnabled() {
        for (enabled in listOf(true, false)) {
            assertFalse(HomeOptions.showGroup(0, enabled))
            assertTrue(HomeOptions.showGroup(1, enabled))
            assertEquals(enabled, HomeOptions.showGroup(2, enabled))
        }
    }
}
