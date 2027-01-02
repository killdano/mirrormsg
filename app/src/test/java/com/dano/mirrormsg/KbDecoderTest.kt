package com.dano.mirrormsg

import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The keyboard's word lists as the app gets them: read from the build's merged
 * assets (`mirrormsg.assets`, set in app/build.gradle.kts), not from src/main,
 * because the build unpacks the .gz files there and drops the ending. Nobody's
 * messages are read: every word here comes from the lists.
 */
class KbDecoderTest {

    private val assets = File(System.getProperty("mirrormsg.assets") ?: error("mirrormsg.assets isn't set"))

    private fun open(name: String): InputStream = File(assets, name).inputStream()

    @Before
    fun loadLists() {
        KbDecoder.useBase(KbDecoder.readBase(::open))
        KbDecoder.build()
    }

    /** Taps on the middle of each letter's key, all moved right by [dx] key widths. */
    private fun taps(word: String, dx: Float = 0f): List<KbDecoder.Tap> = word.map { c ->
        val row = ROWS.indexOfFirst { c in it }
        KbDecoder.Tap(X0[row] + ROWS[row].indexOf(c) + 0.5f + dx, row + 0.5f, false, null)
    }

    private fun type(word: String): KbDecoder.Result = KbDecoder.read(taps(word), word, "")

    @Test
    fun bothPackagedListsLoad() {
        val b = KbDecoder.readBase(::open)
        assertEquals(emptyMap<String, Exception>(), b.failed)
        for (lang in KbDecoder.LANGS) assertTrue("$lang: ${b.rows[lang]} rows", b.rows[lang]!! > 50_000)
        assertTrue("${b.words.size} words", b.words.size > 100_000)
        assertEquals(b.words.size, b.p.size)
    }

    @Test
    fun oneListStillLoadsWithoutTheOther() {
        for (missing in KbDecoder.LANGS) {
            val b = KbDecoder.readBase { if (it == "kb_$missing.txt") throw FileNotFoundException(it) else open(it) }
            assertEquals(setOf(missing), b.failed.keys)
            assertEquals(0, b.rows[missing])
            val other = KbDecoder.LANGS.single { it != missing }
            assertTrue("$other: ${b.rows[other]} rows", b.rows[other]!! > 50_000)
            assertEquals(b.rows[other], b.words.size)
        }
    }

    @Test
    fun commonWordsAreSuggested() {
        for ((start, word) in listOf("tomorr" to "tomorrow", "becau" to "because", "graci" to "gracias", "mañan" to "mañana")) {
            val typed = start.replace('ñ', 'n')
            assertTrue("$start: no $word", word in type(typed).words)
        }
    }

    @Test
    fun mistypedWordsAreCorrected() {
        for ((typed, word) in listOf("teh" to "the", "becuase" to "because", "dont" to "don't", "grscias" to "gracias")) {
            val r = type(typed)
            assertTrue("$typed: not corrected", r.auto)
            assertEquals(typed, word, r.words[1])
        }
    }

    @Test
    fun wordsTypedRightStay() {
        for (w in listOf("hello", "the", "house", "thanks", "hola", "casa", "gracias", "bueno")) {
            val r = type(w)
            assertFalse("$w became ${r.words[1]}", r.auto)
            assertEquals(w, r.words[1])
        }
    }

    private companion object {
        val ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        val X0 = floatArrayOf(0f, 0.5f, 1.5f)
    }
}
