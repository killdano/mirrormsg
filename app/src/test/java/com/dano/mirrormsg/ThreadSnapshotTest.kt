package com.dano.mirrormsg

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ThreadSnapshotTest {
    private fun message(id: String, timestamp: String) =
        JSONObject().put("messageID", id).put("timestamp", timestamp)

    @Test fun aLiveAppendReusesTheParsedArrayAndMatchesAReopenedThread() {
        val messages = JSONArray().put(message("a", "1")).put(message("b", "2"))
        val added = message("c", "2").put("reactions", JSONArray())
        messages.put(added)

        val live = MessageStore.sortedMessages(messages)
        val reopened = MessageStore.sortedMessages(JSONArray(messages.toString()))
        assertSame(messages, live)
        assertSame(added, live.getJSONObject(2))
        assertEquals(reopened.toString(), live.toString())
        assertEquals("3:c", MessageStore.version(live))
        assertEquals(MessageStore.version(reopened), MessageStore.version(live))
    }

    @Test fun oldOutOfOrderMessagesKeepTheirReactionsAndEqualTimeOrder() {
        val earlier = message("a", "invalid")
        val first = message("b", "4").put("reactions", JSONArray().put(JSONObject().put("count", 2)))
        val second = JSONObject().put("timestamp", "4")
            .put("anotherMessageID", JSONObject().put("messageID", "c"))
        val stored = JSONArray().put(first).put(earlier).put(second)

        val sorted = MessageStore.sortedMessages(stored)
        assertSame(earlier, sorted.getJSONObject(0))
        assertSame(first, sorted.getJSONObject(1))
        assertSame(second, sorted.getJSONObject(2))
        assertEquals("3:c", MessageStore.version(stored))
        assertEquals("0:none", MessageStore.version(JSONArray()))
    }
}
