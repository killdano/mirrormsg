package com.dano.mirrormsg.feedback

import android.content.Context

/**
 * The app's own log words, which [MsgLogFilter] leaves as they are: the
 * build's `assets/mirrormsg_log_words.txt` (feedback/build.gradle.kts,
 * LogWordsTask), the network ids the app supplies, a few of the log's
 * own, and the diagnostic `power` event's reasons ([PowerWhy]). Read once. Without the file every word is shaped, which is safe.
 */
internal object LogWords {

    private const val ASSET = "mirrormsg_log_words.txt"

    /** Tags and words written outside the app's log literals (the kit's tag, levels). */
    private val OWN = listOf("sessions", "mirrormsg", "feedback", "testbuildupdater", "d", "i", "w", "e")

    /**
     * The words of the watch app's own diagnostic lines (`WATCH-DIAG:`), from
     * its format strings: heap, image, GIF, video, voice and touch counters,
     * and the one-letter labels its numbers are written against (`y12`). A
     * word the watch adds later is only shaped until it's added here.
     */
    internal val WATCH = (
        "after alloc ar aud back bar bm built busy cache cleared comp d detail detail_idx enc end ev " +
            "fail forced fr frame free ft full g gbpr giffail gifok go have heap i idx ignored img " +
            "imgstr in j kept launch left len low med media mp ms n need no none of ok ovf ovl ovr " +
            "phone pool reason recv reject replied replies room scroll session skip st stale start " +
            "stride stuck table tap thumbs tight to total transfer use used vid voice want watchdog " +
            "x y"
        ).split(' ')

    @Volatile
    private var cached: Set<String>? = null

    @Volatile
    var extra: () -> Collection<String> = { emptyList() }

    fun get(context: Context): Set<String> {
        cached?.let { return it }
        val words = HashSet<String>(2048)
        try {
            context.assets.open(ASSET).bufferedReader().useLines { lines ->
                lines.forEach { w -> w.trim().takeIf { it.isNotEmpty() }?.let { words += it.lowercase() } }
            }
        } catch (_: Throwable) {
        }
        try {
            extra().forEach { words += it.lowercase() }
        } catch (_: Throwable) {
        }
        words += OWN
        words += WATCH
        words += PowerWhy.WORDS
        cached = words
        return words
    }
}
