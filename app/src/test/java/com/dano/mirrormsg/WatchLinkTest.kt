package com.dano.mirrormsg

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** The diagnostic logs' `watch_link` events: a watch connected, or gone. */
class WatchLinkTest {

    private val links = ArrayList<Pair<Any?, Any?>>()   // connected, how many

    private val recording = object : Diag.Sink {
        override val active = true
        override fun log(t: Long, level: String, tag: String, msg: String) {}
        override fun event(kind: String, fields: Map<String, Any?>, worthy: Boolean, carry: Boolean, at: Long) {
            if (kind == "conn" && fields["what"] == "watch_link") links += fields["connected"] to fields["watches"]
        }
    }

    @Before
    fun record() {
        Diag.sink = recording
    }

    @After
    fun stop() {
        Diag.sink = null
    }

    @Test
    fun eachChangeIsToldOnce() = runTest {
        // The Pebble app says it again whenever anything about a watch changes.
        val says = flow { for (n in listOf(1, 1, 0, 1, 1, 2)) { emit(n); delay(1_000) }; delay(Long.MAX_VALUE) }
        backgroundScope.launch { WatchLink({ says }).run() }
        delay(10_000)
        assertEquals(listOf<Pair<Any?, Any?>>(true to 1, false to 0, true to 1, true to 2), links)
    }

    @Test
    fun aPebbleAppThatDoesNotAnswerIsAskedAgain() = runTest {
        var asked = 0
        val watches: () -> Flow<Int> = { asked++; if (asked < 3) error("x") else MutableStateFlow(1) }
        backgroundScope.launch { WatchLink(watches).run() }
        delay(3 * WatchLink.AGAIN_MS)
        assertEquals(3, asked)
        assertEquals(listOf<Pair<Any?, Any?>>(true to 1), links)
    }

    @Test
    fun nothingIsAskedWhileNotRecording() = runTest {
        var asked = 0
        var on = false
        backgroundScope.launch { WatchLink({ asked++; MutableStateFlow(1) }, { on }).run() }
        delay(5 * WatchLink.AGAIN_MS)
        assertEquals(0, asked)
        on = true
        delay(WatchLink.AGAIN_MS + 1)
        assertEquals(listOf<Pair<Any?, Any?>>(true to 1), links)
    }
}
