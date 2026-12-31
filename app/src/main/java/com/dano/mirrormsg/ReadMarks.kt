package com.dano.mirrormsg

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Marks a chat read on its own network when it's acted on from the watch. A message that
 * only showed there stays unread.
 *
 * Three things say so: the chat was opened (the phone's own open, once it has the
 * chat's newest messages); the watch reporting its chat read (KEY_MARK_THREAD_READ: on
 * screen again, back from a message's own view or the reply menu, or a press on a message
 * that came in while it was open); and an answer, from the watch app or from a
 * notification ([answering]).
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
    private const val ANSWER_WAIT_MS = 1_000L

    // Each chat's newest message its network took a mark for, and the tries under way.
    private val done = object : LinkedHashMap<String, String>(MAX_CHATS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_CHATS
    }
    private val tries = HashMap<String, Pair<String, Job>>()

    /**
     * Mark [convoId] read on [svc] up to its newest stored message; [how] is for the log.
     * Nothing goes when that message was marked already, or is being tried. With nothing
     * stored for the chat it's marked up to [message] instead. [tried] completes after
     * the first try, or when there's none to wait for.
     */
    fun mark(ctx: Context, scope: CoroutineScope, svc: MessagingService, convoId: String, how: String,
             message: String = "", tried: CompletableDeferred<Unit>? = null) {
        LiveRouter.chatRead(convoId)
        if (!svc.supportsMarkRead || Mirror.isFeed(convoId)) { tried?.complete(Unit); return }
        val key = svc.id + "|" + convoId
        scope.launch {
            val newest = MessageStore.newestMessageId(ctx, convoId).ifEmpty { message }
            val going = newest.isNotEmpty() && synchronized(done) {
                val under = tries[key]
                if (done[key] == newest || (under?.first == newest && under.second.isActive)) false
                else {
                    under?.second?.cancel()
                    tries[key] = newest to scope.launch { send(ctx, svc, convoId, key, newest, how, tried) }
                    true
                }
            }
            if (!going) tried?.complete(Unit)
        }
    }

    /**
     * [convoId] is being answered (a message, reply, reaction or voice message of the
     * user's own): that reads it, so it's marked first, as opening it would have. A send
     * waits for that a second at most, so on a network that keeps one place per chat the
     * mark doesn't land behind the answer.
     */
    suspend fun answering(ctx: Context, scope: CoroutineScope, svc: MessagingService, convoId: String,
                          message: String = "") {
        val tried = CompletableDeferred<Unit>()
        mark(ctx, scope, svc, convoId, "answer", message, tried)
        withTimeoutOrNull(ANSWER_WAIT_MS) { tried.await() }
    }

    private suspend fun send(ctx: Context, svc: MessagingService, convoId: String, key: String,
                             newest: String, how: String, tried: CompletableDeferred<Unit>?) {
        for (attempt in 1..RETRY_MS.size + 1) {
            // Answered since the last try: up to the answer, never back behind it.
            val upTo = if (attempt > 1 && MessageStore.newestSnippet(ctx, convoId)?.isMe == true)
                MessageStore.newestMessageId(ctx, convoId) else newest
            val res = try {
                svc.markRead(convoId, upTo)
            } catch (e: Exception) {
                JSONObject().put("error", e.javaClass.simpleName).toString()
            }
            val ok = !ReadRules.failed(res)
            LogStore.i(TAG, "Read mark ($how, try $attempt) $convoId on ${svc.id}: ${if (ok) "ok" else Pii.err(res)}")
            Diag.event("read", "svc" to svc.id, "how" to how, "try" to attempt, "ok" to ok)
            if (ok) {
                synchronized(done) {
                    done[key] = upTo
                    if (tries[key]?.first == newest) tries.remove(key)
                }
                tried?.complete(Unit)
                return
            }
            tried?.complete(Unit)
            if (attempt <= RETRY_MS.size) delay(RETRY_MS[attempt - 1])
        }
        synchronized(done) { if (tries[key]?.first == newest) tries.remove(key) }
    }
}
