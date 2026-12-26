package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadRulesTest {
    private val list = listOf("a", "b", "c", "d")
    private val tok: (String) -> Int = { it.hashCode() }

    @Test
    fun aTokenNamesTheChatWhateverTheRow() {
        // Chat c was open at row 2; a message moved it to row 0, so row 2 is b's now.
        val moved = listOf("c", "a", "b", "d")
        assertEquals("c", ReadRules.chatFor("c", tok("c"), moved[2], moved, tok))
        // The phone app restarted meanwhile and has no chat open: found in the list.
        assertEquals("c", ReadRules.chatFor(null, tok("c"), moved[2], moved, tok))
        // A chat in neither: none.
        assertNull(ReadRules.chatFor("a", tok("z"), "b", list, tok))
    }

    @Test
    fun aRowAloneMarksOnlyTheOpenChat() {
        assertEquals("b", ReadRules.chatFor("b", null, "b", list, tok))
        // Another chat's row by now (the list moved, or a new message's chat was pushed
        // over it): nobody gets a receipt for a chat that wasn't read.
        assertNull(ReadRules.chatFor("c", null, "b", list, tok))
        // Being opened: its open marks it.
        assertNull(ReadRules.chatFor(null, null, "b", list, tok))
        assertNull(ReadRules.chatFor("c", null, null, list, tok))
    }

    @Test
    fun answersThatDidNotGo() {
        for (bad in listOf("", "{\"error\":\"whatsapp not connected\"}", "{\"dcError\":\"not started\"}",
            "{\"ok\":false}", "{ \"ok\" : false }")) assertTrue(bad, ReadRules.failed(bad))
        for (good in listOf("{}", "{\"ok\":true}", "{\"messageId\":\"12\"}",
            "{\"conversationId\":\"1\",\"messageId\":\"error\"}")) assertFalse(good, ReadRules.failed(good))
    }

    private fun them(id: String, ts: Long) = ReadRules.Msg(id, ts, false)
    private fun me(id: String, ts: Long) = ReadRules.Msg(id, ts, true)
    private fun ids(l: List<ReadRules.Msg>) = l.map { it.id }

    @Test
    fun everyUnreadMessageOfTheirsIsCovered() {
        val msgs = listOf(them("1", 1), me("2", 2), them("3", 3), them("4", 4), them("5", 5))
        // No mark yet: their last run, not what came before our own message.
        assertEquals(listOf("3", "4", "5"), ids(ReadRules.unread(msgs, "5", 0)))
        // After a mark: from its second on (another message can share it).
        assertEquals(listOf("4", "5"), ids(ReadRules.unread(msgs, "5", 4)))
        assertEquals(emptyList<String>(), ids(ReadRules.unread(msgs, "5", 6)))
        // Never past the message asked for.
        assertEquals(listOf("3", "4"), ids(ReadRules.unread(msgs, "4", 0)))
    }

    @Test
    fun ourOwnNewestMessageDoesNotHideTheirs() {
        // Answered from the notification, the chat never opened: theirs before it count.
        val msgs = listOf(me("1", 1), them("2", 2), them("3", 3), me("4", 4))
        assertEquals(listOf("2", "3"), ids(ReadRules.unread(msgs, "4", 0)))
        assertEquals(listOf("3"), ids(ReadRules.unread(msgs, "4", 3)))
        // An id that isn't stored: up to the newest.
        assertEquals(listOf("2", "3"), ids(ReadRules.unread(msgs, "gone", 0)))
        assertEquals(2, ReadRules.unread((1..9L).map { them("$it", it) }, "9", 0, max = 2).size)
    }
}
