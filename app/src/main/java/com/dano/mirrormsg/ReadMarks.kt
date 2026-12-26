package com.dano.mirrormsg

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Marks a chat read on its own network when it's read on the watch.
 *
 * Two things say so: the chat was opened (the phone's own open, once it has the
 * chat's newest messages), and the watch reporting its chat on screen again
 * (KEY_MARK_THREAD_READ: back from a message's own view, or from the reply menu).
 *
 * The watch names a chat by its row in the list, and rows move whenever another chat
 * gets a message, so a row alone never decides: [ReadRules.chatFor] picks only a chat the
 * phone knows is open, or the one whose token came along. When in doubt nothing is
 * marked, because a mark can show someone a read receipt.
 *
 * A mark the network didn't take (still connecting after a doze, say) is tried again
 * for a couple of minutes, up to the same message.
 */
object ReadMarks {
    private const val TAG = "MirrorMsgSpike"
    private val RETRY_MS = longArrayOf(5_000L, 30_000L, 120_000L)
    private const val MAX_CHATS = 64

    // Each chat's newest message its network took a mark for, and the tries under way.
    private val done = object : LinkedHashMap<String, String>(MAX_CHATS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_CHATS
    }
    private val tries = HashMap<String, Pair<String, Job>>()

    /**
     * Mark [convoId] read on [svc] up to its newest stored message; [how] is for the log.
     * Nothing goes when that message was marked already, or is being tried.
     */
    fun mark(ctx: Context, scope: CoroutineScope, svc: MessagingService, convoId: String, how: String) {
        if (!svc.supportsMarkRead || Mirror.isFeed(convoId)) return
        val key = svc.id + "|" + convoId
        scope.launch {
            val newest = MessageStore.newestMessageId(ctx, convoId)
            if (newest.isEmpty()) return@launch
            synchronized(done) {
                if (done[key] == newest) return@launch
                val under = tries[key]
                if (under != null) {
                    if (under.first == newest && under.second.isActive) return@launch
                    under.second.cancel()
                }
                tries[key] = newest to scope.launch { send(svc, convoId, key, newest, how) }
            }
        }
    }

    private suspend fun send(svc: MessagingService, convoId: String, key: String, newest: String, how: String) {
        for (attempt in 1..RETRY_MS.size + 1) {
            val res = try {
                svc.markRead(convoId, newest)
            } catch (e: Exception) {
                JSONObject().put("error", e.javaClass.simpleName).toString()
            }
            val ok = !ReadRules.failed(res)
            LogStore.i(TAG, "Read mark ($how, try $attempt) $convoId on ${svc.id}: ${if (ok) "ok" else Pii.err(res)}")
            Diag.event("read", "svc" to svc.id, "how" to how, "try" to attempt, "ok" to ok)
            if (ok) {
                synchronized(done) {
                    done[key] = newest
                    if (tries[key]?.first == newest) tries.remove(key)
                }
                return
            }
            if (attempt <= RETRY_MS.size) delay(RETRY_MS[attempt - 1])
        }
        synchronized(done) { if (tries[key]?.first == newest) tries.remove(key) }
    }
}
