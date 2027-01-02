package com.dano.mirrormsg

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Only a local read can delay SHOW. A burst of cards shares one background lookup per chat. */
internal class CardPhotos(private val scope: CoroutineScope) {
    private val pending = ConcurrentHashMap.newKeySet<Pair<String, String>>()

    suspend fun pixels(service: String, chat: String, cached: () -> ByteArray?, fetch: () -> Unit): ByteArray? {
        val read = scope.async(Dispatchers.IO) {
            cached()?.let { return@async it }
            val key = service to chat
            // Sibling of the read: the card can go out while the network is still busy.
            if (pending.add(key)) scope.launch(Dispatchers.IO) {
                try { fetch() } finally { pending.remove(key) }
            }
            null
        }
        return withTimeoutOrNull(MapCardRules.PHOTO_WAIT_MS) { read.await() }
    }
}

/** An empty marker, named by the avatar cache. A new photo id always takes precedence. */
internal class CardPhotoMiss(private val file: File, private val ttl: Long) {
    fun resolve(known: String?, now: Long, lookup: () -> String?): String? {
        if (known != null) return known
        if (skipLookup(now)) return null
        // Exceptions leave no marker, so a transient failure can be retried.
        return lookup().also { if (it == null) remember(now) }
    }

    fun skipLookup(now: Long): Boolean {
        val at = file.lastModified()
        return at > 0 && now - at in 0 until ttl
    }

    fun remember(at: Long) {
        if (file.lastModified() == at) return
        try {
            file.writeText("")
            if (!file.setLastModified(at)) file.delete()
        } catch (_: java.io.IOException) {}
    }

    fun clear() { file.delete() }
}
