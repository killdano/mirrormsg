package com.dano.mirrormsg

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The Messenger bridge's events in the log: which get a line, and the summary of the rest. */
class FbEventLogTest {

    private var armed = 0
    private val log = FbEventLog { armed++ }

    @Test
    fun tableUpdatesAreCountedAndEveryOtherEventKeepsItsLine() {
        assertTrue(log.count("EVT"))
        assertTrue(log.count("TABLEDUMP"))
        for (type in FbEventLog.KNOWN - setOf("EVT", "TABLEDUMP")) assertFalse(type, log.count(type))
        assertFalse(log.count("SOMETHING_NEW"))
        assertFalse(log.count(""))
        val s = log.take()!!
        assertEquals(1, s.eventCount)
        assertEquals(1, s.tableCount)
    }

    @Test
    fun aRunOfUpdatesIsOneSummary() {
        repeat(12) { log.count("EVT") }
        repeat(9) { log.count("TABLEDUMP") }
        val s = log.take()!!
        assertEquals(12, s.eventCount)
        assertEquals(9, s.tableCount)
        // Taken: nothing is left for the next one.
        assertNull(log.take())
        assertNull(log.timerFired())
    }

    @Test
    fun nothingCountedIsNoSummary() {
        assertNull(log.take())
        assertNull(log.timerFired())
        assertEquals(0, armed)
    }

    @Test
    fun theFirstCountedEventStartsOneTimer() {
        log.count("EVT")
        log.count("TABLEDUMP")
        log.count("EVT")
        assertEquals(1, armed)
        val s = log.timerFired()!!
        assertEquals(2, s.eventCount)
        assertEquals(1, s.tableCount)
        // The timer ran out: the next counted event starts another.
        log.count("TABLEDUMP")
        assertEquals(2, armed)
        assertEquals(1, log.timerFired()!!.tableCount)
    }

    @Test
    fun aSummaryTakenForAMessageLeavesTheTimerRunning() {
        log.count("EVT")
        assertEquals(1, log.take()!!.eventCount)   // a message came
        // Counted before the timer ran out: no second timer, and the first one logs it.
        log.count("EVT")
        log.count("TABLEDUMP")
        assertEquals(1, armed)
        val s = log.timerFired()!!
        assertEquals(1, s.eventCount)
        assertEquals(1, s.tableCount)
    }

    @Test
    fun onlyMessagesAndChatUpdatesEndARun() {
        assertTrue(FbEventLog.endsBurst("MESSAGE"))
        assertTrue(FbEventLog.endsBurst("CONVERSATION"))
        for (type in FbEventLog.KNOWN - setOf("MESSAGE", "CONVERSATION")) assertFalse(type, FbEventLog.endsBurst(type))
    }

    @Test
    fun aKnownTypeIsLoggedAsItIsAndAnyOtherIsTagged() {
        for (type in FbEventLog.KNOWN) assertEquals(type, FbEventLog.word(type))
        val other = FbEventLog.word("made up words")
        assertEquals(Pii.err("made up words"), other)
        assertTrue(other.startsWith(Pii.OPEN.toString() + Pii.KIND_ERROR))
        // Only an exact name is known.
        assertEquals(Pii.err("message"), FbEventLog.word("message"))
        assertEquals(Pii.err("MESSAGE "), FbEventLog.word("MESSAGE "))
    }

    @Test
    fun theWordListHasEveryType() {
        assertTrue(FbEventLog.WORDS.containsAll(FbEventLog.KNOWN))
        // Fixed names only: capitals, digits and "_", so none can be a word of a message.
        for (type in FbEventLog.KNOWN) assertTrue(type, Regex("[A-Z][A-Z0-9_]*").matches(type))
    }

    /** The bridge's own event types, read from its source: [FbEventLog.KNOWN] must match them. */
    @Test
    fun knownTypesAreTheBridgesOwn() {
        val bridge = File("../combined-go/fbmessagebridge/bridge_fb.go")
        assumeTrue(bridge.isFile)
        val emitted = Regex("""\bemit\("([A-Z][A-Z0-9_]*)"""").findAll(bridge.readText())
            .map { it.groupValues[1] }.toSortedSet()
        assertTrue("found only ${emitted.size} event types; is the scan broken?", emitted.size >= 10)
        assertEquals(emitted, FbEventLog.KNOWN.toSortedSet())
    }

    /** Every event the service acts on has a known type. */
    @Test
    fun handledTypesAreKnown() {
        val service = File("src/main/java/com/dano/mirrormsg/FacebookMessengerService.kt")
        assumeTrue(service.isFile)
        val src = service.readText()
        val start = src.indexOf("override fun onEvent(")
        assertTrue(start >= 0)
        val body = src.substring(start, src.indexOf("\n    }\n", start))
        val handled = Regex("""^\s*"([A-Z][A-Z0-9_]*)" ->""", RegexOption.MULTILINE).findAll(body)
            .map { it.groupValues[1] }.toList()
        assertTrue("found only ${handled.size} handled types; is the scan broken?", handled.size >= 5)
        for (type in handled) assertTrue(type, type in FbEventLog.KNOWN)
    }
}
