package com.dano.mirrormsg

/** Finding the watch's message row in a chat's rows here, by the message's hash. */
internal object ReplyTarget {
    /**
     * [idx] when that row of [rows] matches [hash], else the first row that does, else
     * -1. [rows] must be the rows of the chat the reply or reaction goes to.
     */
    fun <T> locate(rows: List<T>, idx: Int, hash: Int, matches: (T, Int) -> Boolean): Int {
        if (idx in rows.indices && matches(rows[idx], hash)) return idx
        return rows.indexOfFirst { matches(it, hash) }
    }
}
