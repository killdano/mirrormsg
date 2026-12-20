package com.dano.mirrormsg

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The build check for private data in log lines. Every value a log line
 * includes must be tagged where it's written (`Pii.name`, `Pii.msg`,
 * `Pii.err`, `Pii.url`) or be one of the reviewed safe kinds below: counts,
 * lengths, sizes and times; true/false; ids; network ids; class names; the
 * app's own code words. Anything else fails the build, so a new log line
 * can't skip the audit: tag the value, or, when it really is one of these
 * kinds, give it a name that says so.
 *
 * Diagnostic logs and bug reports then shape every tagged value on the phone
 * (feedback module, MsgLogFilter), and shape any word that isn't one of the
 * app's own log words anyway.
 */
class LogAuditTest {

    private val roots = listOf(File("src/main/java"), File("src/base/java"))

    private fun sources(): List<File> =
        roots.filter { it.isDirectory }.flatMap { r -> r.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList() }
            .sortedBy { it.path }

    @Test
    fun everyLoggedValueIsTaggedOrASafeKind() {
        val problems = ArrayList<String>()
        var calls = 0
        for (f in sources()) {
            for (call in LogCalls.find(f.readText())) {
                calls++
                for (v in call.values) {
                    if (!LogAudit.safe(v)) problems += "${f.name}:${call.line}: ${v.replace('\n', ' ')}"
                }
            }
        }
        // A scanner that finds nothing would pass everything.
        assertTrue("found only $calls log calls; is the scanner broken?", calls > 500)
        if (problems.isNotEmpty()) {
            fail(
                "${problems.size} logged value(s) neither tagged nor a reviewed safe kind. Wrap names in " +
                    "Pii.name(), message text in Pii.msg(), error or bridge text in Pii.err(), links in " +
                    "Pii.url() (LogAuditTest has the safe kinds):\n" + problems.joinToString("\n"),
            )
        }
    }

    // ---- The scanner and the rules, on made-up source -------------------------

    @Test
    fun scannerFindsTheValues() {
        val src = """
            fun f() {
                LogStore.i(TAG, "plain text only")
                LogStore.i(TAG, "count ${'$'}n of ${'$'}{list.size}: ${'$'}{Pii.msg(text)}")
                LogStore.w("T", "a " + body + " b" + (if (ok) " yes ${'$'}name" else ""))
                LogStore.e(TAG, "failed for ${'$'}convoId", e)   // the throwable isn't a value
                // LogStore.i(TAG, "in a comment ${'$'}secret")
                val s = "LogStore.i(TAG, ${'$'}inString)"
                LogStore.d(TAG, jsonPayload)
                LogStore.i(TAG, String.format(Locale.US, "%d %s", count, who))
                LogStore.i(TAG, "x=${'$'}{a ?: "none"}")
            }
        """.trimIndent()
        val calls = LogCalls.find(src)
        assertEquals(7, calls.size)
        assertEquals(emptyList<String>(), calls[0].values)
        assertEquals(listOf("n", "list.size", "Pii.msg(text)"), calls[1].values)
        assertEquals(listOf("body", "name"), calls[2].values)
        assertEquals(listOf("convoId"), calls[3].values)
        assertEquals(listOf("jsonPayload"), calls[4].values)
        assertEquals(listOf("count", "who"), calls[5].values)
        assertEquals(listOf("a"), calls[6].values)
    }

    @Test
    fun rulesTellSafeFromPrivate() {
        for (v in listOf(
            "Pii.name(sender)", "Pii.err(e)", "list.size", "text.length", "System.currentTimeMillis() - t0",
            "msgIdx", "convoId", "mid.takeLast(8)", "svc.id", "ownerServiceId", "e.javaClass.simpleName",
            "hasImage", "isMe", "a != null", "42", "Mirror.notifyMode", "attempt",
        )) assertTrue(v, LogAudit.safe(v))
        for (v in listOf(
            "body", "text", "sender", "e.message", "t.message", "jsonPayload", "title.take(20)", "result",
            "name", "displayName", "s", "json", "payload", "url",
        )) assertTrue(v, !LogAudit.safe(v))
    }
}

/**
 * The reviewed safe kinds. Each pattern is a kind of value that can't carry
 * message text, a name or a number: change one only after reading every log
 * line it lets through.
 */
internal object LogAudit {

    fun safe(value: String): Boolean {
        var v = value.trim()
        while (true) {
            val before = v
            v = v.removeSuffix("!!").removeSuffix(".toString()").removePrefix("!").trim()
            if (v.startsWith("(") && v.endsWith(")") && LogCalls.matching(v, 0) == v.length - 1) v = v.substring(1, v.length - 1).trim()
            if (v == before) break
        }
        if (v.startsWith("Pii.")) return true
        if (LITERAL.matches(v)) return true
        // A value with a string or a lambda in it isn't one simple value: its parts are.
        if (v.contains('"') || v.contains('{')) return KINDS_WITH_LITERALS.any { it.containsMatchIn(v) }
        if (KINDS.any { it.containsMatchIn(v) }) return true
        return false
    }

    /** The few safe kinds whose expression has a literal in it. */
    private val KINDS_WITH_LITERALS = listOf(
        Regex("""^Mirror\.TONE_NAMES\.getOrElse\(\w+\) \{ "\?" \}$"""),
        Regex("""^imgIndices\.count \{ trimmed\[it\]\.animated \}$"""),
    )

    private val LITERAL = Regex("""-?\d[\d_]*L?|true|false|null|'.'""")

    /** The last name in a dotted expression, before any call or index. */
    private const val LAST = """(?:^|[.?])"""

    private val KINDS = listOf(
        // Tagged where it's made (MapCardRules.logWord: a code word or "unknown").
        Regex("""^Pii\."""),
        Regex("""^MapCardRules\.logWord\("""),
        // A bridge event type: one of the bridge's fixed names, else tagged (FbEventLog.word).
        Regex("""^FbEventLog\.word\("""),
        // Counts, lengths, sizes, times and arithmetic (only numbers have - * / %).
        Regex("""(?:\.size|\.length|\.lastIndex|\.size\(\)|\.length\(\)|\.count\(\)|\.count \{.*\})$"""),
        Regex("""\S\s[-*/%]\s\S"""),
        Regex("""(?:currentTimeMillis|elapsedRealtime|nanoTime|uptimeMillis)\(\)$"""),
        Regex(
            LAST + """(?:[a-z][A-Za-z0-9]*)?(?:Count|count|Total|total|Idx|idx|Index|index|Row|row|Seq|seq|""" +
                """Page|page|Ms|ms|Sec|Secs|Kb|kb|Bytes|bytes|Size|size|Len|len|Depth|depth|Budget|budget|""" +
                """Width|width|Height|height|Span|span|Ofs|ofs|Pct|pct|Ts|ts|Millis|millis|Attempt|attempt|""" +
                """Tries|tries|Bands|bands|Max|max|Min|min|Start|End|Hz|Fps|Px|px|Ttl|Level|level|Vol|Abs|abs|""" +
                """Off|off|Num)$""",
        ),
        Regex("""^(?:i|j|k|n|w|h|x|y|dx|dy|ph|pw|lv|nd|dd|cw|ch|ofs|abs|item|took|added|changed|kb|attempt)$"""),
        Regex("""^[A-Z][A-Z0-9_]*(?: / [\d_]+)?$"""), // constants: POLL_INTERVAL_MS
        // true/false.
        Regex("""\s(?:==|!=|<=|>=|<|>|&&|\|\|)\s"""),
        Regex("""\.(?:isEmpty|isNotEmpty|isBlank|isNotBlank|contains|startsWith|endsWith)\(.*\)$"""),
        Regex(LAST + """(?:is|has|can|was|did|should|use|needs|allow|wants)[A-Z]\w*(?:\(.*\))?$"""),
        Regex(
            """^(?:ok|full|animated|launched|muted|signedIn|advanced|watchOpen|sameChatOpen|wasOpen|wipeCache|""" +
                """silent|hasImage|hasVideo|hasReply|isMe|sent|lost|Mirror\.watchAnimThumbs|""" +
                """BeeperState\.\w+\(.*\))$""",
        ),
        // Ids: chats, messages, rooms, media, folders (never a name: names are tagged).
        Regex("""(?i)(?:^|[.?])\w*id(?:s)?(?:\.take(?:Last)?\(\d+\))?$"""),
        Regex("""^(?:convo|threadKey|closedConvoId|Rooms\.depth\(\)|row\.postId\.takeLast\(\d+\))$"""),
        // Network ids ("whatsapp", "tgnative"): ServiceRegistry ids, never accounts.
        Regex("""(?i)(?:^|[.?])(?:\w*serviceId|svc\??\.id|reqService|owner|net|network)$"""),
        // Class names.
        Regex("""(?:javaClass\.simpleName|javaClass\.name|::class\.java\.simpleName|::class\.simpleName)$"""),
        Regex("""^className$"""),
        // Code constants: a Beeper network's log prefix ("Beeper-discord:"), a calling
        // app's label (Calls), the map app a card came from (MapCard, checked by
        // MapCardRules.validApp), the fallback a failed reply takes, a colour in hex.
        Regex("""^(?:logPrefix|logTag|app\.label|app|m\.app|it\.app|instead|Integer\.toHexString\(.*\))$"""),
        // The app's own code words: modes, kinds, states, formats.
        Regex(
            """^(?:type|kind|mode|what|how|where|op|action|eventType|phase|state|openView|quality|priority|""" +
                """encoding|fmt|imgFormat|mime|mimes|lang|protocol|target\.protocol|draftOp|pairTarget|""" +
                """req\.kind|m\.kind\.name\.lowercase\(\)|Mirror\.notifyMode|Mirror\.TONE_NAMES\[.*\]|""" +
                """Mirror\.TONE_VOL_NAMES\[.*\]|Mirror\.TONE_NAMES\.getOrElse\(.*\)|actionName\(\w+\))$""",
        ),
    )
}
