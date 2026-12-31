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

    /** The app's own words in the lines below, as the build's word list would hold them. */
    private val measureWords = words + LogWords.WATCH + setOf(
        "watch", "diag", "streamed", "blob", "rows", "contact", "photos", "asked", "at", "chunk", "seq",
        "gzip", "compress", "msg", "banded", "recording", "on", "owner", "upload", "every", "patch", "crop",
        "lv", "video", "rung",
    )

    @Test
    fun aNumberKeepsItsUnitOrLabel() {
        for (line in listOf(
            "Streamed convo blob 3/4 20 rows, 1512B",
            "Contact photos: 4 asked at 96px",
            "chunk seq=10 sent, 1423B (702B gzip)",
            "COMPRESS msg 0 (banded x3)",
            "recording on (owner), upload every 300s",
            "PATCH 7: crop 120x90 of 800x600 lv2 d6 in 1.5s",
            "VIDEO 1280x720 4200ms rung 2 96x54 12fps 64c",
            "sent 12KB of 3MB 2x",
        )) {
            assertEquals(line, MsgLogFilter.line(line, full = true, words = measureWords))
            assertEquals(line, MsgLogFilter.line(line, full = false, words = measureWords))
        }
    }

    @Test
    fun theWatchTouchAndLaunchLinesArriveWhole() {
        for (diag in listOf(
            "BAR scroll 0 -109 412ms y18 n3 g250 j0 i0",
            "BAR tap -2 -2 96ms y-4 n1 g-1 j0 i2",
            "BAR go 40 1 380ms y52 n9 g1200 j1 i0",
            "BAR back 12 0 150ms y9 n2 g64 j0 i0",
            "BAR none 0 0 20ms y0 n0 g-1 j0 i0",
            "LAUNCH reason=2 ovl=ok 48ms",
            "LAUNCH reason=1 ovl=FAIL 0ms",
        )) {
            // The watch's text is tagged as error text (Pii.err).
            val line = "WATCH-DIAG: " + tag('E', diag)
            assertEquals("WATCH-DIAG: $diag", MsgLogFilter.line(line, full = true, words = measureWords))
            assertEquals(
                "WATCH-DIAG: [error len=${diag.length}]",
                MsgLogFilter.line(line, full = false, words = measureWords),
            )
        }
    }

    /** Every diagnostic line the watch sends, with made-up numbers. */
    @Test
    fun theWatchWordListCoversItsLines() {
        val w = LogWords.WATCH.toSet()
        for (diag in listOf(
            "IMG watchdog cleared stuck transfer",
            "VID end forced",
            "GIFFAIL table",
            "MP media left 2 after detail",
            "GIFFAIL frame 3 len=900 used=4000 of 5000",
            "HEAP free=30112 low=20000 thumbs=3 pool=2 med=1 cache=4 ev=0 ovl=1 ovf=0",
            "HEAP free=9000 low=8000 used=40000 thumbs=2 ovl=1 ovr=0 ovf=0",
            "LAUNCH reason=2 ovl=ok 48ms",
            "BAR scroll 0 -109 412ms y18 n3 g250 j0 i0",
            "BAR go 40 1 380ms y-52 n9 g-1 j1 i0",
            "BAR back 12 0 150ms y9 n2 g64 j0 i0",
            "BAR tap -2 -2 96ms y-4 n1 g-1 j0 i2",
            "BAR none 0 0 20ms y0 n0 g-1 j0 i0",
            "START 3/7 stale (want 4/7)",
            "START 3 IGNORED busy=2",
            "START 3 REJECT have=1 in=2",
            "IMG SKIP 200x228 need=45600 free=30112",
            "COMP FAIL enc=1200 free=900",
            "IMGSTR 200x150 d=6 gbpr=100 tight=1 use=2 phone=1",
            "ALLOC FAIL 200x150 free=900",
            "GIFFAIL 96x96 d=4 n=12 ar=30000 room=20000",
            "GIFOK 96x96 d=4 n=12 ar=30000 bm=9000 fr=4",
            "built FULL 3 (detail_idx=3 full=1)",
            "IMG idx=3 200x150 stride=100 recv=15000 total=15000 built=1",
            "AUD busy 1 st 2",
            "AUD full left 3",
            "FT free heap=30112",
            "FT n=4096 heap=30112",
            "VOICE pool kept 2048",
            "VOICE pool 2048 of 8192",
            "VOICE no session (heap 30112)",
        )) {
            assertEquals(diag, MsgLogFilter.line(diag, full = true, words = w))
        }
    }

    @Test
    fun aNumberInsideAWordIsStillShaped() {
        // Only the fixed units and labels stay: nothing a message is written in.
        assertEquals("xxx x9 xx9 9xxx 9xx x9 9xx", full("see b4 gr8 2day 4pm w8 2nd"))
        assertEquals("x9 9x 9xxxxx 9x9x", full("u2 4u 5items 4x4x"))
        // A long number stays a shape with a unit or a label on it too.
        assertEquals("convo 9999999xx x9999999 9999999x999", full("convo 5550001ms y5550001 5550001x228"))
        assertEquals("convo 99999999999X", full("convo 15550001234B"))
        assertEquals("convo [id] [id]", redacted("convo 2day 5550001ms"))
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
