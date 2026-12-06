package com.dano.mirrormsg.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Made-up lines only. */
class MsgLogFilterTest {

    private val words = setOf(
        "i", "w", "e", "mirrormsgspike", "routeincoming", "ian", "convo", "mode", "img", "false", "true",
        "reply", "sent", "to", "chars", "failed", "live", "message", "stored", "for", "added", "notice",
        "tg", "send", "picture", "title",
    )

    private fun full(s: String) = MsgLogFilter.line(s, full = true, words = words)
    private fun redacted(s: String) = MsgLogFilter.line(s, full = false, words = words)

    private fun tag(kind: Char, v: String) = "${MsgLogFilter.OPEN}$kind$v${MsgLogFilter.CLOSE}"

    @Test
    fun powerReasonsStay() {
        val w = PowerWhy.WORDS.toSet()
        for (why in listOf("action_power_connected", "action_power_disconnected", "device_idle_mode_changed",
            "power_save_mode_changed", "battery_low", "battery_okay", "snapshot")) {
            assertTrue(why, why in w)
            assertEquals(why, MsgLogFilter.wordCheck(why, full = false, words = w))
        }
        assertEquals("action_power_connected", PowerWhy.of("android.intent.action.ACTION_POWER_CONNECTED"))
    }

    @Test
    fun appWordsNumbersAndPackagesStay() {
        val line = "I/MirrorMsgSpike: routeIncoming: IAN convo 42 (mode=2, img=false) com.whatsapp"
        assertEquals(line, full(line))
    }

    @Test
    fun aMessageNobodyTaggedLeavesAsItsShape() {
        // Short numbers stay: they're how counts and times read.
        assertEquals("I/MirrorMsgSpike: Xxxx xxx xxxxx 5", full("I/MirrorMsgSpike: Meet you there 5"))
        assertEquals("xxx xxx xx xxx xxxxxxx", full("see you at the station"))
    }

    @Test
    fun taggedNamesBecomeTheirLength() {
        val out = full("Notice: " + tag('C', "Alex Placeholder"))
        assertEquals("Notice: [Name len=16]", out)
        assertEquals(out, redacted("Notice: " + tag('C', "Alex Placeholder")))
    }

    @Test
    fun taggedMessagesBecomeTheirShape() {
        assertEquals("Live message stored [shape \"Xx xxxxx!\" len=9]", full("Live message stored " + tag('M', "Hi there!")))
        // Even when the text is all app words.
        assertEquals("[shape \"xxxx xxxx\" len=9]", full(tag('M', "sent live")))
    }

    @Test
    fun errorTextKeepsAppWordsInFullAndIsAPlaceholderInRedacted() {
        val line = "TG send failed: " + tag('E', "IOException: timeout talking to Placeholder Person")
        assertEquals("TG send failed: IOException: xxxxxxx xxxxxxx to Xxxxxxxxxxx Xxxxxx", full(line))
        assertEquals("TG send failed: [error len=50]", redacted(line))
    }

    @Test
    fun linksKeepOnlyAKnownHostInFull() {
        assertEquals("picture https://media.beeper.com/…", full("picture https://media.beeper.com/abc/def?x=1"))
        assertEquals("picture [link]", full("picture https://example.org/private/page"))
        assertEquals("picture [link]", redacted("picture https://media.beeper.com/abc"))
        assertEquals("picture [link]", full("picture " + tag('U', "mxc://beeper.local/abc")))
    }

    @Test
    fun codesAndEmailsGoInEveryMode() {
        assertEquals("send [code]", full("send mm_live_abcdefghijklmnop1234"))
        assertEquals("send [email]", full("send someone@example.com"))
    }

    @Test
    fun longNumbersAndIdsAreShapedAndRedactedBecomesId() {
        assertEquals("convo 9999999999", full("convo 5550001234"))
        assertEquals("convo xxx999", full("convo abc123"))
        assertEquals("convo [id]", redacted("convo abc123"))
        assertEquals("convo 42", redacted("convo 42"))
    }

    @Test
    fun emojiAndOtherScriptsAreShaped() {
        assertEquals("reply E", full("reply 😀"))
        assertEquals("reply xxxxxx", full("reply привет"))
    }

    @Test
    fun unclosedTagRunsToTheEnd() {
        assertEquals("reply [shape \"xxxx x xxx\" len=10]", full("reply " + MsgLogFilter.OPEN + "Mhalf a msg"))
    }

    @Test
    fun scrubPlaceholdersAndOwnOutputSurviveASecondPass() {
        val once = full("reply [phone] [12 chars] " + tag('C', "Sam") + " " + tag('M', "Yo 2"))
        assertEquals(once, full(once))
        assertTrue(once.contains("[phone]"))
        assertTrue(once.contains("[12 chars]"))
    }

    @Test
    fun exceptionClassNamesStay() {
        assertEquals("failed: java.net.SocketTimeoutException", full("failed: java.net.SocketTimeoutException"))
        assertEquals("failed: IllegalStateException", full("failed: IllegalStateException"))
    }

    @Test
    fun dottedWordsStayOnlyUnderAKnownRootOrHost() {
        // A lowercase handle or a domain name looks like a package: shaped.
        for (tok in listOf("first.last", "example.org", "word.word2", "messagix.Event_Ready")) {
            val out = full("discord READY $tok dms=3")
            assertFalse(tok, out.contains(tok))
            assertTrue(out, out.endsWith("=3"))
        }
        assertEquals("failed: com.whatsapp", full("failed: com.whatsapp"))
        assertEquals("picture android.title", full("picture android.title"))
        assertEquals("failed: java.net.SocketTimeoutException", full("failed: java.net.SocketTimeoutException"))
        assertEquals("failed gateway.instagram.com", full("failed gateway.instagram.com"))
        assertEquals("failed discord.com", full("failed discord.com"))
        // Every part an app word still stays, as before.
        assertEquals("reply.sent 1.5", full("reply.sent 1.5"))
    }

    @Test
    fun nothingPrivateSurvivesInAnyMode() {
        val secret = "Dinner at Placeholder Bistro tonight"
        for (mode in listOf(true, false)) {
            val out = MsgLogFilter.line("I/X: $secret", mode, words)
            for (w in secret.split(" ")) assertFalse(out.contains(w))
        }
    }
}
