package com.dano.mirrormsg.feedback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.mirrorapps.kit.LogsMode
import com.mirrorapps.kit.MirrorAppsKit
import com.mirrorapps.kit.sessions.Carry
import com.mirrorapps.kit.sessions.SessionChunks
import com.mirrorapps.kit.sessions.SessionRecorder
import com.mirrorapps.kit.sessions.SessionSpec
import com.mirrorapps.kit.sessions.SharingWording
import org.json.JSONObject

/**
 * "Diagnostic logs": MirrorMsg's diagnostic logs for the reviewer, session
 * app `mirrormsg` in the backend's trip-review/SPEC.md. The row and its
 * consent and delete dialogs are mirrorapps-kit's "Share my ..." row (the one
 * Dash uses for its trips); the words are here. Off by default; the owner's
 * code always records, so for it the row is on and can't be switched. Shown
 * on the Feedback screen, only while a code is set.
 *
 * What's recorded comes from the app (its `Diag` events and its log, through
 * [add] and [log]) and from the power receiver here. The "Logs in bug
 * reports" setting applies: None records nothing and sends nothing
 * ([ChunkGate] refuses every chunk); Full and Redacted are what
 * [MsgLogFilter] does to every line and every event text right before upload.
 *
 * The recorder starts with the kit ([MsgFeedback.init]), when the app's
 * process starts.
 */
object MsgDiagnostics {

    /** The session app and chunk source. Wire values: never rename them. */
    private const val SESSION_APP = "mirrormsg"

    /**
     * Version of the consent wording below; the backend's `CONSENT_VERSION`
     * is the lowest it accepts. If the meaning changes, bump both together.
     */
    const val CONSENT_VERSION = 1

    internal val recorder = SessionRecorder(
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

    @Volatile
    private var app: Context? = null

    /**
     * True while recording: the backend says to record for this code, and
     * "Logs in bug reports" isn't None.
     */
    val recording: Boolean
        get() {
            if (!recorder.isRecording) return false
            val c = app ?: return false
            return MsgFeedback.logsMode(c) != LogsMode.NONE
        }

    /**
     * One event (`SessionChunks.event`); texts already shaped. [notif] puts it
     * under the notification cap. [carry]: a state change that must reach the
     * reviewer even when its window holds no message activity (the recorder
     * moves it on to the next window that's uploaded).
     */
    fun add(event: JSONObject, notif: Boolean, worthy: Boolean, carry: Carry = Carry.NO) {
        if (recording) recorder.add(event, isNotif = notif, worthy = worthy, carry = carry)
    }

    /** One log line, as the app wrote it (tags in: the upload check shapes them). Must not log. */
    fun log(t: Long, line: String) {
        if (recording) recorder.onLog(t, line)
    }

    /** After MirrorAppsKit.init. Safe to call more than once. */
    internal fun start(context: Context) {
        val c = context.applicationContext
        if (app != null) return
        app = c
        recorder.start(c)
        startPower(c)
    }

    // ---- Power: Doze, battery saver, battery level ------------------------------

    private var powerReceiver: BroadcastReceiver? = null

    private fun startPower(c: Context) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                power(ctx, PowerWhy.of(intent.action))
            }
        }
        val filter = IntentFilter().apply { PowerWhy.ACTIONS.forEach { addAction(it) } }
        try {
            ContextCompat.registerReceiver(c, r, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            powerReceiver = r
        } catch (t: Throwable) {
            MirrorAppsKit.config.logSource.w("Feedback", "Diagnostic logs: no power events", t)
        }
    }

    /** A `power` event: what changed ([why]) and the state now. */
    private fun power(c: Context, why: String?) {
        if (!recording) return
        try {
            val pm = c.getSystemService(Context.POWER_SERVICE) as PowerManager
            val bm = c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            add(
                SessionChunks.event(
                    System.currentTimeMillis(),
                    "power",
                    linkedMapOf(
                        "why" to why,
                        "doze" to pm.isDeviceIdleMode,
                        "battery_saver" to pm.isPowerSaveMode,
                        "battery_pct" to bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
                        "charging" to bm.isCharging,
                        "unrestricted" to pm.isIgnoringBatteryOptimizations(c.packageName),
                    ),
                ),
                notif = false,
                worthy = false,
                // Only the newest power state moves on past idle windows.
                carry = Carry.LATEST,
            )
        } catch (_: Throwable) {
        }
    }

    /** The power state now, as a `power` event (the reviewer's starting point). */
    fun powerNow() {
        app?.let { power(it, PowerWhy.SNAPSHOT) }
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
            .put("logs", app?.let { MsgFeedback.logsMode(it).wire } ?: JSONObject.NULL)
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
                "while you use it: which networks messages came from and how they were laid " +
                "out, whether each one reached your watch and how long that took, replies " +
                "sent from the watch, the watch's connection, battery saver, and the app's " +
                "own log.",
            "Your messages never leave your phone. Before anything is sent, message text " +
                "is replaced by its shape (letters become x, digits become 9) and names by " +
                "their length. Phone numbers, email addresses and access codes are removed.",
            "\"Logs in bug reports\" on this screen applies too: Redacted also hides ids, " +
                "links and error details, and None sends nothing at all.",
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

/**
 * The `why` of a `power` event: the broadcast's action, its last part in
 * lowercase (`action_power_connected`, `device_idle_mode_changed`), or
 * [SNAPSHOT]. [WORDS] are every value it can take, which the upload's word
 * check keeps as they are ([LogWords]).
 */
internal object PowerWhy {

    /** The broadcasts [MsgDiagnostics] records a `power` event for. */
    val ACTIONS = listOf(
        PowerManager.ACTION_POWER_SAVE_MODE_CHANGED,
        PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED,
        Intent.ACTION_BATTERY_LOW,
        Intent.ACTION_BATTERY_OKAY,
        Intent.ACTION_POWER_CONNECTED,
        Intent.ACTION_POWER_DISCONNECTED,
    )

    /** The power state at the start, not a change. */
    const val SNAPSHOT = "snapshot"

    fun of(action: String?): String? = action?.substringAfterLast('.')?.lowercase()

    val WORDS: List<String> = ACTIONS.mapNotNull { of(it) } + SNAPSHOT
}
