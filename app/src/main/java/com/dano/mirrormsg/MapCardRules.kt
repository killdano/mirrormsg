package com.dano.mirrormsg

/**
 * Message card hand-off to MirrorMap Dash: the names, numbers and decisions of the
 * exchange. Plain Kotlin (no Android types) so the JVM unit tests cover it; [MapCard]
 * is the Android half (the bound service, the Messenger, the timeouts).
 *
 * When a new message would force-open the MirrorMsg watchapp, MirrorMsg first asks
 * Dash's bound service ([ACTION_MSG_CARD]) to show it as a small card inside the map
 * watchapp on screen. Dash answers with a [MSG_RESULT]; later it reports what the user
 * did with the card ([MSG_EVENT]). Only the sender's display name, the message text and
 * the sender's photo go to Dash, to be drawn on the card; chat ids stay here, behind a
 * token.
 */
object MapCardRules {
    const val ACTION_MSG_CARD = "com.mirrormap.dash.action.MSG_CARD"

    // Message.what
    const val MSG_SHOW = 1       // MirrorMsg -> Dash: show a card
    const val MSG_RESULT = 2     // Dash -> replyTo: the answer to a SHOW
    const val MSG_EVENT = 3      // Dash -> replyTo: what the user did with a card
    const val MSG_RETURN = 4     // MirrorMsg -> Dash: relaunch that map app
    const val MSG_RETURNED = 5   // Dash -> replyTo: the launch was handed on

    // Message.data fields
    const val KEY_TOKEN = "token"
    const val KEY_SENDER = "sender"
    const val KEY_TEXT = "text"
    const val KEY_COLOR = "color"
    const val KEY_BUZZ = "buzz"
    /** Optional: the sender's photo, [KEY_PHOTO_D] x [KEY_PHOTO_D] watch pixels ([Avatars.cardPixels]). */
    const val KEY_PHOTO = "photo"
    const val KEY_PHOTO_D = "photo_d"
    const val KEY_RESULT = "result"
    const val KEY_APP = "app"
    const val KEY_EVENT = "event"
    const val KEY_OK = "ok"

    // RESULT values (Dash's)
    const val RESULT_SHOWN = "shown"
    const val RESULT_QUEUED = "queued"
    const val RESULT_NOT_SHOWN = "not_shown"
    const val RESULT_NOT_OPEN = "not_open"
    const val RESULT_NOT_ALLOWED = "not_allowed"
    const val RESULT_BAD_REQUEST = "bad_request"
    const val RESULT_FAILED = "failed"
    // MirrorMsg's own, never sent by Dash: no answer in time, or no service to ask.
    const val RESULT_TIMEOUT = "timeout"
    const val RESULT_UNAVAILABLE = "unavailable"

    // EVENT values
    const val EVENT_OPENED = "opened"
    const val EVENT_DISMISSED = "dismissed"
    const val EVENT_TIMEOUT = "timeout"
    const val EVENT_DROPPED = "dropped"

    // The map apps a card can be on.
    const val APP_MIRRORMAP = "mirrormap"
    const val APP_MIRRORMOV = "mirrormov"

    /** The whole SHOW exchange: bind, send, Dash's own wait for the watch (up to 3 s). */
    const val SHOW_TIMEOUT_MS = 5500L
    /** The RETURN exchange: bind, send, Dash hands the launch to the Pebble app. */
    const val RETURN_TIMEOUT_MS = 4000L
    /** A "back to the map when this chat closes" mark lasts this long. */
    const val MARK_TTL_MS = 30L * 60 * 1000
    /** Tokens remembered, so an event for an older card still finds its chat. */
    const val MAX_TOKENS = 8
    // A card's "opened" again within this is a repeat, not a second tap (CardTokens.open).
    const val REOPEN_MS = 5_000L
    /** The sender's photo on the card: its size on the watch, in px. */
    const val PHOTO_PX = 41
    /**
     * How long a card waits for a photo that isn't on the phone yet (fetched as the chat
     * list's photos are); without it by then, the card goes without, and the fetch carries
     * on for the next one.
     */
    const val PHOTO_WAIT_MS = 1500L
    /** Characters handed to Dash at most (it clips to the watch's bytes itself). */
    const val SENDER_MAX_CHARS = 64
    const val TEXT_MAX_CHARS = 400

    /** What MirrorMsg does after Dash's answer to a SHOW. */
    enum class Action {
        /** The card is up, or will be: nothing more. */
        DONE,
        /** The map app is on screen but can't show cards: the Pebble notification instead. */
        NOTIFY,
        /** Anything else (no map app, refused, failed, no answer): force-open as before. */
        FORCE_OPEN,
    }

    fun actionFor(result: String?): Action = when (result) {
        RESULT_SHOWN, RESULT_QUEUED -> Action.DONE
        RESULT_NOT_SHOWN -> Action.NOTIFY
        else -> Action.FORCE_OPEN
    }

    /**
     * Every result, event and map-app word, for the diagnostic logs' word list: they
     * reach log lines and events as values, so the build's scan of log literals
     * doesn't see them, and they'd be shaped.
     */
    val WORDS: List<String> = listOf(
        RESULT_SHOWN, RESULT_QUEUED, RESULT_NOT_SHOWN, RESULT_NOT_OPEN, RESULT_NOT_ALLOWED,
        RESULT_BAD_REQUEST, RESULT_FAILED, RESULT_TIMEOUT, RESULT_UNAVAILABLE,
        EVENT_OPENED, EVENT_DISMISSED, EVENT_TIMEOUT, EVENT_DROPPED,
        APP_MIRRORMAP, APP_MIRRORMOV,
    )

    /**
     * The diagnostic `forward` event for Dash's answer to a card ([result]): `via=card`,
     * [ms] since the message arrived (-1 unknown), `ok` when the card is up or will be,
     * the answer as a word, `err` with it when not ok, and the map app [host] when Dash
     * named one. Then [MapCard]'s fallback (the notification or the force-open) reports
     * its own `forward`.
     */
    fun forwardEvent(svc: String, ms: Long, result: String?, host: String?): Array<Pair<String, Any?>> {
        val ok = actionFor(result) == Action.DONE
        val word = logWord(result)
        val f = arrayListOf<Pair<String, Any?>>("svc" to svc, "via" to "card", "ms" to ms, "ok" to ok, "result" to word)
        if (!ok) f += "err" to word
        if (validApp(host)) f += "host" to host
        return f.toTypedArray()
    }

    /** One of the map apps a card can be on (the only values RETURN may name). */
    fun validApp(app: String?): Boolean = app == APP_MIRRORMAP || app == APP_MIRRORMOV

    /** A value from Dash fit for a log line: a short lowercase word, else "?". */
    fun logWord(s: String?): String =
        s?.takeIf { it.isNotEmpty() && it.length <= 16 && it.all { c -> c in 'a'..'z' || c == '_' } } ?: "?"

    /** [s] cut to [max] characters, never splitting a surrogate pair. */
    fun clip(s: String, max: Int): String {
        if (s.length <= max) return s
        var end = max
        if (end > 0 && Character.isHighSurrogate(s[end - 1])) end--
        return s.substring(0, end)
    }

    /**
     * The card's colour for a network (its ServiceRegistry id), as a GColor8 argb byte
     * (0b11rrggbb, 2 bits per channel), or 0 for any other network: the watch then
     * draws its default, Vivid Violet. The watch fills the whole card with it and
     * picks white or black text, whichever reads better on it (black on Malachite,
     * Vivid Cerulean, Baby Blue Eyes and Brilliant Rose). Each colour is the one
     * nearest the network's own that still reads well on the watch. Native and Beeper
     * paths to one network share its colour. X is 0xC0 (black), never 0x00, which
     * means "none".
     */
    fun colorFor(serviceId: String?): Int = when (serviceId) {
        "google" -> 0xE3                         // VividViolet, white text
        "facebook", "fbmessenger" -> 0xC2        // DukeBlue, white text
        "whatsapp", "wabeeper" -> 0xCD           // Malachite, black text
        "tgnative", "tgbeeper" -> 0xCB           // VividCerulean, black text
        "discord", "dcbeeper" -> 0xEB            // BabyBlueEyes, black text
        "signalnative", "signal" -> 0xC3         // Blue, white text
        "instagram", "igbeeper" -> 0xF6          // BrilliantRose, black text
        "xnative", "x" -> 0xC0                   // Black, white text
        else -> 0
    }
}

/**
 * The last [max] cards' tokens and the chat each one stands for, so an event from Dash
 * (which knows only the token) finds its chat. Tokens are positive and count up; past
 * Int.MAX_VALUE they start again at 1. Thread-safe.
 */
class CardTokens(private val max: Int = MapCardRules.MAX_TOKENS, start: Int = 0) {
    class Entry(val convoId: String, val ownerServiceId: String, val msgId: String = "") {
        /** The map app Dash said the card went to (from its RESULT), if it said. */
        @Volatile var app: String? = null
        /** When the card was last opened, [MapCardRules.REOPEN_MS] apart (guarded by the table's lock; 0 never). */
        var openedAt: Long = 0
        // The chat id never in a log line.
        override fun toString(): String = "Entry(owner=$ownerServiceId, app=$app)"
    }

    private var last = start
    private val entries = LinkedHashMap<Int, Entry>()

    /** A new token for a card about message [msgId] of [convoId] of [ownerServiceId]. */
    @Synchronized fun add(convoId: String, ownerServiceId: String, msgId: String = ""): Int {
        last = if (last <= 0 || last == Int.MAX_VALUE) 1 else last + 1
        entries.remove(last)
        entries[last] = Entry(convoId, ownerServiceId, msgId)
        while (entries.size > max) entries.remove(entries.keys.first())
        return last
    }

    @Synchronized fun get(token: Int): Entry? = if (token > 0) entries[token] else null

    /**
     * [token]'s entry when its card is opened at [nowMs] (a monotonic clock); null when
     * unknown, or when it was opened less than [MapCardRules.REOPEN_MS] before: a repeated
     * "opened" must not open the chat twice, but a card brought back on the watch and
     * tapped again opens it again.
     */
    @Synchronized fun open(token: Int, nowMs: Long): Entry? {
        val e = get(token) ?: return null
        if (e.openedAt != 0L && nowMs - e.openedAt < MapCardRules.REOPEN_MS) return null
        e.openedAt = if (nowMs == 0L) 1L else nowMs
        return e
    }

    @Synchronized fun size(): Int = entries.size
}

/**
 * "Back to [app] when chat [convoId] closes": set when the chat is opened from a card,
 * for [MapCardRules.MARK_TTL_MS]. Times are a monotonic clock's milliseconds.
 */
class ReturnMark(val convoId: String, val app: String, val atMs: Long) {
    fun liveAt(now: Long): Boolean = now >= atMs && now - atMs < MapCardRules.MARK_TTL_MS
    override fun toString(): String = "ReturnMark(app=$app)"
}

/** The one mark there can be. Thread-safe. */
class ReturnMarkSlot {
    private var mark: ReturnMark? = null

    @Synchronized fun set(m: ReturnMark) { mark = m }

    @Synchronized fun peek(): ReturnMark? = mark

    /**
     * The mark, cleared, when the chat that just closed ([closedConvoId], the chat the
     * phone had open) is the marked one and the mark hasn't expired; else null (an
     * expired mark is dropped too).
     */
    @Synchronized fun take(closedConvoId: String?, now: Long): ReturnMark? {
        val m = mark ?: return null
        if (!m.liveAt(now)) { mark = null; return null }
        if (closedConvoId == null || closedConvoId != m.convoId) return null
        mark = null
        return m
    }

    /** Clears the mark, returning what it was. */
    @Synchronized fun clear(): ReturnMark? { val m = mark; mark = null; return m }

    /** Clears the mark unless it is for [convoId] (another chat took the screen). */
    @Synchronized fun clearUnless(convoId: String): ReturnMark? {
        val m = mark ?: return null
        if (m.convoId == convoId) return null
        mark = null
        return m
    }
}
