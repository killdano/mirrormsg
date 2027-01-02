package com.dano.mirrormsg

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Messages that found no watch connected, and what the watch gets once it's back. */
@OptIn(ExperimentalCoroutinesApi::class)
class MissedMessagesTest {

    private val here = MutableStateFlow(false)
    private val went = ArrayList<Pair<String, Long>>()     // each one delivered, and when
    private val tried = ArrayList<Long>()                  // every try, and when
    private val answeredChats = HashSet<String>()
    private var tookMs = 0L
    private var no = 0L

    private fun msg(id: String, chat: String = "a", at: Long = ++no) =
        NewMsg(at, chat, "", "", "", false, "net", id, null)

    /** As the app has it, on the test's clock; [there] is what a launch would find. */
    private fun TestScope.missed(
        tells: () -> Flow<Boolean> = { here },
        there: () -> Boolean = { here.value },
        scope: CoroutineScope = backgroundScope,
    ) = MissedMessages(scope, tells, answered = { it.convoId in answeredChats }) { m ->
        tried += currentTime
        delay(tookMs)
        if (there()) { went += m.msgId to currentTime; Took.SENT } else Took.NO_WATCH
    }

    private val first = MissedMessages.SETTLE_MS
    private val gap = MissedMessages.GAP_MS

    @Test
    fun allComeInOrderTenSecondsApartOnceTheWatchIsBack() = runTest {
        val q = missed()
        q.add(msg("1", "a")); q.add(msg("2", "b")); q.add(msg("3", "a"))
        delay(3_600_000)
        assertTrue(tried.isEmpty())                        // nothing is tried while it's away
        val back = currentTime
        here.value = true
        delay(60_000)
        assertEquals(10_000L, gap)
        assertEquals(listOf("1" to back + first, "2" to back + first + gap, "3" to back + first + 2 * gap), went)
        assertEquals(0, q.size)
    }

    @Test
    fun thereIsNoLimit() = runTest {
        val q = missed()
        repeat(100) { q.add(msg("$it", "chat$it")) }
        here.value = true
        delay(100 * gap + first)
        assertEquals((0 until 100).map { "$it" }, went.map { it.first })
    }

    @Test
    fun theGapStartsWhenTheOneBeforeItIsThere() = runTest {
        tookMs = 4_000
        val q = missed()
        q.add(msg("1")); q.add(msg("2"))
        here.value = true
        delay(60_000)
        assertEquals(gap + tookMs, went[1].second - went[0].second)
    }

    @Test
    fun aWatchBackBeforeAnyoneLookedCounts() = runTest {
        val q = missed()
        here.value = true                                  // back by the time it's added
        q.add(msg("1"))
        delay(first + 1)
        assertEquals(listOf("1"), went.map { it.first })
    }

    @Test
    fun aNewMessageGoesBehindTheOnesStillWaiting() = runTest {
        val q = missed()
        assertFalse(q.behind(msg("0")))                    // none waiting: it goes by itself
        q.add(msg("1")); q.add(msg("2"))
        here.value = true
        delay(first + gap / 2)                             // 1 is there, 2 has yet to come
        assertTrue(q.behind(msg("3")))
        delay(60_000)
        assertEquals(listOf("1", "2", "3"), went.map { it.first })
        assertEquals(gap, went[2].second - went[1].second)
        assertFalse(q.behind(msg("4")))
    }

    @Test
    fun theyKeepTheOrderTheyCameInNotTheOneTheyWereMissedIn() = runTest {
        val q = missed()
        q.add(msg("1", at = 1)); q.add(msg("3", at = 3)); q.add(msg("2", at = 2))
        here.value = true
        delay(60_000)
        assertEquals(listOf("1", "2", "3"), went.map { it.first })
    }

    @Test
    fun aWatchThatGoesAgainGetsTheRestWhenItsBack() = runTest {
        val q = missed()
        q.add(msg("1")); q.add(msg("2")); q.add(msg("3"))
        here.value = true
        delay(first + 1)
        here.value = false
        delay(600_000)
        assertEquals(listOf("1"), went.map { it.first })
        assertEquals(2, tried.size)                        // one try found it gone, then none
        val back = currentTime
        here.value = true
        delay(60_000)
        assertEquals(listOf("2" to back + first, "3" to back + first + gap), went.drop(1))
    }

    @Test
    fun aChatReadMeanwhileStaysQuiet() = runTest {
        val q = missed()
        q.add(msg("1", "a")); q.add(msg("2", "b")); q.add(msg("3", "a"))
        assertEquals(2, q.read("a"))
        assertEquals(0, q.read("c"))
        here.value = true
        delay(60_000)
        assertEquals(listOf("2"), went.map { it.first })
    }

    @Test
    fun aChatAnsweredMeanwhileStaysQuietAndTakesNoTurn() = runTest {
        val q = missed()
        q.add(msg("1", "a")); q.add(msg("2", "b"))
        answeredChats += "a"
        here.value = true
        delay(first + 1)
        assertEquals(listOf("2"), went.map { it.first })
    }

    @Test
    fun oneThatShowsNothingTakesNoTurn() = runTest {
        val q = MissedMessages(backgroundScope, { here }, answered = { false }) { m ->
            if (m.msgId == "1") Took.NOTHING else { went += m.msgId to currentTime; Took.SENT }
        }
        q.add(msg("1")); q.add(msg("2"))
        here.value = true
        delay(first + 1)
        assertEquals(listOf("2"), went.map { it.first })
    }

    @Test
    fun oneThatFailsDoesntTakeTheOthersWithIt() = runTest {
        val failures = ArrayList<String?>()
        val q = MissedMessages(backgroundScope, { here }, answered = { false }, failed = { failures += it.message }) { m ->
            if (m.msgId == "1") error("x")
            went += m.msgId to currentTime
            Took.SENT
        }
        q.add(msg("1")); q.add(msg("2"))
        here.value = true
        delay(first + 1)
        assertEquals(listOf<String?>("x"), failures)
        assertEquals(listOf("2"), went.map { it.first })
        assertEquals(0, q.size)
    }

    @Test
    fun allReadEndsItAndTheNextOneStartsItAgain() = runTest {
        val q = missed()
        q.add(msg("1"))
        q.read("a")
        delay(600_000)
        here.value = true
        delay(60_000)
        assertTrue(tried.isEmpty())
        here.value = false
        q.add(msg("2"))
        delay(1_000)
        here.value = true
        delay(first + 1)
        assertEquals(listOf("2"), went.map { it.first })
    }

    @Test
    fun aLaterOneOfTheSameChatIsKnown() = runTest {
        val q = missed()
        val one = msg("1", "a"); val two = msg("2", "b"); val three = msg("3", "a")
        q.add(one); q.add(two); q.add(three)
        assertTrue(q.newerInChat(one))
        assertFalse(q.newerInChat(two))
        assertFalse(q.newerInChat(three))
    }

    @Test
    fun withNoTellingItTriesNowAndThen() = runTest {
        var there = false
        for (cannotTell in listOf<() -> Flow<Boolean>>(
            { flow { throw SecurityException("no provider") } }, { flow { awaitCancellation() } }, { error("x") },
        )) {
            there = false; tried.clear(); went.clear()
            val q = missed(cannotTell, { there })
            q.add(msg("1"))
            delay(3_600_000)
            assertTrue("${tried.size} tries", tried.size in 10..20)
            there = true
            delay(MissedMessages.retryMs(99) + 10_000)
            assertEquals(listOf("1"), went.map { it.first })
        }
    }

    @Test
    fun withNoTellingTheWatchappOpeningIsASign() = runTest {
        var there = false
        val q = missed({ flow { throw SecurityException("no provider") } }, { there })
        q.add(msg("1"))
        delay(3_600_000)
        there = true
        q.nudge()
        delay(first + 1)
        assertEquals(listOf("1"), went.map { it.first })
    }

    @Test
    fun aWatchSaidToBeThereThatTakesNothingIsNotAskedNonStop() = runTest {
        here.value = true
        val q = missed(there = { false })
        q.add(msg("1"))
        delay(3_600_000)
        assertTrue("${tried.size} tries", tried.size in 5..20)
        assertEquals(1, q.size)
    }
}
