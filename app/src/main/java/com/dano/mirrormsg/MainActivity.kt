package com.dano.mirrormsg

import com.dano.mirrormsg.feedback.FeedbackFlavor
import com.dano.mirrormsg.testbuild.TestBuilds
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import androidx.core.view.ViewCompat
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.LinearLayout
import android.text.InputType
import android.widget.EditText
import android.widget.TextView
import android.widget.ScrollView
import android.widget.FrameLayout
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.app.Dialog
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.provider.Settings
import fi.mirrormsg.mirrorbridge.Bridge
import fi.mirrormsg.mirrorbridge.EventSink
import fi.mirrormsg.mirrorbridge.GoogleVerification
import fi.mirrormsg.mirrorbridge.Mirrorbridge
import io.rebble.pebblekit2.common.model.PebbleDictionaryItem
import io.rebble.pebblekit2.client.PebbleSender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * MirrorMsg main activity.
 *
 * Login: built-in WebView (honest UA passes Google's gate) + CookieManager
 * harvest -> libgm. Pair once, persist session, restore on relaunch.
 * Pushes the conversation list to the watch on button tap.
 * PebbleListenerService handles tap-in requests from the watch.
 * Shared state (bridge, convoOrder, sender) lives in Mirror.
 */
class MainActivity : Activity() {

    private var webView: WebView? = null
    @Volatile private var paired = false
    private var statusView: TextView? = null
    private var homeShowing = false

    // Each component owns its own coroutine scope.
    private val pebbleScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val prefs by lazy { getSharedPreferences("mirrormsg", MODE_PRIVATE) }

    companion object {
        private const val TAG = "MirrorMsgSpike"
        private const val PREF_SESSION = MirrorConnections.PREF_SESSION   // sealed: Vault
        // The home tab showing, kept across a recreation (rotation, fold).
        private const val STATE_TAB = "home_tab"

        // The home tabs in the order they're drawn: label and activeTab value. The
        // Feedback screen (test builds) draws the same row from these labels.
        internal val HOME_TABS = listOf("Networks" to 0, "Status" to 2, "Settings" to 1)

        // An activeTab value to show: the tab tapped on a Feedback screen that the
        // share sheet opened over another app (test builds, FeedbackFlavor).
        internal const val EXTRA_HOME_TAB = "com.dano.mirrormsg.HOME_TAB"

        // False only when the process is freshly (re)created — i.e. a cold start /
        // launch-after-complete-close, NOT a foreground resume or config-change
        // Activity recreation (companion statics survive those within one process).
        private var coldStartHandled = false
        private const val MAX_CONVOS = 15
        private const val SNIPPET_MAX = 60

        private const val LOGIN_URL =
            "https://accounts.google.com/AccountChooser?continue=https://messages.google.com/web/config"

        private val COOKIE_URLS = listOf(
            "https://accounts.google.com",
            "https://messages.google.com",
            "https://www.google.com"
        )

        // A Gaia pairing request lives 300 s on Google's side (libgm sends it with
        // that TTL). Google normally answers "timed out" itself; when no answer comes
        // at all (the connection dropped while the phone slept), the confirm screen
        // gives the emoji up this long after it appeared.
        private const val PAIR_EXPIRE_MS = 330_000L

        // The pairing screens.
        private const val PAIR_NONE = 0
        private const val PAIR_STARTING = 1   // asking Google for an emoji
        private const val PAIR_CONFIRM = 2    // the emoji, to tap in Google Messages
        private const val PAIR_EXPIRED = 3    // the emoji ran out before it was tapped
        private const val PAIR_FAILED = 4     // Google said no, or the attempt broke
        private const val PAIR_VERIFYING = 5  // Google requested an extra security check
    }

    private val sink = object : EventSink {
        override fun onEvent(eventType: String, jsonPayload: String) {
            ConnDiag.bridgeEvent("google", eventType, jsonPayload)   // diagnostic logs: connection
            GoogleLiveness.onBridgeEvent(eventType, jsonPayload)
            when (eventType) {
                "MESSAGE"      -> {
                    LogStore.i(TAG, "MESSAGE ${Pii.msg(jsonPayload)}")
                    // Google's native long-poll: owner is always "google".
                    ingestLiveMessage("google", jsonPayload)
                }
                "CONVERSATION" -> {
                    LogStore.i(TAG, "CONVERSATION ${Pii.msg(jsonPayload)}")
                    // Conversation list changed — invalidate cached list.
                    Mirror.invalidateConvoList()
                    // Capture the account's own number from the live event (it's
                    // in simCard.SIMData and arrives regardless of watch state,
                    // unlike the push path which needs a reachable watch).
                    if (Mirror.accountNumber.isEmpty()) {
                        try {
                            val num = JSONObject(jsonPayload)
                                .optJSONObject("simCard")
                                ?.optJSONObject("SIMData")
                                ?.optString("formattedPhoneNumber") ?: ""
                            if (num.isNotEmpty()) Mirror.setAccountNumber(this@MainActivity, num)
                        } catch (e: Exception) { /* ignore parse miss */ }
                    }
                }
                "LOGGED_OUT"   -> {
                    LogStore.e(TAG, "Session died — clearing saved session.")
                    prefs.edit().remove(PREF_SESSION).apply()
                }
                "TYPING" -> { /* GoogleLiveness took it; never logged */ }
                else -> {
                    LogStore.d(TAG, "$eventType ${Pii.msg(jsonPayload)}")
                    // The Settings event (gmproto.Settings) fires on every connect
                    // and carries the account's own number. It arrives as protobuf
                    // text (not JSON), so pull formattedPhoneNumber with a regex.
                    // This is the most reliable capture point: the push path may
                    // serve cached convos (skipping listConversations) and a
                    // CONVERSATION event isn't always emitted.
                    if (Mirror.accountNumber.isEmpty() && jsonPayload.contains("formattedPhoneNumber")) {
                        val m = Regex("formattedPhoneNumber:\\\\?\"([^\"\\\\]+)").find(jsonPayload)
                        val num = m?.groupValues?.getOrNull(1) ?: ""
                        if (num.isNotEmpty()) {
                            Mirror.setAccountNumber(this@MainActivity, num)
                            LogStore.i(TAG, "Captured account number: ${Pii.name(num)}")
                        }
                    }
                }
            }
        }
    }

    /**
     * Live-message ingest. Forwards to LiveRouter (the process-lifetime home for
     * store + notify + force-open routing), which is safe to call whether or not
     * this Activity is alive. Google's long-poll EventSink calls this with
     * "google"; Beeper's per-network pumps call LiveRouter.ingestLiveMessage
     * directly with their own registry id. Kept here as a thin forwarder so the
     * existing sink call site is unchanged.
     */
    fun ingestLiveMessage(serviceId: String, jsonPayload: String) =
        LiveRouter.ingestLiveMessage(serviceId, jsonPayload)

    private val heapHandler = Handler(Looper.getMainLooper())
    private val heapRunnable = object : Runnable {
        override fun run() {
            LogStore.logHeap("periodic")
            heapHandler.postDelayed(this, 120_000L) // every 2 minutes
        }
    }
    private fun startHeapTimer() {
        heapHandler.removeCallbacks(heapRunnable)
        heapHandler.postDelayed(heapRunnable, 120_000L)
        LogStore.logHeap("startup")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Mirror.appContext = applicationContext
        Mirror.loadSettings(this)
        // Anchor the process. Before this, every network connection was
        // established here and nothing kept the process alive afterwards, so
        // Android reclaimed it after a few idle hours and notifications stopped
        // until the app was reopened. Idempotent — a no-op if already running
        // (e.g. started at boot, which is the normal case).
        MirrorForegroundService.start(this)
        LogStore.init(this)
        ServiceRegistry.ensureLoaded(this)   // discover installed network modules
        // Networks now starts collapsed into a single row per service. Open each
        // detail with all groups visible. This never changes group enablement.
        if (!coldStartHandled) {
            coldStartHandled = true
            for (svc in ServiceRegistry.available(this)) {
                if (svc.id == "tgnative" || svc.id == "discord") setSubsShown(svc.id, HomeOptions.ALL)
            }
        }
        // Land on Networks, except when Android recreated this screen (a rotation,
        // a fold or unfold): then stay on the tab that was showing. Opened for a
        // tab (EXTRA_HOME_TAB): that one.
        val keptTab = savedInstanceState?.getInt(STATE_TAB, 0)
            ?: intent?.getIntExtra(EXTRA_HOME_TAB, 0) ?: 0
        activeTab = if (homeTabs.any { it.second == keptTab }) keptTab else 0
        detail = savedInstanceState?.getString("home_detail").orEmpty()
        savedInstanceState?.getStringArrayList("expanded_settings")?.let { expandedSettings.addAll(it) }
        replyDraft = savedInstanceState?.getStringArrayList(QuickRepliesEditor.DRAFT)
        savedInstanceState?.getBundle("home_scrolls")?.let { saved ->
            saved.keySet().forEach { positions[it] = saved.getInt(it) }
        }
        LogStore.i(TAG, "App started")
        startHeapTimer()
        // Android 13+ needs runtime permission to post notifications.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 9001)
            }
        }
        val saved = Vault.getString(prefs, PREF_SESSION)   // sealed in the Keystore
        if (saved.isNotEmpty()) {
            LogStore.i(TAG, "Found saved session — restoring, skipping login.")
            showHome("Restoring saved session\u2026")
            thread(name = "bridge-restore") { restoreAndConnect(saved) }
        } else {
            // Logged out of Google, but the app is serverless/unlocked and the other
            // services (Facebook, Discord, Telegram, and all Beeper networks) have
            // their OWN saved sessions. Connect them regardless of the Google session —
            // otherwise every Beeper network stays read-only (no live ContentObserver/
            // poll, no notifications), since those register inside connectIfPossible.
            LogStore.i(TAG, "No saved Google session — connecting other registered services.")
            showHome("All accounts logged out")
            thread(name = "svc-restore") {
                connectRegisteredServices()
                runOnUiThread { reportConnectionStatus() }
            }
        }
        handleNotificationLaunch(intent)
    }

    override fun onNewIntent(newIntent: Intent) {
        super.onNewIntent(newIntent)
        setIntent(newIntent)
        // A tab tapped on a Feedback screen over another app (test builds): onResume,
        // which runs next, draws it.
        if (newIntent.hasExtra(EXTRA_HOME_TAB)) {
            val tab = newIntent.getIntExtra(EXTRA_HOME_TAB, 0)
            if (homeTabs.any { it.second == tab }) { activeTab = tab; detail = "" }
        }
        handleNotificationLaunch(newIntent)
    }

    override fun onResume() {
        super.onResume()
        activityResumed = true
        // Back (from Google Messages, or anywhere) to a pairing that ran out while the
        // app was away: its emoji is no longer in Google Messages, so start a new
        // pairing at once rather than leave the dead one up.
        if (checkPairingExpiry() || pairRestartOnResume) {
            pairRestartOnResume = false
            LogStore.i(TAG, "Pairing ran out while the app was away; starting over.")
            startPairingOver()
        }
        // Re-render so the notification-permission checkmark reflects any change
        // made in system settings, and day/night theme stays current.
        if (homeShowing) renderHome()
    }

    override fun onPause() {
        activityResumed = false
        super.onPause()
    }

    // Rotating or folding the phone recreates this screen; onCreate reads the
    // tab back from here.
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, activeTab)
        outState.putString("home_detail", detail)
        outState.putStringArrayList("expanded_settings", ArrayList(expandedSettings))
        outState.putStringArrayList(QuickRepliesEditor.DRAFT, currentDraft())
        rememberScrolls()
        outState.putBundle("home_scrolls", Bundle().apply {
            positions.forEach { (key, value) -> putInt(key, value) }
        })
    }

    // A home tab tapped on the Feedback screen (test builds): that screen has
    // closed, and onResume, which runs next, draws the tab. Back from it changes
    // nothing.
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val pos = FeedbackFlavor.tabChosen(requestCode, resultCode, data)
        if (pos in homeTabs.indices) { activeTab = homeTabs[pos].second; detail = "" }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // System day/night switch.
        if (homeShowing) renderHome()
        else if (pairKind != PAIR_NONE) showPairingScreen(pairKind, pairEmoji, pairDetail)
    }

    // Back during Google sign-in or pairing: the sign-in page steps back, and
    // anything else cancels the pairing and returns to the home screen. Below
    // Android 16 back arrives here; from 16 (target SDK 36) it arrives through
    // the callback setPairingBack registers instead.
    @Deprecated("Back below Android 16; see setPairingBack")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            pairingBack -> onPairingBack()
            homeShowing && hasDetailBack() -> openPage("")
            else -> super.onBackPressed()
        }
    }

    /**
     * If we were opened from a message notification ("Open on phone"), force-open
     * the watchapp to the triggering conversation, on the account that owns it (the
     * notification's EXTRA_SERVICE_ID, as OpenWatchReceiver does: never the active one,
     * or the thread would open under whichever account the watch happened to show).
     */
    private fun handleNotificationLaunch(launchIntent: Intent?) {
        // A call from the watch couldn't start for want of a permission: its notification
        // opens this to ask for them.
        if (launchIntent?.getBooleanExtra(Calls.EXTRA_SETUP, false) == true) {
            launchIntent.removeExtra(Calls.EXTRA_SETUP)
            if (Mirror.watchCalls) requestCallPermissions()
            return
        }
        if (launchIntent?.getBooleanExtra(Notifier.EXTRA_FROM_NOTIF, false) != true) return
        val convoId = launchIntent.getStringExtra(Notifier.EXTRA_CONVO_ID) ?: return
        val owner = launchIntent.getStringExtra(Notifier.EXTRA_SERVICE_ID)
        LogStore.i(TAG, "Opened from notification for convo $convoId (owner=${owner ?: "?"}) — opening watchapp")
        // startAppOnTheWatch is a suspend fun, so run it in a coroutine.
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            // A force-open under way: the watchapp open's own list refreshes leave the
            // list to it (PebbleListenerService.openRefreshMayStream).
            Mirror.forceOpensUnderWay.incrementAndGet()
            val opening = owner?.let { Mirror.OpeningFor(it, convoId) }
            try {
                val ticket = LiveRouter.keptForceOpen.start()
                val sender = Mirror.sender(this@MainActivity)
                // Set the open-convo target so the watch lands on this thread.
                Mirror.currentOpenConvoId = convoId
                if (opening != null) Mirror.openingFor = opening
                val closes = Mirror.watchCloses
                WatchOpens.phoneAsked()
                val launched = sender.startAppOnTheWatch(Schema.WATCH_UUID, watches = null)
                LogStore.i(TAG, "startAppOnTheWatch -> $launched")
                // Give the watchapp a moment to boot, then push this thread: on its own
                // account (switching to it) when the notification says which.
                kotlinx.coroutines.delay(1200)
                val pls = PebbleListenerService.instance
                if (owner != null) pls?.pushForceOpen(convoId, Schema.VIEW_CHAT, owner, closesAtLaunch = closes, ticket = ticket)
                else pls?.pushThreadUpdate(convoId)
            } catch (e: Exception) {
                LogStore.e(TAG, "notification watch-open failed", e)
            } finally {
                if (opening != null) Mirror.doneOpening(opening)
                Mirror.forceOpensUnderWay.decrementAndGet()
            }
        }
    }

    // ---- Theming (violet accent from app icon; day/night by system) -------

    private data class Palette(
        val accent: Int, val bg: Int, val card: Int, val cardBorder: Int,
        val text: Int, val subtext: Int, val onAccent: Int)

    private fun palette(): Palette {
        val colors = HomeViews(this)
        return Palette(colors.solid, colors.bg, colors.card, colors.line, colors.text, colors.muted, Color.WHITE)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dp(28)
    }

    private fun rounded(fill: Int, radius: Int, stroke: Int = 0, strokeColor: Int = 0) =
        GradientDrawable().apply {
            setColor(fill); cornerRadius = dp(radius).toFloat()
            if (stroke > 0) setStroke(dp(stroke), strokeColor)
        }

    private var activeTab = 0   // 0=Networks, 1=Settings, 2=Status; launch default chosen in onCreate by license state

    private val homeTabs = HOME_TABS

    // ---- Google pairing: attempts, the pairing screens, expiry ------------
    // One Gaia pairing attempt at a time, each on its own bridge. An attempt that
    // is cancelled, started over or runs out is stopped: its bridge is
    // disconnected (which also withdraws the prompt in Google Messages when it
    // still can), its events are dropped and its result never changes the
    // screen. The sign-in page and every pairing screen have a close X at the
    // top right, and back cancels, so the confirm screen can't strand anyone on
    // an emoji Google Messages no longer shows. Closing ends the attempt; signing
    // in again starts a new pairing from the beginning.
    private class PairAttempt {
        // WAITING -> PAIRED (the pairing thread) or WAITING -> STOPPED (the UI);
        // whichever gets there first wins.
        val state = java.util.concurrent.atomic.AtomicInteger(WAITING)
        val verification = Job()
        @Volatile var bridge: Bridge? = null
        var emojiAt = 0L   // elapsedRealtime when its emoji appeared; 0 = not yet
        @Volatile var multiDevice = false   // the account has several phones that could take it
        @Volatile var refusal: String? = null   // what to say when Google refused it (PAIR_FAILED)
        val stopped get() = state.get() == STOPPED
        companion object { const val WAITING = 0; const val PAIRED = 1; const val STOPPED = 2 }
    }

    private var pairing: PairAttempt? = null          // the live attempt, main thread only
    private var pairKind = PAIR_NONE                  // the pairing screen showing
    private var pairEmoji = ""
    private var pairDetail = ""
    private var pairRestartOnResume = false
    private var activityResumed = false
    private var pairingBack = false                   // back cancels (sign-in or pairing up)
    private var backCallback: Any? = null             // android.window.OnBackInvokedCallback
    private val pairHandler = Handler(Looper.getMainLooper())
    private val pairExpiry = Runnable { checkPairingExpiry() }
    // When the Google account has Google Messages on several phones, libgm asks
    // the one seen most recently, which may not be the one in hand. Then the
    // next attempt asks the next phone (the bridge's SetPairingTarget).
    @Volatile private var pairMultiDevice = false     // set by the last attempt
    private var pairTarget = 0

    /** The bridge's events for one attempt: dropped once that attempt is stopped. */
    private fun attemptSink(a: PairAttempt) = object : EventSink {
        override fun onEvent(eventType: String, jsonPayload: String) {
            if (a.stopped) return
            when (eventType) {
                "PAIR_EMOJI" -> {
                    val emoji = try { JSONObject(jsonPayload).optString("emoji") } catch (_: Exception) { "" }
                    runOnUiThread { if (pairing === a) onPairingEmoji(emoji) }
                }
                "PAIR_STEP", "PAIR_LOG", "PAIR_FAILED" -> onPairingDiag(a, eventType, jsonPayload)
                else -> sink.onEvent(eventType, jsonPayload)
            }
        }
    }

    /**
     * The bridge's account of a pairing (bridge_pair.go): the config fetch,
     * libgm's own steps (counts, timings and errors only) and why it stopped.
     * Logged, so View logs shows where a pairing got to.
     */
    private fun onPairingDiag(a: PairAttempt, type: String, payload: String) {
        if (type == "PAIR_FAILED") LogStore.w(TAG, "Pairing stopped: ${Pii.err(payload)}")
        else LogStore.i(TAG, "Pairing: $type ${Pii.err(payload)}")
        if (type == "PAIR_FAILED") try {
            val j = JSONObject(payload)
            a.refusal = GoogleSignIn.refusalText(j.optString("reason"))
            // On its own: the payload above is error text, which bug reports redact.
            if (a.refusal != null) LogStore.w(TAG, "Pairing: Google refused the sign-in, code ${Pii.num(j.optInt("googleCode"))}")
        } catch (_: Exception) {}
        val several = try {
            val j = JSONObject(payload)
            j.optInt("devices", 0) > 1 || j.optBoolean("multiDevice", false)
        } catch (_: Exception) { false }
        if (several && !a.multiDevice) {
            a.multiDevice = true
            pairMultiDevice = true
            LogStore.i(TAG, "Pairing: this Google account has more than one phone with Google Messages (asked phone $pairTarget).")
        }
    }

    /** Stops the live attempt, if any (unless it has already paired). */
    private fun stopPairAttempt() {
        val a = pairing ?: return
        pairing = null
        pairHandler.removeCallbacks(pairExpiry)
        if (!a.state.compareAndSet(PairAttempt.WAITING, PairAttempt.STOPPED)) return
        a.verification.cancel()
        val b = a.bridge ?: return   // not built yet: the pairing thread stops it itself
        if (Mirror.bridge === b) Mirror.bridge = null
        thread(name = "bridge-unpair") { try { b.disconnect() } catch (_: Exception) {} }
    }

    private fun onPairingEmoji(emoji: String) {
        val a = pairing ?: return
        if (a.stopped) return
        a.emojiAt = SystemClock.elapsedRealtime()
        showPairingScreen(PAIR_CONFIRM, emoji)
        checkPairingExpiry()   // arms the expiry timer
    }

    /**
     * Gives up the live attempt's emoji once PAIR_EXPIRE_MS have passed since it
     * appeared with no answer from Google; otherwise (re)arms the timer for the time
     * left. Measured on elapsedRealtime, so time asleep counts. True if it expired now.
     */
    private fun checkPairingExpiry(): Boolean {
        val a = pairing ?: return false
        if (a.emojiAt == 0L || a.stopped) return false
        val left = PAIR_EXPIRE_MS - (SystemClock.elapsedRealtime() - a.emojiAt)
        pairHandler.removeCallbacks(pairExpiry)
        if (left > 0) {
            pairHandler.postDelayed(pairExpiry, left)
            return false
        }
        pairingExpired("no answer from Google ${PAIR_EXPIRE_MS / 1000} s after the emoji")
        return true
    }

    private fun pairingExpired(why: String) {
        LogStore.w(TAG, "Pairing expired (${Pii.err(why)}).")
        stopPairAttempt()
        paired = false
        showPairingScreen(PAIR_EXPIRED)
        // Not looking: start over when the app comes back. Looking: leave the
        // expired screen up, so an app left open doesn't re-prompt forever.
        if (!activityResumed) pairRestartOnResume = true
    }

    private fun pairingFailed(a: PairAttempt, msg: String) {
        if (pairing !== a) return
        // libgm: ErrPairingTimeout is "pairing timed out" (Google's own expiry).
        if (msg.contains("pairing timed out")) { pairingExpired("Google: timed out"); return }
        stopPairAttempt()
        paired = false
        val m = msg.lowercase()
        // Tapped or turned down in Google Messages: the prompt reached the phone
        // in hand, so the next attempt asks that same one.
        if ("incorrect emoji" in m || "cancelled pairing on phone" in m) pairMultiDevice = false
        val reason = when {
            "incorrect emoji" in m -> "A different emoji was tapped in Google Messages."
            "cancelled pairing on phone" in m -> "Pairing was cancelled in Google Messages."
            "no devices found" in m ->
                "Google didn't find Google Messages for this account. Check Google Messages on your phone uses this Google account."
            "client init timed out" in m -> "Google Messages didn't answer. Check your phone is online."
            "requires cookies" in m -> "The Google sign-in didn't finish."
            else -> "Something went wrong while pairing."
        }
        // Google's refusal: signing in again right away gets the same answer.
        showPairingScreen(PAIR_FAILED, detail = a.refusal
            ?: "$reason Close it and sign in again to try again.")
    }

    /** A new pairing: with the Google sign-in already in the cookies, else from the sign-in page. */
    private fun startPairingOver() {
        stopPairAttempt()
        paired = false
        val cookies = harvestCookies()
        if (cookies.contains("__Secure-3PSID")) {
            LogStore.i(TAG, "Starting pairing over with the Google sign-in already made.")
            paired = true
            pairWithCookies(cookies)
        } else {
            LogStore.i(TAG, "No Google sign-in to reuse; starting over from the sign-in page.")
            startWebViewLogin()
        }
    }

    private fun cancelPairing() {
        LogStore.i(TAG, "Pairing cancelled.")
        stopPairAttempt()
        pairRestartOnResume = false
        paired = false
        val wv = webView
        webView = null
        harvesting = null
        showHome(statusMsg)
        reportConnectionStatus()
        try { wv?.destroy() } catch (_: Exception) {}
    }

    private fun onPairingBack() {
        val wv = webView
        if (wv != null && wv.canGoBack()) wv.goBack() else cancelPairing()
    }

    /** Back cancels while the sign-in page or a pairing screen is up (see onBackPressed). */
    private fun setPairingBack(on: Boolean) {
        if (on) updateDetailBack(false)
        if (pairingBack == on) return
        pairingBack = on
        if (Build.VERSION.SDK_INT < 33) return
        if (on) {
            val cb = android.window.OnBackInvokedCallback { onPairingBack() }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb)
            backCallback = cb
        } else {
            (backCallback as? android.window.OnBackInvokedCallback)?.let {
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it)
            }
            backCallback = null
        }
    }

    /** Home is back up: no pairing screen, back behaves normally again. */
    private fun endPairingUi() {
        pairKind = PAIR_NONE
        setPairingBack(false)
    }

    // The emoji to tap is in the Google Messages app on the phone (Device pairing
    // prompt), NOT in this app.
    private fun showPairingScreen(kind: Int, emoji: String = "", detail: String = "") {
        homeShowing = false
        pairKind = kind; pairEmoji = emoji; pairDetail = detail
        setPairingBack(true)
        val p = palette()
        val title: String
        val icon: String
        val body: String
        when (kind) {
            PAIR_VERIFYING -> {
                title = "Checking sign-in…"
                icon = "\uD83D\uDD12"
                body = "Google Messages needs an extra security check before it can show the emoji."
            }
            PAIR_CONFIRM -> {
                title = "Confirm pairing"
                icon = if (emoji.isNotEmpty()) emoji else "\uD83D\uDD17"
                body = "Open Google Messages on your phone, find the device-pairing prompt, and tap this emoji."
            }
            PAIR_EXPIRED -> {
                title = "Pairing expired"
                icon = "\u231B"
                body = "This pairing ran out before it was confirmed, so its emoji is no longer in Google Messages. Close it and sign in again to get a new one."
            }
            PAIR_FAILED -> {
                title = "Pairing didn't finish"
                icon = "\u26A0\uFE0F"
                body = detail
            }
            else -> {
                title = "Starting pairing\u2026"
                icon = "\uD83D\uDD17"
                body = "Asking Google Messages for a pairing emoji."
            }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(p.bg)
            setPadding(dp(32), dp(48), dp(32), dp(48))
        }
        root.addView(TextView(this).apply {
            text = title; textSize = 22f; setTextColor(p.text)
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = icon
            textSize = 72f; gravity = Gravity.CENTER
            setPadding(0, dp(24), 0, dp(24))
        })
        root.addView(TextView(this).apply {
            text = body
            textSize = 16f; setTextColor(p.subtext); gravity = Gravity.CENTER
        })
        if (pairMultiDevice && kind != PAIR_STARTING) root.addView(TextView(this).apply {
            text = "This Google account has Google Messages on more than one phone, so the " +
                "prompt may be on another one. Signing in again asks the next phone."
            textSize = 14f; setTextColor(p.subtext); gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        })
        // Scrolls when the screen is too short (a folded phone in landscape). The
        // close X sits on top at the top right, out of the way of the content.
        val frame = FrameLayout(this).apply { setBackgroundColor(p.bg) }
        frame.addView(ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(p.bg)
            addView(root, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        frame.addView(pairingCloseButton(p), FrameLayout.LayoutParams(dp(48), dp(48),
            Gravity.TOP or Gravity.END).apply {
            topMargin = statusBarHeight() + dp(4); marginEnd = dp(8)
        })
        setContentView(frame)
    }

    /**
     * The close X on the sign-in page and every pairing screen: it ends the
     * pairing (or the sign-in) and goes back to Networks. Signing in again then
     * starts over from the beginning.
     */
    private fun pairingCloseButton(p: Palette): TextView = TextView(this).apply {
        text = "\u2715"; textSize = 22f; setTextColor(p.text)
        gravity = Gravity.CENTER
        contentDescription = "Close"
        isClickable = true; isFocusable = true
        val ripple = android.util.TypedValue()
        if (context.theme.resolveAttribute(
                android.R.attr.selectableItemBackgroundBorderless, ripple, true))
            setBackgroundResource(ripple.resourceId)
        setOnClickListener {
            LogStore.i(TAG, "Pairing: close tapped.")
            cancelPairing()
        }
    }

    // ---- Home and account navigation -------------------------------------

    private fun showHome(initial: String) {
        statusMsg = initial
        renderHome()
    }

    private var statusMsg = ""
    private var detail = ""
    private val expandedSettings = mutableSetOf<String>()
    private var replyEditor: QuickRepliesEditor? = null
    private var replyDraft: ArrayList<String>? = null

    private fun currentDraft() = (replyEditor?.values() ?: replyDraft)?.takeUnless { it == Mirror.quickReplies }

    private var pendingLogin: String? = null
    private lateinit var ui: HomeViews
    private val scrolls = mutableMapOf<String, ScrollView>()
    private val positions = mutableMapOf<String, Int>()
    private var detailBack: Any? = null

    private fun openPage(page: String) {
        detail = page
        renderHome()
    }

    private fun hasDetailBack() = HomeOptions.hasDetailBack(ui.wide, detail)

    private fun chooseTab(index: Int) {
        if (ui.wide && index == 0 && activeTab == 0 && detail != HomeOptions.ADD) return
        activeTab = index
        openPage("")
    }

    private fun updateDetailBack(enabled: Boolean) {
        if (Build.VERSION.SDK_INT < 33 || enabled == (detailBack != null)) return
        if (enabled) {
            val callback = android.window.OnBackInvokedCallback { openPage("") }
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
            detailBack = callback
        } else {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(
                detailBack as android.window.OnBackInvokedCallback)
            detailBack = null
        }
    }

    private fun rememberScrolls() {
        scrolls.forEach { (key, view) ->
            if (view.isLaidOut) positions[key] = view.scrollY
        }
    }

    private fun renderHome() {
        homeShowing = true
        endPairingUi()
        rememberScrolls()
        scrolls.clear()
        replyDraft = currentDraft()
        replyEditor = null
        statusView = null
        Mirror.onSoundChanged = null
        ui = HomeViews(this)
        val p = palette()
        val root = ui.column().apply { setBackgroundColor(ui.bg) }
        ui.insets(root)
        val wide = ui.wide
        // Unfolding a phone while a settings page is open moves it into its column.
        if (wide && activeTab == 1 && detail.isNotEmpty()) {
            expandedSettings.add(detail)
            detail = ""
        }
        val home = homeTabs.first { it.second == activeTab }.first
        val services = if (activeTab == 0) ServiceRegistry.available(this) else emptyList()
        val direct = services.filterNot { it is BeeperServiceBase }
        val connected = direct.filter { it.isLoggedIn() }
        if (detail == HomeOptions.ADD && connected.any { it.id == pendingLogin }) {
            detail = ""
            pendingLogin = null
        }
        val linked = services.filterIsInstance<BeeperServiceBase>()
        val online = if (activeTab == 0) linked.count { it.isLoggedIn() } else 0
        val setup = connected.isEmpty() && online == 0
        val showBack = hasDetailBack()
        val header = ui.row().apply {
            setPadding(dp(if (showBack) 6 else 19), dp(4), dp(14), dp(8))
            minimumHeight = dp(62)
        }
        if (showBack) header.addView(ui.action(R.drawable.mm_arrow_left, "Back") { openPage("") })
        updateDetailBack(showBack)
        header.addView(ui.label(home, if (ui.compact) 24 else 29, p.text, true), ui.space())
        if (activeTab == 0 && !setup && detail != HomeOptions.ADD && (wide || detail.isEmpty())) {
            header.addView(ui.link("Add network", R.drawable.mm_plus) { openPage(HomeOptions.ADD) })
        }
        root.addView(header)
        val body = ui.row()
        root.addView(body, LinearLayout.LayoutParams(-1, 0, 1f))

        fun pane(key: String, weight: Float = 1f): LinearLayout {
            if (body.childCount > 0) body.addView(View(this).apply { setBackgroundColor(p.cardBorder) },
                LinearLayout.LayoutParams(dp(1), -1))
            val scroller = ScrollView(this)
            body.addView(scroller, LinearLayout.LayoutParams(0, -1, weight))
            val column = ui.column().apply {
                val side = dp(if (wide) 21 else if (ui.compact) 12 else 16)
                setPadding(side, dp(4), side, dp(22))
            }
            scroller.addView(column)
            scrolls[key] = scroller
            val y = positions[key] ?: 0
            if (y > 0) scroller.post { scroller.scrollTo(0, y) }
            return column
        }

        when (activeTab) {
            1 -> when (detail) {
                HomeOptions.SOUND -> buildSound(pane("sound"), p)
                HomeOptions.IMAGES -> buildImages(pane("images"), p)
                else -> {
                    val c = pane("settings")
                    buildSettingsTab(c, if (wide) pane("media") else c, p)
                }
            }
            2 -> {
                val c = pane("status")
                buildStatusTab(c, if (wide) pane("permissions") else c, p)
            }
            else -> {
                val target = detail.ifEmpty {
                    when {
                        !wide -> ""
                        connected.isNotEmpty() -> (connected.find { it.id == "tgnative" } ?: connected.first()).id
                        online > 0 -> HomeOptions.BEEPER
                        else -> ""
                    }
                }
                if (wide || target.isEmpty()) {
                    buildAccountsTab(pane("networks", 0.76f), p, direct, connected, online, setup, target)
                }
                if (wide || target.isNotEmpty()) {
                    val c = pane("detail:$target")
                    when (target) {
                        HomeOptions.ADD -> buildAddNetworks(c, p, direct - connected.toSet())
                        HomeOptions.BEEPER -> buildBeeperSection(c, p, linked)
                        else -> {
                            val svc = direct.find { it.id == target }
                            if (svc != null) buildNetworkDetail(c, p, svc)
                            else {
                                c.addView(ui.label("Connect a network", 23, p.text, true))
                                note(c, "Choose a network to sign in or use an account linked through Beeper.")
                            }
                        }
                    }
                }
            }
        }
        val labels = homeTabs.map { it.first } + if (FeedbackFlavor.available) listOf("Feedback") else emptyList()
        root.addView(ui.navigation(labels, homeTabs.indexOfFirst { it.second == activeTab }) { pos ->
            if (pos in homeTabs.indices) chooseTab(homeTabs[pos].second)
            else FeedbackFlavor.open(this, homeTabs.map { it.first })
        })
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    private fun note(parent: LinearLayout, message: String) {
        parent.addView(ui.label(message, 13, ui.muted).apply {
            setPadding(dp(4), dp(9), dp(4), dp(8))
        })
    }

    private fun sectionLabel(parent: LinearLayout, p: Palette, text: String, first: Boolean = false) {
        parent.addView(ui.label(text, 16, p.text, true).apply {
            setPadding(dp(3), dp(if (first) 4 else 18), 0, dp(9))
        })
    }

    private fun card(p: Palette): LinearLayout = ui.column().apply {
        background = rounded(p.card, 19, 1, p.cardBorder)
        setPadding(dp(13), dp(4), dp(13), dp(4))
    }

    private fun setting(parent: LinearLayout, key: String, title: String, summary: String,
                        icon: Int, open: () -> Unit = { openPage(key) }) =
        ui.SettingRow(parent, title, summary, icon, key in expandedSettings, { expanded ->
            if (expanded) expandedSettings.add(key) else expandedSettings.remove(key)
        }, open)

    private fun buildSettingsTab(c: LinearLayout, media: LinearLayout, p: Palette) {
        sectionLabel(c, p, "Messages", first = true)
        val messages = card(p)
        fun replySummary() = Mirror.quickReplies.joinToString(" · ").let { if (it.length > 40) it.take(40) + "…" else it }
        val replies = setting(messages, HomeOptions.REPLIES, "Quick replies", replySummary(),
            R.drawable.mm_message_square_text) {
            startActivity(Intent(this, QuickRepliesActivity::class.java)
                .putStringArrayListExtra(QuickRepliesEditor.DRAFT, replyDraft))
            replyDraft = null
        }
        if (ui.wide) {
            val editor = QuickRepliesEditor(this, ui, replyDraft ?: Mirror.quickReplies)
            replyEditor = editor
            replies.content.addView(editor.content)
            fun closeEditor() {
                replies.expand(false)
                editor.reset()
                replies.summary.text = replySummary()
            }
            val actions = ui.row().apply { setPadding(0, dp(8), 0, dp(10)) }
            actions.addView(Button(this).apply {
                text = "Cancel"
                isAllCaps = false
                setTextColor(ui.accent)
                background = ui.round(ui.surface)
                setOnClickListener { closeEditor() }
            }, ui.space().apply { marginEnd = dp(8) })
            actions.addView(editor.saveButton { closeEditor() }, ui.space())
            replies.content.addView(actions)
        }
        if (Mirror.emojiSubForWatch()) {
            addDivider(messages, p)
            addToggleRow(messages, p, "Replace unsupported emoji",
                "Show the closest matching emoji on Pebble.", Mirror.emojiSubstitution, R.drawable.mm_smile) { on ->
                Mirror.setEmojiSubstitution(this, on)
                pushConversationsToWatch()
            }
        }
        Mirror.onWatchWidthChanged = {
            runOnUiThread { if (homeShowing && activeTab == 1 && activityResumed) renderHome() }
        }
        addDivider(messages, p)
        addToggleRow(messages, p, "Calls from Pebble",
            "Start a call on this phone from the watch’s reply menu.", Mirror.watchCalls, R.drawable.mm_phone) { on ->
            Mirror.setWatchCalls(this, on)
            if (on) requestCallPermissions()
        }
        c.addView(messages)
        sectionLabel(c, p, "Watch display")
        val display = card(p)
        val night = listOf(Mirror.NIGHT_AUTO, Mirror.NIGHT_ON, Mirror.NIGHT_OFF)
        addChoiceRow(display, p, "Night mode", "Auto follows this phone’s appearance.",
            listOf("Auto", "On", "Off"), night.indexOf(Mirror.nightSetting)) { pick ->
            Mirror.setNightSetting(this, night[pick])
            PebbleListenerService.instance?.sendNightMode("setting")
        }
        addDivider(display, p)
        addToggleRow(display, p, "Smart lock",
            "On Time 2 and Round 2, lock touch when a notification opens MirrorMsg or after " +
                "60 seconds without a touch or button press. Any button unlocks touch and works " +
                "as usual. While the padlock is visible, the first press only unlocks.",
            Mirror.smartLock) { on ->
            Mirror.setSmartLock(this, on)
            PebbleListenerService.instance?.sendSmartLock()
        }
        c.addView(display)

        sectionLabel(media, p, "Sound", first = media !== c)
        val sound = card(p)
        fun summary() = if (Mirror.pushTone == 0) "Off"
            else "${Mirror.TONE_NAMES[Mirror.lastTone]} · ${Mirror.TONE_LEVEL_NAMES[Mirror.toneLevel()]}"
        val tone = setting(sound, HomeOptions.SOUND, "Notification sound", summary(), R.drawable.mm_volume_2)
        val refreshSound = if (ui.wide) soundControls(tone.content, p) else null
        Mirror.onSoundChanged = {
            runOnUiThread {
                if (sound.isAttachedToWindow) {
                    tone.summary.text = summary()
                    refreshSound?.invoke()
                }
            }
        }
        if (Media.engine.playsVideo) {
            addDivider(sound, p)
            addChoiceRow(sound, p, "Video sound quality",
                "Low sends half the audio data, leaving more room for the picture.",
                listOf("Standard", "Low"), if (Mirror.videoSoundLow) 1 else 0) { pick ->
                Mirror.setVideoSoundLow(this, pick == 1)
            }
        }
        media.addView(sound)
        sectionLabel(media, p, "Images")
        val images = card(p)
        val quality = setting(images, HomeOptions.IMAGES, "Picture quality",
            "Colors, dithering and compression", R.drawable.mm_image)
        if (ui.wide) imageControls(quality.content, p)
        media.addView(images)
        buildTestSettings(media, p)
    }

    private fun buildSound(c: LinearLayout, p: Palette) {
        c.addView(ui.label("Notification sound", 24, p.text, true))
        val setCard = card(p)
        val refresh = soundControls(setCard, p)
        Mirror.onSoundChanged = { runOnUiThread { refresh() } }
        c.addView(setCard)
    }

    private fun soundControls(setCard: LinearLayout, p: Palette): () -> Unit {
        val favorites = FavoriteTonePicker(this, ui)
        setCard.addView(favorites.content)
        addDivider(setCard, p)
        val picker = ui.column()
        setCard.addView(picker)
        fun group(title: String, hint: String, ids: List<Int>): (Int) -> Unit {
            val show = addChoiceRow(picker, p, title, hint, ids.map { Mirror.TONE_NAMES[it] },
                ids.indexOf(Mirror.lastTone), stacked = true) { pick ->
                Mirror.setPushTone(this, ids[pick])
                PebbleListenerService.instance?.sendSound(play = true)
            }
            return { id -> show(ids.indexOf(id)) }
        }
        // The watch can answer while either the full page or inline picker is open.
        var shownMask = 0
        val groups = mutableListOf<(Int) -> Unit>()
        fun refreshPicker() {
            val tones = Mirror.tones
            if (shownMask != tones.mask) {
                shownMask = tones.mask
                picker.removeAllViews()
                groups.clear()
                groups += group("Default tone",
                    "Choose a tone to turn sound on and hear it on Pebble. Quiet Time still applies. Videos follow the watch’s sound switch.",
                    tones.regularIds)
                if (tones.christmasIds.isNotEmpty()) {
                    addDivider(picker, p)
                    groups += group("Christmas",
                        "When these tones leave in a watch update, your previous year-round tone returns.",
                        tones.christmasIds)
                }
            }
            groups.forEach { it(tones.last) }
        }
        refreshPicker()
        addDivider(setCard, p)
        // How loud, or off (step 111): one setting with the watch's sound row at the top of
        // its account switcher, which steps through the same four; this row follows it.
        val showLevel = addChoiceRow(setCard, p, "Notification sound volume",
            "Limited by Pebble’s speaker volume. You can also change this at the top of the watch’s account switcher.",
            Mirror.TONE_LEVEL_NAMES, Mirror.toneLevel()) { pick ->
            Mirror.setToneLevel(this, pick)
            PebbleListenerService.instance?.sendSound(play = Mirror.pushTone > 0)
        }
        return { refreshPicker(); showLevel(Mirror.toneLevel()); favorites.refresh() }
    }

    private fun buildImages(c: LinearLayout, p: Palette) {
        c.addView(ui.label("Picture quality", 24, p.text, true))
        // ---- IMAGE QUALITY ------------------------------------------------
        // Three sliders and a switch (see Mirror's Image quality section): how
        // readily thumbnails and opened pictures settle for fewer colors (up to 16,
        // fixed), Dithering from faster (Off) to more detailed, and Keep compressible
        // (solid flat areas).
        // No intro paragraph: each row's line says what its current value does.
        sectionLabel(c, p, "Image quality")
        val iqCard = card(p)
        imageControls(iqCard, p)
        c.addView(iqCard)
    }

    private fun imageControls(iqCard: LinearLayout, p: Palette) {
        val colorsCaption = "fewer colors  \u2190          \u2192  more colors"
        addSliderRow(iqCard, p, "Thumbnail colors", 10, Mirror.imgThumbCoverage, colorsCaption,
            { v -> "$v%" }, { v -> colorsLine(v, "thumbnail") }) { v ->
            Mirror.setImgThumbCoverage(this, v)
        }
        addDivider(iqCard, p)
        addSliderRow(iqCard, p, "Opened picture colors", 10, Mirror.imgFullCoverage, colorsCaption,
            { v -> "$v%" }, { v -> colorsLine(v, "picture") }) { v ->
            Mirror.setImgFullCoverage(this, v)
        }
        addDivider(iqCard, p)
        addSliderRow(iqCard, p, "Dithering", 0, Mirror.imgSmooth,
            "faster  \u2190          \u2192  more detailed", ::smoothValue, ::smoothLine) { v ->
            Mirror.setImgSmooth(this, v)
        }
        addDivider(iqCard, p)
        var solidLine: TextView? = null
        solidLine = addToggleRow(iqCard, p, "Keep compressible", solidFlatLine(Mirror.imgSolidFlat),
            Mirror.imgSolidFlat) { on ->
            Mirror.setImgSolidFlat(this, on)
            solidLine?.text = solidFlatLine(on)
        }
    }

    private fun buildTestSettings(c: LinearLayout, p: Palette) {
        // ---- TEST BUILDS --------------------------------------------------
        // Test (debug) builds only (TestBuilds; release builds have no updater):
        // install newer test builds by themselves. The detail line follows the
        // updater: installed, newest, and what it's doing.
        if (TestBuilds.available) {
            sectionLabel(c, p, "Test builds")
            val tbCard = card(p)
            val detail = addToggleRow(tbCard, p, "Install new test builds automatically",
                TestBuilds.detail(), TestBuilds.autoInstall) { on ->
                TestBuilds.setAutoInstall(this, on)
            }
            TestBuilds.bindDetail(detail)
            // The owner code (FeedbackFlavor): the Feedback screen asks for it only
            // while none is set, so changing or clearing a saved one is here.
            if (FeedbackFlavor.available) {
                addDivider(tbCard, p)
                addOwnerCodeRow(tbCard, p)
            }
            c.addView(tbCard)
        }
    }

    // Settings > Test builds: the owner code, set or not; a tap pastes a new one
    // or clears it (FeedbackFlavor.editOwnerCode). Debug builds only.
    private fun addOwnerCodeRow(parent: LinearLayout, p: Palette) {
        fun state() = if (FeedbackFlavor.hasOwnerCode(this)) "Set. Tap to change or clear it"
            else "Not set. Tap to paste your access code"
        val sub = TextView(this).apply {
            text = state(); textSize = 13f; setTextColor(p.subtext)
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
            setOnClickListener {
                FeedbackFlavor.editOwnerCode(this@MainActivity) { sub.text = state() }
            }
        }
        val txt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        txt.addView(TextView(this).apply {
            text = "Owner code"; textSize = 16f; setTextColor(p.text)
        })
        txt.addView(sub)
        row.addView(txt, LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(this).apply {
            text = "\u203A"; textSize = 22f; setTextColor(p.subtext)
        })
        parent.addView(row)
    }

    // ---- Image quality rows -------------------------------------------------

    /** A colors row's line: what its slider does at this value. */
    private fun colorsLine(pct: Int, what: String): String =
        if (pct >= 100) "Up to ${Mirror.IMG_COLORS} colors, as many as each $what needs"
        else "Up to ${Mirror.IMG_COLORS} colors, fewer when a few fill $pct% of the $what"

    private fun smoothValue(v: Int): String = if (v <= 0) "Off" else "$v"

    // The Keep compressible row's line (the solid flat areas switch).
    private fun solidFlatLine(on: Boolean): String =
        if (on) "Solid flat areas stay plain, so images are smaller. Dithering is kept where it matters"
        else "Off: solid flat areas are dithered too, so images are bigger"

    // Less dithering = lighter pictures that compress better and arrive faster;
    // more = smoother gradients (skies, shadows).
    private fun smoothLine(v: Int): String = when {
        v <= 0 -> "Off: gradients aren't smoothed. Pictures are lightest and arrive fastest, but skies show bands"
        v >= 100 -> "Smooths gradients like skies and shadows the most. Pictures are bigger and take longer to arrive"
        else -> "Smooths gradients like skies and shadows. Lower is lighter, compresses better and arrives faster"
    }

    // A slider row from min to 100: the title, a line saying what the current value
    // does, the value on the right, and a caption under the bar. The line and the
    // value follow the thumb live; onChange fires on release.
    private fun addSliderRow(parent: LinearLayout, p: Palette, title: String, min: Int,
                             current: Int, caption: String, valueText: (Int) -> String,
                             lineText: (Int) -> String, onChange: (Int) -> Unit) {
        val start = current.coerceIn(min, 100)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(ui.label(title, 15, p.text, true))
        val line = ui.label(lineText(start), 13, p.subtext).apply { setPadding(0, dp(3), 0, 0) }
        titles.addView(line)
        header.addView(titles, LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val valueLabel = ui.label(valueText(start), 14, ui.accent, true).apply { setPadding(dp(8), 0, 0, 0) }
        header.addView(valueLabel)
        col.addView(header)
        var shown = start
        val seek = android.widget.SeekBar(this).apply {
            max = 100 - min                // 0..max maps to min..100
            progress = start - min
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, prog: Int, fromUser: Boolean) {
                    val v = (prog + min).coerceIn(min, 100)
                    valueLabel.text = valueText(v)
                    line.text = lineText(v)
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {
                    val v = ((sb?.progress ?: (shown - min)) + min).coerceIn(min, 100)
                    if (v != shown) { shown = v; onChange(v) }
                }
            })
        }
        col.addView(seek, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(TextView(this).apply {
            text = caption; textSize = 11f; setTextColor(p.subtext)
        })
        parent.addView(col)
    }

    // ---- Accounts tab -----------------------------------------------------

    private fun buildAccountsTab(c: LinearLayout, p: Palette, direct: List<MessagingService>,
                                 connected: List<MessagingService>, online: Int, setup: Boolean,
                                 selected: String) {
        if (setup) sectionLabel(c, p, "Connect a network", first = true)
        if (!setup) {
            val missing = phonePermissions().filter { it.relevant && !it.granted }
            if (missing.isNotEmpty()) {
                val alert = ui.destination("Check permissions",
                    if (missing.size == 1) missing.first().title else "${missing.size} settings to review",
                    ui.badge(R.drawable.mm_circle_alert)) { chooseTab(2) }
                c.addView(card(p).apply { addView(alert) },
                    LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
            }
        }
        val list = if (setup) direct else connected
        if (list.isNotEmpty()) {
            val accounts = card(p).apply { setPadding(dp(1), dp(1), dp(1), dp(1)) }
            list.forEachIndexed { index, svc ->
                if (index > 0) addDivider(accounts, p)
                val loggedIn = svc in connected
                val name = svc.displayName
                val sub = if (loggedIn) svc.accountLabel().ifBlank { "Connected" } else "Connect"
                val item = ui.row().apply {
                    minimumHeight = dp(62)
                    setPadding(dp(12), dp(9), dp(4), dp(9))
                    if (selected == svc.id) background = rounded(ui.tint, 16)
                }
                item.addView(ui.brand(svc.id))
                item.addView(ui.copy(name, sub), ui.space())
                if (loggedIn) item.addView(muteButton(svc.id, name))
                item.addView(ui.icon(R.drawable.mm_chevron_right, p.subtext), ui.box(27, 19))
                ui.clickable(item) {
                    if (loggedIn || ui.wide) openPage(svc.id) else attemptNativeLogin(p, svc)
                }
                accounts.addView(item)
            }
            c.addView(accounts)
            if (!setup) note(c, "Muting silences alerts. Chats stay on Pebble.")
        } else if (direct.isEmpty()) note(c, "No direct messaging networks in this build.")
        val installed = BeeperState.isInstalled(this)
        val enabled = installed && BeeperState.masterEnabled(this)
        val summary = when {
            !installed -> "Not installed"
            !enabled -> "Use accounts linked in Beeper"
            !BeeperState.hasPermissions(this) -> "Allow Beeper access"
            online == 1 -> "1 account connected"
            else -> "$online accounts connected"
        }
        val entry = ui.destination("Beeper", summary, ui.brand("beeper", false, 34)) {
            openPage(HomeOptions.BEEPER)
        }
        if (installed) entry.addView(ui.label(if (enabled) "On" else "Off", 13, p.subtext),
            entry.childCount - 1)
        c.addView(card(p).apply {
            if (selected == HomeOptions.BEEPER) background = rounded(ui.tint, 19)
            addView(entry)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    private fun buildAddNetworks(c: LinearLayout, p: Palette, services: List<MessagingService>) {
        c.addView(ui.label("Add a network", 23, p.text, true))
        note(c, "Connect directly for full support for images, replies and reactions.")
        if (services.isEmpty()) return note(c, "All direct networks are connected.")
        val choices = card(p)
        services.forEachIndexed { index, svc ->
            if (index > 0) addDivider(choices, p)
            val conflict = ServiceRegistry.conflictingActive(this, svc.id)
            choices.addView(ui.destination(svc.displayName,
                if (conflict != null) "Connected through Beeper" else "Sign in", ui.brand(svc.id)) {
                attemptNativeLogin(p, svc)
            })
        }
        c.addView(choices)
    }

    private fun eye(value: Int, beeper: Boolean, change: (Int) -> Unit): View {
        val ids = listOf(R.drawable.mm_eye_closed, R.drawable.mm_eye, R.drawable.mm_eye_half)
        val titles = if (beeper) listOf("connected accounts", "all supported networks", "detected accounts")
            else listOf("no entries", "all entries", "enabled entries")
        val next = HomeOptions.next(value)
        return ui.action(ids[value], "Showing ${titles[value]}. Show ${titles[next]}") { change(next) }
            .apply { background = rounded(ui.card, 15, 1, ui.line) }
    }

    private fun buildNetworkDetail(c: LinearLayout, p: Palette, svc: MessagingService) {
        val loggedIn = svc.isLoggedIn()
        val groups = loggedIn && (svc.id == "discord" || svc.id == "tgnative")
        val header = ui.row()
        header.addView(ui.brand(svc.id, size = 48))
        val title = ui.column()
        title.addView(ui.label(svc.displayName, 21, p.text, true))
        val id = if (loggedIn) svc.accountLabel() else ""
        if (id.isNotBlank()) title.addView(ui.label(id, 14))
        val summary = ui.label("", 13, p.subtext)
        title.addView(summary)
        header.addView(title, ui.space())
        c.addView(header)
        if (!loggedIn) {
            summary.text = "Direct connection"
            c.addView(ui.link("Connect ${svc.displayName}", R.drawable.mm_link) {
                attemptNativeLogin(p, svc)
            })
            return
        }
        val muted = MuteState.isMuted(this, svc.id)
        if (groups) {
            val items = subAccounts(svc.id)
            val state = subsShown(svc.id).coerceIn(0, 2)
            val kind = if (svc.id == "discord") "servers" else "folders"
            summary.text = "${items.count { it.enabled }} of ${items.size} $kind enabled" +
                if (muted) " · Muted" else ""
            header.addView(eye(state, false) { next ->
                setSubsShown(svc.id, next)
                renderHome()
            })
            val visible = items.filter { HomeOptions.showGroup(state, it.enabled) }
            if (visible.isNotEmpty()) {
                val list = card(p)
                visible.forEachIndexed { index, item ->
                    if (index > 0) addDivider(list, p)
                    addSubAccount(list, p, svc.id, item)
                }
                c.addView(list, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
            } else if (state != HomeOptions.CLOSED) {
                note(c, if (items.isEmpty()) "No $kind available yet." else "No $kind enabled.")
            }
            if (state != HomeOptions.CLOSED) note(c, if (svc.id == "discord")
                "Server mute and notification levels also change in Discord. Network mute takes priority."
                else "Enable a folder to give it its own entry in the watch’s account switcher.")
        } else summary.text = if (muted) "Connected · Muted" else "Connected directly"
        c.addView(ui.link("Disconnect ${svc.displayName}", R.drawable.mm_log_out, ui.danger) {
            showLogoutConfirm(p, svc)
        }.apply { setPadding(0, dp(15), 0, dp(12)) })
    }

    private fun buildBeeperSection(c: LinearLayout, p: Palette, services: List<BeeperServiceBase>) {
        c.addView(ui.row().apply {
            addView(ui.label("Beeper", 24, p.text, true), ui.space())
            addView(ui.action(R.drawable.mm_info, "About Beeper accounts") { showBeeperInfo() })
        })
        val installed = BeeperState.isInstalled(this)
        val master = installed && BeeperState.masterEnabled(this)
        val access = installed && BeeperState.hasPermissions(this)
        val controls = card(p)
        if (installed) {
            addToggleRow(controls, p, "Use Beeper",
                "Connect accounts from the Beeper app. Direct connections support more images, replies and reactions.",
                master, R.drawable.mm_link) { on ->
                BeeperState.setMasterEnabled(this, on)
                thread(name = "beeper-master") {
                    for (svc in services) if (on) svc.connectIfPossible() else svc.disconnect()
                }
                if (on && services.none { BeeperState.isAccountEnabled(this, it.id) })
                    setBeeperShowState(HomeOptions.PARTIAL)
                renderHome()
                pushConversationsToWatch()
                PebbleListenerService.instance?.refreshSwitcher()
            }
            if (master && !access) {
                addDivider(controls, p)
                controls.addView(ui.destination("Allow Beeper access", "Read and send messages through Beeper",
                    ui.badge(R.drawable.mm_messages_square)) { requestBeeperAccess() })
            }
        } else controls.addView(ui.destination("Get Beeper", "Open Google Play",
            ui.badge(R.drawable.mm_link)) { openBeeperPlayListing() })
        c.addView(controls)
        val active = master && access
        val filter = if (active) beeperShowState().coerceIn(0, 2) else HomeOptions.ALL
        val entries = services.sortedBy { it.displayName.lowercase() }.map { svc ->
            svc to (active && svc.isPresentInBeeper(this))
        }.filter { (svc, present) ->
            HomeOptions.showBeeper(filter, present, BeeperState.isAccountEnabled(this, svc.id))
        }
        val bar = ui.row().apply { setPadding(0, dp(14), 0, dp(8)) }
        bar.addView(ui.label(if (active) "Accounts  ${entries.size}" else "${entries.size} supported networks",
            16, p.text, true), ui.space())
        if (active) bar.addView(eye(filter, true) { setBeeperShowState(it); renderHome() })
        c.addView(bar)
        if (entries.isEmpty()) return note(c, when (filter) {
            HomeOptions.CLOSED -> "No Beeper accounts are connected to MirrorMsg."
            HomeOptions.PARTIAL -> "No accounts detected in Beeper."
            else -> "No networks available."
        })
        val accounts = card(p)
        entries.forEachIndexed { index, (svc, present) ->
            if (index > 0) addDivider(accounts, p)
            val enabled = present && BeeperState.isAccountEnabled(this, svc.id)
            val direct = present && !enabled && ServiceRegistry.conflictingActive(this, svc.id) != null
            val row = ui.row().apply {
                minimumHeight = dp(if (active) 60 else 52)
                setPadding(0, dp(5), 0, dp(5))
            }
            row.addView(ui.brand(svc.id, enabled || direct, 34))
            val description = ui.label(if (active) HomeOptions.beeperStatus(
                present, enabled, direct, MuteState.isMuted(this, svc.id)) else "", 13, p.subtext)
            val words = ui.column()
            words.addView(ui.label(svc.displayName, if (ui.compact) 14 else 15,
                if (enabled || direct) p.text else p.subtext, true))
            if (active) words.addView(description)
            row.addView(words, ui.space())
            if (enabled) row.addView(muteButton(svc.id, svc.displayName, changed = { muted ->
                description.text = HomeOptions.beeperStatus(true, true, false, muted)
            }))
            if (direct) row.addView(ui.icon(R.drawable.mm_check, p.subtext), ui.box(24))
            else if (present) row.addView(ui.toggle("Connect ${svc.displayName} to MirrorMsg", enabled) { on ->
                if (on) {
                    val conflict = BeeperState.tryEnableAccount(this, svc.id)
                    if (conflict != null) {
                        renderHome()
                        showConflictBlock(p, svc.displayName, conflict)
                        return@toggle
                    }
                } else BeeperState.setAccountEnabled(this, svc.id, false)
                thread(name = "beeper-acct-${svc.id}") {
                    if (on) svc.connectIfPossible() else svc.disconnect()
                }
                renderHome()
                pushConversationsToWatch()
                PebbleListenerService.instance?.refreshSwitcher()
            })
            accounts.addView(row)
        }
        c.addView(accounts)
    }

    private fun requestBeeperAccess() {
        requestPermissions(arrayOf(
            "com.beeper.android.permission.READ_PERMISSION",
            "com.beeper.android.permission.SEND_PERMISSION"), 9002)
    }

    // Deep-link to Beeper's Play Store listing (market:// first, web fallback).
    private fun openBeeperPlayListing() {
        val pkg = BeeperState.PKG
        try {
            startActivity(Intent(Intent.ACTION_VIEW,
                android.net.Uri.parse("market://details?id=$pkg")))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW,
                    android.net.Uri.parse("https://play.google.com/store/apps/details?id=$pkg")))
            } catch (_: Exception) {}
        }
    }

    private fun beeperShowState(): Int = prefs.getInt("beeper_show_state", 0)
    private fun setBeeperShowState(state: Int) =
        prefs.edit().putInt("beeper_show_state", state).apply()

    private fun showBeeperInfo() {
        android.app.AlertDialog.Builder(this)
            .setTitle("About Beeper accounts")
            .setMessage(
                "For the networks we support directly, the native account " +
                "is the better choice for most people \u2014 it handles images and " +
                "rich chats correctly. The Beeper versions are here only for the " +
                "convenience of existing Beeper users who'd rather not log in " +
                "again.\n\n" +
                "Beeper's connection has limits: it can't directly reply to a " +
                "specific message or send emoji reactions (you can still see them, " +
                "and send an emoji as a normal message). Images aren't available " +
                "through Beeper's API \u2014 they're pulled from its notifications, " +
                "which is less consistent, so you won't see images you sent " +
                "yourself, or images that never showed up in a notification.")
            .setPositiveButton("Got it", null)
            .show()
    }

    private fun addToggleRow(parent: LinearLayout, p: Palette, title: String, sub: String,
                             initial: Boolean, icon: Int = 0, onChange: (Boolean) -> Unit): TextView {
        val row = ui.row().apply { setPadding(0, dp(9), 0, dp(9)) }
        if (icon != 0) row.addView(ui.badge(icon))
        val copy = ui.column()
        copy.addView(ui.label(title, 15, p.text, true))
        val description = ui.label(sub, 13, p.subtext).apply { setPadding(0, dp(3), dp(8), 0) }
        copy.addView(description)
        row.addView(copy, ui.space())
        row.addView(ui.toggle(title, initial, onChange))
        parent.addView(row)
        return description
    }

    private fun addChoiceRow(parent: LinearLayout, p: Palette, title: String, subtitle: String,
                             labels: List<String>, current: Int, stacked: Boolean = false,
                             onPick: (Int) -> Unit): (Int) -> Unit {
        val block = ui.column().apply { setPadding(0, dp(10), 0, dp(10)) }
        block.addView(ui.copy(title, subtitle, p.text).apply { setPadding(0, 0, 0, dp(10)) })
        parent.addView(block)
        if (!stacked && labels.size <= 4) return ui.choices(block, labels, current, pick = onPick)
        val options = labels.mapIndexed { index, name ->
            val row = ui.row().apply {
                minimumHeight = dp(48)
                addView(ui.label(name, 15), ui.space())
                addView(ui.icon(R.drawable.mm_check), ui.box(20))
            }
            ui.clickable(row) { onPick(index) }
            block.addView(row)
            row
        }
        fun show(value: Int) {
            options.forEachIndexed { i, view ->
                view.isSelected = i == value
                view.getChildAt(1).visibility = if (view.isSelected) View.VISIBLE else View.INVISIBLE
            }
        }
        show(current)
        return ::show
    }


    private data class SubAccount(val id: String, val name: String, val enabled: Boolean)

    private fun subAccounts(service: String): List<SubAccount> {
        val telegram = service == "tgnative"
        val items = try {
            if (telegram) JSONObject(TelegramService.foldersJson()).optJSONArray("folders")
            else JSONObject(DiscordService.guildsJson()).optJSONArray("guilds")
        } catch (_: Throwable) { null } ?: return emptyList()
        return (0 until items.length()).mapNotNull { index ->
            val value = items.optJSONObject(index) ?: return@mapNotNull null
            if (telegram) {
                val id = value.optInt("id", -1)
                if (id < 0) return@mapNotNull null
                SubAccount(id.toString(), value.optString("title").ifEmpty { "Channel" }, tgSubEnabled(id))
            } else {
                val id = value.optString("id")
                if (id.isEmpty()) return@mapNotNull null
                SubAccount(id, value.optString("name").ifEmpty { "Server" }, DiscordService.serverEnabled(this, id))
            }
        }
    }

    private fun addSubAccount(parent: LinearLayout, p: Palette, service: String, item: SubAccount) {
        val telegram = service == "tgnative"
        val id = item.id
        val subId = if (telegram) "tgsub:$id" else "dcserver:$id"
        val inline = ui.wide && (telegram || resources.configuration.screenWidthDp >= 920) &&
            resources.configuration.fontScale <= 1.15f
        val main = ui.row().apply { setPadding(0, dp(7), 0, dp(7)) }
        val toggle = ui.toggle(item.name, item.enabled) { value ->
            if (telegram) setTgSubEnabled(id.toInt(), value)
            else DiscordService.setServerEnabled(this, id, value)
            renderHome()
            pushConversationsToWatch()
        }
        if (inline) main.addView(toggle)
        else main.addView(ui.badge(if (telegram) R.drawable.mm_folder else R.drawable.mm_hash))
        val words = ui.column()
        val status = ui.label(if (item.enabled) "Enabled" else "Disabled", 13, p.subtext)
        words.addView(ui.label(item.name, 15, p.text, true))
        words.addView(status)
        main.addView(words, ui.space().apply { if (inline) marginStart = dp(9) })
        if (!inline) main.addView(toggle)
        parent.addView(main)
        if (!item.enabled) return

        val options = ui.row()
        if (inline) main.addView(options)
        else {
            val indent = if (ui.compact || ui.wide || resources.configuration.fontScale > 1.15f) 0 else dp(50)
            options.setPadding(indent, 0, 0, dp(8))
            parent.addView(options)
        }
        val changed: (Boolean) -> Unit = { muted ->
            status.text = if (muted) "Enabled · Muted" else "Enabled"
        }
        if (telegram) {
            options.addView(muteButton(subId, item.name, withText = true, changed = changed))
        } else {
            val levels = ui.column()
            val tight = ui.compact || resources.configuration.fontScale > 1.15f
            options.addView(levels, if (tight) ui.space() else LinearLayout.LayoutParams(dp(160), -2))
            if (!inline && !tight) options.addView(View(this), ui.space())
            discordNotifications(levels, id)
            options.addView(muteButton(subId, item.name, withText = true, changed = changed,
                isMutedProvider = { DiscordService.serverMutedInDiscord(id) },
                onToggle = { desired, revert ->
                    thread {
                        if (!DiscordService.setServerMutedInDiscord(id, desired)) runOnUiThread {
                            revert()
                            discordUnavailable()
                        }
                    }
                },
                onAttach = { DiscordService.registerSettingRefresher("$id#mute", it) },
                onDetach = { DiscordService.unregisterSettingRefresher("$id#mute") },
                isUnknownProvider = { DiscordService.serverNotifyLevel(id) < 0 }
            ))
        }
    }

    private fun discordUnavailable() {
        android.widget.Toast.makeText(this, "Couldn't reach Discord", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun View.whileAttached(start: () -> Unit, stop: () -> Unit) {
        addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = start()
            override fun onViewDetachedFromWindow(v: View) = stop()
        })
    }

    private fun discordNotifications(parent: LinearLayout, id: String) {
        var level = DiscordService.serverNotifyLevel(id)
        lateinit var show: (Int) -> Unit
        fun refresh() {
            level = DiscordService.serverNotifyLevel(id)
            parent.alpha = if (level < 0) .6f else 1f
            show(level)
        }
        show = ui.choices(parent, listOf("All", "@ only", "None"), level, small = true) { selected ->
            val previous = level
            level = selected
            thread {
                if (!DiscordService.setServerNotifyLevel(id, selected)) runOnUiThread {
                    if (level == selected) {
                        level = previous
                        show(previous)
                    }
                    discordUnavailable()
                }
            }
        }
        parent.whileAttached({
            DiscordService.registerSettingRefresher("$id#notify", ::refresh)
            refresh()
        }, { DiscordService.unregisterSettingRefresher("$id#notify") })
    }

    private fun muteButton(
        serviceId: String, name: String, withText: Boolean = false,
        changed: (Boolean) -> Unit = {},
        isMutedProvider: () -> Boolean = { MuteState.isMuted(this, serviceId) },
        onToggle: (Boolean, () -> Unit) -> Unit = { desired, _ ->
            MuteState.setMuted(this, serviceId, desired)
        },
        onAttach: (refresh: () -> Unit) -> Unit = {},
        onDetach: () -> Unit = {},
        isUnknownProvider: () -> Boolean = { false }
    ): View {
        var muted = isMutedProvider()
        val button = ui.row().apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(46)
            minimumWidth = dp(if (withText) 83 else 44)
        }
        fun paint() {
            button.removeAllViews()
            val unknown = isUnknownProvider()
            val ink = if (muted || unknown) ui.muted else ui.accent
            val label = if (muted) "Unmute" else "Mute"
            button.contentDescription = "$label $name"
            button.background = if (muted) rounded(ui.surface, 13) else null
            button.alpha = if (unknown) .6f else 1f
            button.addView(ui.icon(if (muted) R.drawable.mm_bell_off else R.drawable.mm_bell, ink),
                ui.box(if (withText) 16 else 20))
            if (withText) button.addView(ui.label(label, 13, ink, true).apply {
                setPadding(dp(4), 0, 0, 0)
            })
            changed(muted)
        }
        paint()
        ui.clickable(button) {
            val previous = muted
            muted = !muted
            paint()
            onToggle(muted) {
                muted = previous
                paint()
            }
            LogStore.i(TAG, "Account $serviceId muted=$muted")
            if (ui.wide && !withText && activeTab == 0 &&
                (detail == serviceId || detail.isEmpty())) renderHome()
        }
        button.whileAttached({
            onAttach { muted = isMutedProvider(); paint() }
        }, onDetach)
        return button
    }

    private fun tgSubEnabled(folderId: Int): Boolean =
        prefs.getBoolean("tgsub_enabled_$folderId", true)
    private fun setTgSubEnabled(folderId: Int, on: Boolean) =
        prefs.edit().putBoolean("tgsub_enabled_$folderId", on).apply()

    private fun subsShown(serviceId: String): Int =
        prefs.getInt("subs_state_$serviceId", 0)
    private fun setSubsShown(serviceId: String, state: Int) =
        prefs.edit().putInt("subs_state_$serviceId", state).apply()

    /**
     * Native login entry point, gated by native<->Beeper mutual exclusion. If the
     * twin in the same conflictGroup is already active (e.g. Beeper Facebook when
     * the user taps Log in on native Facebook), block and tell them to turn it off
     * first — two clients on one account fight over the connection. Otherwise hand
     * off to the network's own login flow. The Beeper side enforces the mirror of
     * this in BeeperState.tryEnableAccount.
     */
    private fun attemptNativeLogin(p: Palette, svc: MessagingService) {
        val conflict = ServiceRegistry.conflictingActive(this, svc.id)
        if (conflict != null) {
            showConflictBlock(p, svc.displayName, conflict.displayName)
            return
        }
        pendingLogin = svc.id
        svc.startLogin(this)
    }

    /** Both permissions Calls from the watch asks for are granted. */
    private fun hasCallPermissions(): Boolean = Calls.PERMISSIONS.all {
        checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /** Ask for whichever of Calls from the watch's permissions are missing. */
    private fun requestCallPermissions() {
        val missing = Calls.PERMISSIONS.filter {
            checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 9010)
    }

    /** Keep optional access available in Status even when its feature is off. */
    private data class PhonePermission(val title: String, val granted: Boolean,
                                       val detail: String, val relevant: Boolean = true,
                                       val request: () -> Unit)

    private fun phonePermissions(): List<PhonePermission> {
        val rows = mutableListOf(
            PhonePermission("Notifications", hasNotificationPermission(),
                "Show new message alerts on Pebble.", request = ::openNotificationSettings),
            PhonePermission("Unrestricted battery", isBatteryUnrestricted(),
                "Keep MirrorMsg running so messages arrive reliably.", request = ::requestBatteryUnrestricted)
        )
        val installed = BeeperState.isInstalled(this)
        val linked = installed && BeeperState.masterEnabled(this)
        if (Mirror.watchCalls) {
            rows += PhonePermission("Phone calls and contacts", hasCallPermissions(),
                "Start calls on this phone from Pebble.", request = ::requestCallPermissions)
            rows += PhonePermission("Display over other apps", Settings.canDrawOverlays(this),
                "Start WhatsApp, Signal and Telegram calls in one tap.") {
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:$packageName")))
                } catch (e: Exception) { LogStore.e(TAG, "Overlay settings didn't open", e) }
            }
        }
        if (installed || Mirror.watchCalls) {
            val description = when {
                installed && Mirror.watchCalls -> "Get images from Beeper notifications and hang up calls from Pebble."
                installed -> "Get images from Beeper notifications."
                else -> "Hang up calls from Pebble."
            }
            rows += PhonePermission("Notification access", hasNotificationListenerAccess(), description,
                linked || Mirror.watchCalls, ::openNotificationListenerSettings)
        }
        if (installed) rows += PhonePermission("Beeper access", BeeperState.hasPermissions(this),
            "Read and send messages through Beeper.", linked, ::requestBeeperAccess)
        return rows.sortedBy { if (!it.relevant) 2 else if (it.granted) 1 else 0 }
    }

    private fun addCheckRow(parent: LinearLayout, p: Palette, title: String,
                            granted: Boolean, sub: String, onTap: () -> Unit) {
        val row = ui.row().apply {
            minimumHeight = dp(62)
            setPadding(0, dp(8), 0, dp(8))
        }
        row.addView(ui.copy(title, sub, p.text), ui.space().apply { marginEnd = dp(8) })
        if (granted) row.addView(ui.icon(R.drawable.mm_check, ui.success).apply {
            contentDescription = "Granted"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }, ui.box(24))
        else {
            row.addView(ui.label("Allow", 14, ui.accent, true))
            ui.clickable(row, onTap)
        }
        parent.addView(row)
    }

    private fun buildPermissionsSection(c: LinearLayout, p: Palette, checks: List<PhonePermission>) {
        sectionLabel(c, p, "Phone permissions", first = ui.wide)
        val permissions = card(p)
        checks.forEachIndexed { index, check ->
            if (index > 0) addDivider(permissions, p)
            addCheckRow(permissions, p, check.title, check.granted, check.detail, check.request)
        }
        c.addView(permissions)
    }

    // ---- Status tab -------------------------------------------------------

    private fun buildStatusTab(c: LinearLayout, other: LinearLayout, p: Palette) {
        val checks = phonePermissions()
        val needsReview = checks.any { it.relevant && !it.granted }
        val accounts = ServiceRegistry.loggedIn(this)
        val muted = accounts.count { MuteState.isMuted(this, it.id) }
        val connected = accounts.size
        val hero = ui.row().apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(
                Color.parseColor("#49348C"), Color.parseColor("#7752DE"))).apply {
                cornerRadius = dp(22).toFloat()
            }
            setPadding(dp(18), dp(14), dp(8), dp(14))
        }
        val copy = ui.column()
        val title = ui.row()
        title.addView(View(this).apply {
            background = rounded(when {
                connected == 0 -> Color.WHITE
                needsReview -> Color.parseColor("#FFC990")
                else -> Color.parseColor("#71EFBE")
            }, 6)
        }, ui.box(9).apply { marginEnd = dp(7) })
        title.addView(ui.label(when {
            connected == 0 -> "Ready to set up"
            needsReview -> "Needs attention"
            else -> "Mirroring active"
        }, 14, Color.WHITE, true))
        copy.addView(title)
        copy.addView(ui.label("Pebble", 25, Color.WHITE, true).apply { setPadding(0, dp(6), 0, dp(3)) })
        copy.addView(ui.label(if (connected > 0)
            (if (connected == 1) "1 account connected" else "$connected accounts connected") + " · $muted muted"
            else "Connect a network to start mirroring.", 14, Color.WHITE))
        hero.addView(copy, ui.space())
        hero.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.mm_watch)
        }, ui.box(if (ui.compact) 76 else 98, 102))
        c.addView(hero)
        c.addView(ui.label(statusMsg, 13, p.subtext).apply {
            setPadding(dp(4), dp(8), dp(4), 0)
            visibility = if (isHeadlineRedundant(statusMsg)) View.GONE else View.VISIBLE
        }.also { statusView = it })

        val permissionsFirst = needsReview && !ui.wide
        if (permissionsFirst) buildPermissionsSection(other, p, checks)
        sectionLabel(c, p, "When a message arrives")
        val options = card(p)
        val modes = listOf(Mirror.MODE_NOTIFY, Mirror.MODE_FORCE, Mirror.MODE_HYBRID)
        val hint = when (Mirror.notifyMode) {
            Mirror.MODE_FORCE -> "Open the message directly on Pebble."
            Mirror.MODE_HYBRID -> "Notify for texts and open the chat for pictures."
            else -> "Show a notification on Pebble. Tap to open the message."
        }
        addChoiceRow(options, p, "On your Pebble", hint, listOf("Notify", "Open chat", "Hybrid"),
            modes.indexOf(Mirror.notifyMode)) { index ->
            Mirror.setNotifyMode(this, modes[index])
            renderHome()
        }
        if (Mirror.notifyMode == Mirror.MODE_NOTIFY || Mirror.notifyMode == Mirror.MODE_HYBRID) {
            addDivider(options, p)
            val hybrid = Mirror.notifyMode == Mirror.MODE_HYBRID
            addToggleRow(options, p, "While MirrorMsg is open",
                "Show an in-app notification while the watch app is open.",
                if (hybrid) Mirror.hybridIanWhenOpen else Mirror.notifyIanWhenOpen) { on ->
                if (hybrid) Mirror.setHybridIanWhenOpen(this, on)
                else Mirror.setNotifyIanWhenOpen(this, on)
            }
        }
        c.addView(options)
        if (!permissionsFirst) buildPermissionsSection(other, p, checks)
        sectionLabel(other, p, "Diagnostics")
        other.addView(card(p).apply {
            addView(ui.destination("View logs", "Connection and watch activity",
                ui.badge(R.drawable.mm_file_text)) {
                startActivity(Intent(this@MainActivity, LogViewerActivity::class.java))
            })
        })
    }

    /** Styled "can't turn this on, its twin is active" notice (matches our dialogs). */
    private fun showConflictBlock(p: Palette, attempted: String, active: String) {
        val dlg = Dialog(this)
        val pad = dp(20)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = rounded(p.card, 18)
        }
        root.addView(TextView(this).apply {
            text = "Can't turn on $attempted"
            textSize = 18f; setTextColor(p.text)
        })
        root.addView(TextView(this).apply {
            text = "$active is already active. Turn it off first — the same account " +
                "can't run through two connections at once."
            textSize = 13f; setTextColor(p.subtext)
            setPadding(0, dp(8), 0, dp(20))
        })
        root.addView(TextView(this).apply {
            text = "Got it"; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(p.accent); setPadding(0, dp(6), 0, 0)
            setOnClickListener { dlg.dismiss() }
        })
        dlg.setContentView(root, ViewGroup.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.86f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT))
        dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dlg.show()
    }

    private fun showLogoutConfirm(p: Palette, service: MessagingService) {
        val dlg = Dialog(this)
        val pad = dp(20)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = rounded(p.card, 18)
        }
        root.addView(TextView(this).apply {
            text = "Log out of ${service.displayName}?"
            textSize = 18f; setTextColor(p.text)
        })
        root.addView(TextView(this).apply {
            text = "This clears your saved login. You'll need to sign in again to keep mirroring messages."
            textSize = 13f; setTextColor(p.subtext)
            setPadding(0, dp(8), 0, dp(20))
        })

        // Slide track.
        val trackH = dp(52)
        val thumbW = dp(64)
        val track = FrameLayout(this).apply {
            background = rounded(p.cardBorder, trackH / 2)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, trackH)
        }
        val hint = TextView(this).apply {
            text = "Slide to log out  \u203A\u203A"
            textSize = 14f; setTextColor(p.subtext)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val thumb = TextView(this).apply {
            text = "\u203A"
            textSize = 22f; setTextColor(p.onAccent)
            gravity = Gravity.CENTER
            background = rounded(Color.parseColor("#C0392B"), trackH / 2)  // red = destructive
            layoutParams = FrameLayout.LayoutParams(thumbW, trackH)
        }
        track.addView(hint)
        track.addView(thumb)
        root.addView(track)

        // Cancel.
        root.addView(TextView(this).apply {
            text = "Cancel"; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(p.subtext); setPadding(0, dp(18), 0, 0)
            setOnClickListener { dlg.dismiss() }
        })

        // Drag handling: thumb follows finger; release past ~75% confirms.
        var downX = 0f
        var startTx = 0f
        track.post {
            val maxX = (track.width - thumbW).toFloat()
            thumb.setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { downX = ev.rawX; startTx = v.translationX; true }
                    MotionEvent.ACTION_MOVE -> {
                        var nx = startTx + (ev.rawX - downX)
                        if (nx < 0f) nx = 0f
                        if (nx > maxX) nx = maxX
                        v.translationX = nx
                        hint.alpha = 1f - (nx / maxX).coerceIn(0f, 1f)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (v.translationX >= maxX * 0.75f) {
                            v.translationX = maxX
                            dlg.dismiss()
                            performLogout(service)
                        } else {
                            v.animate().translationX(0f).setDuration(150).start()
                            hint.animate().alpha(1f).setDuration(150).start()
                        }
                        true
                    }
                    else -> false
                }
            }
        }

        dlg.setContentView(root, ViewGroup.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.86f).toInt(),
            ViewGroup.LayoutParams.WRAP_CONTENT))
        dlg.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        dlg.show()
    }

    private fun performLogout(service: MessagingService) {
        LogStore.i(TAG, "Logging out of ${Pii.name(service.displayName)}.")
        // 1. Let the service clear its own session/state (Google clears its
        //    session + cached number; Facebook clears its fb_session, etc.).
        service.logout(this)
        // A different account may sign in under this same service ID.
        Mirror.forgetFavoriteChats(this, service.id)
        // Its cached conversation lists go too, and an open watchapp is told now:
        // it gets the next logged-in account's list, or the empty roster (the
        // watch then drops its saved list and asks to log in on the phone).
        Mirror.dropCachedConvoLists(this, service.id)
        PebbleListenerService.instance?.refreshSwitcher()
        // 2. Wipe WebView cookies so the next login starts fresh. (Both Google
        //    and Facebook log in via harvested WebView cookies, so this is
        //    shared cleanup — harmless for services that don't use it.)
        try {
            val cm = CookieManager.getInstance()
            cm.removeAllCookies(null)
            cm.flush()
        } catch (e: Exception) { LogStore.e(TAG, "Cookie clear failed", e) }
        // 3. Back to the normal home UI, now showing the logged-out state.
        //    (Login WebView only opens when the user taps "Sign in".)
        runOnUiThread { detail = ""; showHome("All accounts logged out") }
    }

    private fun addDivider(parent: LinearLayout, p: Palette) {
        parent.addView(View(this).apply { setBackgroundColor(p.cardBorder) }, LinearLayout.LayoutParams(-1, dp(1)))
    }

    // ---- Notification permission helpers ----------------------------------

    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        else true
    }

    private fun openNotificationSettings() {
        // Take the user to MirrorMsg's notification settings page.
        try {
            val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            startActivity(i)
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = android.net.Uri.parse("package:$packageName")
            })
        }
    }

    // ---- Notification-access (listener) helpers ---------------------------

    private fun hasNotificationListenerAccess(): Boolean {
        return try {
            val flat = Settings.Secure.getString(
                contentResolver, "enabled_notification_listeners") ?: return false
            val mine = android.content.ComponentName(
                this, BeeperNotificationListenerService::class.java)
            flat.split(":").any {
                android.content.ComponentName.unflattenFromString(it) == mine
            }
        } catch (e: Exception) { false }
    }

    private fun openNotificationListenerSettings() {
        // Deep-link straight to our listener's toggle on API 30+; fall back to
        // the listener list, then app details, so the user always lands
        // somewhere they can grant it.
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val cn = android.content.ComponentName(
                    this, BeeperNotificationListenerService::class.java)
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).apply {
                    putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        cn.flattenToString())
                })
                return
            }
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            } catch (e2: Exception) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = android.net.Uri.parse("package:$packageName")
                })
            }
        }
    }

    // ---- Battery-optimization helpers -------------------------------------

    private fun isBatteryUnrestricted(): Boolean {
        return try {
            val pm = getSystemService(android.content.Context.POWER_SERVICE)
                as android.os.PowerManager
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (e: Exception) { false }
    }

    @android.annotation.SuppressLint("BatteryLife")
    private fun requestBatteryUnrestricted() {
        // Prefer the direct "ignore optimizations for this app" dialog; fall
        // back to the general battery-optimization list if unavailable.
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = android.net.Uri.parse("package:$packageName")
            })
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e2: Exception) {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = android.net.Uri.parse("package:$packageName")
                })
            }
        }
    }

    private fun setStatus(s: String) {
        statusMsg = s   // keep stored value in sync so renderHome() won't revert to stale text
        runOnUiThread {
            statusView?.let { v ->
                v.text = s
                v.visibility = if (isHeadlineRedundant(s)) View.GONE else View.VISIBLE
            }
        }
    }

    /**
     * True if a status message merely restates what the Status light + headline
     * already convey (overall key/connection/mirroring state), so the subtitle
     * stays hidden rather than repeat it. Operational, watch, and error messages
     * ("Loading…", "No watch connected", "Push failed…") are NOT redundant.
     */
    private fun isHeadlineRedundant(msg: String): Boolean {
        val m = msg.trim()
        if (m.isBlank()) return true
        if (m == "All accounts logged out") return true
        if (m == "Connected. Mirroring live.") return true
        if (m.endsWith("Mirroring live")) return true  // "$count accounts connected · Mirroring live"
        return false
    }

    // ---- Push conversation list to the watch --------------------------

    private fun pushConversationsToWatch() {
        setStatus("Loading conversations\u2026")
        pebbleScope.launch {
            try {
                // Pull from the ACTIVE service (Google or Facebook), not a hardwired
                // bridge. Each service returns the same conversation JSON shape; FB
                // simply omits the SIM/RCS fields, which the optJSONObject/optString
                // reads below tolerate via defaults.
                val svc = Mirror.activeService()
                    ?: run { setStatus("No active service."); return@launch }
                if (!svc.isLoggedIn()) { setStatus("${svc.displayName} not connected yet."); return@launch }
                val json = svc.listConversations(MAX_CONVOS)
                val arr = JSONObject(json).getJSONArray("conversations")
                val count = minOf(arr.length(), MAX_CONVOS)

                val sender = Mirror.sender(this@MainActivity)
                WatchOpens.phoneAsked()
                val launched = sender.startAppOnTheWatch(Schema.WATCH_UUID, watches = null)
                if (launched == null) { setStatus("Pebble app unreachable"); return@launch }
                if (launched.isEmpty()) { setStatus("No watch connected"); return@launch }
                delay(1500)

                // Tell the watch which networks exist + which is active, so holding
                // up reveals the switcher rail with the right selection.
                pushServiceListToWatch(sender)

                Mirror.convoOrder.clear()
                Mirror.simRoutes.clear()
                var sent = 0
                for (i in 0 until count) {
                    val c = arr.getJSONObject(i)
                    Mirror.convoOrder.add(c.optString("conversationID"))

                    // Cache SIM routing info for SendMessage (reply path). Absent for
                    // Facebook — defaults to "2"/2/2, harmlessly unused since FB send
                    // ignores SIM routing.
                    val participantID = c.optString("defaultOutgoingID", "2")
                    val simData = c.optJSONObject("simCard")?.optJSONObject("SIMData")
                    val simPayload = simData?.optJSONObject("SIMPayload")
                    val simTwo    = (simPayload?.optInt("two", 2) ?: 2).toLong()
                    val simNumber = (simPayload?.optInt("SIMNumber", 2) ?: 2).toLong()
                    Mirror.simRoutes.add(Mirror.SimRoute(participantID, simTwo, simNumber))
                    // The account's own number is the same across conversations;
                    // capture it once for the account subtitle. (Google only.)
                    if (Mirror.accountNumber.isEmpty()) {
                        val num = simData?.optString("formattedPhoneNumber") ?: ""
                        if (num.isNotEmpty()) Mirror.setAccountNumber(this@MainActivity, num)
                    }

                    val name    = c.optString("name").ifEmpty { "(no name)" }
                    val snippet = c.optJSONObject("latestMessage")
                        ?.optString("displayContent")?.take(SNIPPET_MAX) ?: ""
                    val color   = convoColor(c)
                    val type    = when (c.optString("type")) {
                        "RCS" -> 4
                        "FB"  -> 5
                        else  -> 1
                    }
                    val unread  = if (c.optBoolean("unread", false)) 1 else 0

                    val frame = mapOf(
                        Schema.KEY_OP      to PebbleDictionaryItem.Int32(Schema.OP_CONVO),
                        Schema.KEY_IDX     to PebbleDictionaryItem.Int32(i),
                        Schema.KEY_COUNT   to PebbleDictionaryItem.Int32(count),
                        Schema.KEY_NAME    to PebbleDictionaryItem.Text(name),
                        Schema.KEY_SNIPPET to PebbleDictionaryItem.Text(snippet),
                        Schema.KEY_COLOR   to PebbleDictionaryItem.Text(color),
                        Schema.KEY_TYPE    to PebbleDictionaryItem.Int32(type),
                        Schema.KEY_UNREAD  to PebbleDictionaryItem.Int32(unread)
                    )
                    val r = sender.sendDataToPebble(Schema.WATCH_UUID, frame, watches = null)
                    LogStore.i(TAG, "convo $i -> ${Pii.err(r)}")
                    sent++
                    delay(150)
                }
                setStatus("Pushed $sent ${svc.displayName} conversations. Tap one on the watch.")
            } catch (e: Exception) {
                LogStore.e(TAG, "Push failed", e)
                setStatus("Push failed: ${e.message}")
            }
        }
    }

    /**
     * Reports the list of logged-in networks + the active one to the watch, so
     * the watch's account-switcher rail (revealed by holding up in conversation
     * view) shows the right options and selection. Sent as a \x1e-separated label
     * list (KEY_SERVICES) plus the active index (KEY_ACTIVE_SERVICE).
     */
    private suspend fun pushServiceListToWatch(sender: PebbleSender) {
        try {
            // Same augmented rail as PebbleListenerService.reportServiceList (built
            // via Mirror so both emitters + the selector agree): logged-in services
            // plus each enabled Telegram folder as an indented sub-account.
            val entries = Mirror.switcherEntries(this)
            if (entries.size < 2) return  // no switcher needed for a single account
            Mirror.lastSwitcherEntries = entries
            val labels = entries.joinToString("\u001e") { it.label }
            val activeIdx = entries.indexOfFirst {
                it.serviceId == Mirror.activeServiceId &&
                    it.folderId == Mirror.activeTgFolder &&
                    it.guildId == Mirror.activeDiscordGuild
            }.coerceAtLeast(0)
            val serviceFlags = Mirror.switcherFlags(this, entries)
            val frame = mapOf(
                Schema.KEY_OP             to PebbleDictionaryItem.Int32(Schema.OP_CONVO),
                Schema.KEY_SERVICES       to PebbleDictionaryItem.Text(labels),
                Schema.KEY_ACTIVE_SERVICE to PebbleDictionaryItem.Int32(activeIdx),
                Schema.KEY_SERVICE_FLAGS  to PebbleDictionaryItem.Int32(serviceFlags),
                Schema.KEY_NEWCHAT_MASK   to PebbleDictionaryItem.Int32(Mirror.newChatMask(this, entries)),
                Schema.KEY_PHONE_VER      to PebbleDictionaryItem.Text(BuildConfig.VERSION_NAME.take(23))
            )
            sender.sendDataToPebble(Schema.WATCH_UUID, frame, watches = null)
            LogStore.i(TAG, "Pushed service list to watch: [${Pii.name(labels)}] active=$activeIdx flags=${Pii.num(serviceFlags)}")
        } catch (e: Exception) {
            LogStore.e(TAG, "pushServiceListToWatch failed", e)
        }
    }

    private fun convoColor(c: JSONObject): String {
        c.optString("avatarHexColor").let { if (it.isNotEmpty()) return it }
        val parts = c.optJSONArray("participants")
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val p = parts.getJSONObject(i)
                if (!p.optBoolean("isMe", false)) {
                    val col = p.optString("avatarHexColor")
                    if (col.isNotEmpty()) return col
                }
            }
        }
        return "#7E57C2"
    }

    // ---- Restore path -------------------------------------------------

    private fun restoreAndConnect(savedSession: String) {
        // The anchor service may already have restored Google headlessly (it runs
        // at boot, with no Activity). Creating a second bridge here would open a
        // SECOND long-poll on the same account and double-deliver every message,
        // so adopt the existing one instead. (Interactive login is unaffected: it
        // builds its own bridge through startWebViewLogin, which is what installs
        // the UI-capable sink needed for the pairing emoji.)
        // Both restores hold googleLock from this check until their bridge is up, so
        // one started by the service while this one connects waits and then adopts.
        val adopted = synchronized(MirrorConnections.googleLock) {
            if (Mirror.bridge != null) {
                true
            } else {
                try {
                    val b = Mirrorbridge.newBridge(savedSession, sink)
                    Mirror.bridge = b
                    if (b.isLoggedIn) {
                        b.connect()
                        LogStore.i(TAG, "Restored + connected (google).")
                    } else {
                        prefs.edit().remove(PREF_SESSION).apply()
                    }
                } catch (e: Exception) {
                    LogStore.e(TAG, "Restore failed; clearing google session.", e)
                    prefs.edit().remove(PREF_SESSION).apply()
                }
                false
            }
        }
        if (adopted) {
            LogStore.i(TAG, "Google bridge already live (headless restore) — adopting it.")
            connectRegisteredServices()
            runOnUiThread { reportConnectionStatus() }
            return
        }
        // Connect every other registered service, then report status. Split out so it
        // can ALSO run when there's no Google session (serverless/unlocked boot) — see
        // connectRegisteredServices.
        connectRegisteredServices()
        reportConnectionStatus()
    }

    /**
     * Connect every registered NON-Google service (Facebook, Discord, Telegram, and
     * all Beeper networks) via each service's own self-gating connectIfPossible(),
     * which reads that service's own saved session/cookies and no-ops if it can't
     * connect. This MUST run on every startup regardless of the Google session state:
     * the app is serverless/unlocked, so a boot with no Google session still needs the
     * Beeper live ContentObserver + poll (registered inside connectIfPossible) and the
     * other services' connections brought up. Gating this behind the Google session
     * left every Beeper network with no live updates or notifications (read-only).
     */
    private fun connectRegisteredServices() {
        try {
            for (svc in ServiceRegistry.available(this)) {
                if (svc.id == "google") continue  // Google restored via Mirror.bridge
                try {
                    val ok = svc.connectIfPossible()
                    LogStore.i(TAG, "Connect ${svc.id}: connectIfPossible=$ok")
                } catch (e: Throwable) {
                    LogStore.e(TAG, "Connect ${svc.id} failed", e)
                }
            }
        } catch (e: Throwable) {
            LogStore.e(TAG, "Registered-service connect failed", e)
        }
    }

    /**
     * Sets the home status line based on what's actually logged in across every
     * service (Google + registry services), instead of the old Google-only check.
     */
    private fun reportConnectionStatus() {
        var count = 0
        // Google isn't a registry service in the same way; check its bridge.
        if (Mirror.bridge?.isLoggedIn == true) count++
        try {
            for (svc in ServiceRegistry.loggedIn(this)) {
                if (svc.id == "google") continue
                count++
            }
        } catch (_: Throwable) {}

        if (count == 0) {
            runOnUiThread { if (homeShowing) showHome("All accounts logged out") }
        } else {
            val noun = if (count == 1) "account" else "accounts"
            val msg = "$count $noun connected · Mirroring live"
            setStatus(msg)
            runOnUiThread { if (activityResumed && homeShowing && activeTab != 1) renderHome() }
            LogStore.i(TAG, Pii.err(msg))
        }
    }

    // ---- WebView login path -------------------------------------------

    internal fun startWebViewLogin() {
        homeShowing = false
        stopPairAttempt()
        paired = false          // a new sign-in always pairs once its page loads
        pairKind = PAIR_NONE
        setPairingBack(true)    // back steps back through the page, then cancels
        val wv = WebView(this)
        webView = wv

        // The WebView used to go straight into setContentView with no top padding
        // at all, so the page's own content started drawing at y=0 and clipped
        // under the status bar. Wrap it in a container and pad for the REAL,
        // live system-bar inset (not a static resource-id guess) so it holds up
        // across notches/cutouts/gesture-nav and any status-bar height Android
        // reports at runtime.
        // A slim bar above the page holds the close X at the top right, so the
        // sign-in can always be left (back works too).
        val p = palette()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(p.bg)
        }
        container.addView(FrameLayout(this).apply {
            addView(pairingCloseButton(p), FrameLayout.LayoutParams(dp(48), dp(48),
                Gravity.CENTER_VERTICAL or Gravity.END).apply { marginEnd = dp(8) })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)))
        container.addView(wv, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        container.setOnApplyWindowInsetsListener { v, insets ->
            val top: Int
            if (Build.VERSION.SDK_INT >= 30) {
                top = insets.getInsets(WindowInsets.Type.systemBars()).top
            } else {
                @Suppress("DEPRECATION") top = insets.systemWindowInsetTop
            }
            v.setPadding(0, top, 0, 0)
            insets
        }
        container.requestApplyInsets()
        setContentView(container)

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(wv, true)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        // Do NOT override UA — WebView's honest default passes Google's gate.

        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (url == null || webView !== wv) return
                val uri = try { android.net.Uri.parse(url) } catch (_: Exception) { null }
                // Host and path only: the query can name the account.
                val page = uri?.let { "${it.host}${it.path}" } ?: "?"
                LogStore.i(TAG, "Pairing: sign-in page loaded: $page")
                // The Messages site itself, by host and path. Google's own sign-in
                // pages carry its address in their query (continue=...), and matching
                // the whole URL started the cookie check while the user was still
                // signing in.
                if (GoogleSignIn.isMessagesPage(url) && !paired && harvesting !== wv) {
                    harvesting = wv
                    tryHarvest(wv, 0)
                }
            }
        }
        wv.loadUrl(LOGIN_URL)
    }

    private var harvesting: WebView? = null   // the sign-in page being checked for its cookie

    /**
     * Pairs with the sign-in cookies once __Secure-3PSID is there. Google can set
     * it a moment after the Messages page has loaded, with no further page load
     * to wait for, so look again every second for as long as the sign-in page is
     * up. It never gives up by itself: the user may still be signing in, and back
     * (or the close X) leaves the page.
     */
    private fun tryHarvest(wv: WebView, tries: Int) {
        if (paired || webView !== wv) return
        if (!hasSignInCookie()) {
            if (tries == 0) LogStore.w(TAG, "At messages page but __Secure-3PSID not set yet; waiting.")
            else if (tries % 30 == 0) LogStore.w(TAG, "Pairing: still no sign-in cookie after ${tries}s; the sign-in page stays up.")
            pairHandler.postDelayed({ tryHarvest(wv, tries + 1) }, 1000L)
            return
        }
        val cookies = harvestCookies()
        paired = true
        LogStore.i(TAG, "Login complete; harvested cookies. Pairing…")
        pairWithCookies(cookies)
    }

    /** Whether the Google sign-in cookie is set yet. Quiet: tryHarvest asks every second. */
    private fun hasSignInCookie(): Boolean {
        val cm = CookieManager.getInstance()
        return COOKIE_URLS.any { u ->
            cm.getCookie(u)?.split("; ")?.any { it.startsWith("__Secure-3PSID=") } == true
        }
    }

    private fun harvestCookies(): String {
        val cm = CookieManager.getInstance()
        cm.flush()
        val json = JSONObject()
        for (u in COOKIE_URLS) {
            val raw = cm.getCookie(u) ?: continue
            for (pair in raw.split("; ")) {
                val i = pair.indexOf('=')
                if (i > 0) json.put(pair.substring(0, i), pair.substring(i + 1))
            }
        }
        LogStore.i(TAG, "Harvested ${json.length()} cookies.")
        return json.toString()
    }

    private fun pairWithCookies(cookiesJson: String) {
        stopPairAttempt()
        // The last attempt went to one of several phones and was never answered
        // there: ask the next one this time.
        if (pairMultiDevice) {
            pairTarget++
            LogStore.i(TAG, "Pairing: asking the next phone on this Google account (phone $pairTarget).")
        }
        pairMultiDevice = false
        val target = pairTarget
        val a = PairAttempt()
        pairing = a
        showPairingScreen(PAIR_STARTING)
        // The sign-in page is done with once its cookies are harvested. This can run
        // inside its onPageFinished, so destroy it after that callback returns.
        webView?.let { wv ->
            webView = null
            harvesting = null
            Handler(Looper.getMainLooper()).post { try { wv.destroy() } catch (_: Exception) {} }
        }
        thread(name = "bridge-pair") {
            try {
                // A fresh bridge per attempt: a stopped one's context is cancelled for good.
                val b = Mirrorbridge.newBridge("", attemptSink(a))
                a.bridge = b
                if (a.stopped) { try { b.disconnect() } catch (_: Exception) {}; return@thread }
                b.setCookies(cookiesJson)
                b.setPairingTarget(target.toLong())
                LogStore.i(TAG, "Gaia pairing — confirm the emoji on your phone… (phone ${Pii.num(target)})")
                b.startGaiaPairing(object : GoogleVerification {
                    // libgm calls on bridge-pair only when Google requests the check.
                    // Wait on that worker while the UI stays responsive to Back.
                    override fun verify(script: String): String = try {
                        runBlocking(Dispatchers.Main + a.verification) {
                            if (pairing !== a || a.stopped) return@runBlocking ""
                            showPairingScreen(PAIR_VERIFYING)
                            val reply = GooglePairingCheck.run(this@MainActivity, script)
                            if (pairing === a && reply.isNotEmpty()) showPairingScreen(PAIR_STARTING)
                            reply
                        }
                    } catch (_: Exception) {
                        // No WebView error or response belongs in diagnostics.
                        ""
                    }
                })
                if (!a.state.compareAndSet(PairAttempt.WAITING, PairAttempt.PAIRED)) {
                    LogStore.w(TAG, "Pairing went through after it was stopped; dropping it.")
                    try { b.disconnect() } catch (_: Exception) {}
                    return@thread
                }
                pairMultiDevice = false   // this phone answered: keep asking it
                synchronized(MirrorConnections.googleLock) {
                    // Retain the pairing if the first live connection is interrupted.
                    Vault.putString(prefs, PREF_SESSION, b.exportSession())
                    b.connect()
                    Mirror.bridge = b
                }
                LogStore.i(TAG, "Paired, session saved and connected.")
                // A new sign-in: drop any Google list cached while signed out (it
                // was empty) or from the last account, so the watch fetches this
                // one's, and tell an open watchapp Google is back on its switcher.
                Mirror.dropCachedConvoLists(this@MainActivity, "google")
                PebbleListenerService.instance?.refreshSwitcher()
                runOnUiThread {
                    if (pairing !== a) return@runOnUiThread
                    pairing = null
                    pairHandler.removeCallbacks(pairExpiry)
                    detail = ""
                    showHome("Connected. Mirroring live.")
                }
            } catch (e: Exception) {
                if (a.stopped) {
                    LogStore.i(TAG, "Stopped pairing attempt ended (${Pii.err(e.message)}).")
                    return@thread
                }
                if (a.state.get() == PairAttempt.PAIRED && Mirror.bridge !== a.bridge) {
                    try { a.bridge?.disconnect() } catch (_: Exception) {}
                }
                LogStore.e(TAG, "Pairing failed", e)
                runOnUiThread { pairingFailed(a, e.message ?: "") }
            }
        }
    }

    override fun onDestroy() {
        updateDetailBack(false)
        Mirror.onSoundChanged = null   // the Settings picker goes with this screen
        Mirror.onWatchWidthChanged = null
        stopPairAttempt()
        pairHandler.removeCallbacksAndMessages(null)
        webView?.destroy()
        // Leave Mirror.bridge alive — PebbleListenerService may still need it.
        super.onDestroy()
    }
}
