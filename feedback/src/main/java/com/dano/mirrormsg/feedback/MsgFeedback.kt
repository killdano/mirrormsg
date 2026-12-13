package com.dano.mirrormsg.feedback

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.mirrorapps.kit.BundleContributor
import com.mirrorapps.kit.FeedbackOptions
import com.mirrorapps.kit.KitApp
import com.mirrorapps.kit.KitColors
import com.mirrorapps.kit.KitConfig
import com.mirrorapps.kit.KitHost
import com.mirrorapps.kit.KitLog
import com.mirrorapps.kit.KitTheme
import com.mirrorapps.kit.LogsMode
import com.mirrorapps.kit.MirrorAppsKit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient

/**
 * MirrorMsg's side of mirrorapps-kit's Feedback tab: the hub app id, the
 * app's colours, and the settings that belong to Feedback (the owner code,
 * "Logs in bug reports" and "Diagnostic logs", [MsgDiagnostics]). What only
 * the app knows (its log, its bug-report sections, where the code is
 * stored) comes in through [Host].
 *
 * A bug report never holds message text, contact or chat names, numbers or
 * account names: the app's log is scrubbed as it's written and goes through
 * [MsgLogFilter] before it's attached ([reportLog]), logcat is left out
 * ([FeedbackOptions.logcat] = false, because the bridges log there
 * unscrubbed), and the bundle sections are counts and states only. The
 * diagnostic logs ([MsgDiagnostics]) pass the same filter on upload.
 */
object MsgFeedback {

    /** The hub's app id. A wire value: never rename it. */
    const val APP = "mirrormsg"

    /** What the app supplies. */
    class Host(
        val host: KitHost,
        val log: KitLog,
        val bundle: BundleContributor,
        /** The stored owner code, or null. */
        val loadCode: () -> String?,
        /** Stores the owner code (null clears it). */
        val saveCode: (String?) -> Unit,
        /** Code words the log filter keeps besides the log's own (the networks' ids). */
        val extraWords: () -> Collection<String> = { emptyList() },
        /**
         * The home screen's other tabs, in order, for a Feedback screen the
         * share sheet opened ([SharedPictures]): it draws them like [open]'s.
         */
        val navigation: (Activity, List<String>, (Int) -> Unit) -> android.view.View,
        val homeTabs: List<String> = emptyList(),
        /** Opens the home screen on the tab at this position in [homeTabs]. */
        val openHome: (Activity, Int) -> Unit = { _, _ -> },
    )

    private const val PREFS = "mirrormsg_feedback"
    private const val KEY_LOGS = "logs_mode"

    private val code = MutableStateFlow<String?>(null)

    @Volatile
    private var host: Host? = null

    @Volatile
    private var mode: LogsMode? = null

    @Volatile
    private var appContext: Context? = null

    val isInitialized: Boolean get() = host != null

    /** The owner code right now (null when none is set). */
    val ownerCode: StateFlow<String?> get() = code

    /** Sets up the kit. Safe to call more than once; the first call wins. */
    @Synchronized
    fun init(context: Context, host: Host) {
        if (this.host != null) return
        val app = context.applicationContext
        appContext = app
        code.value = runCatching { host.loadCode() }.getOrNull()?.takeIf { it.isNotBlank() }
        LogWords.extra = host.extraWords
        // Every diagnostic-logs chunk passes ChunkGate on its way out: checked in
        // the "Logs in bug reports" mode, or not sent at all when that's None.
        val http = OkHttpClient.Builder()
            .addInterceptor(
                ChunkGate(
                    mode = { logsMode(app) },
                    words = { LogWords.get(app) },
                    onRefused = { why ->
                        if (why != "logs_none") host.log.w("Feedback", "Diagnostic logs: a chunk failed its check, not sent")
                    },
                ),
            )
            .build()
        MirrorAppsKit.init(
            app,
            KitConfig(
                apps = listOf(KitApp(APP, "MirrorMsg")),
                host = host.host,
                credential = code,
                logSource = host.log,
                theme = MsgTheme,
                bundleContributors = listOf(host.bundle),
                httpClient = http,
                feedback = FeedbackOptions(
                    logsMode = { logsMode(app) },
                    setLogsMode = { setLogsMode(app, it) },
                    installIdPrefs = PREFS,
                    logName = "log",
                    fullLogsText = "Full logs include the app's own log and its error details. " +
                        "Message text, names, numbers and email addresses never leave your phone, " +
                        "whatever you choose: they're replaced by their shape and length first. " +
                        "Logs go with a report you start, and with diagnostic logs if they're on. " +
                        "You can change this at the top of this screen.",
                    app = APP,
                    logcat = false,
                ),
            ),
        )
        this.host = host
        // The "Diagnostic logs" recorder, and the switch on the Feedback screen.
        try {
            MsgDiagnostics.start(app)
            host.log.i("Feedback", "Diagnostic logs: logs setting ${logsMode(app).wire}")
        } catch (t: Throwable) {
            host.log.w("Feedback", "Diagnostic logs: couldn't start", t)
        }
    }

    /**
     * The app's log as a bug report attaches it: every line through
     * [MsgLogFilter] in the "Logs in bug reports" mode (empty for None, which
     * attaches no log anyway).
     */
    fun reportLog(raw: String): String {
        val app = appContext ?: return ""
        val m = logsMode(app)
        if (m == LogsMode.NONE) return ""
        val words = LogWords.get(app)
        val full = m == LogsMode.FULL
        return raw.lineSequence().joinToString("\n") { MsgLogFilter.line(it, full, words) }
    }

    private const val EXTRA_TABS = "com.dano.mirrormsg.feedback.TABS"
    private const val EXTRA_TAB = "com.dano.mirrormsg.feedback.TAB"

    /**
     * Opens the Feedback screen as the last tab of the app's home screen: it
     * draws the home header and [tabs] (the other tabs' labels, in order) with
     * Feedback selected after them. Tapping one of them closes it with that
     * tab's position as the result ([tabChosen]). Neither way slides, so it
     * looks like a tab switch.
     */
    fun open(activity: Activity, tabs: List<String>, requestCode: Int) {
        activity.startActivityForResult(
            Intent(activity, FeedbackActivity::class.java).putExtra(EXTRA_TABS, tabs.toTypedArray()),
            requestCode,
        )
        // From Android 14 the Feedback screen turns its own transitions off.
        if (Build.VERSION.SDK_INT < 34) {
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(0, 0)
        }
    }

    /** The position of the home tab tapped on the Feedback screen, or -1 (Back). */
    fun tabChosen(resultCode: Int, data: Intent?): Int =
        if (resultCode == Activity.RESULT_OK) data?.getIntExtra(EXTRA_TAB, -1) ?: -1 else -1

    internal fun tabs(intent: Intent): List<String> =
        intent.getStringArrayExtra(EXTRA_TABS)?.toList().orEmpty()

    internal fun tabResult(position: Int): Intent = Intent().putExtra(EXTRA_TAB, position)

    /** The home tabs a Feedback screen opened from the share sheet draws. */
    internal fun navigation(activity: Activity, labels: List<String>, choose: (Int) -> Unit) =
        checkNotNull(host).navigation(activity, labels, choose)

    internal fun homeTabs(): List<String> = host?.homeTabs.orEmpty()

    /** A home tab tapped on a Feedback screen the share sheet opened: the app's home screen on that tab. */
    internal fun openHome(activity: Activity, position: Int) {
        val h = host ?: return
        try {
            h.openHome(activity, position)
        } catch (t: Throwable) {
            h.log.w("Feedback", "Share sheet: couldn't open the home screen", t)
        }
    }

    /** Pictures shared to MirrorMsg's "Feedback": into the chat's draft ([SharedPictures]). */
    internal fun shareIn(activity: Activity, intent: Intent) {
        val h = host ?: return
        try {
            SharedPictures.attach(activity, intent, h.log)
        } catch (t: Throwable) {
            h.log.w("Feedback", "Share sheet: couldn't attach the shared pictures", t)
        }
    }

    /** Saves the owner code; blank clears it. */
    fun setOwnerCode(value: String?) {
        val v = value?.trim()?.takeIf { it.isNotEmpty() }
        host?.saveCode?.invoke(v)
        code.value = v
    }

    /** "Logs in bug reports"; it applies to the diagnostic logs too. */
    fun logsMode(context: Context): LogsMode {
        mode?.let { return it }
        val wire = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LOGS, null)
        return (LogsMode.entries.firstOrNull { it.wire == wire } ?: LogsMode.REDACTED).also { mode = it }
    }

    fun setLogsMode(context: Context, mode: LogsMode) {
        val was = logsMode(context)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LOGS, mode.wire).apply()
        this.mode = mode
        if (mode != was) {
            host?.log?.i(
                "Feedback",
                "Logs setting ${mode.wire}" + when {
                    mode == LogsMode.NONE -> ": diagnostic logs record and send nothing"
                    was == LogsMode.NONE -> ": diagnostic logs record again"
                    else -> ""
                },
            )
        }
    }
}

/** MirrorMsg's palette, day and night (MainActivity's palette()). */
internal object MsgTheme : KitTheme {
    val accent = Color(0xFF7851E6)

    @Composable
    override fun colors(): KitColors = if (isSystemInDarkTheme()) {
        KitColors(
            bg = Color(0xFF101017),
            fg = Color(0xFFFAF9FF),
            cardBg = Color(0xFF1D1D27),
            cardDivider = Color(0xFF343240),
            sectionFg = Color(0xFFAAA7BC),
            helpFg = Color(0xFFAAA7BC),
            accent = accent,
            accentFg = Color.White,
            disabledFg = Color(0xFF5A5A60),
        )
    } else {
        KitColors(
            bg = Color(0xFFF5F5FB),
            fg = Color(0xFF1A1827),
            cardBg = Color.White,
            cardDivider = Color(0xFFE0DEEA),
            sectionFg = Color(0xFF605E72),
            helpFg = Color(0xFF605E72),
            accent = accent,
            accentFg = Color.White,
            disabledFg = Color(0xFFB0B0B8),
        )
    }
}
