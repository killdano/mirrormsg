package com.dano.mirrormsg.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** How many shared pictures go into the draft, and what the person is told. */
class SharedPicturesTest {

    @Test
    fun oneScreenshotIntoAnEmptyDraft() {
        val p = SharedPictures.plan(pictures = 1, attached = 0, max = 10)
        assertEquals(1, p.take)
        assertNull(p.message)
    }

    @Test
    fun severalFitNextToWhatsAlreadyAttached() {
        val p = SharedPictures.plan(pictures = 4, attached = 6, max = 10)
        assertEquals(4, p.take)
        assertNull(p.message)
    }

    @Test
    fun moreThanFitTakesTheFirstOnesAndSaysSo() {
        val p = SharedPictures.plan(pictures = 12, attached = 0, max = 10)
        assertEquals(10, p.take)
        assertTrue(p.message!!.startsWith("Attached 10 of 12 pictures"))
    }

    @Test
    fun aFullDraftTakesNone() {
        val p = SharedPictures.plan(pictures = 2, attached = 10, max = 10)
        assertEquals(0, p.take)
        assertTrue(p.message!!.contains("already has the most"))
    }

    @Test
    fun noPictureInTheShare() {
        val p = SharedPictures.plan(pictures = 0, attached = 0, max = 10)
        assertEquals(0, p.take)
        assertEquals("Only pictures can be shared to Feedback.", p.message)
    }

    @Test
    fun overfullNeverGoesNegative() {
        assertEquals(0, SharedPictures.plan(pictures = 3, attached = 11, max = 10).take)
    }
}
