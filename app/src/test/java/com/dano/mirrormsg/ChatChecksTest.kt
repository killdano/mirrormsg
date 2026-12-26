package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which Google chats are fetched by name while Google throttles its pushes, and when. */
class ChatChecksTest {

    private val now = 1_000_000L
    private val checks = ChatChecks()

    private fun stopped(chat: String = "a", at: Long = now) =
        checks.typing(chat, started = false, throttled = true, now = at)

    @Test
    fun stoppedTypingFetchesThatChatShortlyAfter() {
        assertTrue(stopped())
        assertEquals(now + ChatChecks.TYPING_MS, checks.nextAt())
        assertTrue(checks.take(now + ChatChecks.TYPING_MS - 1).isEmpty())
        val d = checks.take(now + ChatChecks.TYPING_MS).single()
        assertEquals("a", d.chat)
        assertEquals(ChatChecks.TYPING, d.why)
        assertEquals(now, d.askedAt)
        // Taken: it doesn't run twice.
        assertNull(checks.nextAt())
    }

    @Test
    fun onlyStoppedDuringAThrottleWithAChatCounts() {
        assertFalse(checks.typing("a", started = true, throttled = true, now = now))
        assertFalse(checks.typing("a", started = false, throttled = false, now = now))
        assertFalse(checks.typing("", started = false, throttled = true, now = now))
        assertNull(checks.nextAt())
    }

    @Test
    fun aStopWhileTheChatIsBeingFetchedGetsOneMore() {
        stopped()
        checks.take(now + 300)
        stopped(at = now + 400)
        stopped(at = now + 500)
        assertEquals(1, checks.take(now + 800).size)
        assertTrue(checks.take(now + 60_000).isEmpty())
    }

    @Test
    fun eachChatWaitsItsOwnTime() {
        stopped("a", now)
        stopped("b", now + 200)
        assertEquals(listOf("a"), checks.take(now + 300).map { it.chat })
        assertEquals(now + 500, checks.nextAt())
        assertEquals(listOf("b"), checks.take(now + 500).map { it.chat })
    }

    @Test
    fun checksThatKeepFindingNothingPauseUntilANewText() {
        repeat(ChatChecks.MAX_EMPTY - 1) { checks.typingFoundNothing() }
        assertTrue(stopped())
        checks.take(now + 300)
        checks.typingFoundNothing()
        assertFalse(stopped())
        checks.unpause()
        assertTrue(stopped())
    }

    @Test
    fun aPictureStillDownloadingIsLookedAtAFewTimes() {
        var t = now
        repeat(ChatChecks.MAX_PICTURE_TRIES) {
            assertTrue(checks.pictureWaiting("a", "m1", t))
            assertEquals(t + ChatChecks.PICTURE_MS, checks.nextAt())
            t += ChatChecks.PICTURE_MS
            assertEquals(ChatChecks.PICTURE, checks.take(t).single().why)
        }
        // One that never finishes isn't fetched for ever, nor by the chat's next text.
        assertFalse(checks.pictureWaiting("a", "m1", t))
        assertFalse(checks.pictureWaiting("a", "m1", t + 600_000L))
        assertNull(checks.nextAt())
        assertTrue(checks.pictureWaiting("a", "m2", t))
    }

    @Test
    fun theNotificationsCheckTakesAWaitingPicture() {
        checks.pictureWaiting("a", "m1", now)
        assertFalse(checks.takePicture("b"))
        assertTrue(checks.takePicture("a"))
        assertFalse(checks.takePicture("a"))
        assertNull(checks.nextAt())
        // A typing check isn't a picture's: it stays.
        stopped()
        assertFalse(checks.takePicture("a"))
        assertEquals(now + ChatChecks.TYPING_MS, checks.nextAt())
    }

    @Test
    fun aTypingCheckComesBeforeAPicturesNextLook() {
        checks.pictureWaiting("a", "m1", now)
        stopped()
        assertEquals(now + ChatChecks.TYPING_MS, checks.nextAt())
        checks.pictureWaiting("a", "m1", now)
        assertEquals(ChatChecks.TYPING, checks.take(now + ChatChecks.TYPING_MS).single().why)
    }

    @Test
    fun thePauseDoesNotStopPictures() {
        repeat(ChatChecks.MAX_EMPTY) { checks.typingFoundNothing() }
        assertTrue(checks.pictureWaiting("a", "m1", now))
    }
}
