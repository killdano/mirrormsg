package com.dano.mirrormsg.feedback

import com.mirrorapps.kit.LogsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Made-up chunks only. */
class ChunkFilterTest {

    private val words = setOf("i", "routeincoming", "ian", "convo", "muted", "notification", "failed")
    private val open = MsgLogFilter.OPEN
    private val close = MsgLogFilter.CLOSE

    private fun chunk(): JSONObject = JSONObject()
        .put("v", 1).put("app", "mirrormsg").put("source", "mirrormsg").put("session", "mirrormsg-x")
        .put("seq", 3).put("t0", 1000).put("t1", 2000)
        .put("client", JSONObject().put("name", "MirrorMsg").put("version", "1.2.0-test.1"))
        .put("end", JSONObject.NULL)
        .put(
            "events",
            JSONArray()
                .put(
                    JSONObject().put("t", 1500).put("k", "incoming").put("svc", "whatsapp")
                        .put("text", JSONObject().put("shape", "Xx xxxxx").put("len", 8))
                        .put("sender", JSONObject().put("name", "Name").put("len", 4))
                        .put("why", "muted"),
                )
                .put(JSONObject().put("t", 1600).put("k", "route").put("err", "Placeholder secret words")),
        )
        .put(
            "logs",
            JSONArray()
                .put(JSONArray().put(1501).put("I/MirrorMsgSpike: routeIncoming: IAN convo 7"))
                .put(JSONArray().put(1502).put("I/X: notification ${open}CAlex${close} ${open}MSee you${close}"))
                .put(JSONArray().put(1503).put("I/X: Untagged private words")),
        )

    @Test
    fun logsAndEventTextsAreChecked() {
        val out = ChunkFilter.filter(chunk(), full = true, words = words)
        val logs = out.getJSONArray("logs")
        assertEquals("I/MirrorMsgSpike: routeIncoming: IAN convo 7".let { MsgLogFilter.line(it, true, words) }, logs.getJSONArray(0).getString(1))
        assertEquals("I/X: notification [Name len=4] [shape \"Xxx xxx\" len=7]", logs.getJSONArray(1).getString(1))
        assertEquals("I/X: Xxxxxxxx xxxxxxx xxxxx", logs.getJSONArray(2).getString(1))
        val ev = out.getJSONArray("events")
        val first = ev.getJSONObject(0)
        assertEquals("incoming", first.getString("k"))
        assertEquals(1500L, first.getLong("t"))
        assertEquals("Xx xxxxx", first.getJSONObject("text").getString("shape"))
        assertEquals("Name", first.getJSONObject("sender").getString("name"))
        assertEquals("muted", first.getString("why"))
        assertEquals("Xxxxxxxxxxx xxxxxx xxxxx", ev.getJSONObject(1).getString("err"))
        // The recorder's own fields are untouched.
        assertEquals("1.2.0-test.1", out.getJSONObject("client").getString("version"))
        assertEquals(3, out.getInt("seq"))
    }

    @Test
    fun notifKeysAndChannelStayVerbatim() {
        val keys = JSONArray().put("android.title").put("abcd_ef").put("xyz_abcde_fghijklm_nopq_rs")
            .put("Outer${'$'}Inner").put("two words").put("mm_live_placeholder").put("caf\u00e9_key")
        val e = JSONObject().put("t", 1).put("k", "notif").put("pkg", "com.beeper.android")
            .put("channel", "ABCDEFGH_2").put("keys", keys).put("style", "Placeholder")
        for (full in listOf(true, false)) {
            val out = ChunkFilter.event(e, full, words)
            assertEquals("ABCDEFGH_2", out.getString("channel"))
            val k = out.getJSONArray("keys")
            assertEquals("android.title", k.getString(0))
            assertEquals("abcd_ef", k.getString(1))
            assertEquals("xyz_abcde_fghijklm_nopq_rs", k.getString(2))
            assertEquals("Outer${'$'}Inner", k.getString(3))
            assertEquals("xxx xxxxx", k.getString(4))
            assertEquals("[code]", k.getString(5))
            assertFalse(k.getString(6).contains("caf"))
            // Other fields keep the word check.
            assertEquals("Xxxxxxxxxxx", out.getString("style"))
        }
        // A long one is checked like any other text.
        val long = "a".repeat(65)
        val out = ChunkFilter.event(JSONObject().put("k", "notif").put("channel", long), true, words)
        assertEquals("x".repeat(65), out.getString("channel"))
        // Only the notif event's fields skip the check.
        val other = ChunkFilter.event(JSONObject().put("k", "route").put("channel", "ABCDEFGH_2"), true, words)
        assertEquals("XXXXXXXX_9", other.getString("channel"))
    }

    @Test
    fun aShapeThatIsntOneIsShapedAgain() {
        val c = chunk()
        c.getJSONArray("events").getJSONObject(0).getJSONObject("text").put("shape", "Hello")
        val out = ChunkFilter.filter(c, full = true, words = words)
        assertEquals("Xxxxx", out.getJSONArray("events").getJSONObject(0).getJSONObject("text").getString("shape"))
    }

    // ---- The gate, end to end -----------------------------------------------

    private fun gz(b: ByteArray): ByteArray {
        val o = ByteArrayOutputStream()
        GZIPOutputStream(o).use { it.write(b) }
        return o.toByteArray()
    }

    private fun gunzip(b: ByteArray) = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }

    private fun post(server: MockWebServer, mode: LogsMode, refused: MutableList<String>): Int {
        val client = OkHttpClient.Builder()
            .addInterceptor(ChunkGate({ mode }, { words }, { refused += it }))
            .build()
        val req = Request.Builder()
            .url(server.url("/v1/trips/chunk"))
            .header("Content-Encoding", "gzip")
            .post(gz(chunk().toString().toByteArray()).toRequestBody("application/json".toMediaType()))
            .build()
        return client.newCall(req).execute().use { it.code }
    }

    @Test
    fun noneSendsNothing() {
        val server = MockWebServer()
        server.start()
        val refused = ArrayList<String>()
        assertEquals(413, post(server, LogsMode.NONE, refused))
        assertEquals(0, server.requestCount)
        assertEquals(listOf("logs_none"), refused)
        server.shutdown()
    }

    @Test
    fun redactedSendsTheCheckedChunk() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        server.start()
        assertEquals(200, post(server, LogsMode.REDACTED, ArrayList()))
        val got = server.takeRequest()
        assertEquals("gzip", got.getHeader("Content-Encoding"))
        val body = String(gunzip(got.body.readByteArray()))
        assertFalse(body.contains("Alex"))
        assertFalse(body.contains("See you"))
        assertFalse(body.contains("Untagged private"))
        assertFalse(body.contains("Placeholder"))
        assertTrue(body.contains("[Name len=4]"))
        server.shutdown()
    }

    @Test
    fun otherRequestsPassUntouched() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok"))
        server.start()
        val client = OkHttpClient.Builder()
            .addInterceptor(ChunkGate({ LogsMode.NONE }, { words }, {}))
            .build()
        val req = Request.Builder().url(server.url("/v1/trips/enabled?app=mirrormsg")).build()
        assertEquals(200, client.newCall(req).execute().use { it.code })
        assertEquals(1, server.requestCount)
        server.shutdown()
    }
}
