package com.dano.mirrormsg.feedback

import com.mirrorapps.kit.privacy.ShapeFilter

/**
 * The last check before a MirrorMsg log line leaves the phone, in a bug
 * report or in the diagnostic logs. Pure Kotlin, unit-tested in
 * `MsgLogFilterTest`.
 *
 * Tagged values (the app's `Pii`) go by kind:
 * - names: `[Name len=5]`;
 * - message text: its shape, `[shape "Xxx xxx" len=7]`;
 * - error and bridge text: [full]: the word check below; Redacted:
 *   `[error len=42]`;
 * - links: [full]: `https://host/…` for a network's own hosts, else
 *   `[link]`; Redacted: `[link]`;
 * - anything else: its shape.
 *
 * Untagged text gets the word check: every word that isn't one of the app's
 * own log words ([words]) becomes its shape (letters `x`/`X`, digits `9`).
 * Short numbers (counts, times), a short number with its unit or label
 * attached (`45ms`, `1512B`, `200x228`, `y12`), package and class names
 * under a known root (`com.`, `java.`, ...), the networks' own host names
 * and error class names stay; any other dotted word (`first.last`,
 * `example.org`) becomes its shape. Access codes become `[code]`, emails
 * `[email]`, links as above.
 * Redacted also turns ids (a word with a digit in it) into `[id]`.
 * Emoji and other non-ASCII symbols become their shapes too.
 *
 * So even a line nobody tagged can't carry a message: "see you there" leaves
 * the phone as "xxx xxx xxxxx", whatever the log line around it.
 */
object MsgLogFilter {

    const val OPEN = ''
    const val CLOSE = ''

    const val KIND_NAME = 'C'
    const val KIND_MESSAGE = 'M'
    const val KIND_URL = 'U'
    const val KIND_ERROR = 'E'

    /**
     * Words of the filter's own output and of the app's scrubbing
     * (`[phone]`, `[12 chars]`), which a second pass must leave alone.
     */
    val BUILT_IN: Set<String> = setOf(
        "name", "len", "shape", "error", "link", "code", "email", "id", "phone", "jid",
        "user", "token", "chars", "bearer", "null", "true", "false",
    )

    /** One log line, filtered. [words] are lowercase. Never throws. */
    fun line(line: String, full: Boolean, words: Set<String>): String = try {
        filter(line, full, words)
    } catch (_: Throwable) {
        "[line dropped: ${line.length} chars]"
    }

    private fun filter(line: String, full: Boolean, words: Set<String>): String {
        if (line.isEmpty()) return line
        val out = StringBuilder(line.length + 16)
        var i = 0
        var plainStart = 0
        while (i < line.length) {
            val c = line[i]
            if (c != OPEN && c != CLOSE) {
                i++
                continue
            }
            if (i > plainStart) out.append(untagged(line.substring(plainStart, i), full, words))
            if (c == CLOSE) {
                // A stray closer: dropped.
                i++
                plainStart = i
                continue
            }
            val kind = if (i + 1 < line.length) line[i + 1] else ' '
            // A tag whose closer never arrived runs to the end of the line.
            val close = line.indexOf(CLOSE, i + 2).let { if (it < 0) line.length else it }
            val value = if (i + 2 <= close) line.substring(i + 2, close).replace(OPEN.toString(), "") else ""
            out.append(tagged(kind, value, full, words))
            i = close + 1
            plainStart = i
        }
        if (plainStart < line.length) out.append(untagged(line.substring(plainStart), full, words))
        return out.toString()
    }

    private fun tagged(kind: Char, value: String, full: Boolean, words: Set<String>): String = when (kind) {
        KIND_NAME -> "[Name len=${ShapeFilter.length(value)}]"
        KIND_URL -> link(value, full)
        KIND_ERROR ->
            if (full) untagged(value, true, words) else "[error len=${ShapeFilter.length(value)}]"
        else -> "[shape \"${ShapeFilter.shape(value)}\" len=${ShapeFilter.length(value)}]"
    }

    /** Untagged text: codes, emails and links first, then the word check. */
    fun untagged(text: String, full: Boolean, words: Set<String>): String {
        if (text.isEmpty()) return text
        val out = StringBuilder(text.length)
        var last = 0
        for (m in SPECIAL.findAll(text)) {
            out.append(wordCheck(text.substring(last, m.range.first), full, words))
            val v = m.value
            out.append(
                when {
                    v.startsWith("mm_") -> "[code]"
                    v.contains("://") -> link(v, full)
                    else -> "[email]"
                },
            )
            last = m.range.last + 1
        }
        out.append(wordCheck(text.substring(last), full, words))
        return out.toString()
    }

    /** A link: a network's own host in [full], else a placeholder. Never its path. */
    fun link(url: String, full: Boolean): String {
        if (!full) return "[link]"
        val m = URL_PARTS.find(url.trim()) ?: return "[link]"
        val scheme = m.groupValues[1].lowercase()
        val host = m.groupValues[2].lowercase().substringBefore(':')
        if (scheme !in SCHEMES || KNOWN_HOSTS.none { host == it || host.endsWith(".$it") }) return "[link]"
        return "$scheme://$host/…"
    }

    /** Every word not in [words] (and not a short number, package or class name) becomes its shape. */
    fun wordCheck(text: String, full: Boolean, words: Set<String>): String {
        if (text.isEmpty()) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            if (isWordChar(cp)) {
                val end = tokenEnd(text, i)
                out.append(token(text.substring(i, end), full, words))
                i = end
            } else {
                val n = Character.charCount(cp)
                if (cp in 0x20..0x7E || cp == '\t'.code || cp == '\n'.code) {
                    out.appendCodePoint(cp)
                } else {
                    // Emoji, symbols and other scripts' punctuation: their shape.
                    out.append(ShapeFilter.shape(text.substring(i, i + n)))
                }
                i += n
            }
        }
        return out.toString()
    }

    private fun token(tok: String, full: Boolean, words: Set<String>): String {
        if (keep(tok, words)) return tok
        if (!full && tok.length >= 4 && tok.any { it.isDigit() }) return "[id]"
        return ShapeFilter.shape(tok)
    }

    private fun keep(tok: String, words: Set<String>): Boolean {
        val lower = tok.lowercase()
        if (lower in words || lower in BUILT_IN) return true
        if (SHORT_NUMBER.matches(tok)) return true
        if (measure(tok)) return true
        if (tok.indexOf('.') > 0) {
            if (tok.split('.').all { p -> p.lowercase().let { it in words || it in BUILT_IN } || SHORT_NUMBER.matches(p) }) return true
            // The shape alone isn't enough: `first.last` handles and domains look
            // like packages too. Only a known package root or a known host stays.
            if (PACKAGE.matches(tok) && tok.substringBefore('.') in PACKAGE_ROOTS) return true
            if (HOST.matches(tok) && lower.let { h -> KNOWN_HOSTS.any { h == it || h.endsWith(".$it") } }) return true
        }
        if (ERROR_CLASS.matches(tok)) return true
        return false
    }

    /**
     * A short number written against its unit or label, the way sizes and
     * timings are logged: `45ms`, `1.5s`, `1512B` (a unit of [UNITS]),
     * `200x228` (a size), `y12`, `lv3` (a label of [LABELS]). The letters
     * come from those two fixed lists, three at most, so no word of a message
     * fits: `b4`, `gr8` and `2day` are still shaped.
     */
    private fun measure(tok: String): Boolean {
        NUMBER_UNIT.matchEntire(tok)?.let { return it.groupValues[1].lowercase() in UNITS }
        if (SIZE.matches(tok)) return true
        LABEL_NUMBER.matchEntire(tok)?.let { return it.groupValues[1].lowercase() in LABELS }
        return false
    }

    private fun isWordChar(cp: Int): Boolean = Character.isLetterOrDigit(cp) || cp == '_'.code

    /** A word: letters, digits and `_`, with dots inside (`com.whatsapp`, `1.5`). */
    private fun tokenEnd(s: String, start: Int): Int {
        var i = start
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (isWordChar(cp)) {
                i += Character.charCount(cp)
                continue
            }
            if (cp == '.'.code && i + 1 < s.length && isWordChar(s.codePointAt(i + 1)) && i > start) {
                i++
                continue
            }
            break
        }
        return i
    }

    // -------------------------------------------------------------------------

    /** Counts, times, sizes, versions: up to six digits a part. */
    private val SHORT_NUMBER = Regex("""-?\d{1,6}(?:\.\d{1,6})*""")

    /** `45ms`, `1.5s`, `1512B`: a short number, then letters to look up in [UNITS]. */
    private val NUMBER_UNIT = Regex("""\d{1,6}(?:\.\d{1,6})?([A-Za-z]{1,3})""")

    /** The units a log line writes against a number, lowercase. */
    private val UNITS = setOf("ms", "s", "px", "b", "kb", "mb", "x", "fps", "c")

    /** A picture's or a screen's size: `200x228`. */
    private val SIZE = Regex("""\d{1,6}x\d{1,6}""")

    /** `y12`, `x3`, `lv3`: letters to look up in [LABELS], then a short number. */
    private val LABEL_NUMBER = Regex("""([A-Za-z]{1,2})\d{1,6}""")

    /**
     * The labels a log line writes against a number, lowercase: the watch's
     * touch line (`y12 n3 g250 j0 i0`), the picture lines (`d6`, `x3`, `lv2`).
     */
    private val LABELS = setOf("d", "g", "i", "j", "n", "x", "y", "lv")

    /** `com.whatsapp`, `android.title`, `java.net.SocketTimeoutException`. */
    private val PACKAGE = Regex("""[a-z][a-z0-9_]*(?:\.[A-Za-z_][A-Za-z0-9_]*)+""")

    /** The first part of a package or class name a log line may keep (`com.whatsapp`). */
    private val PACKAGE_ROOTS = setOf(
        "com", "org", "net", "io", "android", "androidx", "java", "javax", "kotlin", "kotlinx", "go",
    )

    /** A host name: `gateway.instagram.com`. */
    private val HOST = Regex("""[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+""")

    /** `IOException`, `IllegalStateException`, `OutOfMemoryError`. */
    private val ERROR_CLASS = Regex("""[A-Z][A-Za-z0-9]*(?:Exception|Error)""")

    /** Access codes, links and emails, in that order of precedence. */
    private val SPECIAL = Regex(
        """\bmm_(?:live|beta|test)_[A-Za-z0-9_\-…]*""" +
            """|\b[A-Za-z][A-Za-z0-9+.\-]{1,15}://[^\s"'<>)\]]*""" +
            """|[A-Za-z0-9._%+\-]{1,64}@[A-Za-z0-9.\-]{1,253}\.[A-Za-z]{2,24}""",
    )

    private val URL_PARTS = Regex("""^([A-Za-z][A-Za-z0-9+.\-]*)://([^/?#\s]*)""")

    private val SCHEMES = setOf("http", "https", "wss", "ws")

    /** The networks' and the app's own hosts: the only hosts a Full log keeps. */
    private val KNOWN_HOSTS = listOf(
        "mirrormap.app", "beeper.com", "beeper.chat", "beeper-tools.com", "whatsapp.net", "whatsapp.com",
        "facebook.com", "fbcdn.net", "messenger.com", "instagram.com", "cdninstagram.com",
        "telegram.org", "t.me", "discord.com", "discordapp.com", "discordapp.net", "discord.gg",
        "signal.org", "google.com", "googleapis.com", "googleusercontent.com", "gstatic.com",
        "x.com", "twitter.com", "twimg.com", "slack.com", "slack-edge.com", "linkedin.com", "licdn.com",
        "line.me", "line-apps.com", "tenor.com", "giphy.com", "github.com",
    )
}
