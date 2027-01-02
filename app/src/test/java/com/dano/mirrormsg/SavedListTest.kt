package com.dano.mirrormsg

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** The saved chat list a force-open's message goes with, and its chat's row there. */
@OptIn(ExperimentalCoroutinesApi::class)
class SavedListTest {

    private val now = 1_790_000_000_000L                      // ms

    /** A Google Messages row: its last message [minAgo] minutes ago, in microseconds as text. */
    private fun google(id: String, minAgo: Int, pinned: Boolean = false): JSONObject =
        JSONObject().put("conversationID", id).put("name", "chat $id")
            .put("lastMessageTimestamp", ((now - minAgo * 60_000L) * 1000).toString())
            .apply { if (pinned) put("pinned", true) }

    private fun list(vararg rows: JSONObject): String =
        JSONObject().put("conversations", JSONArray().apply { rows.forEach { put(it) } }).toString()

    private fun ids(json: String?): List<String> {
        val arr = JSONObject(json!!).getJSONArray("conversations")
        return (0 until arr.length()).map { SavedList.idOf(arr.getJSONObject(it)) }
    }

    private val micros = now * 1000                           // what the message store holds

    @Test
    fun aChatsNewMessagePutsItOnTop() {
        val saved = list(google("a", 1), google("b", 5), google("c", 9))
        assertEquals(listOf("c", "a", "b"), ids(SavedList.withChat(saved, "c", micros)))
    }

    @Test
    fun theFreshListThenHasTheSameRows() {
        val saved = list(google("p", 900, pinned = true), google("a", 1), google("b", 5), google("c", 9))
        val fresh = list(google("p", 900, pinned = true), google("c", 0), google("a", 1), google("b", 5))
        assertEquals(ids(fresh), ids(SavedList.withChat(saved, "c", micros)))
        // The fresh list has it in its place: not touched.
        assertSame(fresh, SavedList.withChat(fresh, "c", micros))
    }

    @Test
    fun anOlderMessageGoesUnderTheChatsWithNewerOnes() {
        // A message card tapped later: other chats have had messages since.
        val saved = list(google("a", 1), google("b", 5), google("c", 9), google("d", 20))
        val fourMinAgo = (now - 4 * 60_000L) * 1000
        assertEquals(listOf("a", "d", "b", "c"), ids(SavedList.withChat(saved, "d", fourMinAgo)))
    }

    @Test
    fun aChatAlreadyInItsPlaceLeavesTheListAlone() {
        val saved = list(google("a", 1), google("b", 5))
        assertSame(saved, SavedList.withChat(saved, "a", micros))
        assertSame(saved, SavedList.withChat(saved, "b", 0))  // nothing stored for it
        val pinned = list(google("a", 1, pinned = true), google("b", 5, pinned = true))
        assertSame(pinned, SavedList.withChat(pinned, "b", micros))
    }

    @Test
    fun aListWithoutTheChatIsNoUse() {
        assertNull(SavedList.withChat(list(google("a", 1)), "new", micros))
        assertNull(SavedList.withChat(list(), "new", micros))
        assertNull(SavedList.withChat("{}", "new", micros))
        assertNull(SavedList.withChat("not a list", "new", micros))
    }

    @Test
    fun rowsThatDontSayTheirAgeStayInOrder() {
        val saved = list(JSONObject().put("conversationID", "a"), JSONObject().put("conversationID", "b"))
        assertSame(saved, SavedList.withChat(saved, "b", micros))
    }

    @Test
    fun rowsWithMillisecondsWorkTheSame() {
        fun row(id: String, minAgo: Int) = JSONObject().put("conversationID", id).put("_ts", now - minAgo * 60_000L)
        val saved = list(row("a", 1), row("b", 5))
        val placed = SavedList.withChat(saved, "b", micros)
        assertEquals(listOf("b", "a"), ids(placed))
        assertEquals(now, JSONObject(placed!!).getJSONArray("conversations").getJSONObject(0).getLong("_ts"))
    }

    @Test
    fun theNextChatIsPlacedByTheMovedOnesNewTime() {
        val saved = list(google("a", 10), google("b", 20), google("c", 30))
        val first = SavedList.withChat(saved, "b", micros)!!                    // b: now
        val second = SavedList.withChat(first, "c", (now - 60_000L) * 1000)     // c: a minute ago
        assertEquals(listOf("b", "c", "a"), ids(second))
    }

    @Test
    fun aRowNamedOnlyByItsGroupIdIsFound() {
        val old = google("", 9).put("someKindOfGroupID", JSONObject().put("conversationID", "g"))
        assertEquals(listOf("g", "a"), ids(SavedList.withChat(list(google("a", 1), old), "g", micros)))
    }

    @Test
    fun everythingElseInTheRowsIsKept() {
        val saved = list(google("a", 1), google("b", 5).put("unread", true).put("defaultOutgoingID", "2"))
        val top = JSONObject(SavedList.withChat(saved, "b", micros)!!).getJSONArray("conversations").getJSONObject(0)
        assertEquals("chat b", top.getString("name"))
        assertEquals("2", top.getString("defaultOutgoingID"))
        assertEquals(true, top.getBoolean("unread"))
    }

    // ---- The wait for the fresh list ------------------------------------------

    @Test
    fun aQuickListIsWaitedFor() = runTest {
        val list = CompletableDeferred<String>()
        launch { delay(150); list.complete("fresh") }
        assertEquals("fresh", SavedList.soon(list, 200))
        assertEquals(150L, currentTime)
    }

    @Test
    fun aSlowOneIsnt() = runTest {
        val list = CompletableDeferred<String>()
        assertNull(SavedList.soon(list, 200))
        assertEquals(200L, currentTime)
        // The time was up before it was asked: no wait, unless it's here already.
        assertNull(SavedList.soon(list, -900))
        assertEquals(200L, currentTime)
        list.complete("fresh")
        assertNotNull(SavedList.soon(list, -900))
    }

    @Test
    fun aListThatFailedCountsAsNone() = runTest {
        val list = CompletableDeferred<String>()
        launch { delay(50); list.completeExceptionally(java.io.IOException("no network")) }
        assertNull(SavedList.soon(list))
        assertEquals(50L, currentTime)
    }
}
