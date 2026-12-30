package com.dano.mirrormsg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A new message on its way to the watch: all [LiveRouter] needs to route it, and to do
 * that again later. [no] is its place in the order the messages came in.
 */
internal class NewMsg(
    val no: Long, val convoId: String, val sender: String, val body: String, val groupName: String,
    val hasImage: Boolean, val serviceId: String, val msgId: String, val mediaRef: NotificationImages.Ref?,
) {
    /** While [MissedMessages] delivers it: where to say how that went. Null for one just in. */
    @Volatile var late: CompletableDeferred<Took>? = null
}

/** What became of a new message sent to the watch. */
enum class Took {
    /** It went (or the user's settings say it shouldn't). */
    SENT,
    /** No watch was connected to take it. */
    NO_WATCH,
    /** Nothing was shown for it: a newer one of its chat, still to come, brings it along. */
    NOTHING,
}

/**
 * The new messages no watch was connected for, and their delivery once one is: each as
 * the new message it was, in the order they came, [GAP_MS] apart so that they don't push
 * each other off the watch's screen. However many there are, and however long it took.
 *
 * While some wait, a message that comes in goes [behind] them: shown at once, an older
 * one would cover it seconds later.
 *
 * [here] tells whether a watch is connected, now and whenever that changes. When it can't
 * tell (it fails, or says nothing), a delivery is tried now and then instead. [answered]:
 * the user has answered since, so it isn't new any more. [deliver] sends one. [back]: a
 * watch is there again, with this many waiting. [failed]: sending one threw this.
 *
 * No Android types here: the JVM unit tests cover it.
 */
internal class MissedMessages(
    private val scope: CoroutineScope,
    private val here: () -> Flow<Boolean>,
    private val answered: (NewMsg) -> Boolean,
    private val back: (Int) -> Unit = {},
    private val failed: (Exception) -> Unit = {},
    private val deliver: suspend (NewMsg) -> Took,
) {
    private val waiting = ArrayList<NewMsg>()   // by NewMsg.no; its lock guards running too
    private var running: Any? = null            // the run under way
    // Something changed: look again whether a watch is there.
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** No watch was there for [m]. */
    fun add(m: NewMsg) = synchronized(waiting) {
        // Two chats' messages can turn out missed in another order than they came in.
        waiting.add(waiting.indexOfFirst { it.no > m.no }.let { if (it < 0) waiting.size else it }, m)
        start()
    }

    /** [m] just came in. True when others still wait: it's delivered after them. */
    fun behind(m: NewMsg): Boolean = synchronized(waiting) {
        if (waiting.isEmpty()) return false
        add(m)
        wake.trySend(Unit)
        true
    }

    /** The user has read [convoId]: nothing in it is new any more. The number dropped. */
    fun read(convoId: String): Int = synchronized(waiting) {
        val n = waiting.size
        waiting.removeAll { it.convoId == convoId }
        n - waiting.size
    }

    /** Whether a later message of [m]'s chat waits too. */
    fun newerInChat(m: NewMsg): Boolean =
        synchronized(waiting) { waiting.any { it.convoId == m.convoId && it.no > m.no } }

    /** A sign of the watch (its app opened): look again now. */
    fun nudge() { wake.trySend(Unit) }

    val size: Int get() = synchronized(waiting) { waiting.size }

    private fun start() {
        if (running != null) return
        val me = Any()
        running = me
        scope.launch {
            val watching = launch { watch() }
            try {
                work()
            } finally {
                watching.cancel()
                synchronized(waiting) { if (running === me) running = null }
            }
        }
    }

    /** The oldest one waiting. None: the run is over (the next [add] starts another). */
    private fun oldest(): NewMsg? = synchronized(waiting) {
        waiting.firstOrNull().also { if (it == null) running = null }
    }

    private fun done(m: NewMsg): Int = synchronized(waiting) { waiting.remove(m); waiting.size }

    private suspend fun work() {
        var away = true   // they're here because no watch was
        var tries = 0
        while (true) {
            val m = oldest() ?: return
            if (away) {
                val woken = withTimeoutOrNull(retryMs(tries)) { wake.receive() } != null
                if (connected() == false) {
                    if (!woken) tries++
                    continue
                }
                // It has just come back: the app on its screen says so to the phone first
                // (a map app shows the message as a card, and isn't closed for it).
                delay(SETTLE_MS)
                away = false
                val n = size
                if (n > 0) back(n)
                continue
            }
            val how = try {
                if (answered(m)) Took.NOTHING else deliver(m)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)   // this one is lost, not the ones after it
                Took.NOTHING
            }
            when (how) {
                Took.SENT -> { tries = 0; if (done(m) > 0) delay(GAP_MS) }
                Took.NOTHING -> done(m)
                Took.NO_WATCH -> { away = true; tries++ }
            }
        }
    }

    /** Wakes the run each time a watch connects. */
    private suspend fun watch() {
        try {
            var was = false
            here().collect { now ->
                if (now && !was) wake.trySend(Unit)
                was = now
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Can't tell: the run tries now and then.
        }
    }

    /** Whether a watch is connected now; null when there's no telling. */
    private suspend fun connected(): Boolean? = try {
        withTimeoutOrNull(ASK_MS) { here().firstOrNull() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        /** Between two of them (Dan's number). */
        const val GAP_MS = 10_000L
        /** From the watch's return to the first one. */
        const val SETTLE_MS = 3_000L
        private const val ASK_MS = 5_000L
        private const val RETRY_MIN_MS = 10_000L
        private const val RETRY_MAX_MS = 300_000L

        /** How long to wait for a sign of the watch before looking anyway: 10 s, doubling to 5 min. */
        internal fun retryMs(tries: Int): Long = minOf(RETRY_MIN_MS shl tries.coerceIn(0, 5), RETRY_MAX_MS)
    }
}
