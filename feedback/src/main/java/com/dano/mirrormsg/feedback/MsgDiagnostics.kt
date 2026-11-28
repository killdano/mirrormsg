package com.dano.mirrormsg.feedback

import android.content.Context
import android.os.Build
import com.mirrorapps.kit.MirrorAppsKit
import com.mirrorapps.kit.sessions.SessionRecorder
import com.mirrorapps.kit.sessions.SessionSpec
import com.mirrorapps.kit.sessions.SharingWording
import org.json.JSONObject

/**
 * "Diagnostic logs": the user's switch for sending MirrorMsg's diagnostic
 * logs to the reviewer, session app `mirrormsg` in the backend's
 * trip-review/SPEC.md. The row and its consent and delete dialogs are
 * mirrorapps-kit's "Share my ..." row (the one Dash uses for its trips); the
 * words are here. Off by default; the owner's code always records, so for
 * it the row is on and can't be switched. Shown on the Feedback screen,
 * only while a code is set.
 *
 * The recorder starts with the kit ([MsgFeedback.init]). Nothing adds
 * events or log lines to it yet, so every window is empty and none is
 * uploaded: the switch only tells the backend the user's answer.
 */
internal object MsgDiagnostics {

    /** The session app and chunk source. Wire values: never rename them. */
    private const val SESSION_APP = "mirrormsg"

    /**
     * Version of the consent wording below; the backend's `CONSENT_VERSION`
     * is the lowest it accepts. If the meaning changes, bump both together.
     */
    const val CONSENT_VERSION = 1

    val recorder = SessionRecorder(
        SessionSpec(
            app = SESSION_APP,
            source = SESSION_APP,
            platform = SESSION_APP,
            consentVersion = CONSENT_VERSION,
            sessionPrefix = SESSION_APP,
            prefsName = "mirrormsg_diagnostics",
            client = { clientInfo() },
            noun = "diagnostics",
        ),
    )

    /** After MirrorAppsKit.init. Safe to call more than once. */
    fun start(context: Context) {
        recorder.start(context)
    }

    private fun clientInfo(): JSONObject {
        val host = MirrorAppsKit.config.host
        return JSONObject()
            .put("name", host.name)
            .put("version", host.versionName)
            .put("versionCode", host.versionCode)
            .put("platform", "android")
            .put("sdk", Build.VERSION.SDK_INT)
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
    }

    /** The words of the "Diagnostic logs" row and its dialogs. */
    val wording = SharingWording(
        rowLabel = "Diagnostic logs",
        rowHelp = "Send how the app is working to the developer, to help fix problems. " +
            "Never your messages.",
        ownerHelp = "Always on for the developer's access code.",
        deleteLink = "Delete my logs",
        consentTitle = "Share diagnostic logs with the developer?",
        // Version CONSENT_VERSION. If the meaning changes, bump it here and
        // on the backend together.
        consentParagraphs = listOf(
            "When this is on, MirrorMsg sends the developer a record of how it's working " +
                "while you use it: which apps' notifications it saw and how they were laid " +
                "out, whether each one reached your watch and how long that took, replies " +
                "sent from the watch, the watch's connection, battery saver, and the app's " +
                "own log.",
            "Your messages never leave your phone. Before anything is sent, message text " +
                "is replaced by its shape (letters become x, digits become 9) and names by " +
                "their length. Phone numbers, email addresses and access codes are removed.",
            "The developer and an AI reviewer will see it. It's used only to find and fix " +
                "problems so MirrorMsg works better with your apps and your watch. Never " +
                "sold, never shared, never used for ads.",
            "Everything is deleted 30 days after it's sent. You can turn this off at any " +
                "time and delete everything you've shared right away.",
            "Thank you. Real use on other phones helps more than anything.",
        ),
        consentAccept = "Share diagnostic logs",
        // MirrorMsg's privacy page doesn't cover this yet: the Play build
        // has no Feedback screen, so nothing is linked.
        privacyUrl = null,
        deleteTitle = "Delete my logs?",
        deleteText = "Every log you've shared is deleted now, and sharing turns off.",
        deleted = { n -> if (n == 1) "Deleted 1 day of logs" else "Deleted $n days of logs" },
        unreachableRetry = "Couldn't connect. Will retry.",
        unreachable = "Couldn't connect. Try again.",
    )
}
