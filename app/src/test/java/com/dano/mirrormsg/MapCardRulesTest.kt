package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MapCardRulesTest {

    // ---- Dash's answer -> what MirrorMsg does ----------------------------------------

    @Test fun shownAndQueuedAreDone() {
        assertEquals(MapCardRules.Action.DONE, MapCardRules.actionFor("shown"))
        assertEquals(MapCardRules.Action.DONE, MapCardRules.actionFor("queued"))
    }

    @Test fun notShownIsTheNotification() {
        assertEquals(MapCardRules.Action.NOTIFY, MapCardRules.actionFor("not_shown"))
    }

    @Test fun everythingElseForceOpens() {
        for (r in listOf("not_open", "not_allowed", "bad_request", "failed", "timeout", "unavailable",
                "", "SHOWN", "shown ", "anything")) {
            assertEquals(r, MapCardRules.Action.FORCE_OPEN, MapCardRules.actionFor(r))
        }
        assertEquals(MapCardRules.Action.FORCE_OPEN, MapCardRules.actionFor(null))
    }

    @Test fun ownResultsAreNotDashs() {
        // MirrorMsg's own "no answer" and "no service" mean force-open too.
        assertEquals(MapCardRules.Action.FORCE_OPEN, MapCardRules.actionFor(MapCardRules.RESULT_TIMEOUT))
        assertEquals(MapCardRules.Action.FORCE_OPEN, MapCardRules.actionFor(MapCardRules.RESULT_UNAVAILABLE))
    }

    @Test fun contractNumbersAndNames() {
        assertEquals("com.mirrormap.dash.action.MSG_CARD", MapCardRules.ACTION_MSG_CARD)
        assertEquals(1, MapCardRules.MSG_SHOW)
        assertEquals(2, MapCardRules.MSG_RESULT)
        assertEquals(3, MapCardRules.MSG_EVENT)
        assertEquals(4, MapCardRules.MSG_RETURN)
        assertEquals(5, MapCardRules.MSG_RETURNED)
        assertEquals(5500L, MapCardRules.SHOW_TIMEOUT_MS)
        assertEquals(30L * 60 * 1000, MapCardRules.MARK_TTL_MS)
        assertEquals(8, MapCardRules.MAX_TOKENS)
    }

    @Test fun onlyTheMapAppsAreValid() {
        assertTrue(MapCardRules.validApp("mirrormap"))
        assertTrue(MapCardRules.validApp("mirrormov"))
        assertFalse(MapCardRules.validApp(null))
        assertFalse(MapCardRules.validApp(""))
        assertFalse(MapCardRules.validApp("MirrorMap"))
        assertFalse(MapCardRules.validApp("dash"))
    }

    // ---- Colours -----------------------------------------------------------------------

    private val main = listOf("google", "facebook", "whatsapp", "tgnative", "discord", "signalnative",
        "instagram", "xnative", "googlechat", "linkedin", "line", "slack", "imessage")
    private val all = main + listOf("fbmessenger", "wabeeper", "tgbeeper", "dcbeeper", "signal", "igbeeper",
        "x")

    @Test fun unknownNetworkIsTheDefault() {
        assertEquals(0, MapCardRules.colorFor(null))
        assertEquals(0, MapCardRules.colorFor(""))
        assertEquals(0, MapCardRules.colorFor("gvoice"))
        assertEquals(0, MapCardRules.colorFor("Google"))
    }

    @Test fun knownNetworksAreOpaqueGColor8() {
        for (id in all) {
            val c = MapCardRules.colorFor(id)
            assertTrue("$id: 0x${Integer.toHexString(c)}", c in 0xC0..0xFF)
        }
    }

    @Test fun nativeAndBeeperShareTheColour() {
        for ((a, b) in listOf("facebook" to "fbmessenger", "whatsapp" to "wabeeper", "tgnative" to "tgbeeper",
                "discord" to "dcbeeper", "signalnative" to "signal", "instagram" to "igbeeper", "xnative" to "x")) {
            assertEquals("$a / $b", MapCardRules.colorFor(a), MapCardRules.colorFor(b))
        }
    }

    @Test fun mainNetworksTellApart() {
        val colours = main.map { MapCardRules.colorFor(it) }
        assertEquals(colours.toString(), main.size, colours.toSet().size)
    }

    @Test fun networkColours() {
        assertEquals(0xE3, MapCardRules.colorFor("google"))        // VividViolet
        assertEquals(0xCD, MapCardRules.colorFor("whatsapp"))      // Malachite
        assertEquals(0xCB, MapCardRules.colorFor("tgnative"))      // VividCerulean
        assertEquals(0xC2, MapCardRules.colorFor("facebook"))      // DukeBlue
        assertEquals(0xC3, MapCardRules.colorFor("signalnative"))  // Blue
        assertEquals(0xEB, MapCardRules.colorFor("discord"))       // BabyBlueEyes
        assertEquals(0xC0, MapCardRules.colorFor("xnative"))       // Black, never 0
        assertEquals(0xF6, MapCardRules.colorFor("instagram"))     // BrilliantRose
        assertEquals(0xC5, MapCardRules.colorFor("googlechat"))
        assertEquals(0xC6, MapCardRules.colorFor("linkedin"))
        assertEquals(0xC8, MapCardRules.colorFor("line"))
        assertEquals(0xD1, MapCardRules.colorFor("slack"))
        assertEquals(0xC9, MapCardRules.colorFor("imessage"))
    }

    // ---- Strings for Dash and for the log ------------------------------------------------

    @Test fun clipKeepsShortStrings() {
        assertEquals("", MapCardRules.clip("", 5))
        assertEquals("abc", MapCardRules.clip("abc", 5))
        assertEquals("abcde", MapCardRules.clip("abcde", 5))
        assertEquals("abcd", MapCardRules.clip("abcdef", 4))
    }

    @Test fun clipNeverSplitsASurrogatePair() {
        val s = "ab\uD83D\uDE00cd"            // a, b, one emoji (two chars), c, d
        assertEquals("ab", MapCardRules.clip(s, 3))
        assertEquals("ab\uD83D\uDE00", MapCardRules.clip(s, 4))
    }

    @Test fun logWordKeepsOnlyContractWords() {
        assertEquals("not_shown", MapCardRules.logWord("not_shown"))
        assertEquals("opened", MapCardRules.logWord("opened"))
        assertEquals("?", MapCardRules.logWord(null))
        assertEquals("?", MapCardRules.logWord(""))
        assertEquals("?", MapCardRules.logWord("Hello there"))
        assertEquals("?", MapCardRules.logWord("abcdefghijklmnopq"))   // 17 letters
    }

    // ---- Tokens --------------------------------------------------------------------------

    @Test fun tokensArePositiveAndCountUp() {
        val t = CardTokens()
        val a = t.add("c1", "google")
        val b = t.add("c2", "whatsapp")
        assertEquals(1, a)
        assertEquals(2, b)
        assertEquals("c1", t.get(a)!!.convoId)
        assertEquals("google", t.get(a)!!.ownerServiceId)
        assertEquals("c2", t.get(b)!!.convoId)
        assertNull(t.get(0))
        assertNull(t.get(-1))
        assertNull(t.get(3))
    }

    @Test fun onlyTheLastEightAreKept() {
        val t = CardTokens()
        val tokens = (1..10).map { t.add("c$it", "google") }
        assertEquals(8, t.size())
        assertNull(t.get(tokens[0]))
        assertNull(t.get(tokens[1]))
        for (i in 2 until 10) assertEquals("c${i + 1}", t.get(tokens[i])!!.convoId)
    }

    @Test fun tokensWrapToOne() {
        val t = CardTokens(start = Int.MAX_VALUE - 1)
        assertEquals(Int.MAX_VALUE, t.add("a", "google"))
        assertEquals(1, t.add("b", "google"))
        assertEquals(2, t.add("c", "google"))
        assertEquals("a", t.get(Int.MAX_VALUE)!!.convoId)
    }

    @Test fun aRepeatedOpenIsIgnoredButALaterTapOpensAgain() {
        val t = CardTokens()
        val a = t.add("c1", "google", "m1")
        val e = t.open(a, 10_000)
        assertNotNull(e)
        assertEquals("c1", e!!.convoId)
        assertEquals("m1", e.msgId)
        assertNull(t.open(a, 10_000 + MapCardRules.REOPEN_MS - 1))
        assertNotNull(t.open(a, 10_000 + MapCardRules.REOPEN_MS))
        assertNull(t.open(99, 10_000))
    }

    @Test fun aCardWithoutItsMessageHasNoId() {
        val t = CardTokens()
        assertEquals("", t.get(t.add("c1", "google"))!!.msgId)
    }

    @Test fun entriesHideTheChat() {
        val t = CardTokens()
        val a = t.add("secret-chat-id", "google")
        assertFalse(t.get(a).toString().contains("secret"))
    }

    // ---- The return mark -----------------------------------------------------------------

    private val ttl = MapCardRules.MARK_TTL_MS

    @Test fun markMatchesItsChatBeforeItExpires() {
        val slot = ReturnMarkSlot()
        slot.set(ReturnMark("c1", "mirrormap", 1000L))
        val m = slot.take("c1", 1000L + ttl - 1)
        assertNotNull(m)
        assertEquals("mirrormap", m!!.app)
        assertNull(slot.peek())                      // taken once
        assertNull(slot.take("c1", 1000L + 5))
    }

    @Test fun markExpires() {
        val slot = ReturnMarkSlot()
        slot.set(ReturnMark("c1", "mirrormov", 1000L))
        assertNull(slot.take("c1", 1000L + ttl))
        assertNull(slot.peek())                      // an expired mark is dropped
    }

    @Test fun markFromTheFutureIsNotLive() {
        val m = ReturnMark("c1", "mirrormap", 5000L)
        assertFalse(m.liveAt(4999L))
        assertTrue(m.liveAt(5000L))
    }

    @Test fun anotherChatClosingKeepsTheMark() {
        val slot = ReturnMarkSlot()
        val mark = ReturnMark("c1", "mirrormap", 0L)
        slot.set(mark)
        assertNull(slot.take("c2", 10L))
        assertNull(slot.take(null, 10L))
        assertSame(mark, slot.peek())
    }

    @Test fun anotherChatForceOpenedClearsIt() {
        val slot = ReturnMarkSlot()
        val mark = ReturnMark("c1", "mirrormap", 0L)
        slot.set(mark)
        assertNull(slot.clearUnless("c1"))           // the same chat again: kept
        assertSame(mark, slot.peek())
        assertSame(mark, slot.clearUnless("c2"))
        assertNull(slot.peek())
    }

    @Test fun watchappClosingClearsIt() {
        val slot = ReturnMarkSlot()
        assertNull(slot.clear())
        slot.set(ReturnMark("c1", "mirrormap", 0L))
        assertNotNull(slot.clear())
        assertNull(slot.take("c1", 1L))
    }

    @Test fun aNewMarkReplacesTheOld() {
        val slot = ReturnMarkSlot()
        slot.set(ReturnMark("c1", "mirrormap", 0L))
        slot.set(ReturnMark("c2", "mirrormov", 10L))
        assertNull(slot.take("c1", 20L))
        assertEquals("mirrormov", slot.take("c2", 20L)!!.app)
    }

    @Test fun thePhotoFitsTheCardAndItsWait() {
        // The watch's card draws 16 to 41 px photos; the chat list's encoder makes 8 to 64.
        assertEquals(41, MapCardRules.PHOTO_PX)
        // The photo's wait comes before the SHOW, and leaves it its whole time.
        assertTrue(MapCardRules.PHOTO_WAIT_MS in 1..2000)
        assertEquals("photo", MapCardRules.KEY_PHOTO)
        assertEquals("photo_d", MapCardRules.KEY_PHOTO_D)
    }

    @Test fun markHidesTheChat() {
        assertFalse(ReturnMark("secret-chat-id", "mirrormap", 0L).toString().contains("secret"))
    }

    // ---- The diagnostic `forward` event for a card ----------------------------------

    @Test fun shownCardEvent() {
        val f = MapCardRules.forwardEvent("google", 92, "shown", "mirrormap").toMap()
        assertEquals(mapOf<String, Any?>("svc" to "google", "via" to "card", "ms" to 92L, "ok" to true,
            "result" to "shown", "host" to "mirrormap"), f)
    }

    @Test fun queuedCardIsOk() {
        val f = MapCardRules.forwardEvent("whatsapp", 40, "queued", null).toMap()
        assertEquals(true, f["ok"])
        assertFalse(f.containsKey("err"))
        assertFalse(f.containsKey("host"))
    }

    @Test fun notShownCardEventCarriesTheAnswer() {
        val f = MapCardRules.forwardEvent("google", 21, "not_shown", "mirrormov").toMap()
        assertEquals(false, f["ok"])
        assertEquals("not_shown", f["err"])
        assertEquals("mirrormov", f["host"])
        for (r in listOf(MapCardRules.RESULT_TIMEOUT, MapCardRules.RESULT_UNAVAILABLE, MapCardRules.RESULT_NOT_OPEN)) {
            assertEquals(r, MapCardRules.forwardEvent("google", -1, r, null).toMap()["err"])
        }
    }

    @Test fun cardEventNeverCarriesAStrangeWordOrHost() {
        val f = MapCardRules.forwardEvent("google", -1, "Some Text!", "com.example").toMap()
        assertEquals(false, f["ok"])
        assertEquals("?", f["err"])
        assertEquals("?", f["result"])
        assertFalse(f.containsKey("host"))
        assertEquals("?", MapCardRules.forwardEvent("google", -1, null, null).toMap()["err"])
    }

    @Test fun cardWordsAreReadable() {
        for (w in MapCardRules.WORDS) assertEquals(w, MapCardRules.logWord(w))
        assertTrue(MapCardRules.WORDS.containsAll(listOf("shown", "queued", "not_shown", "timeout", "unavailable")))
    }
}
