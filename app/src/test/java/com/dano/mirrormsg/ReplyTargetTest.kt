package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Test

/** ReplyTarget.locate: a reply's target is looked up in the chat the reply goes to. Made-up ids only. */
class ReplyTargetTest {
    private val match = { id: Int, hash: Int -> id == hash }
    private val chatA = listOf(11, 12, 13, 14)    // the draft's chat
    private val chatB = listOf(21, 22, 23)        // a chat opened after the keyboard

    @Test fun sameRow() = assertEquals(1, ReplyTarget.locate(chatA, 1, 12, match))

    @Test fun watchRowsBehind() = assertEquals(3, ReplyTarget.locate(chatA, 1, 14, match))

    @Test fun notThere() = assertEquals(-1, ReplyTarget.locate(chatA, 1, 99, match))

    @Test fun draftForChatAWhileChatBIsOpenKeepsItsTarget() {
        // The watch answered row 1 of chat A. Looked up in chat B (the old bug) it is
        // lost; in chat A, the draft's own chat, it is found.
        assertEquals(-1, ReplyTarget.locate(chatB, 1, 12, match))
        assertEquals(1, ReplyTarget.locate(chatA, 1, 12, match))
    }

    @Test fun emptyChat() = assertEquals(-1, ReplyTarget.locate(emptyList<Int>(), 0, 12, match))
}
