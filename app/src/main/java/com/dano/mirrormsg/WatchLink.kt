package com.dano.mirrormsg

import android.content.Context
import io.rebble.pebblekit2.client.DefaultPebbleInfoRetriever
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/**
 * Diagnostic logs (test builds): whether a watch is connected to the phone, as `conn`
 * events `what=watch_link`, `connected`, `watches` (how many): once when recording starts,
 * then at each change. A close of the watchapp with one next to it is a lost connection;
 * one without is the app going behind another, or quitting.
 *
 * [watches] is the Pebble app's own word, which it gives again whenever it changes. It's
 * asked for only while [active].
 */
internal class WatchLink(
    private val watches: () -> Flow<Int>,
    private val active: () -> Boolean = { Diag.active },
) {
    suspend fun run() {
        var last = -1
        while (true) {
            if (active()) {
                try {
                    watches().takeWhile { active() }.collect { n ->
                        if (n != last) Diag.event("conn", "what" to "watch_link", "connected" to (n > 0), "watches" to n)
                        last = n
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Can't tell now: asked again below.
                }
            } else {
                last = -1
            }
            delay(AGAIN_MS)
        }
    }

    companion object {
        /** Until it looks again whether to record, and whether the Pebble app answers. */
        const val AGAIN_MS = 60_000L

        /** Test builds, once per process: when the diagnostic logs are set up. */
        fun start(context: Context) {
            val app = context.applicationContext
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                WatchLink({ DefaultPebbleInfoRetriever(app).getConnectedWatches().map { it.size } }).run()
            }
        }
    }
}
