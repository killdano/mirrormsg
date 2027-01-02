package com.dano.mirrormsg

import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select

/**
 * Starting the watchapp for a force-open, and how that went.
 *
 * The launch call answers in well under a second as a rule, but when the watch's
 * answer to the Pebble app is lost it takes the Pebble app's whole 10 s time limit,
 * even though the watchapp opened right away. So [ask] goes on at whichever comes
 * first: the call's answer, or the watchapp's own open. When the call times out and
 * the watchapp still hasn't opened, [open] asks once more.
 *
 * No Android types here: the JVM unit tests cover it.
 */
object WatchLaunch {

    // The launch calls themselves. The library's call can't be cancelled, so one that
    // nobody waits for any more runs to its end here, not in the force-open it was for.
    private val calls = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The watchapp opened before the call answered. */
    const val PENDING = "pending"
    /** No answer from the Pebble app (null): not installed, or it couldn't be bound. */
    const val UNREACHABLE = "unreachable"
    /** The answer named no watch at all (empty): none is connected. */
    const val NO_WATCH = "no_watch"
    /** The call threw. */
    const val FAILED = "failed"
    const val SUCCESS = "success"
    private const val TIMEOUT = "timeout"
    private const val ERR = "launch_"

    private val FAILURES = listOf(
        "not_connected", "nacked", TIMEOUT, "different_app", "no_permission", "unknown",
    )

    /**
     * Every word an [Outcome] can put in a log line or an event, for the diagnostic
     * logs' word list: the build's scan of log literals doesn't see values.
     */
    val WORDS: List<String> =
        listOf(PENDING, UNREACHABLE, NO_WATCH, FAILED, SUCCESS) + FAILURES +
            (FAILURES + UNREACHABLE).map { ERR + it }

    /** One watch's result as a code word (never `Unknown`'s own message). */
    private fun wordOf(r: TransmissionResult): String = when (r) {
        TransmissionResult.Success -> SUCCESS
        TransmissionResult.FailedWatchNotConnected -> "not_connected"
        TransmissionResult.FailedWatchNacked -> "nacked"
        TransmissionResult.FailedTimeout -> TIMEOUT
        TransmissionResult.FailedDifferentAppOpen -> "different_app"
        TransmissionResult.FailedNoPermissions -> "no_permission"
        is TransmissionResult.Unknown -> "unknown"
    }

    /**
     * Why no watch took a message sent to the watchapp ([answer] is the send's own), as a
     * code word; null when one did. One is enough, as for a launch: another connected
     * watch without the watchapp open always answers `different_app`.
     */
    fun refused(answer: Map<WatchIdentifier, TransmissionResult>?): String? {
        if (answer == null) return UNREACHABLE
        if (answer.isEmpty()) return NO_WATCH
        val words = answer.values.map { wordOf(it) }
        return if (SUCCESS in words) null else words.first()
    }

    /**
     * How a launch went. [word] is safe to log: a word for each watch, no watch ids.
     * [err]: why no watch took the launch, or null (one did, or it isn't known yet).
     * [timedOut]: no watch took it, and one of them never answered.
     */
    class Outcome private constructor(val word: String, val err: String?, val timedOut: Boolean = false) {
        companion object {
            /** The watchapp opened first; the call is still out. */
            val OPENED = Outcome(PENDING, null)

            /** The call's own answer. */
            fun of(answer: Map<WatchIdentifier, TransmissionResult>?): Outcome {
                if (answer == null) return Outcome(UNREACHABLE, ERR + UNREACHABLE)
                if (answer.isEmpty()) return Outcome(NO_WATCH, NO_WATCH)
                val words = answer.values.map { wordOf(it) }
                val err = if (SUCCESS in words) null else ERR + words.first()
                return Outcome(words.joinToString(","), err, timedOut = err != null && TIMEOUT in words)
            }
        }
    }

    /**
     * Makes the launch call [launch] and waits for it to answer or, when the watchapp
     * was closed ([wasOpen] false), for the watchapp to open: [opens] (the count of
     * opens) moving on from [opensBefore], its value before the call. When the open
     * comes first the call is left to finish by itself in [scope], and [late] gets the
     * word for its answer. Throws what [launch] throws, unless the open came first.
     */
    suspend fun ask(
        opens: StateFlow<Int>,
        opensBefore: Int,
        wasOpen: Boolean,
        late: (String) -> Unit,
        scope: CoroutineScope = calls,
        launch: suspend () -> Map<WatchIdentifier, TransmissionResult>?,
    ): Outcome {
        val call = scope.async { launch() }
        if (wasOpen) return Outcome.of(call.await())
        val outcome = coroutineScope {
            val opened = async { opens.first { it != opensBefore } }
            try {
                select {
                    opened.onAwait { Outcome.OPENED }
                    call.onAwait { Outcome.of(it) }
                }
            } finally {
                opened.cancel()
            }
        }
        if (outcome === Outcome.OPENED) scope.launch {
            late(try {
                Outcome.of(call.await()).word
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                FAILED
            })
        }
        return outcome
    }

    /**
     * [ask], and once more when that call timed out with the watchapp still closed: the
     * launch was lost, and nothing else would bring this message up on the watch. Only
     * once, and only for a timeout: any other answer says why, and asking again wouldn't
     * change it. An open that comes late, from the first call, ends the second wait too.
     * [again] runs just before the second call.
     */
    suspend fun open(
        opens: StateFlow<Int>,
        opensBefore: Int,
        wasOpen: Boolean,
        late: (String) -> Unit,
        again: () -> Unit,
        scope: CoroutineScope = calls,
        launch: suspend () -> Map<WatchIdentifier, TransmissionResult>?,
    ): Outcome {
        val first = ask(opens, opensBefore, wasOpen, late, scope, launch)
        if (wasOpen || !first.timedOut || opens.value != opensBefore) return first
        again()
        return ask(opens, opensBefore, wasOpen, late, scope, launch)
    }
}
