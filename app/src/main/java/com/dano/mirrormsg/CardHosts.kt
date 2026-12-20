package com.dano.mirrormsg

import android.content.Context
import io.rebble.pebblekit2.common.model.PebbleDictionary
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Card hosts: other watch apps that include the shared message cards.
 *
 * A watch app that lists this app in its `companionApp` sends the cards' hello
 * when it starts: the cards' protocol version, what it can show and its inbox
 * size. This answers with the phone's protocol version and what it will send.
 * Nothing else goes to a host yet; no message reaches another app until the
 * user turns that app on.
 *
 * The cards' keys sit in a range reserved for them, [CARD_KEY_FIRST] to [CARD_KEY_LAST],
 * so a host app's own keys never collide with them. They're the cards' contract
 * with their host apps, not this app's watchapp's, so they live here and not
 * in [Schema]. Append only: a number is never reused or renumbered.
 *
 * Mixed versions: a host whose hello gets no answer (a phone without this) shows
 * no cards and waits for nothing; a hello from a newer host is answered with
 * this phone's version, and the host sends only what both understand.
 */
object CardHosts {
    private const val TAG = "CardHosts"

    /** The cards' protocol version this phone speaks. */
    const val PROTO = 1

    /** The reserved range. */
    const val CARD_KEY_FIRST: UInt = 0x4D4D4300u
    const val CARD_KEY_LAST: UInt = 0x4D4D43FFu

    /** Int32, both ways: the sender's protocol version. Its presence makes a message a hello. */
    const val HELLO: UInt = 0x4D4D4300u

    /** Int32 bits, both ways: the watch's what it can show; the phone's what it will send. */
    const val FEATURES: UInt = 0x4D4D4301u

    /** Int32, watch to phone: the host app's inbox size in bytes. */
    const val INBOX: UInt = 0x4D4D4302u

    /** What this phone sends a host: nothing beyond the answer yet. */
    const val SENDS = 0

    /** Hosts that said hello since the phone app started, and their protocol version. */
    private val hosts = ConcurrentHashMap<UUID, Int>()

    /** A short, stable label for a host app in the log: its UUID's first block. */
    private fun hostId(uuid: UUID): String = uuid.toString().substringBefore('-')

    private fun int(data: PebbleDictionary, key: UInt): Int? =
        (data[key] as? PebbleDictionaryItem.Int32)?.value

    /** Whether a message from another watch app is the cards' hello. */
    fun isHello(data: PebbleDictionary): Boolean = data[HELLO] != null

    /** A hello from [uuid]: note the host. The answer is [answer], sent after the ack. */
    fun onHello(uuid: UUID, data: PebbleDictionary) {
        val proto = int(data, HELLO) ?: 0
        val features = int(data, FEATURES) ?: 0
        val inbox = int(data, INBOX) ?: 0
        val again = hosts.put(uuid, proto) != null
        val id = hostId(uuid)
        LogStore.i(TAG, "Card host hello from app $id: protocol ${Pii.num(proto)}, " +
            "features ${Pii.num(features)}, inbox ${Pii.num(inbox)} B" +
            (if (again) " (again)" else ""))
    }

    /** The answer to a hello: this phone's version and what it will send. */
    fun answerFrame(): Map<UInt, PebbleDictionaryItem> = mapOf(
        HELLO to PebbleDictionaryItem.Int32(PROTO),
        FEATURES to PebbleDictionaryItem.Int32(SENDS),
    )

    /** Answers [uuid]'s hello. */
    suspend fun answer(ctx: Context, uuid: UUID) {
        val id = hostId(uuid)
        try {
            val r = Mirror.sender(ctx).sendDataToPebble(uuid, answerFrame(), watches = null)
            LogStore.i(TAG, "Card host app $id answered: ${Pii.err(r)}")
        } catch (e: Exception) {
            LogStore.e(TAG, "Card host app $id: answer failed", e)
        }
    }

    /** A watch app other than this app's opened: logged only for one that said hello. */
    fun onOpened(uuid: UUID) {
        if (!hosts.containsKey(uuid)) return
        val id = hostId(uuid)
        LogStore.i(TAG, "Card host app $id opened")
    }

    /** A watch app other than this app's closed: logged only for one that said hello. */
    fun onClosed(uuid: UUID) {
        if (!hosts.containsKey(uuid)) return
        val id = hostId(uuid)
        LogStore.i(TAG, "Card host app $id closed")
    }
}
