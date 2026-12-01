package com.dano.mirrormsg

/**
 * A small reader of Kotlin source for [LogAuditTest]: finds every
 * `LogStore.d/i/w/e(...)` call and lists the values each one puts into a log
 * line (string template parts, operands joined with `+`, bare variables). Not a Kotlin parser: just enough of one
 * for log calls (strings, raw strings, templates, comments, `if`/`else`,
 * `?:`).
 */
internal object LogCalls {

    /** One call: where it is, what it is, and the values it logs. */
    data class Call(val line: Int, val name: String, val values: List<String>)

    private val CALL = Regex("""\bLogStore\.([diwe])\s*\(""")

    /** Every log call in [src], with the values its message logs. */
    fun find(src: String): List<Call> {
        val code = blankComments(src)
        val out = ArrayList<Call>()
        for (m in CALL.findAll(code)) {
            if (insideString(code, m.range.first)) continue
            val open = m.range.last
            val close = matching(code, open)
            if (close < 0) continue
            val args = splitTopLevel(code.substring(open + 1, close), ',')
            // The tag is a constant; the message is everything after it, except
            // e()'s throwable, which LogStore tags itself.
            val logged = when (m.groupValues[1]) {
                "e" -> args.drop(1).take(1)
                else -> args.drop(1)
            }
            val line = code.substring(0, m.range.first).count { it == '\n' } + 1
            out += Call(line, "LogStore." + m.groupValues[1], logged.flatMap { values(it) })
        }
        return out
    }

    /** The values an expression puts into a log line. Literal text is not a value. */
    fun values(expr: String): List<String> {
        var e = expr.trim()
        if (e.isEmpty()) return emptyList()
        e = stripParens(e)
        // `a + b + "c"`: each operand.
        val plus = splitTopLevel(e, '+')
        if (plus.size > 1) return plus.flatMap { values(it) }
        // `a ?: "none"`.
        val elvis = splitTopLevelToken(e, "?:")
        if (elvis.size > 1) return elvis.flatMap { values(it) }
        // `if (cond) a else b`: the condition isn't logged.
        ifBranches(e)?.let { (a, b) -> return values(a) + values(b) }
        // `"literal $x ${y}"`.
        if (isSingleString(e)) return templates(e).flatMap { values(it) }
        // `"...".format(a, b)` and String.format(fmt, a, b): the arguments.
        formatArgs(e)?.let { return it.flatMap { a -> values(a) } }
        return listOf(e)
    }

    // -------------------------------------------------------------------------

    /** Comments replaced by spaces (newlines kept), strings untouched. */
    fun blankComments(src: String): String {
        val out = StringBuilder(src)
        var i = 0
        while (i < src.length) {
            val c = src[i]
            when {
                src.startsWith("\"\"\"", i) -> i = endOfRawString(src, i)
                c == '"' -> i = endOfString(src, i)
                c == '\'' -> i = endOfChar(src, i)
                src.startsWith("//", i) -> {
                    while (i < src.length && src[i] != '\n') out[i++] = ' '
                }
                src.startsWith("/*", i) -> {
                    val end = src.indexOf("*/", i + 2).let { if (it < 0) src.length else it + 2 }
                    for (k in i until end) if (out[k] != '\n') out[k] = ' '
                    i = end
                }
                else -> i++
            }
        }
        return out.toString()
    }

    /** Whether [pos] is inside a string literal (outside its templates). */
    private fun insideString(code: String, pos: Int): Boolean {
        var i = 0
        while (i < pos) {
            val c = code[i]
            when {
                code.startsWith("\"\"\"", i) -> {
                    val end = endOfRawString(code, i)
                    if (pos < end) return !inTemplate(code, i, pos)
                    i = end
                }
                c == '"' -> {
                    val end = endOfString(code, i)
                    if (pos < end) return !inTemplate(code, i, pos)
                    i = end
                }
                c == '\'' -> i = endOfChar(code, i)
                else -> i++
            }
        }
        return false
    }

    private fun inTemplate(code: String, start: Int, pos: Int): Boolean {
        val raw = code.startsWith("\"\"\"", start)
        var i = start + if (raw) 3 else 1
        while (i < pos) {
            if (!raw && code[i] == '\\') { i += 2; continue }
            if (code[i] == '$' && i + 1 < code.length && code[i + 1] == '{') {
                val close = matching(code, i + 1)
                if (close < 0 || pos < close) return true
                i = close + 1
                continue
            }
            i++
        }
        return false
    }

    /** Index just past the string literal opening at [start]. */
    fun endOfString(s: String, start: Int): Int {
        var i = start + 1
        while (i < s.length) {
            val c = s[i]
            when {
                c == '\\' -> i += 2
                c == '"' -> return i + 1
                c == '$' && i + 1 < s.length && s[i + 1] == '{' -> {
                    val close = matching(s, i + 1)
                    i = if (close < 0) s.length else close + 1
                }
                c == '\n' -> return i
                else -> i++
            }
        }
        return s.length
    }

    fun endOfRawString(s: String, start: Int): Int {
        var i = start + 3
        while (i < s.length) {
            if (s[i] == '$' && i + 1 < s.length && s[i + 1] == '{') {
                val close = matching(s, i + 1)
                i = if (close < 0) s.length else close + 1
                continue
            }
            if (s.startsWith("\"\"\"", i)) {
                var j = i + 3
                while (j < s.length && s[j] == '"') j++
                return j
            }
            i++
        }
        return s.length
    }

    private fun endOfChar(s: String, start: Int): Int {
        var i = start + 1
        while (i < s.length && i < start + 12) {
            when (s[i]) {
                '\\' -> i += 2
                '\'' -> return i + 1
                '\n' -> return i
                else -> i++
            }
        }
        return start + 1
    }

    /** The index of the bracket closing the one at [open], or -1. */
    fun matching(s: String, open: Int): Int {
        val pairs = mapOf('(' to ')', '[' to ']', '{' to '}')
        val stack = ArrayDeque<Char>()
        var i = open
        while (i < s.length) {
            val c = s[i]
            when {
                s.startsWith("\"\"\"", i) -> { i = endOfRawString(s, i); continue }
                c == '"' -> { i = endOfString(s, i); continue }
                c == '\'' -> { i = endOfChar(s, i); continue }
                c in pairs -> stack.addLast(pairs.getValue(c))
                c == ')' || c == ']' || c == '}' -> {
                    if (stack.isEmpty() || stack.removeLast() != c) return -1
                    if (stack.isEmpty()) return i
                }
            }
            i++
        }
        return -1
    }

    /** Splits at [sep] outside brackets and strings. */
    fun splitTopLevel(s: String, sep: Char): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var last = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                s.startsWith("\"\"\"", i) -> { i = endOfRawString(s, i); continue }
                c == '"' -> { i = endOfString(s, i); continue }
                c == '\'' -> { i = endOfChar(s, i); continue }
                c == '(' || c == '[' || c == '{' -> depth++
                c == ')' || c == ']' || c == '}' -> depth--
                c == sep && depth == 0 && !(sep == '+' && (s.getOrNull(i + 1) == '=' ||
                    s.getOrNull(i + 1) == '+' || s.getOrNull(i - 1) == '+')) -> {
                    out += s.substring(last, i)
                    last = i + 1
                }
            }
            i++
        }
        out += s.substring(last)
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun splitTopLevelToken(s: String, token: String): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        var last = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                s.startsWith("\"\"\"", i) -> { i = endOfRawString(s, i); continue }
                c == '"' -> { i = endOfString(s, i); continue }
                c == '\'' -> { i = endOfChar(s, i); continue }
                c == '(' || c == '[' || c == '{' -> depth++
                c == ')' || c == ']' || c == '}' -> depth--
                depth == 0 && s.startsWith(token, i) -> {
                    out += s.substring(last, i)
                    i += token.length
                    last = i
                    continue
                }
            }
            i++
        }
        out += s.substring(last)
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun stripParens(e: String): String {
        var s = e
        while (s.startsWith("(") && matching(s, 0) == s.length - 1) s = s.substring(1, s.length - 1).trim()
        return s
    }

    private fun isSingleString(e: String): Boolean = when {
        e.startsWith("\"\"\"") -> endOfRawString(e, 0) == e.length
        e.startsWith("\"") -> endOfString(e, 0) == e.length
        else -> false
    }

    /** The expressions of a literal's templates: `$a` gives `a`, `${b.c}` gives `b.c`. */
    fun templates(lit: String): List<String> {
        val raw = lit.startsWith("\"\"\"")
        val out = ArrayList<String>()
        var i = if (raw) 3 else 1
        val end = lit.length - if (raw) 3 else 1
        while (i < end) {
            val c = lit[i]
            if (!raw && c == '\\') { i += 2; continue }
            if (c == '$' && i + 1 < lit.length) {
                if (lit[i + 1] == '{') {
                    val close = matching(lit, i + 1)
                    if (close < 0) break
                    out += lit.substring(i + 2, close)
                    i = close + 1
                    continue
                }
                if (lit[i + 1].isLetter() || lit[i + 1] == '_') {
                    var j = i + 1
                    while (j < end && (lit[j].isLetterOrDigit() || lit[j] == '_')) j++
                    out += lit.substring(i + 1, j)
                    i = j
                    continue
                }
            }
            i++
        }
        return out
    }

    /** `if (cond) a else b` as (a, b), or null. */
    private fun ifBranches(e: String): Pair<String, String>? {
        if (!e.startsWith("if")) return null
        val open = e.indexOf('(')
        if (open < 0 || e.substring(2, open).isNotBlank()) return null
        val close = matching(e, open)
        if (close < 0) return null
        val rest = e.substring(close + 1)
        val parts = splitTopLevelWord(rest, "else")
        if (parts.size != 2) return null
        return unblock(parts[0]) to unblock(parts[1])
    }

    private fun unblock(s: String): String {
        val t = s.trim()
        return if (t.startsWith("{") && matching(t, 0) == t.length - 1) t.substring(1, t.length - 1).trim() else t
    }

    /** Splits at the first [word] outside brackets and strings (`a else if b else c`: `a`, `if b else c`). */
    private fun splitTopLevelWord(s: String, word: String): List<String> {
        var depth = 0
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                s.startsWith("\"\"\"", i) -> { i = endOfRawString(s, i); continue }
                c == '"' -> { i = endOfString(s, i); continue }
                c == '\'' -> { i = endOfChar(s, i); continue }
                c == '(' || c == '[' || c == '{' -> depth++
                c == ')' || c == ']' || c == '}' -> depth--
                depth == 0 && s.startsWith(word, i) &&
                    (i == 0 || !s[i - 1].isLetterOrDigit()) &&
                    (i + word.length >= s.length || !s[i + word.length].isLetterOrDigit()) ->
                    return listOf(s.substring(0, i).trim(), s.substring(i + word.length).trim())
            }
            i++
        }
        return listOf(s)
    }

    /** The values of a `"fmt".format(a, b)` or `String.format(Locale.US, "fmt", a, b)` call. */
    private fun formatArgs(e: String): List<String>? {
        val m = Regex("""^(?:java\.lang\.)?String\.format\s*\(""").find(e)
        if (m != null) {
            val close = matching(e, m.range.last)
            if (close != e.length - 1) return null
            val args = splitTopLevel(e.substring(m.range.last + 1, close), ',')
            return args.filterNot { it.startsWith("Locale.") || isSingleString(it) }
        }
        if (e.startsWith("\"")) {
            val end = endOfString(e, 0)
            val rest = e.substring(end)
            if (rest.startsWith(".format(") && matching(e, end + 7) == e.length - 1) {
                return templates(e.substring(0, end)) +
                    splitTopLevel(e.substring(end + 8, e.length - 1), ',').filterNot { it.startsWith("Locale.") }
            }
        }
        return null
    }
}
