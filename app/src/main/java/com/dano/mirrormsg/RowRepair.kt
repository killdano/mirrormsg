package com.dano.mirrormsg

/** What to push when the watch's rows for the open chat turn out to be behind the ones here. */
internal object RowRepair {
    /** Nothing: a push went a moment ago, and what was asked before it landed still names the old rows. */
    const val WAIT = 0
    /** The chat again, as a new message would push it: enough at the newest, and for a watch that goes by the ids. */
    const val PUSH = 1
    /** The rows around the message asked for, landing on it: the push before this one didn't take. */
    const val LAND = 2

    private const val GAP_MS = 5_000L
    private const val AGAIN_MS = 60_000L

    /** [lastAt]: when this chat was last pushed for this, null if never. [canLand]: the message asked for is a row of the chat on screen. */
    fun next(lastAt: Long?, now: Long, canLand: Boolean): Int = when {
        lastAt == null -> PUSH
        now - lastAt < GAP_MS -> WAIT
        canLand && now - lastAt < AGAIN_MS -> LAND
        else -> PUSH
    }
}
