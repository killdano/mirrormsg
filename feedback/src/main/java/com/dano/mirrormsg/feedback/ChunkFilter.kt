package com.dano.mirrormsg.feedback

import org.json.JSONArray
import org.json.JSONObject

/**
 * The diagnostic-logs chunk (trip-review/SPEC.md, `app: mirrormsg`) as it
 * may leave the phone: every log line through [MsgLogFilter.line], and every
 * text in every event through the same check. Pure Kotlin (org.json aside),
 * unit-tested in `ChunkFilterTest`. [ChunkGate] runs it on each upload.
 *
 * The chunk's own fields (`v`, `app`, `session`, `seq`, times, `client`,
 * `end`, `dropped`) are the recorder's and stay as they are. Event names
 * (`k`) and field names are the app's code and stay too, and so do another
 * app's identifiers in a `notif` event (its extras keys and channel id).
 */
object ChunkFilter {

    /** A filtered copy of [chunk]. Throws on a chunk that isn't the expected shape. */
    fun filter(chunk: JSONObject, full: Boolean, words: Set<String>): JSONObject {
        val out = JSONObject(chunk.toString())
        val logs = out.optJSONArray("logs") ?: JSONArray()
        val cleanLogs = JSONArray()
        for (i in 0 until logs.length()) {
            val pair = logs.getJSONArray(i)
            cleanLogs.put(JSONArray().put(pair.getLong(0)).put(MsgLogFilter.line(pair.getString(1), full, words)))
        }
        out.put("logs", cleanLogs)
        val events = out.optJSONArray("events") ?: JSONArray()
        val cleanEvents = JSONArray()
        for (i in 0 until events.length()) cleanEvents.put(event(events.getJSONObject(i), full, words))
        out.put("events", cleanEvents)
        return out
    }

    /** One event: its kind and times as they are, every text checked. */
    fun event(e: JSONObject, full: Boolean, words: Set<String>): JSONObject {
        val out = JSONObject()
        val ids = IDENTIFIER_FIELDS[e.optString("k")].orEmpty()
        for (key in e.keys()) {
            val v = e.get(key)
            out.put(
                key,
                when {
                    key == "k" || key == "t" -> v
                    key in ids -> identifiers(v, full, words)
                    else -> value(key, v, full, words)
                },
            )
        }
        return out
    }

    /**
     * Event fields that hold another app's identifiers, not user text: a
     * notification's extras key names and its channel id, which are what a
     * format change shows up in (trip-review/SPEC.md). They skip the word
     * check when they look like an identifier ([IDENTIFIER]); anything else
     * in them is checked like any other text.
     */
    private val IDENTIFIER_FIELDS: Map<String, Set<String>> = mapOf(
        "notif" to setOf("keys", "channel"),
    )

    /** Letters, digits and `_ . $ -`, up to 64: `android.title`, `xx_yy`, `chan_2`. */
    private val IDENTIFIER = Regex("""[A-Za-z0-9_.$\-]{1,64}""")

    /** Codes and links stay checked even when they look like an identifier. */
    private val NOT_IDENTIFIER = Regex("""^mm_(?:live|beta|test)_|://|@""", RegexOption.IGNORE_CASE)

    private fun identifiers(v: Any, full: Boolean, words: Set<String>): Any = when (v) {
        is JSONArray -> {
            val a = JSONArray()
            for (i in 0 until v.length()) a.put(identifiers(v.get(i), full, words))
            a
        }
        is String ->
            if (IDENTIFIER.matches(v) && !NOT_IDENTIFIER.containsMatchIn(v)) v else MsgLogFilter.line(v, full, words)
        is JSONObject -> value("", v, full, words)
        else -> v
    }

    private fun value(key: String, v: Any, full: Boolean, words: Set<String>): Any = when (v) {
        is JSONObject -> {
            val o = JSONObject()
            for (k in v.keys()) o.put(k, value(k, v.get(k), full, words))
            o
        }
        is JSONArray -> {
            val a = JSONArray()
            for (i in 0 until v.length()) a.put(value(key, v.get(i), full, words))
            a
        }
        is String -> if (key == "shape") shape(v) else MsgLogFilter.line(v, full, words)
        else -> v
    }

    /**
     * A shape the recorder made already (`Xxxx xx 9`): kept when it is one,
     * shaped again when it holds any letter that isn't x, X or E.
     */
    private fun shape(s: String): String {
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (Character.isLetterOrDigit(cp) && cp != 'x'.code && cp != 'X'.code && cp != 'E'.code && cp != '9'.code) {
                return com.mirrorapps.kit.privacy.ShapeFilter.shape(s)
            }
            if (cp > 0x7E) return com.mirrorapps.kit.privacy.ShapeFilter.shape(s)
            i += Character.charCount(cp)
        }
        return s
    }
}
