package com.dano.mirrormsg.feedback

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.IntentCompat
import com.mirrorapps.kit.KitLog
import com.mirrorapps.kit.feedback.FeedbackSession
import com.mirrorapps.kit.feedback.media.MediaKind

/**
 * "MirrorMsg Feedback" in Android's share sheet (the ShareToFeedback alias of
 * [FeedbackActivity], test builds only): pictures shared from another app,
 * such as the Pebble app's screenshots, go into the Feedback chat's draft the
 * way Attach puts them there (a preview, uploading). Nothing is sent until
 * the person taps Send, with whatever they type.
 *
 * Only another app's pictures are taken: a link to one of MirrorMsg's own
 * files (its FileProvider shares the app's files folder) or a plain file path
 * is refused, so no app can use the share sheet to upload MirrorMsg's files.
 */
internal object SharedPictures {

    /** Whether [intent] came from the share sheet. */
    fun isShare(intent: Intent?): Boolean =
        intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE

    /** Attaches the shared pictures to the chat's draft. Call once per share, not again on a recreation. */
    fun attach(activity: Activity, intent: Intent, log: KitLog) {
        val shared = uris(intent)
        val pictures = shared.filter { acceptable(activity, it, intent.type) }
        val plan = plan(pictures.size, FeedbackSession.attachments.value.size, FeedbackSession.MAX_MEDIA)
        for (uri in pictures.take(plan.take)) FeedbackSession.attach(activity, uri, MediaKind.IMAGE)
        log.i("Feedback", "Share sheet: ${shared.size} shared, ${pictures.size} pictures, ${plan.take} attached")
        plan.message?.let { Toast.makeText(activity, it, Toast.LENGTH_LONG).show() }
    }

    /** How many of the shared pictures go in, and what to tell the person. */
    data class Plan(val take: Int, val message: String?)

    /**
     * [pictures] shared pictures, with [attached] already in the draft and at
     * most [max] in one message.
     */
    fun plan(pictures: Int, attached: Int, max: Int): Plan {
        val room = (max - attached).coerceAtLeast(0)
        val take = minOf(pictures, room)
        val message = when {
            pictures == 0 -> "Only pictures can be shared to Feedback."
            take == 0 -> "This message already has the most attachments one message can carry."
            take < pictures -> "Attached $take of $pictures pictures: that's the most one message can carry."
            else -> null
        }
        return Plan(take, message)
    }

    /** The share's links: EXTRA_STREAM, and the clip Android copies them into. */
    private fun uris(intent: Intent): List<Uri> {
        val out = LinkedHashSet<Uri>()
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?.filterNotNull()?.let { out.addAll(it) }
        } else {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { out.add(it) }
        }
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) clip.getItemAt(i)?.uri?.let { out.add(it) }
        }
        return out.toList()
    }

    /** Another app's picture: a content link that isn't one of MirrorMsg's own. */
    private fun acceptable(context: Context, uri: Uri, intentType: String?): Boolean {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
        val authority = uri.authority ?: return false
        val owner = runCatching {
            val pm = context.packageManager
            val info = if (Build.VERSION.SDK_INT >= 33) {
                pm.resolveContentProvider(authority, PackageManager.ComponentInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.resolveContentProvider(authority, 0)
            }
            info?.packageName
        }.getOrNull()
        if (owner == context.packageName) return false
        val type = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        return type?.startsWith("image/") ?: (intentType?.startsWith("image/") == true)
    }
}
