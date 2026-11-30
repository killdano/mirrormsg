package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Test

class EmojiSubTest {

    @Test
    fun forFontsSwapsWhateverTheSetting() {
        EmojiSub.enabled = false
        EmojiSub.watchDrawsAll = true
        assertEquals("ha 😂", EmojiSub.forFonts("ha 🤣"))
        assertEquals("😍😍", EmojiSub.forFonts("🥰🥰"))
        assertEquals("❤️", EmojiSub.forFonts("♥️"))
    }

    @Test
    fun forFontsLeavesTheRest() {
        assertEquals("plain text", EmojiSub.forFonts("plain text"))
        assertEquals("👍 ok", EmojiSub.forFonts("👍 ok"))     // drawn as is
        assertEquals("hi 👋", EmojiSub.forFonts("hi 👋"))     // no substitute: passed on
        assertEquals("", EmojiSub.forFonts(""))
    }

    @Test
    fun processTextStillFollowsTheSetting() {
        EmojiSub.enabled = false
        EmojiSub.watchDrawsAll = false
        assertEquals("ha 🤣", EmojiSub.processText("ha 🤣"))
    }
}
