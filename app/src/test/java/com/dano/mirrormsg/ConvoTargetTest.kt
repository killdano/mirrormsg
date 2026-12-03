package com.dano.mirrormsg

import org.junit.Assert.assertEquals
import org.junit.Test

/** The other person's number in a chat (ConvoTarget.otherNumber). Made-up numbers only. */
class ConvoTargetTest {
    private val me = ChatMember(isMe = true, visible = true, number = "+15550199")

    @Test fun oneToOne() {
        assertEquals("+15550100", ConvoTarget.otherNumber(listOf(me, ChatMember(false, true, "+15550100"))))
    }

    @Test fun googleStandInBesideThePersonIsNotASecondPerson() {
        // The stand-in isn't marked visible (its JSON leaves the field out).
        val chat = listOf(me, ChatMember(false, true, "+15550100"), ChatMember(false, null, "+15550100"))
        assertEquals("+15550100", ConvoTarget.otherNumber(chat))
        // Listed first, with no number, it still doesn't count.
        val first = listOf(ChatMember(false, null, ""), me, ChatMember(false, true, "+15550100"))
        assertEquals("+15550100", ConvoTarget.otherNumber(first))
    }

    @Test fun groupOfTwoIsNot() {
        val chat = listOf(me, ChatMember(false, true, "+15550100"), ChatMember(false, true, "+15550101"))
        assertEquals("", ConvoTarget.otherNumber(chat))
    }

    @Test fun samePersonTwiceIsOnePerson() {
        val chat = listOf(me, ChatMember(false, true, "+1 555-0100"), ChatMember(false, true, "+15550100"))
        assertEquals("+1 555-0100", ConvoTarget.otherNumber(chat))
    }

    @Test fun networksWithoutVisibilityCountEveryone() {
        val one = listOf(ChatMember(true, null, ""), ChatMember(false, null, "+15550100"))
        assertEquals("+15550100", ConvoTarget.otherNumber(one))
        val two = listOf(ChatMember(true, null, ""), ChatMember(false, null, "+15550100"),
            ChatMember(false, null, "+15550101"))
        assertEquals("", ConvoTarget.otherNumber(two))
        val noNumbers = listOf(ChatMember(false, null, ""), ChatMember(false, null, ""))
        assertEquals("", ConvoTarget.otherNumber(noNumbers))
    }

    @Test fun nobodyOrNoNumber() {
        assertEquals("", ConvoTarget.otherNumber(emptyList()))
        assertEquals("", ConvoTarget.otherNumber(listOf(me)))
        assertEquals("", ConvoTarget.otherNumber(listOf(me, ChatMember(false, true, ""))))
    }
}
