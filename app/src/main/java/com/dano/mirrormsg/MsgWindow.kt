package com.dano.mirrormsg

/**
 * How many message rows the watch holds for the open thread (its window), which
 * is the size of every newest-window push: a shorter push leaves the watch with
 * fewer rows than it holds, and it asks for the rest in a second frame.
 *
 * The watch states the window once, in the count that rides its thread-open
 * request. The count on a message-span request is something else: the rows that
 * request is missing (a scroll step, a hole, the tail of a frame trimmed for
 * size), which is at most the window and usually much less.
 */
internal object MsgWindow {

    /** Until the watch says: 24 rows on the wide screens, 16 on the small one. */
    fun fallback(displayW: Int): Int = if (displayW >= 200) 24 else 16

    /** The window to size a push by: what the watch [stated], else the fallback. */
    fun rows(stated: Int, displayW: Int): Int = if (stated > 0) stated else fallback(displayW)

    /**
     * The stated window after a message-span request for [asked] rows. A request
     * never shrinks it; one for more rows than the window in use shows the watch
     * holds at least that many.
     */
    fun afterSpanRequest(stated: Int, displayW: Int, asked: Int): Int =
        if (asked > rows(stated, displayW)) asked else stated
}
