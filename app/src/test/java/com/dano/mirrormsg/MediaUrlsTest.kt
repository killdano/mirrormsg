package com.dano.mirrormsg

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaUrlsTest {
    @Test
    fun aWebPageIsNotAFile() {
        assertTrue(MediaUrls.isWebPage("text/html"))
        assertTrue(MediaUrls.isWebPage("text/html; charset=utf-8"))
        assertTrue(MediaUrls.isWebPage("Text/HTML;charset=UTF-8"))
        assertTrue(MediaUrls.isWebPage("application/xhtml+xml"))
    }

    @Test
    fun filesAndUnnamedAnswersPass() {
        assertFalse(MediaUrls.isWebPage("video/mp4"))
        assertFalse(MediaUrls.isWebPage("image/jpeg"))
        assertFalse(MediaUrls.isWebPage("application/octet-stream"))
        assertFalse(MediaUrls.isWebPage(""))
        assertFalse(MediaUrls.isWebPage(null))
    }
}
