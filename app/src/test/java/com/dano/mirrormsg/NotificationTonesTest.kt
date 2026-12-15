package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationTonesTest {
    private val regular = 0x3fe // IDs 1..9
    private val christmas = 0xffe // IDs 1..11

    @Test fun originalChoicesKeepTheirIdsUntilTheWatchAnswers() {
        val tones = NotificationTones()
        assertEquals((1..6).toList(), tones.regularIds)
        assertEquals(emptyList<Int>(), tones.christmasIds)
        assertEquals(1, tones.active)
        assertEquals(tones, tones.select(7))
        for (id in 1..6) {
            val chosen = tones.select(id).installed(christmas)
            assertEquals(id, chosen.active)
            assertEquals(id, chosen.fallback)
        }
    }

    @Test fun extendedTonesAlwaysHaveAnAudibleLegacyFallback() {
        val tones = NotificationTones().installed(christmas)
        assertEquals((1..9).toList(), tones.regularIds)
        assertEquals(listOf(10, 11), tones.christmasIds)
        for (id in 7..11) {
            val chosen = tones.select(id)
            assertEquals(id, chosen.active)
            assertEquals(1, chosen.fallback)
            assertEquals(0, chosen.select(0).fallback)
        }
        assertEquals(4, tones.select(4).select(11).fallback)
    }

    @Test fun switchingChristmasTonesDoesNotForgetTheYearRoundChoice() {
        val chosen = NotificationTones().installed(christmas).select(8).select(10).select(11)
        assertEquals(chosen, chosen.installed(christmas))
        val january = chosen.installed(regular)
        assertEquals(emptyList<Int>(), january.christmasIds)
        assertEquals(8, january.active)
        assertEquals(8, january.installed(christmas).active)
    }

    @Test fun packCarriesTheInstalledMaskEvenWhenOff() {
        val tones = NotificationTones().installed(christmas).select(3)
        assertEquals(christmas shl 8, tones.packValue)
        val jingle = tones.select(11)
        assertEquals(11, jingle.packValue and 0xff)
        assertEquals(christmas, jingle.packValue ushr 8)
        assertEquals(christmas shl 8, jingle.select(0).packValue)
    }

    @Test fun offSurvivesRemovalAndTheSoundRowCanTurnItBackOn() {
        val off = NotificationTones().installed(christmas).select(9).select(10).select(0)
        assertEquals(10, off.last)
        val january = off.installed(regular)
        assertEquals(0, january.active)
        assertEquals(9, january.last)
        assertEquals(9, january.select(january.last).active)
    }

    @Test fun unavailableAndUnknownIdsAreNeverReassignedByPosition() {
        val pack = NotificationTones(last = 10, regular = 3).installed(regular or (1 shl 11) or (1 shl 19))
        assertEquals(listOf(11), pack.christmasIds)
        assertEquals(3, pack.active)
        assertEquals(1, NotificationTones(last = 999, regular = -1).installed(regular).active)
    }
}
