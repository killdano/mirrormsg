package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Test

/** How older Image quality settings carry over to the three sliders. */
class ImgSettingsTest {
    @Test fun defaultsAreTheOldDefaults() {
        assertEquals(Mirror.ImgSettings(72, 94, 100), Mirror.ImgSettings())
        assertEquals(16, Mirror.IMG_COLORS)
    }

    // The old "Dither gradients" switch and "Dither strength" slider become the Dithering slider.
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

    @Test fun fasterStopIsSmoothOff() {
        assertEquals(Mirror.ImgSettings(thumbCoverage = 72, fullCoverage = 94, smooth = 0),
            Mirror.imgSettingsFromStop(0))
    }

    @Test fun sharperStopIsBothColorsSlidersFull() {
        assertEquals(Mirror.ImgSettings(thumbCoverage = 100, fullCoverage = 100, smooth = 100),
            Mirror.imgSettingsFromStop(2))
    }

    // Solid flat areas is the old "Keep images compressible" at 1; off is 0.
    @Test fun solidFlatAreasThresholds() {
        assertEquals(Pair(109000L, 30L), Mirror.ditherThresholds(true))
        assertEquals(Pair(110000L, 0L), Mirror.ditherThresholds(false))
    }
}
