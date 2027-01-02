package com.dano.mirrormsg

import io.rebble.pebblekit2.client.DefaultPebbleInfoRetriever
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Process-lifetime home for incoming-message routing (store + notify + force-open).
 *
 * This logic used to live on MainActivity, which tied it to the UI: it only
 * survived backgrounding by accident (the Google bridge's EventSink retained the
 * activity). That accidental coupling is fine for Google but unsafe for Beeper,
 * whose ContentObserver pumps run on background threads with no activity at all.
 *
 * LiveRouter is a singleton (lives for the whole process) driven by
 * Mirror.appContext, so every network — Google's long-poll and Beeper's per-
 * network observers — calls the SAME pipeline the SAME way, foreground or not.
 *
 * Logic here is a verbatim relocation of the former MainActivity pipeline; only
 * the context source changed (applicationContext -> Mirror.appContext) and the
 * coroutine scope owner. The notify gates (recency, self-sent, held-image
 * staging, video) are unchanged.
 */
object LiveRouter {
    private const val TAG = "MirrorMsgSpike"

    // A live incoming message must be no older than this to wake the watch.
    // Re-synced archived threads re-deliver ancient messages that are "new"
    // to our store but not actually new — this rejects them. 2h: a text older
    // than that isn't a "buzz me now" event for a glanceable watch (you'll see
    // it when you open the thread), and it still rejects months-old re-syncs.
    private const val ROUTE_MAX_AGE_MS = 2 * 60 * 60 * 1000L

    /** Diagnostic logs: an `incoming` this late also says how long its network was silent. */
    private const val LATE_MS = 60_000L

    // Message IDs we've already force-opened/notified on, so a later status stage
    // (delivered/read/image-attached) doesn't re-buzz. Bounded so it can't grow
    // without limit.
    private val imageForceOpened = object : LinkedHashSet<String>() {
        override fun add(element: String): Boolean {
            val r = super.add(element)
            while (size > 200) remove(iterator().next())
            return r
        }
    }

    // Message IDs whose first stage we HELD (image still downloading). Only these
    // get later-stage handling, so a normal text's delivered/read status updates
    // never re-notify. Bounded like imageForceOpened.
    private val heldForImage = object : LinkedHashSet<String>() {
        override fun add(element: String): Boolean {
            val r = super.add(element)
            while (size > 200) remove(iterator().next())
            return r
        }
    }

    /**
     * Public live-message ingest seam. The owning network's serviceId is the
     * explicit first param so the force-open path can switch the watch to the
     * RIGHT account (and so image serving via Mirror.activeService() resolves to
     * the owning adapter). Google's internal long-poll calls this with "google";
     * Beeper's per-network pumps (BeeperDiscordService / BeeperGoogleVoiceService)
     * call it with their own registry id ("discord" / "gvoice"), one message at a
     * time in timestamp order. serviceId MUST be the ServiceRegistry id, not a
     * Beeper protocol string.
     *
     * Safe to call from any thread, foreground or backgrounded: it depends only on
     * Mirror.appContext (set in MainActivity.onCreate, process-lifetime), never on
     * a live Activity.
     */
    fun ingestLiveMessage(serviceId: String, jsonPayload: String) {
        // Diagnostic logs: data on that network's connection (the Beeper networks'
        // only sign of it; the bridges' sinks note theirs already).
        ConnDiag.heard(serviceId)
        handleLiveMessage(jsonPayload, serviceId)
    }

    private fun handleLiveMessage(jsonPayload: String, ownerServiceId: String = Mirror.activeServiceId) {
        val ctx = Mirror.appContext ?: run {
            LogStore.w(TAG, "ingestLiveMessage: no appContext yet — dropping message")
            return
        }
        try {
            val m = JSONObject(jsonPayload)
            val convoId = m.optString("conversationID")
            if (convoId.isEmpty()) return
            // Only store messages that are complete (have content or media).
            val infos = m.optJSONArray("messageInfo")
            if (infos == null || infos.length() == 0) return
            val merged = MessageStore.mergeOne(ctx, convoId, m)
            val changed = merged.changed
            val added = merged.added

            // Google Messages embeds the full current reaction set (RCS tapbacks) on
            // every message update. Apply it to the source-agnostic ReactionStore as
            // a wholesale replace, so adds, changes, and removals all resolve from the
            // single embedded array. If it changed, re-push the thread so the badge
            // updates live — but do NOT fall into the notify path below; a reaction is
            // not a new message and must never buzz the wrist.
            if (ownerServiceId == "google") {
                val rMsgId = m.optString("messageID")
                if (rMsgId.isNotEmpty() && applyGoogleReactions(m, rMsgId)) {
                    LogStore.i(TAG, "Google reactions updated for msg ${rMsgId.takeLast(8)} in convo $convoId")
                    Mirror.invalidateConvoList()
                    PebbleListenerService.onLiveReaction(convoId, rMsgId, ownerServiceId)
                }
            }

            // Telegram embeds its reaction set (emoji + count) on each message; a
            // reaction change arrives as a message edit carrying the updated set. Apply
            // it as authoritative counts (adds/changes/removals all resolve). Like the
            // Google path: re-push the badge, never fall through to notify.
            if (ownerServiceId == "tgnative") {
                val rMsgId = m.optString("messageID")
                if (rMsgId.isNotEmpty() && m.has("reactions") && applyTelegramReactions(m, rMsgId)) {
                    LogStore.i(TAG, "Telegram reactions updated for msg ${rMsgId.takeLast(8)} in convo $convoId")
                    Mirror.invalidateConvoList()
                    PebbleListenerService.onLiveReaction(convoId, rMsgId, ownerServiceId)
                }
            }

            if (changed > 0) {
                LogStore.i(TAG, "Live message stored/updated for convo $convoId (added=$added changed=$changed)")
                Mirror.invalidateConvoList()
                // Suppress the fresh thread push while this convo is in its backfill
                // quiet window: the fetched older messages are re-emitted as MESSAGE
                // events for ~1-2s after a backfill fetch, and pushing the newest span
                // for them would jump the reader to the bottom mid-scroll. They're
                // already merged into the store, so they'll appear on the next span.
                val quietUntil = Mirror.backfillQuietUntil[convoId] ?: 0L
                if (System.currentTimeMillis() < quietUntil) {
                    LogStore.i(TAG, "Live push suppressed (backfill quiet window) for $convoId")
                } else {
                    // Always re-push the thread so a status progression that added
                    // media (image arriving in stages) reaches the watch — even when
                    // no brand-new messageID was added.
                    PebbleListenerService.onLiveMessage(convoId, ownerServiceId)
                }

                val sp = m.optJSONObject("senderParticipant")
                // Direction must NOT rely solely on senderParticipant.isMe: some
                // events (e.g. a re-synced archived thread, or certain outgoing
                // rows) arrive with NO senderParticipant block at all, so that
                // read defaults to false and an OUTGOING message gets mistaken for
                // incoming — which force-opened the enhanced view on our OWN sent
                // message. Treat it as ours if ANY of these say so.
                val statusForDir = m.optJSONObject("messageStatus")?.optString("status") ?: ""
                val isMe = (sp?.optBoolean("isMe", false) ?: false) ||
                           m.optBoolean("isMe", false) ||
                           m.optBoolean("fromMe", false) ||
                           statusForDir.startsWith("OUTGOING")
                val msgId = m.optString("messageID").ifEmpty {
                    m.optJSONObject("anotherMessageID")?.optString("messageID") ?: ""
                }
                val hasImage = messageHasImage(m)
                // Every stage gets a chance to contribute the media reference,
                // including stages that trigger no notification of their own.
                if (hasImage) rememberMediaRef(msgId, m)
                // RCS delivers a media message in stages: the FIRST stage has no
                // mediaContent yet and carries status INCOMING_AUTO_DOWNLOADING
                // (the phone is fetching the picture); a later stage flips to
                // INCOMING_COMPLETE with the image attached. A plain text arrives
                // already COMPLETE. So AUTO_DOWNLOADING is our "this is probably
                // an image" signal — used to hold the notification in hybrid mode
                // so a picture force-opens instead of first flashing a text alert.
                val status = m.optJSONObject("messageStatus")?.optString("status") ?: ""
                val downloadingMedia = status == "INCOMING_AUTO_DOWNLOADING"

                if (!isMe) {
                    // Ensure a deep-link target exists for this convo before we
                    // post the notification (streamConvos may not have run yet).
                    if (Mirror.convoTargets[convoId] == null) {
                        val num = sp?.optJSONObject("ID")?.optString("number") ?: ""
                        Mirror.convoTargets[convoId] =
                            ConvoTarget.from(ConvoTarget.SMS, num)
                    }
                    val sender = sp?.optString("firstName")
                        ?.ifEmpty { sp.optString("fullName") } ?: ""
                    val body = extractMessageText(m)
                    val groupName = m.optString("groupName")   // Discord server; "" for DMs/others
                    val silent = m.optBoolean("silent")         // Discord mute / notification level

                    // Recency gate: "added>0" only means new to OUR store, not
                    // newly sent in the real world. When the phone re-syncs an
                    // archived/old thread it re-delivers ancient messages that
                    // were never stored this session, so they pass added>0 and
                    // would force-open the watch for a "phantom" message that
                    // isn't actually new (and shows nothing new in Messages).
                    // A real incoming message's timestamp is within seconds of
                    // now; require it to be recent before we alert. The field is
                    // microseconds (16 digits) — fall back gracefully if absent.
                    val tsRaw = m.optString("timestamp").toLongOrNull() ?: 0L
                    val tsMillis = if (tsRaw > 1_000_000_000_000_000L) tsRaw / 1000 else tsRaw
                    val ageMs = System.currentTimeMillis() - tsMillis
                    val isRecent = tsMillis > 0 && ageMs in -120_000..ROUTE_MAX_AGE_MS
                    if (added > 0 && !isRecent) {
                        LogStore.i(TAG, "routeIncoming: SKIP stale convo $convoId (ageMs=$ageMs, ts=$tsMillis) — re-sync, not a new message")
                    }
                    // Diagnostic logs (test builds): a new incoming message, as shapes.
                    // One silenced or muted on purpose (busy Discord servers) never
                    // alerts, so it doesn't make its window worth an upload by itself:
                    // it rides along with the next window that is uploaded.
                    if (added > 0 && Diag.active) {
                        if (isRecent) Diag.arrivedNow(convoId)
                        val quiet = silent ||
                            Mirror.appContext?.let { MuteState.isMuted(it, ownerServiceId) } == true
                        // A late message: how long its network's connection had been
                        // silent before it.
                        val late: Array<Pair<String, Any?>> =
                            if (ageMs > LATE_MS) arrayOf("lastDataMs" to ConnDiag.lastDataMs(ownerServiceId)) else emptyArray()
                        Diag.event("incoming",
                            "svc" to ownerServiceId, "added" to added, "changed" to changed,
                            "recent" to isRecent, "ageMs" to ageMs, "img" to hasImage,
                            "downloading" to downloadingMedia, "silent" to silent,
                            "group" to groupName.isNotEmpty(), "sender" to Diag.Name(sender),
                            "text" to Diag.Text(body), *late, worthy = !quiet, carry = quiet)
                    }

                    // Route ONLY for a genuinely NEW incoming message — not for
                    // status updates of one we already alerted on (else an image's
                    // 2nd/3rd stage would re-buzz/re-open).
                    if (added > 0 && isRecent) {
                        if ((Mirror.notifyMode == Mirror.MODE_HYBRID
                             || Mirror.notifyMode == Mirror.MODE_NOTIFY)
                            && !hasImage && downloadingMedia
                            && msgId.isNotEmpty()) {
                            // Image still downloading: HOLD this first-stage alert.
                            // The completing stage posts/force-opens ONCE with the
                            // full body (so we don't get a bare "[Image]" first and
                            // a second notification when the caption/image lands).
                            heldForImage.add(msgId)
                            LogStore.i(TAG, "Holding notification for downloading media msg $msgId (mode=${Mirror.notifyMode})")
                        } else {
                            if (hasImage && msgId.isNotEmpty()) imageForceOpened.add(msgId)
                            routeIncoming(convoId, sender, body, groupName, silent, hasImage, ownerServiceId, msgId, NotificationImages.refFor(m))
                        }
                    } else if (msgId.isNotEmpty() && heldForImage.contains(msgId)
                               && !imageForceOpened.contains(msgId)) {
                        // Later stage of a message whose first stage we HELD (only
                        // these — a normal text's delivered/read updates never enter
                        // here, so they don't re-notify).
                        if (hasImage) {
                            imageForceOpened.add(msgId)   // handled once
                            if (Mirror.notifyMode == Mirror.MODE_HYBRID) {
                                LogStore.i(TAG, "Late image attach -> hybrid force-open for msg $msgId")
                                routeIncoming(convoId, sender, body, groupName, silent, true, ownerServiceId, msgId, NotificationImages.refFor(m))
                            } else {
                                // Notify mode: still a notification (routeIncoming's
                                // mode check prevents a force-open), but pass TRUE so
                                // the notification carries hasImage — "Open on watch"
                                // then lands on the enhanced view (straight to the
                                // picture) instead of the chat thread.
                                LogStore.i(TAG, "Late image attach -> notify [Image] for msg $msgId")
                                routeIncoming(convoId, sender, body, groupName, silent, true, ownerServiceId, msgId, NotificationImages.refFor(m))
                            }
                        } else if (status == "INCOMING_COMPLETE") {
                            // Completed with no media after all -> notify text once.
                            imageForceOpened.add(msgId)
                            LogStore.i(TAG, "Held media never arrived -> notify text for msg $msgId")
                            routeIncoming(convoId, sender, body, groupName, silent, false, ownerServiceId, msgId)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            LogStore.e(TAG, "handleLiveMessage failed", e)
        }
    }

    // Parse Google's embedded "reactions" array into actorKey(participantID) -> emoji
    // and hand the full set to ReactionStore.replaceAll. Each ReactionEntry is one
    // emoji (data.unicode) shared by a list of participantIDs. An absent/empty array
    // means the message currently has no reactions (replaceAll then clears any prior
    // ones — that's how a removal-to-empty resolves). Returns whether the store
    // changed.
    /**
     * Hydrate [ReactionStore] from the reactions embedded on every message of a
     * Google thread JSON. Google carries the full reaction set on each message,
     * but only the LIVE-message path ([applyGoogleReactions] at ingest) parsed it
     * — so a thread's PRE-EXISTING reactions never reached the store and didn't
     * show on the watch (the in-memory store is also empty after an app restart).
     * Call this on thread load for Google convos, before the thread is built.
     * Gated per-message on the presence of a "reactions" field, so it's inert for
     * networks that don't embed one; callers should still restrict it to Google.
     * Idempotent — each message is a wholesale replace.
     */
    fun hydrateGoogleReactions(threadJson: String) {
        try {
            val msgs = JSONObject(threadJson).optJSONArray("messages") ?: return
            for (i in 0 until msgs.length()) {
                val m = msgs.optJSONObject(i) ?: continue
                if (!m.has("reactions")) continue
                val msgId = m.optString("messageID")
                if (msgId.isNotEmpty()) applyGoogleReactions(m, msgId)
            }
        } catch (e: Exception) {
            LogStore.e(TAG, "hydrateGoogleReactions failed", e)
        }
    }

    private fun applyGoogleReactions(m: JSONObject, msgId: String): Boolean {
        val arr = m.optJSONArray("reactions")
        val map = LinkedHashMap<String, String>()
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val entry = arr.optJSONObject(i) ?: continue
                val emoji = entry.optJSONObject("data")?.optString("unicode") ?: ""
                if (emoji.isEmpty()) continue
                val parts = entry.optJSONArray("participantIDs") ?: continue
                for (j in 0 until parts.length()) {
                    val pid = parts.optString(j)
                    if (pid.isNotEmpty()) map[pid] = emoji
                }
            }
        }
        return ReactionStore.replaceAll(msgId, map)
    }

    /**
     * Hydrate [ReactionStore] from the reactions embedded on each message of a
     * Telegram thread JSON — the mirror of [hydrateGoogleReactions]. Telegram carries
     * the aggregate reaction set (emoji + count, no per-actor attribution) on every
     * message, so [ReactionStore.setCounts] synthesizes count keys. Call on thread
     * load for tgnative convos, before the thread is built. Idempotent.
     */
    fun hydrateTelegramReactions(threadJson: String) {
        try {
            val msgs = JSONObject(threadJson).optJSONArray("messages") ?: return
            for (i in 0 until msgs.length()) {
                val m = msgs.optJSONObject(i) ?: continue
                if (!m.has("reactions")) continue
                val msgId = m.optString("messageID")
                if (msgId.isNotEmpty()) applyTelegramReactions(m, msgId)
            }
        } catch (e: Exception) {
            LogStore.e(TAG, "hydrateTelegramReactions failed", e)
        }
    }

    // Apply one Telegram message's embedded "reactions":[{emoji,count}] as the
    // authoritative count set. An empty (but present) array clears the badge. Returns
    // whether the stored state changed.
    private fun applyTelegramReactions(m: JSONObject, msgId: String): Boolean {
        val arr = m.optJSONArray("reactions") ?: return false
        val counts = LinkedHashMap<String, Int>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val emoji = e.optString("emoji")
            val c = e.optInt("count", 0)
            if (emoji.isNotEmpty() && c > 0) counts[emoji] = c
        }
        return ReactionStore.setCounts(msgId, counts)
    }

    /**
     * Hydrate [ReactionStore] from the reactions embedded on each message of a Discord
     * thread JSON — identical wire shape to Telegram (aggregate emoji + count, no
     * per-actor attribution), so it defers to [ReactionStore.setCounts]. Call on thread
     * load for discord convos, before the thread is built. This is the historic +
     * server-sync path: every fetch carries the authoritative reaction snapshot, so a
     * reopen reconciles any live per-actor deltas back to the true counts. Idempotent.
     */
    fun hydrateDiscordReactions(threadJson: String) {
        try {
            val msgs = JSONObject(threadJson).optJSONArray("messages") ?: return
            for (i in 0 until msgs.length()) {
                val m = msgs.optJSONObject(i) ?: continue
                if (!m.has("reactions")) continue
                val msgId = m.optString("messageID")
                if (msgId.isNotEmpty()) applyDiscordReactions(m, msgId)
            }
        } catch (e: Exception) {
            LogStore.e(TAG, "hydrateDiscordReactions failed", e)
        }
    }

    // Apply one Discord message's embedded "reactions":[{emoji,count}] as the
    // authoritative count set (unicode only; the bridge skips custom emoji). An empty
    // (but present) array clears the badge. Returns whether the stored state changed.
    private fun applyDiscordReactions(m: JSONObject, msgId: String): Boolean {
        val arr = m.optJSONArray("reactions") ?: return false
        val counts = LinkedHashMap<String, Int>()
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val emoji = e.optString("emoji")
            val c = e.optInt("count", 0)
            if (emoji.isNotEmpty() && c > 0) counts[emoji] = c
        }
        return ReactionStore.setCounts(msgId, counts)
    }

    /** True if the convo's most-recent message carries a (still) image — the "Open on
     *  watch" view decision: land on the enhanced view for a picture so it shows big
     *  immediately, otherwise the chat view (message in context). */
    fun convoLatestHasImage(convoId: String): Boolean {
        val ctx = Mirror.appContext ?: return false
        return try {
            val msgs = JSONObject(MessageStore.loadAsThreadJson(ctx, convoId))
                .optJSONArray("messages") ?: return false
            if (msgs.length() == 0) return false
            // Thread JSON is oldest-first, so the last entry is the triggering message.
            val last = msgs.optJSONObject(msgs.length() - 1) ?: return false
            messageHasImage(last)
        } catch (_: Exception) { false }
    }

    private fun messageHasImage(m: JSONObject): Boolean {
        val infos = m.optJSONArray("messageInfo") ?: return false
        for (j in 0 until infos.length()) {
            val media = infos.getJSONObject(j).optJSONObject("mediaContent") ?: continue
            // Video isn't a still image — it can't render on the watch and must
            // not trigger Hybrid-mode force-open-to-enhanced-view. Only count
            // actual images here.
            val fmt = media.optString("format")
            val mime = media.optString("mimeType")
            if (fmt.startsWith("VIDEO") || mime.startsWith("video/")) continue
            return true
        }
        return false
    }

    /** Route an incoming message per the selected notify mode. */
    private fun routeIncoming(convoId: String, sender: String, body: String, groupName: String, silent: Boolean, hasImage: Boolean, ownerServiceId: String, msgId: String, mediaRef: NotificationImages.Ref? = null) {
        // Per-message silence from the source's own settings (e.g. a muted Discord
        // server/channel). Stored already, browsable on the watch — just no alert.
        if (silent) {
            LogStore.i(TAG, "routeIncoming: message silenced by source settings — no notify/PN (still stored)")
            // Not worth an upload by itself; carried to the next one (see "incoming").
            Diag.event("route", "svc" to ownerServiceId, "via" to "silenced", carry = true)
            return
        }
        route(NewMsg(newMsgNo.incrementAndGet(), convoId, sender, body, groupName, hasImage, ownerServiceId, msgId, mediaRef))
    }

    private val newMsgNo = java.util.concurrent.atomic.AtomicLong()

    // New messages that found no watch connected, until one is (MissedMessages).
    private val missed by lazy {
        MissedMessages(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            here = {
                DefaultPebbleInfoRetriever(checkNotNull(Mirror.appContext)).getConnectedWatches()
                    .map { it.isNotEmpty() }
            },
            answered = { m ->
                val isAnswered = Mirror.appContext?.let { MessageStore.answeredSince(it, m.convoId, m.msgId) } == true
                if (isAnswered) LogStore.i(TAG, "Missed message in convo ${m.convoId}: answered since, not delivered")
                isAnswered
            },
            back = { count -> LogStore.i(TAG, "Missed messages: trying the watch again, $count to deliver") },
            failed = { e -> LogStore.e(TAG, "Missed message: delivery failed", e) },
            deliver = { m -> deliverMissed(m) },
        )
    }

    // How long a missed message's delivery may take before the next one goes on without its
    // answer: a launch that times out twice, a slow chat list, another force-open before it.
    private const val MISSED_WAIT_MS = 90_000L

    /** A missed message, routed again as the new message it is. */
    private suspend fun deliverMissed(m: NewMsg): Took {
        val took = CompletableDeferred<Took>()
        m.late = took
        val leftCount = (missed.size - 1).coerceAtLeast(0)
        LogStore.i(TAG, "Missed message: convo ${m.convoId} goes now as a new one (owner=${m.serviceId}, $leftCount after it)")
        route(m)
        return withTimeoutOrNull(MISSED_WAIT_MS) { took.await() } ?: run { m.late = null; Took.SENT }
    }

    /** What became of [m]. One that found no watch waits for it, unless it's waiting already. */
    private fun settle(m: NewMsg, how: Took) {
        val late = m.late
        m.late = null
        if (late != null) { late.complete(how); return }
        if (how != Took.NO_WATCH) return
        keptForWatch(m)
        missed.add(m)
        val waitingCount = missed.size
        LogStore.i(TAG, "Missed message: convo ${m.convoId} waits for the watch ($waitingCount waiting)")
    }

    // Diagnostic logs: the wait for the watch isn't a delivery time, so nothing sent later
    // for this message reports one.
    private fun keptForWatch(m: NewMsg) {
        Diag.sinceArrival(Diag.arrival(m.convoId), "missed", settle = true)
    }

    /** [convoId] was read (ReadMarks): its missed messages aren't new any more. */
    fun chatRead(convoId: String) {
        val dropped = missed.read(convoId)
        if (dropped > 0) LogStore.i(TAG, "Missed messages: convo $convoId was read, ${Pii.num(dropped)} not delivered")
    }

    private fun route(m: NewMsg) {
        val ctx = Mirror.appContext ?: return settle(m, Took.SENT)
        val convoId = m.convoId
        val hasImage = m.hasImage
        val ownerServiceId = m.serviceId
        // Mute: the message is already in the MessageStore (browsable on the watch),
        // but a muted account never alerts — no notification, no force-open/PN.
        if (MuteState.isMuted(ctx, ownerServiceId)) {
            LogStore.i(TAG, "routeIncoming: $ownerServiceId is muted — no notify/PN (message still stored)")
            Diag.event("route", "svc" to ownerServiceId, "via" to "muted", carry = true)
            settle(m, Took.SENT)
            return
        }
        // The watch is recording a voice message (VoiceRec): a notification or a force-open
        // now would stop its microphone, so this one waits until the recording is over.
        if (VoiceRec.hold { route(m) }) {
            LogStore.i(TAG, "routeIncoming: held while the watch records a voice message")
            Diag.event("route", "svc" to ownerServiceId, "via" to "held", worthy = true)
            settle(m, Took.SENT)
            return
        }
        val mode = Mirror.notifyMode
        // ONE decision -> ONE delivery. Every notify-worthy message gets exactly
        // one of the two base behaviors (never both):
        //   IAN  -> forceOpenWatch (the watch branches on its own view state:
        //           same-chat list = quiet buzz / hold; anywhere else = detail view)
        //   Pebble notification -> alerting Android notification, Pebble mirrors
        //           it and does ALL the alerting; the watchapp stays passive.
        // MODE_FORCE ("In-app notification"): always IAN — including launching the
        //   watchapp when it's closed.
        // MODE_HYBRID: an image is ALWAYS an IAN (can't render in a Pebble
        //   notification — launches the app if closed, sub-option ignored); text
        //   follows the notification path, honoring hybridIanWhenOpen.
        // MODE_NOTIFY: Pebble notification always — unless notifyIanWhenOpen is on
        //   AND the watchapp is currently open, then IAN.
        // SAME-CHAT EXCEPTION (both notification-capable modes): a Pebble
        //   notification must never pop over the conversation the user is actively
        //   viewing. When the watch is open ON this convo's thread, deliver as an
        //   IAN instead — the watch's own same-chat branch turns that into the
        //   quiet double-buzz (follow at bottom / hold when scrolled up), i.e.
        //   exactly the IAN in-chat behavior. currentOpenConvoId is kept honest by
        //   KEY_REQ_OPEN (set on open), KEY_THREAD_CLOSED (cleared on back-out),
        //   and onAppClosed (cleared), so a user browsing the convo list still
        //   gets real Pebble notifications.
        val watchOpen = Mirror.watchAppOpen
        val sameChatOpen = watchOpen && convoId == Mirror.currentOpenConvoId
        val ian = when (mode) {
            Mirror.MODE_FORCE  -> true
            Mirror.MODE_HYBRID -> hasImage || sameChatOpen || (Mirror.hybridIanWhenOpen && watchOpen)
            else               -> sameChatOpen || (Mirror.notifyIanWhenOpen && watchOpen)   // MODE_NOTIFY
        }
        // Older ones still wait for the watch (or their turn on it): this one goes after
        // them. Not one for the chat on the watch's screen: that shows it as it comes.
        if (ian && m.late == null && !sameChatOpen && missed.behind(m)) {
            keptForWatch(m)
            LogStore.i(TAG, "routeIncoming: convo $convoId goes after the missed messages still waiting (owner=$ownerServiceId)")
            Diag.event("route", "svc" to ownerServiceId, "via" to "missed",
                "mode" to mode, "img" to hasImage, "watchOpen" to watchOpen, "sameChat" to sameChatOpen, worthy = true)
            return
        }
        if (ian) {
            LogStore.i(TAG, "routeIncoming: IAN convo $convoId (mode=$mode, img=$hasImage, watchOpen=$watchOpen, sameChat=$sameChatOpen, owner=$ownerServiceId)")
            // MirrorMap or MirrorMov may be on the watch's screen. While the MirrorMsg
            // watchapp is closed, a force-open would close that map app, so MirrorMap
            // Dash is asked first to show the message as a card inside it (MapCard).
            // Without a Dash that can, exactly as before.
            val card = !watchOpen && MapCard.canShow(ctx)
            Diag.event("route", "svc" to ownerServiceId, "via" to (if (card) "card" else "ian"),
                "mode" to mode, "img" to hasImage, "watchOpen" to watchOpen, "sameChat" to sameChatOpen, worthy = true)
            if (card) {
                offerCard(ctx, m)
            } else {
                forceOpenFor(m)
            }
        } else {
            LogStore.i(TAG, "routeIncoming: pebble notification convo $convoId (mode=$mode, img=$hasImage, watchOpen=$watchOpen)")
            Diag.event("route", "svc" to ownerServiceId, "via" to "notification",
                "mode" to mode, "img" to hasImage, "watchOpen" to watchOpen, worthy = true)
            postNotification(ctx, m)
            settle(m, Took.SENT)
        }
    }

    /**
     * The force-open for a new message. The watch opens the chat's newest, so a missed one
     * that no longer is that is named (OpenMsg). A watch that can't open it as a new one
     * gets only the last missed one of each chat: every other would show that one again.
     */
    private fun forceOpenFor(m: NewMsg) {
        val ctx = Mirror.appContext ?: return settle(m, Took.SENT)
        var openMsg: OpenMsg? = null
        if (m.late != null && MessageStore.newestMessageId(ctx, m.convoId) != m.msgId) {
            if (Mirror.watchOpensNew()) openMsg = OpenMsg(m.msgId, isNew = true)
            else if (missed.newerInChat(m)) {
                LogStore.i(TAG, "Missed message in convo ${m.convoId}: a later one brings it along")
                settle(m, Took.NOTHING)
                return
            }
        }
        forceOpenWatch(m.convoId, Schema.VIEW_ENHANCED, m.serviceId, openMsg = openMsg, forMsg = m)
    }

    /**
     * The Pebble notification for a message: an alerting Android notification that the
     * Pebble app mirrors (it does all the alerting; the watchapp stays passive). A
     * picture message, or a link with a picture behind it, waits a bounded time for its
     * picture first.
     */
    private fun postNotification(ctx: android.content.Context, m: NewMsg) {
        val convoId = m.convoId
        val sender = m.sender
        val body = m.body
        val groupName = m.groupName
        val ownerServiceId = m.serviceId
        val msgId = m.msgId
        // PebbleOS renders images attached to Android notifications, so a
        // picture message must carry its picture — otherwise our notification
        // shows "[Image]" where a Pebble-native one shows the photo, and the
        // user's rational move is to turn MirrorMsg off.
        //
        // The fetch can touch the network, so it runs off-thread with a bounded
        // wait: if the image isn't ready in time we post text-only rather than
        // sitting on the notification. Posting late-but-with-picture is fine;
        // never posting is not. (One post either way — a second post to update
        // the same id would not re-alert, so Pebble would keep showing the
        // text-only version anyway.)
        val ref = if (m.hasImage) m.mediaRef else null
        if (ref != null && ref.usable) {
            CoroutineScope(Dispatchers.IO).launch {
                val t0 = System.currentTimeMillis()
                // ONE budget covers both halves — waiting for the reference and
                // fetching the image. Timing them separately would let a slow
                // message stack 4s of waiting on top of 5s of downloading, and a
                // notification that lands 9 seconds late is its own bug.
                val pic = withTimeoutOrNull(NOTIF_IMAGE_TIMEOUT_MS) {
                    // If this stage had no downloadable reference, give the later
                    // stage a moment to bring one; otherwise we'd notify with the
                    // preview thumbnail and it renders as a blur.
                    val best = if (ref.mediaId.isEmpty()) (awaitMediaRef(msgId, convoId, ref) ?: ref) else ref
                    NotificationImages.bitmapFor(best, ownerServiceId, ctx)
                }
                val took = System.currentTimeMillis() - t0
                if (pic == null) {
                    // Distinguish "timed out" from "returned nothing" — they have
                    // completely different fixes and both used to look identical
                    // in the log (a cancelled coroutine logs nothing at all).
                    if (took >= NOTIF_IMAGE_TIMEOUT_MS)
                        LogStore.w(TAG, "Notification image TIMED OUT after ${took}ms for $msgId — posting text-only")
                    else
                        LogStore.i(TAG, "Notification image unavailable (${took}ms) for $msgId — posting text-only")
                } else {
                    LogStore.i(TAG, "Notification image ready in ${took}ms (${pic.width}x${pic.height}) for $msgId")
                }
                Notifier.postNewMessage(ctx, convoId, sender, body, ownerServiceId, msgId, groupName, pic)
                mediaRefs.remove(msgId)
            }
        } else if (LinkPictures.has(body)) {
            // Step 109: a link with a picture behind it (an X / Reddit / Imgur /
            // Instagram / Facebook post, a YouTube video, a GIF picker's link, a
            // picture file) carries that picture too, looked up as the watch's
            // chat would. Dan: a late notification with its picture beats a quick
            // one without, so this waits up to LINK_IMAGE_TIMEOUT_MS.
            CoroutineScope(Dispatchers.IO).launch {
                val t0 = System.currentTimeMillis()
                val pic = try {
                    withTimeoutOrNull(LINK_IMAGE_TIMEOUT_MS) {
                        LinkPictures.forText(ctx, body, LINK_IMAGE_TIMEOUT_MS - 1000L)
                    }
                } catch (e: Throwable) {
                    LogStore.w(TAG, "Link picture failed: ${e.javaClass.simpleName}")
                    null
                }
                val took = System.currentTimeMillis() - t0
                if (pic == null) LogStore.i(TAG, "Link picture unavailable (${took}ms) for $msgId: posting text-only")
                else LogStore.i(TAG, "Link picture ready in ${took}ms (${pic.width}x${pic.height}) for $msgId")
                Notifier.postNewMessage(ctx, convoId, sender, body, ownerServiceId, msgId, groupName, pic)
            }
        } else {
            Notifier.postNewMessage(ctx, convoId, sender, body, ownerServiceId, msgId, groupName)
        }
    }

    /**
     * The force-open [routeIncoming] chose, offered to MirrorMap Dash as a message card
     * first. Off the calling thread: Dash's answer takes up to
     * [MapCardRules.SHOW_TIMEOUT_MS].
     *  - shown / queued: the card is up on the map app (or will be). Done.
     *  - not_shown: a map app is on screen but can't show cards (an older one, or a watch
     *    without them): the Pebble notification, which shows over it without closing it.
     *  - anything else (no map app on screen, refused, failed, no answer): force-open
     *    exactly as before.
     * Muted and silenced messages never get here (routeIncoming returned for them).
     */
    private fun offerCard(ctx: android.content.Context, m: NewMsg) {
        val convoId = m.convoId
        val ownerServiceId = m.serviceId
        // This may still become a force-open, so the convo's debounced repaint is held
        // off from now, as forceOpenWatch does (armed before the coroutine; see there),
        // over the whole exchange. A force-open re-arms it for itself; otherwise only
        // this window is lifted when Dash has answered.
        val quiet = System.currentTimeMillis() + MapCardRules.PHOTO_WAIT_MS + MapCardRules.SHOW_TIMEOUT_MS +
            FORCE_OPEN_QUIET_MS
        Mirror.forceOpenQuietUntil[convoId] = quiet
        val token = MapCard.tokens.add(convoId, ownerServiceId, m.msgId)
        // The card shows who it's from; with no name, the network's.
        val name = m.sender.ifBlank { ServiceRegistry.byId(ctx, ownerServiceId)?.displayName.orEmpty() }
        // The watch buzzes for a card as for the force-open it replaces: that always
        // buzzes once routeIncoming gets this far (the watch itself skips it in Quiet
        // Time), so nothing here turns it off.
        val buzz = true
        LogStore.i(TAG, "routeIncoming: card ${Pii.num(token)} offered to Dash (owner=$ownerServiceId, img=${m.hasImage})")
        // This message's arrival, taken now: the chat may get a newer one before Dash answers.
        val arrival = Diag.arrival(convoId)
        CoroutineScope(Dispatchers.IO).launch {
            val result = try {
                // The sender's photo, as the watch's chat list shows it (none: the card without).
                val photo = MapCard.photo(ctx, convoId, ownerServiceId)
                MapCard.show(ctx, token, name, m.body, MapCardRules.colorFor(ownerServiceId), buzz, photo)
            } catch (e: Exception) {
                LogStore.w(TAG, "Card ${Pii.num(token)} failed: ${e.javaClass.simpleName}")
                MapCardRules.RESULT_FAILED
            }
            // A card that's up has delivered the message: a later open from its tap, and
            // the thread push after it, don't count the wait for the tap as delivery time.
            val shown = MapCardRules.actionFor(result) == MapCardRules.Action.DONE
            Diag.event("forward", *MapCardRules.forwardEvent(ownerServiceId,
                Diag.sinceArrival(arrival, "card", settle = shown), result, MapCard.tokens.get(token)?.app),
                worthy = true)
            when (MapCardRules.actionFor(result)) {
                MapCardRules.Action.DONE -> { liftQuiet(convoId, quiet); settle(m, Took.SENT) }
                MapCardRules.Action.NOTIFY -> {
                    liftQuiet(convoId, quiet)
                    LogStore.i(TAG, "Card ${Pii.num(token)} not shown: pebble notification instead")
                    postNotification(ctx, m)
                    settle(m, Took.SENT)
                }
                MapCardRules.Action.FORCE_OPEN -> {
                    LogStore.i(TAG, "Card ${Pii.num(token)}: ${MapCardRules.logWord(result)}, force-open instead")
                    forceOpenFor(m)
                }
            }
        }
    }

    /** Lifts the repaint hold [offerCard] armed, unless a force-open has re-armed it since. */
    private fun liftQuiet(convoId: String, armed: Long) {
        val m = Mirror.forceOpenQuietUntil
        synchronized(m) { if (m[convoId] == armed) m[convoId] = 0L }
    }

    /**
     * A message card on a map app was tapped (MapCard, Dash's "opened"): open that chat
     * in the MirrorMsg watchapp as a force-open does, on the chat view. With the map app
     * known ([app]), Back from that chat brings it back (MapCard.onThreadClosed).
     */
    fun openFromCard(convoId: String, ownerServiceId: String, app: String?, msgId: String = "") {
        // A watch that opens a card's own message (IMGCAP_CARD_OPEN) gets its enhanced view;
        // an older watch, or a card without its message's id, the chat as before.
        val exact = msgId.isNotEmpty() && (Mirror.watchCaps and Schema.IMGCAP_CARD_OPEN) != 0
        LogStore.i(TAG, "Card opened: opening the ${if (exact) "message" else "chat"} on the watch (owner=$ownerServiceId, from=${app ?: "?"})")
        if (exact) forceOpenWatch(convoId, Schema.VIEW_ENHANCED, ownerServiceId, openMsg = OpenMsg(msgId), fromCard = true)
        else forceOpenWatch(convoId, Schema.VIEW_CHAT, ownerServiceId, fromCard = true)
        if (app != null) MapCard.markReturn(convoId, app)
    }

    // Serializes IAN sequences. A burst of notify-worthy messages fires one
    // forceOpenWatch each (repeatable IANs are intended); without serialization
    // their list-stream + thread-push sequences would interleave on the wire.
    private val forceOpenMutex = Mutex()
    // Chats with a force-open under way (queued on the mutex or running), and the
    // force-opens asked for each while it was (the newest one's view and message).
    // A burst of messages in one chat rides on the force-open under way instead of
    // queueing a full list + thread sequence each. Both guarded by forceOpenBusy.
    private class ForceOpenAgain(val openView: Int, val openMsg: OpenMsg?, val forMsg: Boolean)
    private val forceOpenBusy = HashSet<String>()
    private val forceOpenAgain = HashMap<String, ForceOpenAgain>()
    // The new messages each chat's force-open is for, the ones that rode on it included,
    // until it has taken them on (then it says what became of them: settle).
    private val forceOpenMsgs = HashMap<String, ArrayList<NewMsg>>()
    // How long the debounced live repaint stays suppressed while an IAN sequence
    // is in flight (safety ceiling — it's cleared early the moment the ENHANCED
    // push has gone out). Covers the watchapp-launch delay + account switch +
    // list stream + thread push with margin.
    private const val FORCE_OPEN_QUIET_MS = 6000L
    // How long a watchapp that was closed gets to start before a force-open's list and
    // thread go to it.
    private const val LAUNCH_SETTLE_MS = 1200L
    // How long a notification will wait on its picture before going out without
    // one. Inline images return almost immediately; a downloaded one is a network
    // round-trip, and past a few seconds a late notification is worse than a
    // picture-less one.
    // Total budget for producing a notification picture: waiting for the media
    // reference to arrive PLUS downloading and decoding it. Past this the
    // notification goes out text-only — late is worse than plain.
    // Step 109 (Dan): a late notification with its picture beats a quick one
    // without, so the budget is 15 s (was 7 s).
    private const val NOTIF_IMAGE_TIMEOUT_MS = 15000L
    // The same for a picture found behind a link (a post looked up first, then its
    // picture downloaded).
    private const val LINK_IMAGE_TIMEOUT_MS = 15000L
    // How long a picture notification waits for the media reference to show up.
    // RCS delivers an image message in stages: the stage that triggers the
    // notification carries only a preview (measured: a 275x246 photo arrives as a
    // 69x62 inline thumbnail with NO mediaID field at all), and the downloadable
    // reference appears on a later stage. Posting immediately means posting a
    // blur, so we wait — briefly — for the real reference.
    private const val MEDIA_REF_WAIT_MS = 3000L
    private const val MEDIA_REF_POLL_MS = 400L   // each poll reads the store file

    /** Best media reference seen for a message id, recorded as stages arrive.
     *  Bounded: image messages are rare relative to text, and entries are dropped
     *  once used or when the map grows past a sane ceiling. */
    private val mediaRefs = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, NotificationImages.Ref>(16, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NotificationImages.Ref>?) = size > 64
        })

    /** Record a downloadable reference for [msgId] if this stage has one. Called
     *  for EVERY live message stage, so whichever stage carries the id wins. */
    private fun rememberMediaRef(msgId: String, m: JSONObject) {
        if (msgId.isEmpty()) return
        val ref = NotificationImages.refFor(m) ?: return
        if (ref.mediaId.isEmpty()) return          // preview-only stage: nothing to record
        val prev = mediaRefs[msgId]
        if (prev == null || prev.mediaId.isEmpty()) {
            mediaRefs[msgId] = ref
            LogStore.i(TAG, "Media reference arrived for $msgId")
        }
    }

    /**
     * Wait briefly for a downloadable media reference for [msgId], checking BOTH
     * places one can appear:
     *
     *  - the live-stage map, for sources that deliver the reference on a later
     *    MESSAGE event, and
     *  - MessageStore, which is where Google Messages actually puts it. Verified
     *    from logs: the notification-triggering stage carries no id field at all
     *    (only a preview thumbnail), no later live event brings one either, and
     *    yet the thread parser reads a 62-character mediaID from the store moments
     *    afterwards. MessageStore.merge treats gaining a mediaID as a "richer"
     *    version of the same message, so the id lands there when the fuller copy
     *    arrives — via a path that never passes through this router.
     *
     * Returns the original preview-only ref if nothing shows up in time; a small
     * picture beats none.
     */
    private suspend fun awaitMediaRef(msgId: String, convoId: String,
                                      fallback: NotificationImages.Ref?): NotificationImages.Ref? {
        if (msgId.isEmpty()) return fallback
        val ctx = Mirror.appContext
        val started = System.currentTimeMillis()
        val deadline = started + MEDIA_REF_WAIT_MS
        while (true) {
            mediaRefs[msgId]?.let {
                LogStore.i(TAG, "Media reference for $msgId from live stage after ${System.currentTimeMillis() - started}ms")
                return it
            }
            if (ctx != null) {
                storeRefFor(ctx, convoId, msgId)?.let {
                    LogStore.i(TAG, "Media reference for $msgId from MessageStore after ${System.currentTimeMillis() - started}ms")
                    return it
                }
            }
            if (System.currentTimeMillis() >= deadline) break
            delay(MEDIA_REF_POLL_MS)
        }
        LogStore.i(TAG, "No media reference for $msgId within ${MEDIA_REF_WAIT_MS}ms — using preview")
        return fallback
    }

    /** The stored copy of [msgId], if it has gained a downloadable reference. */
    private fun storeRefFor(ctx: android.content.Context, convoId: String, msgId: String): NotificationImages.Ref? {
        return try {
            val arr = MessageStore.load(ctx, convoId)
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val id = m.optString("messageID").ifEmpty {
                    m.optJSONObject("anotherMessageID")?.optString("messageID") ?: ""
                }
                if (id != msgId) continue
                val ref = NotificationImages.refFor(m)
                return if (ref != null && ref.mediaId.isNotEmpty()) ref else null
            }
            null
        } catch (e: Throwable) {
            LogStore.w(TAG, "MessageStore lookup failed for $msgId: ${Pii.err(e.message)}")
            null
        }
    }

    /**
     * Deliver an IAN: open the watchapp (if closed), landing on the given view.
     * ownerServiceId is the account that OWNS this convo — the force-open switches
     * the watch's active account to it (so the rail + list + image serving all
     * agree), then pushes the thread. This is the multi-account IAN contract: an
     * in-app notification makes its owning account active, always.
     *
     * The convo's debounced live repaint is suppressed for the duration
     * (Mirror.forceOpenQuietUntil): it used to fire ~400ms in, BEFORE this
     * sequence's ENHANCED push — a VIEW_CHAT fresh push that consumed the watch's
     * new-message delta (killing the scrolled-up hold) and overwrote its thread
     * token (turning a should-be IAN into a same-chat quiet buzz). The ENHANCED
     * push streams the full thread itself, so nothing is lost by skipping it.
     */
    private fun forceOpenWatch(convoId: String, openView: Int = Schema.VIEW_CHAT,
                               ownerServiceId: String = Mirror.activeServiceId,
                               openMsg: OpenMsg? = null, fromCard: Boolean = false,
                               again: KeptForceOpen.Kept? = null, forMsg: NewMsg? = null) {
        val ctx = Mirror.appContext ?: return
        val isLate = forMsg?.late != null
        // The open this one runs again for (onWatchAppOpened): a close after it counts.
        val closesAtOpen = Mirror.watchCloses
        // Another chat taking the screen ends a "back to the map" return (MapCard).
        MapCard.onForceOpen(convoId)
        // Arm the repaint suppression BEFORE launching the coroutine, so a repaint
        // debounce started by this same message can't slip through the gap. A force-open
        // for a chat that has one under way rides on it (a burst of messages in one
        // chat): that one sends its newest span again when it's done, only if needed.
        val rides = synchronized(forceOpenBusy) {
            Mirror.forceOpenQuietUntil[convoId] = System.currentTimeMillis() + FORCE_OPEN_QUIET_MS
            if (forMsg != null) forceOpenMsgs.getOrPut(convoId) { ArrayList() }.add(forMsg)
            if (forceOpenBusy.add(convoId)) false
            else { forceOpenAgain[convoId] = ForceOpenAgain(openView, openMsg, forMsg != null); true }
        }
        if (rides) {
            LogStore.i(TAG, "forceOpenWatch: one for convo $convoId is under way; this one rides on it (view=$openView)")
            Diag.event("forward", "svc" to ownerServiceId, "via" to "coalesced",
                "ms" to Diag.sinceArrival(convoId, "coalesced"), worthy = true)
            return
        }
        val ticket = again?.ticket ?: keptForceOpen.start()
        Mirror.forceOpensUnderWay.incrementAndGet()
        val opening = Mirror.OpeningFor(ownerServiceId, convoId)
        // This one's watchapp is open already: its list is about to go (onAppOpened).
        if (again != null) Mirror.openingFor = opening
        CoroutineScope(Dispatchers.IO).launch {
            var released = false
            // The new messages the pass under way is for, and whether it found a watch.
            var msgs = emptyList<NewMsg>()
            var noWatch = false
            fun settleMsgs() {
                val how = if (noWatch) Took.NO_WATCH else Took.SENT
                val these = msgs
                msgs = emptyList()
                for (m in these) settle(m, how)
            }
            try {
                forceOpenMutex.withLock {
                    Mirror.openingFor = opening
                    var view = openView
                    var one = openMsg
                    var closes = if (again != null) closesAtOpen else Mirror.watchCloses
                    msgs = synchronized(forceOpenBusy) { forceOpenMsgs.remove(convoId).orEmpty() }
                    if (again != null) resumeSequence(again, closes)
                    else noWatch = !forceOpenSequence(ctx, convoId, view, ownerServiceId, one, closes, ticket, fromCard, isLate)
                    settleMsgs()
                    while (true) {
                        // Force-opens for this chat that came while that ran: one more
                        // pass for all of them, then done. Checked and released under
                        // the same lock that takes them, so none is left behind.
                        // With no watch connected there's no pass for a new message: it
                        // waits for the watch, as the one it rode on does.
                        val next = synchronized(forceOpenBusy) {
                            msgs = forceOpenMsgs.remove(convoId).orEmpty()
                            forceOpenAgain.remove(convoId)?.takeUnless { noWatch && it.forMsg } ?: run {
                                forceOpenBusy.remove(convoId)
                                // ENHANCED push is out (or failed) — lift the suppression
                                // so later stages of this message (image attach) repaint
                                // normally.
                                Mirror.forceOpenQuietUntil[convoId] = 0L
                                released = true
                                null
                            }
                        } ?: break
                        noWatch = false
                        val always = next.openMsg != null || next.openView != view
                        view = next.openView
                        one = next.openMsg
                        val svc = PebbleListenerService.instance
                        val closesNow = Mirror.watchCloses
                        if (Mirror.watchAppOpen) {
                            closes = closesNow   // it's for this open: only a close after it counts
                            svc?.pushForceOpenAgain(convoId, view, ownerServiceId, one, always, closes, ticket)
                        } else if (always || svc?.threadChangedSinceSent(convoId) != false) {
                            // Closed since, with something it hasn't had: open it again,
                            // as a force-open of its own would have.
                            closes = Mirror.watchCloses
                            noWatch = !forceOpenSequence(ctx, convoId, view, ownerServiceId, one, closes, ticket)
                        } else {
                            LogStore.i(TAG, "forceOpenWatch: watchapp closed, and convo $convoId was sent with its newest messages; not reopened")
                        }
                        settleMsgs()
                    }
                    settleMsgs()   // the ones that got no pass of their own
                }
            } catch (e: Exception) {
                LogStore.e(TAG, "forceOpenWatch failed", e)
                Diag.event("forward", "svc" to ownerServiceId, "via" to "ian", "ok" to false,
                    "err" to e.javaClass.simpleName, worthy = true)
            } finally {
                if (!released) {
                    synchronized(forceOpenBusy) {
                        forceOpenBusy.remove(convoId)
                        forceOpenAgain.remove(convoId)
                        msgs = msgs + forceOpenMsgs.remove(convoId).orEmpty()
                        Mirror.forceOpenQuietUntil[convoId] = 0L
                    }
                    settleMsgs()
                }
                Mirror.doneOpening(opening)
                Mirror.forceOpensUnderWay.decrementAndGet()
            }
        }
    }

    // The force-open whose watchapp closed before its message went, for the next open.
    internal val keptForceOpen = KeptForceOpen()

    /**
     * The watchapp opened. When it closed a moment ago under a force-open, before the
     * message went, that force-open runs again for this open (KeptForceOpen).
     */
    fun onWatchAppOpened() {
        missed.nudge()   // a watch is there
        val k = keptForceOpen.take() ?: return
        forceOpenWatch(k.convoId, k.openView, k.serviceId, k.openMsg, again = k)
    }

    /** A kept force-open on the app that has just opened: no launch, the same sequence. */
    private suspend fun resumeSequence(k: KeptForceOpen.Kept, closesAtOpen: Int) {
        val openView = k.openView
        LogStore.i(TAG, "forceOpenWatch: watchapp open again, convo ${k.convoId} goes to it now (view=$openView, owner=${k.serviceId})")
        // (Closed once more already: there's no open chat, and pushForceOpen says so.)
        if (Mirror.watchAppOpen) Mirror.currentOpenConvoId = k.convoId
        delay(LAUNCH_SETTLE_MS)
        val did = PebbleListenerService.instance?.pushForceOpen(k.convoId, openView, k.serviceId, k.openMsg,
            closesAtOpen, ticket = k.ticket) ?: ForceOpenResult.NO_SERVICE
        forwarded(k.convoId, k.serviceId, did, "from" to "reopen")
    }

    /**
     * The `forward via=ian` event: what the force-open did. The arrival's time goes with
     * the one that sent something; a dropped one leaves it for the next. [launchErr]: the
     * watchapp never opened for it (WatchLaunch), so nothing sent got there.
     */
    private fun forwarded(convoId: String, ownerServiceId: String, did: ForceOpenResult, vararg more: Pair<String, Any?>,
                          launchErr: String? = null) {
        val err = launchErr ?: did.err
        val how: Pair<String, Any?> = if (err == null) "ms" to Diag.sinceArrival(convoId, "ian") else "err" to err
        Diag.event("forward", "svc" to ownerServiceId, "via" to "ian",
            "ok" to (err == null), how, *more, worthy = true)
    }

    /**
     * One force-open: launch the watchapp (if closed), then the service's IAN sequence.
     * False when no watch was connected to take it. [isLate]: for a message that waited
     * for the watch (MissedMessages).
     */
    private suspend fun forceOpenSequence(ctx: android.content.Context, convoId: String, openView: Int,
                                          ownerServiceId: String, openMsg: OpenMsg?, closesAtLaunch: Int,
                                          ticket: Int, fromCard: Boolean = false, isLate: Boolean = false): Boolean {
        // A card's tap, or a missed message: the reviewer tells them from a force-open for
        // one that just came in.
        val from = when {
            fromCard -> arrayOf<Pair<String, Any?>>("from" to "card")
            isLate -> arrayOf<Pair<String, Any?>>("from" to "missed")
            else -> emptyArray()
        }
        val sender = Mirror.sender(ctx)
        // Open in this very chat already: the thread can go before the list.
        val sameChat = Mirror.watchAppOpen && Mirror.currentOpenConvoId == convoId
        Mirror.currentOpenConvoId = convoId
        // Read before wasOpen, so an open landing between the two isn't missed.
        val opens = Mirror.watchOpens
        val wasOpen = Mirror.watchAppOpen
        keptForceOpen.forget()   // the open this launch brings gets this one's message
        WatchOpens.phoneAsked()
        // On at the call's answer or at the watchapp's own open, whichever comes first:
        // an answer lost on the way back holds the call for 10 s with the app long open.
        // A launch that times out with the watchapp still closed is asked for once more.
        var asks = 1
        val launch = WatchLaunch.open(Mirror.watchOpensFlow, opens, wasOpen,
            late = { launched -> LogStore.i(TAG, "forceOpenWatch: the launch call answered after the watchapp opened -> $launched") },
            again = {
                asks++
                LogStore.w(TAG, "forceOpenWatch: the launch timed out and the watchapp isn't open; asking once more (convo $convoId)")
                // As for the first: the open counts as the phone's, and no repaint gets
                // ahead of the push (the first hold ended during the wait).
                WatchOpens.phoneAsked()
                Mirror.forceOpenQuietUntil[convoId] = System.currentTimeMillis() + FORCE_OPEN_QUIET_MS
            }) {
            sender.startAppOnTheWatch(Schema.WATCH_UUID, watches = null)
        }
        val launched = launch.word
        // Only when it was asked twice: the event of every other force-open stays as it was.
        val asked = if (asks > 1) arrayOf<Pair<String, Any?>>("asks" to asks) else emptyArray()
        LogStore.i(TAG, "forceOpenWatch startAppOnTheWatch -> $launched (view=$openView, owner=$ownerServiceId, wasOpen=$wasOpen)")
        // An empty answer means no connected watch took the launch (out of range,
        // Bluetooth off). The watchapp won't open and the service won't start (or it was
        // open when the watch went, and nothing reaches it now), so there is nothing to
        // wait for or push: say so and stop. The message is in the store; a new one goes
        // to the watch once it's back (settle).
        if (launch.err == WatchLaunch.NO_WATCH) {
            LogStore.w(TAG, "forceOpenWatch: no watch connected, convo $convoId not opened (view=$openView, owner=$ownerServiceId)")
            Diag.event("forward", "svc" to ownerServiceId, "via" to "ian",
                "ms" to Diag.sinceArrival(convoId, "ian"), "launched" to launched,
                "wasOpen" to wasOpen, "ok" to false, "err" to launch.err, *from, *asked, worthy = true)
            return false
        }
        // The launch handshake only needs real time when the watchapp was
        // closed; when it's already open a short settle keeps the IAN snappy.
        delay(if (wasOpen) 250L else LAUNCH_SETTLE_MS)
        // Hand the whole IAN sequence to the service: switch active account
        // to the owner, refresh that account's list + rail, then push the
        // enhanced frame carrying the convo's row index (KEY_PN_ROW).
        val did = PebbleListenerService.instance?.pushForceOpen(convoId, openView, ownerServiceId, openMsg,
            closesAtLaunch, threadFirst = sameChat, ticket = ticket) ?: ForceOpenResult.NO_SERVICE
        // No watch took the launch, and the watchapp hasn't opened since: the message
        // isn't on the watch, whatever was just sent. Say why.
        val launchErr = launch.err.takeIf { !wasOpen && Mirror.watchOpens == opens }
        if (launchErr != null) LogStore.w(TAG, "forceOpenWatch: the watchapp didn't open ($launched), convo $convoId not shown (view=$openView, owner=$ownerServiceId)")
        forwarded(convoId, ownerServiceId, did, "launched" to launched, "wasOpen" to wasOpen, *from, *asked, launchErr = launchErr)
        return true
    }

    private fun extractMessageText(m: JSONObject): String {
        val infos = m.optJSONArray("messageInfo") ?: return "New message"
        var text = ""
        var hasImage = false
        // Scan ALL parts (don't early-return): a message can carry both an image
        // and a text caption, and we want to show both.
        for (j in 0 until infos.length()) {
            val info = infos.getJSONObject(j)
            val c = info.optJSONObject("messageContent")?.optString("content") ?: ""
            if (c.isNotEmpty() && text.isEmpty()) text = c.take(120)
            if (info.optJSONObject("mediaContent") != null) hasImage = true
        }
        // First stage of an image hasn't attached the media yet but carries the
        // AUTO_DOWNLOADING status — still label it an image so notify mode shows
        // "[Image]" instead of "New message".
        if (!hasImage) {
            val status = m.optJSONObject("messageStatus")?.optString("status") ?: ""
            if (status == "INCOMING_AUTO_DOWNLOADING") hasImage = true
        }
        return when {
            // Image + caption: "[Image]" on its own line, caption beneath.
            hasImage && text.isNotEmpty() -> "[Image]\n$text"
            hasImage                      -> "[Image]"
            text.isNotEmpty()             -> text
            else                          -> "New message"
        }
    }
}
