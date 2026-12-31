package com.dano.mirrormsg

/**
 * Which Google chats to fetch by name, and when, for [GoogleLiveness]:
 *
 * - [TYPING]: the other person stopped typing while Google throttles its
 *   pushes. That event still comes at once, the text it announces doesn't.
 *   Someone can also stop without sending, so after [MAX_EMPTY] of these in a
 *   row that found nothing they pause until [unpause].
 * - [PICTURE]: a fetched message is a picture the phone is still downloading.
 *   The store has its first stage by then, so nothing else would look at the
 *   chat again. Each such message is tried [MAX_PICTURE_TRIES] times.
 *
 * Times are elapsedRealtime ms. Safe from any thread.
 */
internal class ChatChecks {

    /** One chat to fetch: [askedAt] is when the reason came, [at] when to fetch. */
    class Due(val chat: String, val why: String, val askedAt: Long, val at: Long)

    private val due = LinkedHashMap<String, Due>()      // by chat
    private val tries = LinkedHashMap<String, Int>()    // by message
    private var emptyRun = 0

    /** A typing event. True when it asks for a fetch of [chat]. */
    @Synchronized
    fun typing(chat: String, started: Boolean, throttled: Boolean, now: Long): Boolean {
        if (started || !throttled || chat.isEmpty() || emptyRun >= MAX_EMPTY) return false
        due[chat] = Due(chat, TYPING, now, now + TYPING_MS)
        return true
    }

    /** [message] in [chat] is still downloading. True when the chat will be fetched again for it. */
    @Synchronized
    fun pictureWaiting(chat: String, message: String, now: Long): Boolean {
        if (chat.isEmpty() || message.isEmpty()) return false
        val n = tries.remove(message) ?: 0
        tries[message] = minOf(n + 1, MAX_PICTURE_TRIES)
        while (tries.size > MAX_MESSAGES) tries.remove(tries.keys.first())
        if (n >= MAX_PICTURE_TRIES) return false
        // A typing check of the chat comes sooner and sees the picture too.
        if (due[chat]?.why != TYPING) due[chat] = Due(chat, PICTURE, now, now + PICTURE_MS)
        return true
    }

    /** Is [chat] waiting to be fetched for a picture? The caller fetches it now instead. */
    @Synchronized
    fun takePicture(chat: String): Boolean {
        if (due[chat]?.why != PICTURE) return false
        due.remove(chat)
        return true
    }

    /** The chats whose time has come; they are no longer waiting. */
    @Synchronized
    fun take(now: Long): List<Due> {
        val ready = due.values.filter { it.at <= now }
        for (d in ready) due.remove(d.chat)
        return ready
    }

    /** When the next chat is due, or null when none waits. */
    @Synchronized
    fun nextAt(): Long? = due.values.minOfOrNull { it.at }

    /** A typing check found no new message. */
    @Synchronized
    fun typingFoundNothing() {
        emptyRun++
    }

    /** A new text came, or a new throttle began: typing checks count again. */
    @Synchronized
    fun unpause() {
        emptyRun = 0
    }

    companion object {
        const val TYPING = "typing"
        const val PICTURE = "picture"

        /** From "stopped typing" to the fetch: the text itself comes about then. */
        const val TYPING_MS = 300L
        /** Between two looks at a picture that is still downloading. */
        const val PICTURE_MS = 2_000L
        const val MAX_PICTURE_TRIES = 5
        const val MAX_EMPTY = 5
        private const val MAX_MESSAGES = 64
    }
}
