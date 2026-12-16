package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Test

class MessengerPicturePagesTest {
    private val pages = MessengerPicturePages()
    private val session = Any()
    private val rows = (1..24).map { MessengerPicturePages.Row("mid.$it", it.toLong()) }
    private val fetches = mutableListOf<Pair<MessengerPicturePages.Row, Boolean>>()
    private var time = 100L
    private var reads = 0

    private fun request(id: String, stored: List<MessengerPicturePages.Row> = rows,
                        owner: Any = session, cached: Boolean = false, started: Boolean = true) {
        pages.refresh(owner, "thread", id, { time }, { cached }, { reads++; stored }) { row, forward ->
            fetches.add(row to forward)
            started
        }
    }

    @Test fun missingAlbumAndNearbyPhotosShareOnePage() {
        request("mid.3#2")
        request("mid.3")
        time += 20_000
        request("mid.6")
        assertEquals(listOf(rows[14] to false), fetches)
        assertEquals(1, reads)
    }

    @Test fun aBusyHistoryCollectorAllowsTheNextPreviewToRetry() {
        request("mid.3#2", started = false)
        request("mid.3#1")
        assertEquals(1, fetches.size)
        time += 20_000
        request("mid.3#1")
        assertEquals(2, fetches.size)
    }

    @Test fun newestPictureUsesAnOlderAnchorAndForwardPage() {
        request("mid.24")
        assertEquals(listOf(rows[11] to true), fetches)
    }

    @Test fun aSingleStoredMessageUsesAnExclusiveTimeAfterThePicture() {
        request("mid.1", listOf(rows.first()))
        assertEquals(listOf(rows.first().copy(ms = 2) to false), fetches)
    }

    @Test fun cachedAndUnknownPicturesNeverFetchHistory() {
        request("mid.5", cached = true)
        assertEquals(0, reads)
        request("mid.90")
        assertEquals(0, fetches.size)
    }

    @Test fun anotherSessionAndExpiredFailuresCanFetchAgain() {
        request("mid.1")
        val other = Any()
        request("mid.1", owner = other)
        time += 600_000
        request("mid.1", owner = other)
        assertEquals(3, fetches.size)
    }
}
