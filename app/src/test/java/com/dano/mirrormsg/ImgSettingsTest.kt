package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Test

/** How older Image quality settings carry over to the five settings of the three rows. */
class ImgSettingsTest {
    @Test fun defaultsAreTheOldDefaults() {
        assertEquals(Mirror.ImgSettings(16, 72, 16, 94, 100), Mirror.ImgSettings())
    }

    // The old "Dither gradients" switch and "Dither strength" slider become Smooth gradients.
    @Test fun ditherOffIsSmoothOff() {
        assertEquals(0, Mirror.imgSmoothFromOld(dither = false, strength = 100))
        assertEquals(0, Mirror.imgSmoothFromOld(dither = false, strength = 40))
    }

    @Test fun ditherOnKeepsTheStrength() {
        assertEquals(100, Mirror.imgSmoothFromOld(dither = true, strength = 100))
        assertEquals(60, Mirror.imgSmoothFromOld(dither = true, strength = 60))
    }

    @Test fun ditherOnNeverLandsOnOff() {
        assertEquals(1, Mirror.imgSmoothFromOld(dither = true, strength = 0))
    }

    // The single "Pictures" stop of an earlier test build turns back into values.
    @Test fun balancedStopIsTheDefaults() {
        assertEquals(Mirror.ImgSettings(), Mirror.imgSettingsFromStop(1))
        assertEquals(Mirror.ImgSettings(), Mirror.imgSettingsFromStop(7))
    }

    @Test fun fasterStopIsSmoothOffAndFourColorPreviews() {
        assertEquals(Mirror.ImgSettings(thumbCap = 4, thumbCoverage = 72, fullCap = 16,
            fullCoverage = 94, smooth = 0), Mirror.imgSettingsFromStop(0))
    }

    @Test fun sharperStopIsBothColorsSlidersFull() {
        assertEquals(Mirror.ImgSettings(thumbCap = 16, thumbCoverage = 100, fullCap = 16,
            fullCoverage = 100, smooth = 100), Mirror.imgSettingsFromStop(2))
    }
}
