package com.dano.mirrormsg

import io.rebble.pebblekit2.common.model.TransmissionResult
import io.rebble.pebblekit2.common.model.WatchIdentifier

/**
 * How a thread push went: [sent], what its frame carried, when a watch took it; else
 * [err], why none has it, as the `forward via=thread` event's code word.
 */
internal class ThreadPush private constructor(val sent: ThreadSize.Sent?, val err: String?) {
    companion object {
        /** No frame went out: nothing may be sent to the watch, or the push threw. */
        val NOT_SENT = ThreadPush(null, "NotSent")

        /** A frame carrying [sent] went out, and this is the send's [answer]. */
        fun of(answer: Map<WatchIdentifier, TransmissionResult>?, sent: ThreadSize.Sent): ThreadPush {
            val err = WatchLaunch.refused(answer)
            return ThreadPush(sent.takeIf { err == null }, err)
        }
    }
}

/**
 * Each chat's MessageStore.version (message count + newest id) as the last thread push a
 * watch took carried it. One no watch took changes nothing here.
 */
internal class ThreadsSent {
    private val versions = HashMap<String, String>()

    @Synchronized
    fun note(convoId: String, version: String, push: ThreadPush) {
        if (push.sent != null) versions[convoId] = version
    }

    /** Whether the watch was sent [convoId] as it is at [version]. */
    @Synchronized
    fun has(convoId: String, version: String): Boolean = versions[convoId] == version
}
