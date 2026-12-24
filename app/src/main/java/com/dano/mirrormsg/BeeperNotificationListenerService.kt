package com.dano.mirrormsg

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlin.concurrent.thread

/**
 * Listens for notifications posted by the Beeper app and hands them to
 * [BeeperImages] to capture any attached image. This is the only on-device way
 * to get real image bytes for Beeper-bridged messages — the content provider
 * exposes only unresolvable `mxc://` handles.
 *
 * Lifecycle: Android binds this automatically once the user grants Notification
 * Access (the row in Settings → Permissions → "Notification access", which
 * deep-links to the system grant screen). Until granted, [onListenerConnected]
 * never fires and no callbacks arrive. We filter strictly to the Beeper package
 * and ignore everything else, with one exception: Calls from the watch (Calls.kt)
 * looks for the ongoing call notification of a call it started, only to press its
 * hang-up (Hang up from the watch) and to know when that call ended.
 * And Google Messages' own message notifications are passed to GoogleLiveness,
 * which uses only the fact that one posted (never its words).
 *
 * Threading: callbacks arrive on the system binder thread; image decode + file
 * I/O is pushed onto a worker thread so we never block the binder.
 *
 * Modelled on MirrorMap Dash's MapsNotificationListenerService.
 */
class BeeperNotificationListenerService : NotificationListenerService() {

    companion object {
        private const val TAG = "MirrorMsgSpike"
        private const val BEEPER_PACKAGE = "com.beeper.android"

        // True while Android has this listener bound (i.e. access granted and
        // service connected). Lets the rest of the app know capture is live.
        @Volatile
        var connected: Boolean = false
            private set

        // The bound listener (null when not connected): Calls reads the active
        // notifications through it.
        @Volatile
        var instance: BeeperNotificationListenerService? = null
            private set
    }

    override fun onListenerConnected() {
        GoogleLiveness.onListenerConnected()
        connected = true
        instance = this
        LogStore.i(TAG, "Beeper-Notif: listener connected")
    }

    override fun onListenerDisconnected() {
        connected = false
        instance = null
        LogStore.i(TAG, "Beeper-Notif: listener disconnected")
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        Calls.onNotificationRemoved(Mirror.appContext ?: applicationContext, n)
    }

    /**
     * Diagnostic logs (test builds): the notification's layout, never its words.
     * The title is a name (its length goes), the texts are shaped.
     */
    private fun diag(n: StatusBarNotification) {
        if (!Diag.active) return
        try {
            val nn = n.notification
            val ex = nn.extras
            Diag.event("notif",
                "op" to "posted", "pkg" to n.packageName, "channel" to nn.channelId,
                "category" to nn.category, "flags" to nn.flags,
                "keys" to ex.keySet().sorted(),
                "style" to ex.getString(Notification.EXTRA_TEMPLATE)?.substringAfterLast('.'),
                "title" to Diag.Name(ex.getCharSequence(Notification.EXTRA_TITLE)),
                "text" to Diag.Text(ex.getCharSequence(Notification.EXTRA_TEXT)),
                "bigText" to Diag.Text(ex.getCharSequence(Notification.EXTRA_BIG_TEXT)),
                "messages" to (ex.getParcelableArray(Notification.EXTRA_MESSAGES)?.size ?: 0),
                "reply_action" to (nn.actions?.any { !it.remoteInputs.isNullOrEmpty() } == true),
                worthy = true)
        } catch (_: Throwable) {
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val n = sbn ?: return
        // Google Messages' own notification: the alarm for a Google session that
        // went quiet (GoogleLiveness). Only the fact that it posted is used.
        GoogleLiveness.onNotificationPosted(n)
        if (n.packageName != BEEPER_PACKAGE) return
        diag(n)
        val ctx = Mirror.appContext ?: applicationContext
        thread(name = "beeper-notif") {
            BeeperImages.onBeeperNotification(ctx, n)
        }
    }
}
