package com.dano.mirrormsg

/**
 * Tags private values at the log line that writes them, so whatever sends a
 * log off the phone (a bug report, the diagnostic logs) can shape or remove
 * them by kind instead of guessing from the text.
 *
 * A tagged value is wrapped in two private-use characters with a one-letter
 * kind after the opener: the format of mirrorapps-kit's `PiiTags`, copied
 * here because release builds don't have the kit. The markers stay in the
 * log on the phone; the log viewer, its Share button and logcat show the
 * values without them ([strip]).
 *
 * Tag every name, every message text and every error text a log line
 * includes. `LogAuditTest` fails the build when a log line includes a value
 * that's neither tagged nor one of its reviewed safe kinds (counts, lengths,
 * ids, true/false, network ids).
 *
 * What leaves the phone (feedback module, test builds only): names become
 * `[Name len=5]`, message text its shape (`Xxxx xx 9`), error text the app's
 * own words with everything else shaped (Redacted: a placeholder), links
 * their known host or a placeholder.
 */
object Pii {
    const val OPEN = ''
    const val CLOSE = ''

    /** A contact, sender, chat, group or account name (kit: `PiiTags.KIND_NAME`). */
    const val KIND_NAME = 'C'

    /** Message text: notifications, conversations, replies, drafts (`PiiTags.KIND_MESSAGE`). */
    const val KIND_MESSAGE = 'M'

    /** A link (`PiiTags.KIND_URL`). */
    const val KIND_URL = 'U'

    /**
     * Error or bridge text: exception messages and what the network bridges
     * report. It can repeat content (a JSON parse error repeats its input).
     */
    const val KIND_ERROR = 'E'

    /** A name. */
    fun name(value: Any?): String = wrap(KIND_NAME, value)

    /** Message text, or anything that carries it (a message's JSON). */
    fun msg(value: Any?): String = wrap(KIND_MESSAGE, value)

    /** A link. */
    fun url(value: Any?): String = wrap(KIND_URL, value)

    /** Error or bridge text. */
    fun err(value: Any?): String = wrap(KIND_ERROR, value)

    /** An exception's message, tagged; null when there's none. */
    fun err(t: Throwable?): String = wrap(KIND_ERROR, t?.message)

    /**
     * A number, as itself: not private, and the compiler checks it's a number.
     * For a logged value whose name doesn't say it's a count, size or time.
     */
    fun num(value: Number?): String = value.toString()

    /** A true/false, as itself (see [num]). */
    fun bool(value: Boolean?): String = value.toString()

    /** Wraps [value] with [kind]. `null` stays the plain text "null". */
    fun wrap(kind: Char, value: Any?): String {
        if (value == null) return "null"
        val s = value.toString()
        val clean = if (s.indexOf(OPEN) >= 0 || s.indexOf(CLOSE) >= 0) {
            s.replace(OPEN.toString(), "").replace(CLOSE.toString(), "")
        } else s
        return "$OPEN$kind$clean$CLOSE"
    }

    /** Removes the markers and keeps the values. For display on the phone only. */
    fun strip(text: String): String {
        if (text.indexOf(OPEN) < 0 && text.indexOf(CLOSE) < 0) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            when (val c = text[i]) {
                OPEN -> i += 2
                CLOSE -> i += 1
                else -> {
                    out.append(c)
                    i += 1
                }
            }
        }
        return out.toString()
    }
}
