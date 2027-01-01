package com.dano.mirrormsg

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The diagnostic logs' account of the watchapp's opens and closes. */
class WatchOpensTest {

    private var now = 1_000_000L
    private val events = ArrayList<Pair<Long, Map<String, Any?>>>()   // when it happened, what

    private val recording = object : Diag.Sink {
        override val active = true
        override fun log(t: Long, level: String, tag: String, msg: String) {}
        override fun event(kind: String, fields: Map<String, Any?>, worthy: Boolean, carry: Boolean, at: Long) {
            if (kind == "conn") events += (at - DAY) to fields
        }
    }

    @Before
    fun start() {
        WatchOpens.clock = { now }
        WatchOpens.wall = { DAY + now }
        WatchOpens.reset()
        Diag.sink = recording
    }

    @After
    fun stop() {
        Diag.sink = null
        WatchOpens.reset()
    }

    private fun told() = events.map { it.second["what"] }
    private fun last() = events.last().second

    /** An open of [ms], with what the service does after each: [WatchOpens.settle] once it's time. */
    private fun openFor(ms: Long) {
        WatchOpens.opened()
        if (ms >= WatchOpens.SHORT_MS) {
            now += WatchOpens.SHORT_MS
            WatchOpens.settle()
            now += ms - WatchOpens.SHORT_MS
        } else {
            now += ms
        }
        WatchOpens.closed()
    }

    @Test
    fun readsTheWatchsLaunchLine() {
        val l = WatchOpens.launch("LAUNCH reason=2 ovl=ok 14ms")!!
        assertEquals(2, l.reason)
        assertTrue(l.ovlOk)
        assertEquals(14, l.ms)
        val f = WatchOpens.launch("LAUNCH reason=1 ovl=FAIL 0ms")!!
        assertEquals(1, f.reason)
        assertFalse(f.ovlOk)
    }

    @Test
    fun otherDiagLinesAreNotLaunches() {
        assertNull(WatchOpens.launch("HEAP free=1234 ovl=0 ovf=0"))
        assertNull(WatchOpens.launch("OVL ok ld=3"))
        assertNull(WatchOpens.launch("LAUNCH reason=x ovl=ok 1ms"))
    }

    @Test
    fun anOpenAndItsCloseAreToldWithTheirOwnTimes() {
        val from = now
        openFor(48_600)
        assertEquals(listOf("app_open", "app_closed"), told())
        assertEquals(from, events[0].first)
        assertEquals(false, events[0].second["back"])
        assertEquals(from + 48_600, events[1].first)
        assertEquals(48_600L, last()["openMs"])
        assertEquals(false, last()["forced"])
    }

    @Test
    fun anOpenWhoseTimerNeverRanIsToldAtItsClose() {
        val from = now
        WatchOpens.opened()
        now += 5_000
        WatchOpens.closed()
        assertEquals(listOf("app_open", "app_closed"), told())
        assertEquals(from, events[0].first)
    }

    @Test
    fun aCloseWithoutASeenOpenIsUnknown() {
        WatchOpens.closed()
        assertEquals(listOf("app_closed"), told())
        assertEquals(-1L, last()["openMs"])
    }

    @Test
    fun aRunOfShortOpensIsOneEventBeforeTheOpenThatLasts() {
        openFor(180_000)
        events.clear()
        now += 5_000
        val first = now
        openFor(600)
        now += 2_900
        openFor(1_400)
        now += 3_000
        assertEquals(emptyList<Any?>(), told())          // not over yet
        val lasting = now
        openFor(60_000)
        assertEquals(listOf("short_opens", "app_open", "app_closed"), told())
        val (at, s) = events[0]
        assertEquals(first, at)
        assertEquals(2, s["count"])
        assertEquals(4_900L, s["spanMs"])
        assertEquals(2_000L, s["openMs"])
        assertEquals(lasting, events[1].first)
    }

    @Test
    fun shortOpensWithNoneAfterAreToldOnceTheyAreOver() {
        openFor(500)
        now += WatchOpens.SHORT_GAP_MS - 1
        WatchOpens.settle()
        assertEquals(emptyList<Any?>(), told())
        now += 1
        WatchOpens.settle()
        assertEquals(listOf("short_opens"), told())
        assertEquals(1, last()["count"])
        WatchOpens.settle()
        assertEquals(1, events.size)
    }

    @Test
    fun aShortOpenLongAfterTheLastIsAnother() {
        openFor(500)
        now += WatchOpens.SHORT_GAP_MS                   // (its timer didn't run)
        openFor(700)
        now += WatchOpens.SHORT_GAP_MS
        WatchOpens.settle()
        assertEquals(listOf("short_opens", "short_opens"), told())
        assertEquals(listOf(500L, 700L), events.map { it.second["openMs"] })
    }

    @Test
    fun aDayOfSwitchingFitsInTheAllowance() {
        // As recorded: three minutes open, a few seconds away, a short open, away again.
        repeat(50) {
            openFor(180_000); now += 5_000
            openFor(600); now += 2_900
        }
        now += WatchOpens.SHORT_GAP_MS
        WatchOpens.settle()
        assertEquals(150, events.size)                   // 200 with a pair for each
    }

    @Test
    fun anOpenRightAfterThePhoneAskedIsForced() {
        WatchOpens.phoneAsked(open = false)
        now += 1_500
        openFor(60_000)
        assertEquals(true, last()["forced"])
        // The next open, by hand, isn't.
        now += 4_500
        openFor(60_000)
        assertEquals(false, last()["forced"])
    }

    @Test
    fun anAskLongBeforeTheOpenIsNotItsCause() {
        WatchOpens.phoneAsked(open = false)
        now += WatchOpens.FORCED_WITHIN_MS + 1
        openFor(60_000)
        assertEquals(false, last()["forced"])
    }

    @Test
    fun anAskWhileOpenStartsNothing() {
        WatchOpens.phoneAsked(open = true)
        now += 1_000
        openFor(60_000)
        assertEquals(false, last()["forced"])
    }

    @Test
    fun aChatStillUpJustAfterAnOpenIsPartOfIt() {
        WatchOpens.opened()
        now += 300
        WatchOpens.chatBack(wasOpen = true)
        now += WatchOpens.SHORT_MS
        WatchOpens.settle()
        assertEquals(listOf("app_open"), told())
        assertEquals(true, last()["back"])
    }

    @Test
    fun shortOpensCountTheOnesThatCameBackOrWereForced() {
        WatchOpens.opened()
        WatchOpens.chatBack(wasOpen = true)
        now += 400
        WatchOpens.closed()
        WatchOpens.phoneAsked(open = false)
        now += 2_900
        openFor(400)
        now += WatchOpens.SHORT_GAP_MS
        WatchOpens.settle()
        assertEquals(listOf("short_opens"), told())
        assertEquals(1, last()["back"])
        assertEquals(1, last()["forced"])
        assertEquals(2, last()["count"])
    }

    @Test
    fun aChatStillUpAtAnyOtherTimeIsAnEventOfItsOwn() {
        WatchOpens.opened()
        now += 960_000                                   // counted as open for 16 minutes
        WatchOpens.settle()
        WatchOpens.chatBack(wasOpen = true)
        assertEquals(listOf("app_open", "chat_back"), told())
        assertEquals(true, last()["wasOpen"])
        WatchOpens.closed()
        WatchOpens.chatBack(wasOpen = false)             // before the news of the open
        assertEquals("chat_back", last()["what"])
        assertEquals(false, last()["wasOpen"])
    }

    private companion object {
        const val DAY = 1_700_000_000_000L
    }
}
