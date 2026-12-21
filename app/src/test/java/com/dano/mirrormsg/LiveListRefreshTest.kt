package com.dano.mirrormsg

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveListRefreshTest {
    @Test fun sixRequestsInAThreadBecomeOneFetchAfterBack() = runBlocking {
        var thread = true
        var fetches = 0
        var sends = 0
        val list = LiveListRefresh(this, 0, { 0 }, { 1 }, { thread }) { maySend ->
            fetches++
            if (maySend()) sends++
        }
        repeat(6) { list.request() }
        yield()
        assertEquals(0, fetches)
        thread = false
        repeat(2) { list.resume() }
        yield()
        assertEquals(1, fetches)
        assertEquals(1, sends)
    }

    @Test fun openingAThreadDuringFetchHoldsTheSendAndRefetchesAfterBack() = runBlocking {
        var thread = false
        var fetches = 0
        var sends = 0
        val release = CompletableDeferred<Unit>()
        val list = LiveListRefresh(this, 0, { 0 }, { 1 }, { thread }) { maySend ->
            fetches++
            release.await()
            if (maySend()) sends++
        }
        list.request()
        yield()
        thread = true
        release.complete(Unit)
        yield()
        assertEquals(1, fetches)
        assertEquals(0, sends)
        thread = false
        list.resume()
        yield()
        assertEquals(2, fetches)
        assertEquals(1, sends)
    }

    @Test fun checkThreadAgainBeforeStartingAScheduledFetch() = runBlocking {
        var thread = false
        var fetches = 0
        val list = LiveListRefresh(this, 0, { 0 }, { 1 }, { thread }) { fetches++ }
        list.request()
        thread = true
        yield()
        assertEquals(0, fetches)
        thread = false
        list.resume()
        yield()
        assertEquals(1, fetches)
    }

    @Test fun staleSessionCannotSendOrConsumeTheNextSessionsRequest() = runBlocking {
        var session: Int? = 1
        var sends = 0
        val release = CompletableDeferred<Unit>()
        val list = LiveListRefresh(this, 0, { 0 }, { session }, { false }) { maySend ->
            release.await()
            if (maySend()) sends++
        }
        list.request()
        yield()
        session = null
        list.request()
        session = 2
        list.request()
        release.complete(Unit)
        yield()
        yield()
        assertEquals(1, sends)
    }

    @Test fun requestsDuringFetchAreCoalescedAndRunAfterIt() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var sends = 0
        val list = LiveListRefresh(this, 0, { 0 }, { 1 }, { false }) { maySend ->
            release.await()
            if (maySend()) sends++
        }
        list.request()
        yield()
        repeat(5) { list.request() }
        release.complete(Unit)
        yield()
        yield()
        assertEquals(2, sends)
    }
}
