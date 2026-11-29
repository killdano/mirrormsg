package com.dano.mirrormsg.feedback

import android.content.Context

/**
 * The app's own log words, which [MsgLogFilter] leaves as they are: the
 * build's `assets/mirrormsg_log_words.txt` (feedback/build.gradle.kts,
 * LogWordsTask), the network ids the app supplies, and a few of the log's
 * own. Read once. Without the file every word is shaped, which is safe.
 */
internal object LogWords {

    private const val ASSET = "mirrormsg_log_words.txt"

    /** Tags and words written outside the app's log literals (the kit's tag, levels). */
    private val OWN = listOf("sessions", "mirrormsg", "feedback", "testbuildupdater", "d", "i", "w", "e")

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
        cached = words
        return words
    }
}
