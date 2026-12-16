package com.dano.mirrormsg

import android.content.Context
import android.media.AudioManager
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** No messages, photos or card tokens persist past the current watch session.
 * Serialize arrivals and paging so a slow photo cannot reorder a burst. */
internal object WatchCards {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    @Volatile private var capable = false
    @Volatile private var ring: CardRing? = null

    @Synchronized fun reset() {
        capable = false
        ring = null
    }

    @Synchronized fun capabilities(ctx: Context, bits: Int, hello: Boolean) {
        if (bits and Schema.IMGCAP_CARD == 0) return reset()
        if (!capable || hello) {
            capable = true
            configure(ctx)
        }
    }

    @Synchronized fun configure(ctx: Context) {
        val app = ctx.applicationContext
        val active = capable && Mirror.watchAppOpen
        val next = if (active && Mirror.messageCards) ring ?: CardRing() else null
        ring = next
        if (active) scope.launch {
            lock.withLock {
                if (capable && ring === next) send(app, byteArrayOf(if (next == null) 0 else 1))
            }
        }
    }

    private suspend fun send(ctx: Context, frame: ByteArray): Boolean {
        repeat(3) { attempt ->
            if (attempt > 0) delay(120)
            if (!Mirror.watchAppOpen || !capable) return false
            try {
                val result = Mirror.sender(ctx).sendDataToPebble(Schema.WATCH_UUID,
                    mapOf(Schema.KEY_CARD_FRAME to PebbleDictionaryItem.Bytes(frame)), watches = null)
                if (!result.isNullOrEmpty() && result.values.none { it.toString().contains("fail", true) })
                    return true
            } catch (_: Exception) { /* Busy or disconnected. */ }
        }
        return false
    }

    fun offer(ctx: Context, service: String, chat: String, sender: String, body: String,
              fallback: () -> Unit): Boolean {
        val session = ring ?: return false
        if (!Mirror.watchAppOpen || !Mirror.messageCards) return false
        scope.launch {
            lock.withLock {
                val photo = runCatching { MapCard.photo(ctx, chat, service) }.getOrNull()
                if (ring !== session) {
                    fallback()
                    return@withLock
                }
                val name = sender.ifBlank { ServiceRegistry.byId(ctx, service)?.displayName.orEmpty() }
                val entry = session.add(service, chat, EmojiSub.forFonts(name), EmojiSub.forFonts(body), photo)
                val tone = Mirror.favoriteTones.resolve(Mirror.tones, service, chat).active
                if (!send(ctx, session.frame(entry, tone))) fallback()
            }
        }
        return true
    }

    fun event(ctx: Context, value: Int) {
        val session = ring ?: return
        val token = value ushr 8
        scope.launch {
            lock.withLock {
                if (ring !== session || !Mirror.watchAppOpen) return@withLock
                when (value and 255) {
                    1 -> session.find(token)?.let { LiveRouter.openFromCard(it.chat, it.service, null) }
                    2, 3 -> session.page(token, (value and 255) == 2)?.let { send(ctx, it) }
                }
            }
        }
    }

    // Pebble's track source handles transport. Volume belongs to the Android
    // media stream, independent of the watch notification level.
    fun volume(ctx: Context, value: Int) {
        if (ring == null || !Mirror.watchAppOpen) return
        val direction = when (value) {
            10 -> AudioManager.ADJUST_RAISE
            11 -> AudioManager.ADJUST_LOWER
            else -> return
        }
        try {
            val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (!audio.isVolumeFixed) audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
        } catch (_: SecurityException) { /* Device policy can disallow volume changes. */ }
    }
}
