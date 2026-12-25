package com.dano.mirrormsg

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CardPhotosTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun cachedPhotoGoesWithThisCard() = runBlocking {
        val bytes = byteArrayOf(1, 2)
        assertSame(bytes, CardPhotos(this).pixels("svc", "chat", { bytes }) { error("network") })
    }

    @Test fun slowLookupDoesNotHoldCardsOrStartAnotherFetch() = runBlocking {
        val photos = CardPhotos(this)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val fetch = {
            calls.incrementAndGet()
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
        }
        try {
            // Both calls return before the network is allowed to answer.
            withTimeout(MapCardRules.PHOTO_WAIT_MS) {
                assertNull(photos.pixels("svc", "chat", { null }, fetch))
                assertTrue(started.await(3, TimeUnit.SECONDS))
                assertNull(photos.pixels("svc", "chat", { null }, fetch))
            }
        } finally {
            release.countDown()
        }
        assertEquals(1, calls.get())
    }

    @Test fun nextCardUsesTheCompletedFetch() {
        var saved: ByteArray? = null
        val bytes = byteArrayOf(3)
        runBlocking {
            assertNull(CardPhotos(this).pixels("svc", "chat", { saved }) { saved = bytes })
        }
        runBlocking {
            assertSame(bytes, CardPhotos(this).pixels("svc", "chat", { saved }) { error("refetch") })
        }
    }

    @Test fun temporaryFailureCanBeRetried() {
        val marker = CardPhotoMiss(File(folder.root, "test.none"), 60_000L)
        val failed = runCatching { marker.resolve(null, 10_000L) { error("offline") } }
        assertTrue(failed.isFailure)
        assertEquals("found", marker.resolve(null, 10_001L) { "found" })
    }

    @Test fun missingPhotoSurvivesRestartUntilItsOriginalExpiry() {
        val file = File(folder.root, "test.none")
        val at = 1_000_000L
        val ttl = 60_000L
        val first = CardPhotoMiss(file, ttl)
        assertFalse(first.skipLookup(at))
        assertNull(first.resolve(null, at) { null })
        assertTrue(file.exists())
        assertEquals(0L, file.length())
        val restart = CardPhotoMiss(file, ttl)
        assertFalse(restart.skipLookup(at - 1))
        assertNull(restart.resolve(null, at) { error("repeated lookup") })
        assertEquals("new", restart.resolve("new", at) { error("already known") })
        assertTrue(restart.skipLookup(at + ttl - 1))
        assertEquals("found", restart.resolve(null, at + ttl) { "found" })
        restart.clear()
        assertFalse(first.skipLookup(at + 1))
    }
}
