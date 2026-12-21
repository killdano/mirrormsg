package com.dano.mirrormsg

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Keep one refresh owed to the watch session that requested it. A thread can
 * open while either the throttle or the network fetch is in progress. */
internal class LiveListRefresh(
    private val scope: CoroutineScope,
    private val gapMs: Long,
    private val clock: () -> Long,
    private val openSession: () -> Int?,
    private val inThread: () -> Boolean,
    private val refresh: suspend (maySend: () -> Boolean) -> Unit
) {
    private var owedTo: Int? = null
    private var running = false
    private var lastStart: Long? = null

    @Synchronized fun request() {
        owedTo = openSession()
        resume()
    }

    @Synchronized fun resume() {
        val session = owedTo ?: return
        if (session != openSession()) {
            owedTo = null
            return
        }
        if (running || inThread()) return
        running = true
        val wait = lastStart?.let { (it + gapMs - clock()).coerceIn(0L, gapMs) } ?: 0L
        scope.launch {
            try {
                delay(wait)
                synchronized(this@LiveListRefresh) {
                    if (owedTo != session || !maySend(session)) return@launch
                    owedTo = null
                    lastStart = clock()
                }
                refresh { maySend(session) }
            } finally {
                synchronized(this@LiveListRefresh) {
                    running = false
                    resume()
                }
            }
        }
    }

    @Synchronized private fun maySend(session: Int): Boolean {
        if (session != openSession()) return false
        if (!inThread()) return true
        owedTo = session
        return false
    }
}
