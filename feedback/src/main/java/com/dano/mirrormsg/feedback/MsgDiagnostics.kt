package com.dano.mirrormsg.feedback

import android.content.Context
import android.os.Build
import com.mirrorapps.kit.KitHost
import com.mirrorapps.kit.sessions.SessionRecorder
import com.mirrorapps.kit.sessions.SessionSpec
import com.mirrorapps.kit.sessions.SharingWording
import org.json.JSONObject

/**
 * "Diagnostic logs": the user's opt-in to sending MirrorMsg's diagnostics to
 * the reviewer, as session app `mirrormsg` (`trip-review/SPEC.md` in the
 * backend repo). The Feedback screen shows the switch with the kit's
 * "Share my …" row and dialogs ([com.mirrorapps.kit.sessions.SessionSharingSection]):
 * off by default, on only after the consent dialog, always on for the owner's
 * code, shown only while a code is set.
 *
 * The recorder answers the backend's enabled check and sends the consent.
 * Nothing calls [SessionRecorder.add] or [SessionRecorder.onLog] yet, and
 * the kit never uploads a window with nothing in it, so this sends no logs
 * and no events. Hooks that add them must first shape every text that came
 * from a notification, a conversation or a reply (`ShapeFilter`), so no
 * message content leaves the phone in any logs mode.
 */
object MsgDiagnostics {

    /**
     * Wording version of [wording]'s consent text. Matches `CONSENT_VERSION`
     * on the backend; if the meaning changes, bump both together.
     */
    const val CONSENT_VERSION = 1

    @Volatile
    private var host: KitHost? = null

    val recorder = SessionRecorder(
        SessionSpec(
            app = MsgFeedback.APP,
            source = "mirrormsg",
            platform = "mirrormsg",
            consentVersion = CONSENT_VERSION,
            sessionPrefix = "msg",
            prefsName = "mirrormsg_diagnostics",
            client = { clientInfo() },
            noun = "diagnostic logs",
        ),
    )

    /** The words of the "Diagnostic logs" row and its dialogs. */
    val wording = SharingWording(
        rowLabel = "Diagnostic logs",
        rowHelp = "Send MirrorMsg's logs to the developer to help fix problems. Never your messages.",
        ownerHelp = "Always on for the developer's code.",
        deleteLink = "Delete my diagnostic logs",
        consentTitle = "Share diagnostic logs with the developer?",
        // Version CONSENT_VERSION. If the meaning changes, bump it here and
        // on the backend together.
        consentParagraphs = listOf(
            "When this is on, MirrorMsg sends the developer a record of how it worked while " +
                "you use it: which apps' notifications it saw and how they were laid out, " +
                "whether each one reached your watch and how long that took, replies from " +
                "the watch, the watch connection, battery saver, and MirrorMsg's own log.",
            "Your messages are never sent. On your phone, before anything leaves it, message " +
                "text becomes its shape (letters become x, digits 9), names become their " +
                "length, and phone numbers, emails and codes are removed.",
            "\"Logs in bug reports\" applies here too: Redacted also hides chat ids, links and " +
                "error text, and None sends nothing.",
            "The developer and an AI reviewer will see it. It's used only to find and fix " +
                "problems in MirrorMsg. Never sold, never shared, never used for ads.",
            "Everything is deleted 30 days after it's sent. You can turn this off at any time " +
                "and delete everything you've shared right away.",
        ),
        consentAccept = "Share diagnostic logs",
        privacyUrl = null,
        deleteTitle = "Delete your diagnostic logs?",
        deleteText = "All the diagnostic logs you've shared are deleted now, and sharing turns off.",
        deleted = { n -> if (n == 1) "Deleted 1 day of logs" else "Deleted $n days of logs" },
        unreachableRetry = "Couldn't connect. Will retry.",
        unreachable = "Couldn't connect. Try again.",
    )

    /** Called from [MsgFeedback.init], after the kit is set up. */
    internal fun start(context: Context, host: KitHost) {
        this.host = host
        recorder.start(context)
    }

    private fun clientInfo(): JSONObject {
        val h = host
        return JSONObject()
            .put("name", "MirrorMsg")
            .put("version", h?.versionName ?: "?")
            .put("versionCode", h?.versionCode ?: 0L)
            .put("platform", "android")
            .put("sdk", Build.VERSION.SDK_INT)
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
    }
}
