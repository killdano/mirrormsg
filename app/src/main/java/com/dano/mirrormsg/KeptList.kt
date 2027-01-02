package com.dano.mirrormsg

import android.os.SystemClock

/**
 * The chat list the watchapp had when it closed, as the signature of the frame that
 * brought it.
 *
 * A watch can keep the app as it was behind another one. That is a close and an open here,
 * like those of an app that quit, but it still has its list, and needn't get the same one
 * again. Only the watch can tell the two apart: back in front with a chat up, it says so
 * (KEY_THREAD_BACK), and an app that has just started has no chat up. Without that word
 * the list is sent, as to any app that opens.
 */
internal class KeptList(private val clock: () -> Long = { SystemClock.elapsedRealtime() }) {

    private var list: String? = null
    private var chatUp = false     // a chat was on the screen then: the watch may say that it still is
    private var closedAt = 0L
    private var open = true
    private var same = false       // it said so before the news of its open came
    private var says = false       // this watch is one that does

    /**
     * The app closed. [sent]: the last list it took; null when this open got none, and the
     * one from before stands (nothing was sent over it: [forget]). [chatUp]: a chat was up.
     */
    @Synchronized
    fun closed(sent: String?, chatUp: Boolean) {
        if (sent != null) {
            list = sent
            this.chatUp = chatUp
        }
        closedAt = clock()
        open = false
        same = false
    }

    /** The app opened: the list it has, when that's known already. Too long after the close, none. */
    @Synchronized
    fun opened(): String? {
        open = true
        if (clock() - closedAt > KEEP_MS) list = null
        return if (same) take() else null
    }

    /** The watch says that its chat is still up: the list it has, or null (not known, or not open yet). */
    @Synchronized
    fun back(): String? {
        says = true
        if (open) return take()
        same = true
        return null
    }

    /** Whether the open app may still say that it has the list: worth a moment's wait. */
    @Synchronized
    fun mayComeBack(): Boolean = open && says && chatUp && list != null

    /** A list is on its way to the watch, or the watch dropped its own. */
    @Synchronized
    fun forget() { list = null }

    private fun take(): String? = list.also { list = null }

    companion object {
        /** From the close to the open. Most such closes are over in 30 s. */
        const val KEEP_MS = 30_000L
    }
}
