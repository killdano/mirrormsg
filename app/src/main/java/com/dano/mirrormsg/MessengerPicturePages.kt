package com.dano.mirrormsg

/** Coalesce missing album parts and nearby pictures into one history request. */
internal class MessengerPicturePages {
    data class Row(val id: String, val ms: Long)
    private var lastSession: Any? = null
    private var lastChat = ""
    private val retryAfter = mutableMapOf<String, Long>()

    @Synchronized
    fun refresh(session: Any, chat: String, mediaId: String, now: () -> Long,
                hasPicture: () -> Boolean, messages: () -> List<Row>,
                fetch: (Row, Boolean) -> Boolean) {
        if (hasPicture()) return
        val id = mediaId.substringBefore('#')
        if (lastSession !== session || lastChat != chat) {
            retryAfter.clear()
            lastSession = session
            lastChat = chat
        }
        val time = now()
        if ((retryAfter[id] ?: 0L) > time) return
        val rows = messages().filter { it.id.startsWith("mid.") && it.ms > 0 }
        val index = rows.indexOfFirst { it.id == id }
        if (index < 0) return

        // The cursor is exclusive. Anchor just outside the group of pictures so
        // the requested message itself is in the page, even at the newest end.
        val forward = index == rows.lastIndex && index > 0
        val end = if (forward || rows.size == 1) rows.size else minOf(index + 12, rows.lastIndex)
        val start = maxOf(if (forward) 1 else 0, end - 12)
        val anchor = when {
            end < rows.size -> rows[end]
            forward -> rows[start - 1]
            else -> rows.last().let { it.copy(ms = it.ms + 1) }
        }
        retryAfter.entries.removeAll { it.value <= time }
        for (row in rows.subList(start, end)) retryAfter[row.id] = time + 600_000
        if (!fetch(anchor, forward)) {
            // A normal history fetch may already own this chat. Try after it finishes.
            for (row in rows.subList(start, end)) retryAfter[row.id] = time + 2_000
        }
    }
}
