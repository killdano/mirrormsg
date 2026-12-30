package com.dano.mirrormsg

import android.content.Context
import android.os.SystemClock
import io.rebble.pebblekit2.client.DefaultPebbleInfoRetriever
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The messages waiting for a watch, oldest first. No Android types here: the JVM unit
 * tests cover it.
 */
internal class MissedQueue(private val clock: () -> Long = { System.currentTimeMillis() }) {

    /**
     * A new message on its way to the watch: its chat, its place among the others ([seq])
     * and when it came ([at]). [send] routes it as a new message.
     */
    class Message(val convoId: String, val seq: Long, val at: Long, val send: (Message) -> Unit)

    private val waiting = ArrayList<Message>()
    private var seq = 0L

    @Synchronized
    fun message(convoId: String, send: (Message) -> Unit) = Message(convoId, ++seq, clock(), send)

    /** Puts [m] in its place: one tried again goes before those that came after it. */
    @Synchronized
    fun add(m: Message) {
        if (waiting.any { it.seq == m.seq }) return
        val at = waiting.indexOfFirst { it.seq > m.seq }
        if (at < 0) waiting.add(m) else waiting.add(at, m)
    }

    /** The oldest one, taken out; null when none is left. */
    @Synchronized
    fun next(): Message? {
        prune()
        return if (waiting.isEmpty()) null else waiting.removeAt(0)
    }

    /** Whether chat [convoId] has one waiting. */
    @Synchronized
    fun holds(convoId: String): Boolean = waiting.any { it.convoId == convoId }

    /** Drops [convoId]'s that came up to [upTo]. How many. */
    @Synchronized
    fun forget(convoId: String, upTo: Long = Long.MAX_VALUE): Int {
        val before = waiting.size
        waiting.removeAll { it.convoId == convoId && it.at <= upTo }
        return before - waiting.size
    }

    /** How many still wait. */
    @Synchronized
    fun size(): Int {
        prune()
        return waiting.size
    }

    private fun prune() {
        val now = clock()
        waiting.removeAll { now - it.at > MAX_AGE_MS }
    }

    companion object {
        /** As LiveRouter's recency gate: older than this isn't worth a buzz any more. */
        const val MAX_AGE_MS = 2 * 60 * 60 * 1000L
    }
}

/**
 * Messages whose force-open found no watch (out of range, Bluetooth off), delivered as
 * new ones when a watch is back: in the order they came, [GAP_MS] apart.
 *
 * Each goes through LiveRouter's routing again, so it takes the way a new message would
 * take then (a card on a map app, the watchapp, a notification) and follows the settings
 * of that moment. A force-open brings its whole chat, so the others waiting in that chat
 * are on the watch with it and don't pop up again. A chat opened on the watch, or
 * answered anywhere, has nothing missed any more.
 *
 * The Pebble app says when a watch comes and goes; the watchapp opening, or a force-open
 * that reached it, says so too. Kept in memory only: the messages are in the store
 * whatever happens here.
 */
internal object MissedMessages {
    private const val TAG = "MissedMessages"

    /** Between two of them, and after any other alert. */
    const val GAP_MS = 10_000L
    /** A watch that has just connected gets this long before the first. */
    private const val SETTLE_MS = 3_000L
    /** The Pebble app is asked again this often, should its own word not come. */
    private const val RECHECK_MS = 120_000L
    /** How long a failed launch waits to hear whether a watch is there. */
    private const val ASK_MS = 2_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = MissedQueue()
    /** Whether a watch is there, by the last word on it. */
    private val there = MutableStateFlow(false)
    private var running = false
    @Volatile private var alertedAt = -GAP_MS

    /** A new message in [convoId], for [LiveRouter] to hand back here if no watch takes it. */
    fun message(convoId: String, send: (MissedQueue.Message) -> Unit) = queue.message(convoId, send)

    /** A message goes to the watch now: the next missed one waits its [GAP_MS] from here. */
    fun alerted() { alertedAt = SystemClock.elapsedRealtime() }

    /**
     * True when [m] waits its turn: earlier ones of its chat are being delivered, and it
     * would come up before them.
     */
    fun joins(m: MissedQueue.Message): Boolean {
        synchronized(this) {
            if (!running || !there.value || !queue.holds(m.convoId)) return false
            queue.add(m)
        }
        LogStore.i(TAG, "New message in convo ${m.convoId} goes after the missed ones (waiting=${queue.size()})")
        return true
    }

    /** No watch took these. */
    fun missed(ctx: Context, msgs: List<MissedQueue.Message>) {
        if (msgs.isEmpty()) return
        synchronized(this) {
            there.value = false
            msgs.forEach { queue.add(it) }
            if (!running) {
                running = true
                scope.launch { work(ctx.applicationContext) }
            }
        }
        LogStore.i(TAG, "No watch: kept for when one is back (waiting=${queue.size()})")
    }

    /** A force-open that began at [began] brought chat [convoId] to the watch, with what it held then. */
    fun reached(convoId: String, began: Long) {
        there.value = true
        forget(convoId, began, "on the watch")
    }

    /** The watchapp opened: a watch is there. */
    fun watchHere() { there.value = true }

    /** Chat [convoId] was read on the watch, or answered: what came up to [upTo] isn't missed. */
    fun seen(convoId: String, upTo: Long = Long.MAX_VALUE) = forget(convoId, upTo, "seen")

    private fun forget(convoId: String, upTo: Long, how: String) {
        val count = queue.forget(convoId, upTo)
        if (count > 0) LogStore.i(TAG, "$count missed in convo $convoId dropped: $how (waiting=${queue.size()})")
    }

    /**
     * True when the Pebble app says no watch is connected. Asked off this coroutine: its
     * answer can block, and a force-open waits here. No answer in time is false.
     */
    suspend fun noWatch(ctx: Context): Boolean {
        val ask = scope.async {
            try {
                DefaultPebbleInfoRetriever(ctx.applicationContext).getConnectedWatches().first().isEmpty()
            } catch (e: Exception) {
                LogStore.w(TAG, "The Pebble app didn't say which watches are connected: ${e.javaClass.simpleName}")
                false
            }
        }
        return withTimeoutOrNull(ASK_MS) { ask.await() } ?: run { ask.cancel(); false }
    }

    /** While messages wait: delivers them whenever a watch is there. */
    private suspend fun work(ctx: Context) {
        // Not a child of this one, which would wait for a blocked answer at its end.
        val watches = scope.launch { followWatches(ctx) }
        try {
            while (true) {
                while (withTimeoutOrNull(RECHECK_MS) { there.first { it } } == null) if (done()) return
                delay(SETTLE_MS)
                deliver()
                if (done()) return
            }
        } finally {
            watches.cancel()
        }
    }

    private suspend fun deliver() {
        while (there.value) {
            val waitMs = GAP_MS - (SystemClock.elapsedRealtime() - alertedAt)
            if (waitMs > 0) { delay(waitMs); continue }
            // One under way may be the last of these: it says how it went first.
            if (Mirror.forceOpensUnderWay.get() > 0) { delay(500); continue }
            val m = queue.next() ?: return
            LogStore.i(TAG, "Watch is back: missed message in convo ${m.convoId} goes now (ageMs=${System.currentTimeMillis() - m.at}, waiting=${queue.size()})")
            alerted()
            try {
                m.send(m)
            } catch (e: Exception) {
                LogStore.e(TAG, "Missed message not routed", e)
            }
        }
    }

    /** Nothing waits: the work ends (under the lock [missed] starts it with, so none is left behind). */
    private fun done(): Boolean = synchronized(this) {
        if (queue.size() > 0) return false
        running = false
        true
    }

    /** What the Pebble app says about its watches: now, at every change, and again each [RECHECK_MS]. */
    private suspend fun followWatches(ctx: Context) {
        var count = -1
        while (true) {
            withTimeoutOrNull(RECHECK_MS) {
                try {
                    DefaultPebbleInfoRetriever(ctx).getConnectedWatches().collect { list ->
                        if (list.size != count) LogStore.i(TAG, "Watches connected: ${list.size}")
                        count = list.size
                        there.value = list.isNotEmpty()
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    LogStore.w(TAG, "The Pebble app doesn't say when a watch is back: ${e.javaClass.simpleName}")
                }
                delay(RECHECK_MS)   // it gave up early: ask again at the usual time
            }
        }
    }
}
