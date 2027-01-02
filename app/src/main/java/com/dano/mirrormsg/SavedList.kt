package com.dano.mirrormsg

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * An account's saved chat list, sent with a force-open's message instead of the fresh one.
 *
 * Google Messages gives its list over the network, about 3 s each time, and the message
 * doesn't need it: only its chat's row in some list the watch holds. So the saved list
 * goes first, with the chat where its new message puts it ([withChat]): Back then lands on
 * the list the fresh one will show, and the chat's row stays the same when that comes.
 */
internal object SavedList {

    /** A row's chat id. Google Messages can send it only in someKindOfGroupID. */
    fun idOf(c: JSONObject): String = c.optString("conversationID").ifEmpty {
        c.optJSONObject("someKindOfGroupID")?.optString("conversationID").orEmpty()
    }

    /** What decides a row's place: when its last message came (0 unknown), and a pin. */
    class Row(val at: Long, val pinned: Boolean = false)

    /**
     * The row for the chat on row [from] once its newest message is [newest] (ms): above
     * the first chat that is older, under the pinned ones on top. Never further down, and
     * where it is when the rows don't say how old they are.
     */
    fun placeFor(rows: List<Row>, from: Int, newest: Long): Int {
        if (newest <= 0 || rows[from].pinned) return from
        val top = rows.indexOfFirst { !it.pinned }
        for (i in top until from) if (rows[i].at in 1L until newest) return i
        return from
    }

    /** Milliseconds, from the networks' milliseconds or microseconds. */
    fun ms(t: Long): Long = if (t > 100_000_000_000_000L) t / 1000 else t

    /**
     * [json] with chat [convoId] on the row its newest stored message ([newest]) gives it,
     * [json] itself when it's there already, or null when the list doesn't have the chat.
     */
    fun withChat(json: String, convoId: String, newest: Long): String? = try {
        val root = JSONObject(json)
        val arr = root.optJSONArray("conversations") ?: JSONArray()
        val chats = (0 until arr.length()).map { arr.getJSONObject(it) }
        val from = chats.indexOfFirst { idOf(it) == convoId }
        if (from < 0) null
        else {
            val at = ms(newest)
            val to = placeFor(chats.map { Row(timeOf(it), it.optBoolean("pinned")) }, from, at)
            if (to == from) json
            else {
                val moved = chats[from]
                // Its new time too: the next chat placed in this list goes by it.
                if (moved.has(GOOGLE_TIME)) moved.put(GOOGLE_TIME, (at * 1000).toString()) else moved.put(TIME, at)
                val out = JSONArray()
                chats.toMutableList().apply { removeAt(from); add(to, moved) }.forEach { out.put(it) }
                root.put("conversations", out).toString()
            }
        }
    } catch (_: JSONException) {
        null
    }

    private const val GOOGLE_TIME = "lastMessageTimestamp"   // microseconds, as text
    private const val TIME = "_ts"

    private fun timeOf(c: JSONObject): Long =
        ms(c.optString(GOOGLE_TIME).toLongOrNull() ?: c.optLong(TIME, 0L))

    /** [list] when it's here within [waitMs] (however long it takes, without one), else null; also when its fetch failed. */
    suspend fun soon(list: Deferred<String>, waitMs: Long = Long.MAX_VALUE): String? {
        if (!list.isCompleted && (waitMs <= 0 || withTimeoutOrNull(waitMs) { list.join() } == null)) return null
        return try {
            list.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}
