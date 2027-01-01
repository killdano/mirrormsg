package com.dano.mirrormsg.feedback

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import com.dano.mirrormsg.ConnDiag
import com.dano.mirrormsg.FbEventLog
import com.dano.mirrormsg.GoogleLiveness
import com.dano.mirrormsg.Diag
import com.dano.mirrormsg.LogStore
import com.dano.mirrormsg.HomeViews
import com.dano.mirrormsg.MainActivity
import com.dano.mirrormsg.MapCardRules
import com.dano.mirrormsg.ServiceRegistry
import com.dano.mirrormsg.Vault
import com.dano.mirrormsg.WatchLaunch
import com.dano.mirrormsg.WatchLink
import com.dano.mirrormsg.testbuild.TestBuilds
import com.mirrorapps.kit.KitHost
import com.mirrorapps.kit.KitLog

/**
 * Debug (test) builds: the Feedback screen from the feedback module, set up
 * with MirrorMsg's log, its bug-report sections ([MsgBundle]) and the owner
 * code, which is sealed in the app's [Vault]. The owner code is also the
 * test-build updater's credential ([ownerCode], testbuild/TestBuilds.kt). The
 * Feedback screen asks for it only while none is set; Settings > Test builds
 * changes or clears it ([editOwnerCode]). The release source set has a no-op
 * copy of this object.
 *
 * The kit is set up when the app's process starts ([start], from TestBuildApp),
 * so the diagnostic logs ([MsgDiagSink]) record whether or not the Feedback
 * screen was opened.
 */
internal object FeedbackFlavor {
    val available: Boolean = true

    private const val PREFS = "mirrormsg_feedback_code"
    private const val KEY_CODE = "owner_code"

    /** The Feedback screen's request code; its result is a home tab tapped there. */
    private const val REQ_FEEDBACK = 9310

    /**
     * Opens the Feedback screen as the home screen's last tab: it draws [tabs]
     * (the other tabs' labels, in order) with Feedback selected after them.
     */
    /**
     * When the app's process starts: sets up the kit and the diagnostic logs.
     * Without a code nothing is recorded or asked; with one, the backend says
     * whether to record (always for the owner's code).
     */
    fun start(context: Context) {
        try {
            init(context)
            Diag.sink = MsgDiagSink
            MsgDiagnostics.powerNow()
            WatchLink.start(context)
        } catch (t: Throwable) {
            LogStore.e(TAG, "Feedback: diagnostic logs didn't start", t)
        }
    }

    fun open(activity: Activity, tabs: List<String>) {
        try {
            init(activity)
            MsgFeedback.open(activity, tabs, REQ_FEEDBACK)
        } catch (t: Throwable) {
            LogStore.e(TAG, "Feedback: couldn't open", t)
        }
    }

    /**
     * For the home screen's onActivityResult: the position in open's tabs of the
     * tab tapped on the Feedback screen, or -1 (Back, or another screen's result).
     */
    fun tabChosen(requestCode: Int, resultCode: Int, data: Intent?): Int =
        if (requestCode == REQ_FEEDBACK) MsgFeedback.tabChosen(resultCode, data) else -1

    /**
     * The owner code saved on the Feedback screen, or null. Read from the
     * vault each time, so it works before the Feedback screen was ever opened.
     */
    fun ownerCode(context: Context): String? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Vault.getString(prefs, KEY_CODE).trim().ifEmpty { null }
    }

    /** Whether an owner code is saved (Settings > Test builds shows it). */
    fun hasOwnerCode(context: Context): Boolean = ownerCode(context) != null

    /**
     * Settings > Test builds: paste a new owner code, or clear the saved one.
     * [onChanged] runs after either, on the main thread.
     */
    fun editOwnerCode(activity: Activity, onChanged: () -> Unit) {
        try {
            val hasCode = hasOwnerCode(activity)
            val pad = (20 * activity.resources.displayMetrics.density).toInt()
            val field = EditText(activity).apply {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                hint = if (hasCode) "Saved (paste to replace)" else "Access code"
            }
            val box = FrameLayout(activity).apply {
                setPadding(pad, pad / 2, pad, 0)
                addView(field)
            }
            val builder = AlertDialog.Builder(activity)
                .setTitle("Owner code")
                .setMessage(
                    "Paste your access code. It's stored encrypted on this phone and only " +
                        "sent with your Feedback messages."
                )
                .setView(box)
                .setPositiveButton("Save") { _, _ ->
                    val v = field.text.toString().trim()
                    if (v.isNotEmpty()) setOwnerCode(activity, v, onChanged)
                }
                .setNegativeButton("Cancel", null)
            if (hasCode) builder.setNeutralButton("Clear") { _, _ -> setOwnerCode(activity, null, onChanged) }
            builder.show()
        } catch (t: Throwable) {
            LogStore.e(TAG, "Feedback: couldn't open the owner code dialog", t)
        }
    }

    /** Saves (or with null, clears) the owner code where the Feedback screen keeps it. */
    private fun setOwnerCode(context: Context, value: String?, onChanged: () -> Unit) {
        try {
            init(context)
            MsgFeedback.setOwnerCode(value)
            LogStore.i(TAG, if (value == null) "Feedback: owner code cleared" else "Feedback: owner code saved")
        } catch (t: Throwable) {
            LogStore.e(TAG, "Feedback: couldn't save the owner code", t)
        }
        onChanged()
    }

    private fun init(context: Context) {
        if (MsgFeedback.isInitialized) return
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val info = app.packageManager.getPackageInfo(app.packageName, 0)
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        MsgFeedback.init(
            app,
            MsgFeedback.Host(
                host = KitHost("MirrorMsg", info.versionName ?: "?", code, debug = true),
                log = MsgKitLog,
                bundle = MsgBundle,
                loadCode = { Vault.getString(prefs, KEY_CODE).ifEmpty { null } },
                saveCode = {
                    Vault.putString(prefs, KEY_CODE, it ?: "")
                    if (!it.isNullOrBlank()) TestBuilds.ownerCodeSet()
                },
                // The networks' ids ("whatsapp", "tgnative") are code words, never accounts;
                // so are Dash's answers to a message card ("shown", "not_shown"), and the
                // networks' connection words (Google's alert names, "PingFailed") and the
                // Messenger bridge's event types ("TABLEDUMP", "FBIMG"), and how a launch
                // of the watchapp went ("launch_timeout").
                extraWords = {
                    ServiceRegistry.available(app).map { it.id } + MapCardRules.WORDS + ConnDiag.WORDS +
                        GoogleLiveness.WORDS + FbEventLog.WORDS + WatchLaunch.WORDS
                },
                // A Feedback screen the share sheet opened ("Feedback") draws
                // the home tabs too; a tap on one opens the home screen on it.
                homeTabs = MainActivity.HOME_TABS.map { it.first },
                navigation = { activity, labels, choose ->
                    HomeViews(activity).navigation(labels + "Feedback", labels.size, choose)
                },
                openHome = { activity, position -> openHome(activity, position) },
            ),
        )
        LogStore.i(TAG, "Feedback: kit set up")
    }

    /**
     * A home tab tapped on a Feedback screen that the share sheet opened over
     * another app: MirrorMsg's home screen, in its own task, on that tab.
     * Whatever MirrorMsg had open over its home screen (its own Feedback
     * screen, say) closes, as the tab row there would.
     */
    private fun openHome(activity: Activity, position: Int) {
        val tab = MainActivity.HOME_TABS.getOrNull(position)?.second ?: return
        activity.startActivity(
            Intent(activity, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(MainActivity.EXTRA_HOME_TAB, tab),
        )
    }

    private const val TAG = "Feedback"
}

/**
 * The kit logs into the app's log, and a bug report attaches that log. Every
 * line in it was scrubbed when it was written (LogStore.scrub), and goes
 * through the log filter before it's attached (MsgFeedback.reportLog): tagged
 * names and message text become lengths and shapes, and any word that isn't
 * one of the app's own log words becomes its shape.
 */
private object MsgKitLog : KitLog {
    override fun d(tag: String, message: String) = LogStore.d(tag, message)
    override fun i(tag: String, message: String) = LogStore.i(tag, message)
    override fun w(tag: String, message: String, t: Throwable?) =
        LogStore.w(tag, message + (t?.let { " :: ${it.javaClass.simpleName}" } ?: ""))

    override fun snapshotForReport(): String = MsgFeedback.reportLog(LogStore.dumpTagged())
}
