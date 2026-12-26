package com.dano.mirrormsg

/** What [ReadMarks] decides by, on its own so the unit tests can check it. */
object ReadRules {
    /** One stored message, as far as a read mark cares. */
    class Msg(val id: String, val ts: Long, val mine: Boolean, val sender: String = "")

    /**
     * The chat a KEY_MARK_THREAD_READ is about, or null to mark none.
     * [open]: the chat the phone has open on the watch. [token]: the chat's own token
     * (a newer watch app, once the chat's messages are on it). [rowChat]: the chat at the
     * row the watch named. [listed]: the chats of the list on the watch.
     */
    fun chatFor(open: String?, token: Int?, rowChat: String?, listed: List<String>, tokenOf: (String) -> Int): String? =
        when {
            token != null ->
                if (open != null && tokenOf(open) == token) open
                else listed.firstOrNull { tokenOf(it) == token }
            // Just the row: right only while it still is the open chat's. With none open,
            // it's a chat being opened, which marks itself.
            open != null && rowChat == open -> open
            else -> null
        }

    /** Whether a bridge's answer to a mark says it didn't go. */
    fun failed(answer: String): Boolean = answer.isBlank() || REFUSED.containsMatchIn(answer)
    private val REFUSED = Regex("\"(error|dcError)\"\\s*:|\"ok\"\\s*:\\s*false")

    /**
     * Their messages a mark up to [upTo] covers, oldest first: the ones from [since] on
     * (the last mark's time; another can share it), or with none yet, the last run of theirs (what came
     * before our own newest message was read when we answered). For networks that take
     * a receipt for each message rather than one for the chat. [msgs] oldest first; at
     * most [max], fewer the first time, when how far the chat was read isn't known.
     */
    fun unread(msgs: List<Msg>, upTo: String, since: Long,
               max: Int = if (since > 0L) 250 else 50): List<Msg> {
        val end = msgs.indexOfLast { it.id == upTo }.let { if (it < 0) msgs.size - 1 else it }
        val out = ArrayList<Msg>()
        for (i in end downTo 0) {
            val m = msgs[i]
            if (since > 0L && m.ts < since) break
            if (m.mine) {
                if (since <= 0L && out.isNotEmpty()) break
                continue
            }
            out.add(m)
            if (out.size >= max) break
        }
        return out.asReversed()
    }
}
