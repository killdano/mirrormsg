package com.dano.mirrormsg.feedback

import com.dano.mirrormsg.Diag
import com.mirrorapps.kit.privacy.ShapeFilter
import com.mirrorapps.kit.sessions.Carry
import com.mirrorapps.kit.sessions.SessionChunks

/**
 * Test builds: where the app's [Diag] events and log lines go, the
 * diagnostic logs' recorder ([MsgDiagnostics]). Message text ([Diag.Text])
 * becomes its shape and names ([Diag.Name]) their length here, before
 * anything is recorded; the upload check (ChunkGate) checks every text again
 * right before it leaves the phone.
 */
internal object MsgDiagSink : Diag.Sink {

    override val active: Boolean get() = MsgDiagnostics.recording

    override fun log(t: Long, level: String, tag: String, msg: String) {
        MsgDiagnostics.log(t, "$level/$tag: $msg")
    }

    override fun event(kind: String, fields: Map<String, Any?>, worthy: Boolean, carry: Boolean) {
        val details = LinkedHashMap<String, Any?>(fields.size)
        for ((k, v) in fields) details[k] = safe(v)
        // A connection change (the watchapp opened or closed) is kept even when
        // nothing else happens in its window: it moves on to the next upload. So
        // does an event the app marks [carry] (a silenced or muted message), but
        // under an allowance of its own: a busy muted chat's hundreds of
        // messages never push a connection change out.
        val moves = when {
            kind == "conn" -> Carry.ALL
            carry -> Carry.BULK
            else -> Carry.NO
        }
        MsgDiagnostics.add(
            SessionChunks.event(System.currentTimeMillis(), kind, details),
            notif = kind == "notif",
            worthy = worthy,
            carry = moves,
        )
    }

    private fun safe(v: Any?): Any? = when (v) {
        is Diag.Text -> ShapeFilter.shapeJson(v.value)
        is Diag.Name -> ShapeFilter.nameJson(v.value)
        is Collection<*> -> v.map { safe(it) }
        else -> v
    }
}
