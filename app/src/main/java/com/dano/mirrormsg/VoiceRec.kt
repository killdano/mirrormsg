package com.dano.mirrormsg

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile

/**
 * Voice messages recorded on the watch. The watch's reply menu shows a Voice message row
 * on a chat [canSend] says takes them (Schema.KEY_THREAD_VOICE, to a watch that says
 * Schema.IMGCAP_VOICE_MSG). While it records, it streams the sound here (Schema.KEY_REC,
 * the bytes in Schema.KEY_REC_DATA), and this keeps it in a private file. On Send the
 * whole clip goes to [MediaEngine.sendVoice], which makes the network's voice note; on
 * Discard the file goes. How it went is a notification ([WatchNotice]), which the Pebble
 * app shows on the watch: the watch draws no screens for it.
 *
 * KEY_REC's layouts (little-endian), by the first byte:
 *  - start [1][clip][u16 sample rate][u32 the chat's thread token]
 *  - piece [2][clip][u16 0][u32 offset], the bytes in KEY_REC_DATA
 *  - end   [3][clip][how][why][u32 bytes][u32 token][u16 most bytes the watch held / 16]
 *          [u8 its sends that failed][u8 0]
 * The sound is 8 kHz mono, 4-bit IMA ADPCM (low nibble first), one stream from predictor
 * 0 and index 0: 4000 bytes a second, 60 seconds at most.
 *
 * While the watch records, this app's own alerts wait ([hold]): a notification or a
 * force-open would stop the watch's microphone. They go when it ends, or when the watch
 * has gone quiet for [GIVE_UP_MS], which also drops the clip.
 */
object VoiceRec {
    private const val TAG = "VoiceRec"
    private const val GIVE_UP_MS = 120_000L
    private const val MAX_BYTES = 250_000L       // the watch's 60 s (240,000), and some room
    private const val BYTES_PER_S = 4000
    const val REC_START = 1
    const val REC_DATA = 2
    const val REC_END = 3
    const val HOW_SEND = 1
    const val HOW_DISCARD = 2
    const val HOW_FAILED = 3
    // Why (an end's fourth byte): what went wrong (HOW_FAILED), or why it stopped.
    const val WHY_BUSY = 1
    const val WHY_DENIED = 2
    const val WHY_NO_MIC = 3
    const val WHY_MEMORY = 4
    const val WHY_FULL = 5
    const val WHY_LIMIT = 6
    const val WHY_TAKEN = 7

    private class Clip(val id: Int, val convoId: String?, val serviceId: String?, val file: File) {
        val started = System.currentTimeMillis()
        var last = started          // the last message from the watch about it
        var have = 0L               // bytes held from the start, with no gap
        var pieces = 0
        var gapMax = 0L             // the longest wait between two pieces (ms)
    }

    private val lock = Any()
    private var clip: Clip? = null
    private val held = ArrayList<() -> Unit>()
    private var watchdog: Job? = null

    /** Whether the watch can be offered a Voice message row on [convoId] of [svc]. */
    fun canSend(svc: MessagingService?, convoId: String): Boolean =
        svc != null && !Mirror.isFeed(convoId) && Media.engine.sendsVoice(svc, convoId)

    /**
     * While the watch records, [alert] (a notification or a force-open for a new message)
     * waits until it's over. True when it was held.
     */
    fun hold(alert: () -> Unit): Boolean = synchronized(lock) {
        if (clip == null) return false
        if (held.size < 8) held.add(alert)
        true
    }

    /** A KEY_REC message from the watch ([data]: KEY_REC_DATA's bytes, with a piece). */
    fun onWatch(svc: PebbleListenerService, rec: ByteArray, data: ByteArray?) {
        if (rec.size < 8) return
        val op = rec[0].toInt() and 0xFF
        val id = rec[1].toInt() and 0xFF
        when (op) {
            REC_START -> start(svc, id, u32(rec, 4).toInt())
            REC_DATA -> piece(id, u32(rec, 4), data ?: return)
            REC_END -> if (rec.size >= 16) end(svc, id, rec) else LogStore.w(TAG, "REC end too short")
            else -> LogStore.w(TAG, "REC unknown op ${Pii.num(op)}")
        }
    }

    private fun u32(b: ByteArray, at: Int): Long =
        (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or
            ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)

    private fun dir(ctx: Context): File = File(ctx.cacheDir, "voicerec").apply { mkdirs() }

    // The clip's chat is the one open on the phone, when its thread token is the one the
    // watch names (else none: its end then says it wasn't sent).
    private fun start(svc: PebbleListenerService, id: Int, token: Int) {
        val convoId = Mirror.currentOpenConvoId?.takeIf { svc.threadToken(it) == token }
        val serviceId = Mirror.activeService()?.id
        val f = File(dir(svc.applicationContext), "clip.adpcm")
        val stale = synchronized(lock) {
            val old = clip
            f.delete()
            clip = Clip(id, convoId, serviceId, f)
            old
        }
        if (stale != null) LogStore.w(TAG, "REC start ${Pii.num(id)} replaces ${Pii.num(stale.id)}, never ended")
        val hasChat = convoId != null
        LogStore.i(TAG, "REC start ${Pii.num(id)} chat=$hasChat svc=$serviceId")
        arm(svc)
    }

    private fun piece(id: Int, ofs: Long, bytes: ByteArray) {
        val c = synchronized(lock) { clip?.takeIf { it.id == id } }
        if (c == null) { LogStore.w(TAG, "REC piece for clip ${Pii.num(id)}, not the one recording"); return }
        if (ofs > c.have || ofs + bytes.size > MAX_BYTES) {
            LogStore.w(TAG, "REC piece at ${Pii.num(ofs)} past ${Pii.num(c.have)}: dropped")
            return
        }
        try {
            RandomAccessFile(c.file, "rw").use { it.seek(ofs); it.write(bytes) }
        } catch (e: Exception) {
            LogStore.e(TAG, "REC write failed", e)
            return
        }
        val now = System.currentTimeMillis()
        synchronized(lock) {
            if (ofs + bytes.size > c.have) c.have = ofs + bytes.size
            if (c.pieces > 0 && now - c.last > c.gapMax) c.gapMax = now - c.last
            c.pieces++
            c.last = now
        }
    }

    private fun end(svc: PebbleListenerService, id: Int, rec: ByteArray) {
        val how = rec[2].toInt() and 0xFF
        val why = rec[3].toInt() and 0xFF
        val total = u32(rec, 4)
        val peak = ((rec[12].toInt() and 0xFF) or ((rec[13].toInt() and 0xFF) shl 8)) * 16
        val fails = rec[14].toInt() and 0xFF
        val c = synchronized(lock) { clip?.takeIf { it.id == id } }
        val ms = (total * 1000 / BYTES_PER_S).toInt()
        if (c != null) {
            val took = (System.currentTimeMillis() - c.started).coerceAtLeast(1)
            LogStore.i(TAG, "REC end ${Pii.num(id)} how=$how why=${Pii.num(why)} bytes=${Pii.num(total)} " +
                "have=${Pii.num(c.have)} ms=${Pii.num(ms)} pieces=${Pii.num(c.pieces)} " +
                "rate=${Pii.num(c.have * 1000 / took)}B/s gapMax=${Pii.num(c.gapMax)}ms " +
                "peak=${Pii.num(peak)}B fails=${Pii.num(fails)}")
        } else {
            LogStore.i(TAG, "REC end ${Pii.num(id)} how=$how why=${Pii.num(why)} bytes=${Pii.num(total)} (no clip here)")
        }
        val ctx = svc.applicationContext
        when (how) {
            HOW_SEND -> {
                if (c == null || c.convoId == null || c.have < total || total <= 0) {
                    finish(c)
                    WatchNotice.post(ctx, "Voice message not sent",
                        if (c == null || c.have < total) "Part of it didn't reach the phone" else "The chat changed on the phone")
                    return
                }
                synchronized(lock) { if (clip === c) clip = null }
                watchdog?.cancel()
                release()
                svc.scope.launch { send(ctx, svc.scope, c, ms) }
            }
            HOW_FAILED -> {
                finish(c)
                WatchNotice.post(ctx, failTitle(why), failText(why))
            }
            else -> finish(c)
        }
    }

    private fun failTitle(why: Int): String = when (why) {
        WHY_DENIED -> "Allow the microphone"
        WHY_BUSY -> "Microphone busy"
        WHY_NO_MIC -> "Update your watch"
        else -> "Voice message not recorded"
    }

    private fun failText(why: Int): String = when (why) {
        WHY_DENIED -> "Allow the microphone for MirrorMsg in the Pebble app"
        WHY_BUSY -> "The watch's microphone is busy. Try again"
        WHY_NO_MIC -> "Update your watch to record voice messages"
        WHY_MEMORY -> "The watch had no room to record. Try again"
        else -> "Try again"
    }

    private suspend fun send(ctx: Context, scope: CoroutineScope, c: Clip, ms: Int) {
        val serviceId = c.serviceId
        val msvc = serviceId?.let { ServiceRegistry.byId(ctx, it) }
        val convoId = c.convoId ?: return
        val err = try {
            when {
                msvc == null -> "The account isn't signed in"
                !Media.engine.sendsVoice(msvc, convoId) -> "Voice messages can't be sent to this chat"
                else -> {
                    ReadMarks.answering(ctx, scope, msvc, convoId)   // answered, so read
                    Media.engine.sendVoice(ctx, msvc, convoId, c.file, ms)
                }
            }
        } catch (e: Exception) {
            LogStore.e(TAG, "REC send failed", e)
            "It couldn't be sent"
        }
        c.file.delete()
        if (err == null) {
            LogStore.i(TAG, "REC sent ${Pii.num(c.id)} svc=$serviceId ms=${Pii.num(ms)}")
            WatchNotice.post(ctx, "Voice message sent", "Sent (${mss(ms)})")
        } else {
            LogStore.w(TAG, "REC not sent ${Pii.num(c.id)} svc=$serviceId: ${Pii.err(err)}")
            WatchNotice.post(ctx, "Voice message not sent", err)
        }
    }

    private fun mss(ms: Int): String {
        val s = (ms + 500) / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }

    // The clip is over without a send: its file goes, and the alerts held for it.
    private fun finish(c: Clip?) {
        synchronized(lock) { if (c == null || clip === c) clip = null }
        c?.file?.delete()
        if (synchronized(lock) { clip == null }) {
            watchdog?.cancel()
            release()
        }
    }

    private fun release() {
        val run = synchronized(lock) { ArrayList(held).also { held.clear() } }
        if (run.isNotEmpty()) LogStore.i(TAG, "REC over: ${Pii.num(run.size)} held alert(s) go now")
        for (a in run) {
            try { a() } catch (e: Exception) { LogStore.e(TAG, "A held alert failed", e) }
        }
    }

    // A watch that went quiet (out of range, the app closed): after GIVE_UP_MS the clip
    // goes, with a notification, and so do the held alerts.
    private fun arm(svc: PebbleListenerService) {
        watchdog?.cancel()
        watchdog = svc.scope.launch {
            while (true) {
                delay(10_000)
                val c = synchronized(lock) { clip } ?: return@launch
                if (System.currentTimeMillis() - c.last < GIVE_UP_MS) continue
                LogStore.w(TAG, "REC ${Pii.num(c.id)}: the watch went quiet, dropped")
                synchronized(lock) { if (clip === c) clip = null }
                c.file.delete()
                release()
                WatchNotice.post(svc.applicationContext, "Voice message not sent", "The watch disconnected")
                return@launch
            }
        }
    }
}
