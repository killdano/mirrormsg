package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which Messages notifications wake the Google session, and how often. */
class GoogleLivenessTest {

    private val now = 1_800_000_000_000L

    private fun facts(
        key: String = "0|pkg|1|tag|10",
        category: String? = "msg",
        msgCount: Int = 1,
        newestAt: Long = now - 1_000L,
    ) = NotifFacts(key, "channel_a", category, 0x10, msgCount, newestAt)

    @Test
    fun aNewMessageNotificationCounts() {
        val j = NotifJudge()
        val f = facts()
        assertNull(j.verdict(f, now))
        assertFalse(f.isUpdate)
        assertEquals(1_000L, f.ageMs)
    }

    @Test
    fun onlyTheMessageCategoryCounts() {
        val j = NotifJudge()
        assertEquals("category", j.verdict(facts(category = null), now))
        assertEquals("category", j.verdict(facts(category = "status"), now))
    }

    @Test
    fun aRepostOfTheSameNotificationDoesNot() {
        val j = NotifJudge()
        assertNull(j.verdict(facts(), now))
        val again = facts()
        assertEquals("update", j.verdict(again, now + 15 * 60_000L))
        assertTrue(again.isUpdate)
        // Fewer messages (one was read) and nothing newer: still an update.
        assertEquals("update", j.verdict(facts(msgCount = 0), now + 30 * 60_000L))
    }

    @Test
    fun aNewerOrExtraMessageInTheSameNotificationCounts() {
        val j = NotifJudge()
        assertNull(j.verdict(facts(msgCount = 1, newestAt = now - 5_000L), now))
        val newer = facts(msgCount = 1, newestAt = now)
        assertNull(j.verdict(newer, now))
        assertTrue(newer.isUpdate)
        assertNull(j.verdict(facts(msgCount = 2, newestAt = now), now))
    }

    @Test
    fun anOldMessageStillCounts() {
        // A text the phone got late (Doze) can carry its send time.
        val f = facts(newestAt = now - 3 * 3_600_000L)
        assertNull(NotifJudge().verdict(f, now))
        assertEquals(3 * 3_600_000L, f.ageMs)
    }

    @Test
    fun onlyFirstSeenMessagesPredatingARecentConnectionNeedAStoreLookup() {
        val judge = NotifJudge()
        val old = facts(newestAt = now - 90_000L)
        assertNull(judge.verdict(old, now))
        assertTrue(GoogleLiveness.mayBeRestartRepost(old, 0L))
        assertTrue(GoogleLiveness.mayBeRestartRepost(old, 59_999L))
        assertFalse(GoogleLiveness.mayBeRestartRepost(old, 60_000L))
        assertFalse(GoogleLiveness.mayBeRestartRepost(old, -1L))

        val extra = facts(msgCount = 2, newestAt = old.newestAt)
        assertNull(judge.verdict(extra, now))
        assertFalse(GoogleLiveness.mayBeRestartRepost(extra, 10_000L))

        val fresh = facts(key = "new")
        assertNull(judge.verdict(fresh, now))
        assertFalse(GoogleLiveness.mayBeRestartRepost(fresh, 10_000L))
        val unknown = facts(key = "unknown", newestAt = 0L)
        assertNull(judge.verdict(unknown, now))
        assertFalse(GoogleLiveness.mayBeRestartRepost(unknown, 0L))
    }

    @Test
    fun theJudgeForgetsTheOldestKeys() {
        val j = NotifJudge(cap = 2)
        assertNull(j.verdict(facts(key = "a"), now))
        assertNull(j.verdict(facts(key = "b"), now))
        assertNull(j.verdict(facts(key = "c"), now))
        assertNull(j.verdict(facts(key = "a"), now))     // forgotten: counts as new
        assertEquals("update", j.verdict(facts(key = "c"), now))
    }

    @Test
    fun emptyWakesBackOff() {
        assertEquals(60_000L, GoogleLiveness.wakeGapMs(0))
        assertEquals(120_000L, GoogleLiveness.wakeGapMs(1))
        assertEquals(480_000L, GoogleLiveness.wakeGapMs(3))
        assertEquals(3_600_000L, GoogleLiveness.wakeGapMs(6))
        assertEquals(3_600_000L, GoogleLiveness.wakeGapMs(100))
    }

    @Test
    fun aCheckThatFoundSomethingKeepsNoGap() {
        assertEquals(0L, GoogleLiveness.gapMs(0))
        assertEquals(GoogleLiveness.wakeGapMs(1), GoogleLiveness.gapMs(1))
        assertEquals(3_600_000L, GoogleLiveness.gapMs(100))
    }

    @Test
    fun theGraceIsShortWhileGoogleThrottles() {
        assertEquals(10_000L, GoogleLiveness.graceMs(throttled = false, hot = false))
        assertEquals(GoogleLiveness.FAST_MS, GoogleLiveness.graceMs(throttled = true, hot = false))
        assertEquals(GoogleLiveness.FAST_MS, GoogleLiveness.graceMs(throttled = false, hot = true))
    }

    @Test
    fun onlyAMessageAsNewAsTheNotificationsCountsAsDelivered() {
        // A live text 19 s before the next one doesn't vouch for it.
        assertFalse(GoogleLiveness.delivered(now - 19_000L, now))
        assertTrue(GoogleLiveness.delivered(now, now))
        assertTrue(GoogleLiveness.delivered(now + 500L, now))
        assertTrue(GoogleLiveness.delivered(now - GoogleLiveness.MATCH_MS, now))
        assertFalse(GoogleLiveness.delivered(now - GoogleLiveness.MATCH_MS - 1, now))
        assertFalse(GoogleLiveness.delivered(0L, 0L))   // nothing delivered yet
    }

    @Test
    fun bridgeLagIsUnknownUntilAnIncomingMessageArrives() {
        assertEquals(-1L, GoogleLiveness.bridgeLagMs(0L, now))
        assertEquals(7_000L, GoogleLiveness.bridgeLagMs(now - 7_000L, now))
    }

    @Test
    fun libgmMicrosecondsBecomeMilliseconds() {
        assertEquals(now, GoogleLiveness.toMs(now * 1000))
        assertEquals(now, GoogleLiveness.toMs(now))
        assertEquals(0L, GoogleLiveness.toMs(0L))
    }

    @Test
    fun channelIdsKeepNoDigits() {
        assertEquals("conversation_##_x", NotifFacts.maskDigits("conversation_42_x"))
        assertEquals(48, NotifFacts.maskDigits("a".repeat(100)).length)
    }
}
