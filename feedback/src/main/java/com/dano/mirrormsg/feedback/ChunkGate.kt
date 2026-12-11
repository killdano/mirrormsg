package com.dano.mirrormsg.feedback

import com.mirrorapps.kit.LogsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject

/**
 * The last step before a diagnostic-logs chunk leaves the phone: on the
 * kit's HTTP client, so nothing reaches `/v1/trips/chunk` without it.
 *
 * - "Logs in bug reports" set to None: the chunk isn't sent. The recorder
 *   is answered 413, so it drops the chunk instead of keeping it for later.
 * - Full or Redacted: the chunk is unpacked, checked ([ChunkFilter]) in that
 *   mode and sent.
 * - A chunk that can't be read or checked isn't sent either.
 *
 * Every other request passes untouched.
 */
internal class ChunkGate(
    private val mode: () -> LogsMode,
    private val words: () -> Set<String>,
    private val onRefused: (String) -> Unit,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.method != "POST" || !request.url.encodedPath.endsWith(CHUNK_PATH)) {
            return chain.proceed(request)
        }
        val m = try {
            mode()
        } catch (t: Throwable) {
            LogsMode.NONE
        }
        if (m == LogsMode.NONE) return refuse(request, "logs_none")
        val checked = try {
            check(request, m == LogsMode.FULL)
        } catch (t: Throwable) {
            null
        } ?: return refuse(request, "unchecked")
        return chain.proceed(checked)
    }

    private fun check(request: Request, full: Boolean): Request? {
        val body = request.body ?: return null
        val buf = Buffer()
        body.writeTo(buf)
        val bytes = buf.readByteArray()
        val gzip = request.header("Content-Encoding").equals("gzip", ignoreCase = true)
        val raw = if (gzip) gunzip(bytes) else bytes
        val chunk = JSONObject(String(raw, Charsets.UTF_8))
        val clean = ChunkFilter.filter(chunk, full, words()).toString().toByteArray(Charsets.UTF_8)
        val send = if (gzip) gzip(clean) else clean
        return request.newBuilder()
            .post(send.toRequestBody(body.contentType() ?: JSON))
            .build()
    }

    private fun refuse(request: Request, why: String): Response {
        try {
            onRefused(why)
        } catch (_: Throwable) {
        }
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(413)
            .message("Not sent")
            .body("{\"error\":\"$why\"}".toResponseBody(JSON))
            .build()
    }

    private companion object {
        const val CHUNK_PATH = "/v1/trips/chunk"
        val JSON = "application/json".toMediaType()

        fun gunzip(b: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() }

        fun gzip(b: ByteArray): ByteArray {
            val out = ByteArrayOutputStream(b.size / 4 + 64)
            GZIPOutputStream(out).use { it.write(b) }
            return out.toByteArray()
        }
    }
}
