package com.dano.mirrormsg

import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The force-open's wait for the watchapp: the launch call's answer, or the app's own open. */
@OptIn(ExperimentalCoroutinesApi::class)
class WatchLaunchTest {

    private val watch = WatchIdentifier("watch-1")
    private val other = WatchIdentifier("watch-2")
    private val opens = MutableStateFlow(7)
    private val late = ArrayList<String>()

    private suspend fun TestScope.ask(
        wasOpen: Boolean = false,
        opensBefore: Int = opens.value,
        launch: suspend () -> Map<WatchIdentifier, TransmissionResult>?,
    ) = WatchLaunch.ask(opens, opensBefore, wasOpen, { late += it }, calls(), launch)

    /** As the app's own scope for the calls (a call that throws ends nothing else), on the test's clock. */
    private fun TestScope.calls() = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())

    private fun TestScope.opensAt(ms: Long) = backgroundScope.launch {
        delay(ms)
        opens.value++
    }

    @Test
    fun anAnswerIsTakenAsItComes() = runTest {
        val o = ask { delay(400); mapOf(watch to TransmissionResult.Success) }
        assertEquals(400L, currentTime)
        assertEquals("success", o.word)
        assertNull(o.err)
        assertTrue(late.isEmpty())
    }

    @Test
    fun aCallThatNeverAnswersEndsAtTheOpen() = runTest {
        opensAt(3_500)
        val o = ask { awaitCancellation() }
        assertEquals(3_500L, currentTime)
        assertEquals("pending", o.word)
        assertNull(o.err)
    }

    @Test
    fun theOpenWinsOverALateTimeoutWhichIsStillReported() = runTest {
        opensAt(3_500)
        val o = ask { delay(10_000); mapOf(watch to TransmissionResult.FailedTimeout) }
        assertEquals(3_500L, currentTime)
        assertNull(o.err)
        assertTrue(late.isEmpty())
        delay(7_000)
        assertEquals(listOf("timeout"), late)
    }

    @Test
    fun aLateCallThatThrowsIsReportedNotThrown() = runTest {
        opensAt(3_500)
        ask { delay(10_000); error("x") }
        delay(7_000)
        assertEquals(listOf("failed"), late)
    }

    @Test
    fun aTimeoutWithNoOpenSaysSo() = runTest {
        val o = ask { delay(10_000); mapOf(watch to TransmissionResult.FailedTimeout) }
        assertEquals(10_000L, currentTime)
        assertEquals("timeout", o.word)
        assertEquals("launch_timeout", o.err)
    }

    @Test
    fun anOpenBetweenTheCountAndTheCallCounts() = runTest {
        val before = opens.value
        opens.value++
        ask(opensBefore = before) { awaitCancellation() }
        assertEquals(0L, currentTime)
    }

    @Test
    fun anOpenWatchappWaitsForTheAnswer() = runTest {
        opensAt(100)
        val o = ask(wasOpen = true) { delay(300); mapOf(watch to TransmissionResult.Success) }
        assertEquals(300L, currentTime)
        assertEquals("success", o.word)
    }

    @Test
    fun aCallThatThrowsThrows() = runTest {
        try {
            ask { delay(10); throw IllegalStateException("x") }
        } catch (_: IllegalStateException) {
            return@runTest
        }
        fail("nothing thrown")
    }

    @Test
    fun everyAnswerHasItsWord() {
        fun err(r: TransmissionResult) = WatchLaunch.Outcome.of(mapOf(watch to r)).err
        assertNull(err(TransmissionResult.Success))
        assertEquals("launch_not_connected", err(TransmissionResult.FailedWatchNotConnected))
        assertEquals("launch_nacked", err(TransmissionResult.FailedWatchNacked))
        assertEquals("launch_timeout", err(TransmissionResult.FailedTimeout))
        assertEquals("launch_different_app", err(TransmissionResult.FailedDifferentAppOpen))
        assertEquals("launch_no_permission", err(TransmissionResult.FailedNoPermissions))
        assertEquals("launch_unknown", err(TransmissionResult.Unknown("some text")))
        assertEquals("no_watch", WatchLaunch.Outcome.of(emptyMap()).err)
        assertEquals("launch_unreachable", WatchLaunch.Outcome.of(null).err)
    }

    @Test
    fun oneWatchThatStartedItIsEnough() {
        val o = WatchLaunch.Outcome.of(
            mapOf(watch to TransmissionResult.FailedTimeout, other to TransmissionResult.Success),
        )
        assertEquals("timeout,success", o.word)
        assertNull(o.err)
    }

    @Test
    fun wordsCarryNothingFromTheWatchOrTheLibrary() {
        val o = WatchLaunch.Outcome.of(mapOf(watch to TransmissionResult.Unknown("some text")))
        assertEquals("unknown", o.word)
        assertFalse(o.toString().contains("watch-1"))
        for (r in listOf(
            TransmissionResult.Success, TransmissionResult.FailedWatchNotConnected,
            TransmissionResult.FailedWatchNacked, TransmissionResult.FailedTimeout,
            TransmissionResult.FailedDifferentAppOpen, TransmissionResult.FailedNoPermissions,
            TransmissionResult.Unknown(),
        )) {
            val w = WatchLaunch.Outcome.of(mapOf(watch to r))
            assertTrue(w.word, w.word in WatchLaunch.WORDS)
            w.err?.let { assertTrue(it, it in WatchLaunch.WORDS) }
        }
    }
}
