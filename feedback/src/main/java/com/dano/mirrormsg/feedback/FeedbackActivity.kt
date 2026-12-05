package com.dano.mirrormsg.feedback

import android.annotation.SuppressLint
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mirrorapps.kit.KitColors
import com.mirrorapps.kit.feedback.FeedbackPane
import com.mirrorapps.kit.sessions.SessionSharingSection

/**
 * The Feedback screen, the last tab of the app's home screen: MirrorMsg's
 * header and the home tabs (Feedback selected), the owner code card while no
 * code is set (Settings > Test builds changes or clears a saved one), the
 * "Diagnostic logs" switch once one is ([MsgDiagnostics]), then the kit's
 * Feedback chat, which shows "Logs in bug reports" at its top (the same chat
 * as the other apps). A tap on another tab closes it, and the home screen
 * shows that tab. Test builds only.
 *
 * It's also "Feedback" in Android's share sheet (the ShareToFeedback alias,
 * under MirrorMsg's name): the shared pictures go into the chat's draft
 * ([SharedPictures]), and the screen opens over the app that shared them, so
 * Back returns there.
 * A home tab tapped on it opens MirrorMsg's home screen on that tab.
 */
class FeedbackActivity : ComponentActivity() {
    /** Opened from the share sheet rather than from the home screen's tab row. */
    private var fromShare = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fromShare = SharedPictures.isShare(intent)
        // Recreated on its own after the process died: the app sets the kit
        // up when it opens this screen, so go back to the app. (The test
        // builds' Application sets it up when the process starts, so a share
        // finds it ready.)
        if (!MsgFeedback.isInitialized) {
            if (fromShare) Toast.makeText(this, "Feedback isn't ready. Open MirrorMsg and share again.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        // A tab of the home screen: no slide in or out (below Android 14,
        // MsgFeedback.open and showTab turn the slide off). From the share
        // sheet it opens like any other screen.
        if (!fromShare && Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        }
        enableEdgeToEdge()
        val tabs = if (fromShare) MsgFeedback.homeTabs() else MsgFeedback.tabs(intent)
        // The shared pictures, once: not again when a rotation or a fold
        // recreates the screen.
        if (fromShare && savedInstanceState == null) MsgFeedback.shareIn(this, intent)
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = if (dark) {
                darkColorScheme(primary = MsgTheme.accent)
            } else {
                lightColorScheme(primary = MsgTheme.accent)
            }
            MaterialTheme(colorScheme = scheme) {
                FeedbackScreen(tabs, ::showTab)
            }
        }
    }

    /** A home tab tapped here: close, and the home screen shows it. */
    private fun showTab(position: Int) {
        if (isFinishing) return
        if (fromShare) {
            // Over another app: MirrorMsg's home screen, in its own task, on that tab.
            MsgFeedback.openHome(this, position)
            finish()
            return
        }
        setResult(RESULT_OK, MsgFeedback.tabResult(position))
        finish()
        if (Build.VERSION.SDK_INT < 34) {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}

@Composable
private fun FeedbackScreen(tabs: List<String>, onTab: (Int) -> Unit) {
    val c = MsgTheme.colors()
    val code by MsgFeedback.ownerCode.collectAsState()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.bg)
            .imePadding()
            .navigationBarsPadding(),
    ) {
        HomeHeader(c)
        HomeTabs(c, tabs, onTab)
        if (code == null) {
            OwnerCodeCard(c)
            Spacer(modifier = Modifier.height(8.dp))
        } else {
            DiagnosticLogsRow()
        }
        FeedbackPane(modifier = Modifier.weight(1f))
    }
}

// The header and tab row copy MainActivity.renderHome, which draws them with
// Views: the same text, colours and sizes, its whole-pixel dp, its status bar
// height and TextView's font padding, so they don't move when the tab changes.

/** Text laid out like a TextView's. */
@Suppress("DEPRECATION")
private val ViewText = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = true))

/** MainActivity's dp(): whole pixels, rounded down. */
@Composable
private fun vdp(v: Int): Dp {
    val density = LocalDensity.current
    return with(density) { (v * density.density).toInt().toDp() }
}

/** MainActivity's statusBarHeight(). */
@SuppressLint("DiscouragedApi", "InternalInsetResource")
@Composable
private fun statusBarHeight(): Dp {
    val res = LocalContext.current.resources
    val id = res.getIdentifier("status_bar_height", "dimen", "android")
    return if (id > 0) with(LocalDensity.current) { res.getDimensionPixelSize(id).toDp() } else vdp(28)
}

@Composable
private fun HomeHeader(c: KitColors) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(c.accent)
            .padding(start = vdp(20), end = vdp(20), top = statusBarHeight() + vdp(6), bottom = vdp(18)),
    ) {
        Text(
            "MirrorMsg",
            color = c.accentFg,
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            style = ViewText,
        )
        Text(
            "Messages on your Pebble",
            color = c.accentFg.copy(alpha = 0.85f),
            fontSize = 14.sp,
            style = ViewText,
        )
    }
}

/** The home tabs, [tabs] then Feedback (selected); a tap on one calls [onTab] with its position. */
@Composable
private fun HomeTabs(c: KitColors, tabs: List<String>, onTab: (Int) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = vdp(16), top = vdp(16), end = vdp(16), bottom = vdp(8)),
    ) {
        tabs.forEachIndexed { i, label ->
            HomeTab(c, label, selected = false, onClick = { onTab(i) })
            Spacer(modifier = Modifier.width(vdp(6)))
        }
        HomeTab(c, "Feedback", selected = true, onClick = null)
    }
}

@Composable
private fun RowScope.HomeTab(c: KitColors, label: String, selected: Boolean, onClick: (() -> Unit)?) {
    val shape = RoundedCornerShape(vdp(10))
    val stroke = vdp(1)
    var modifier = Modifier
        .weight(1f)
        .clip(shape)
        .background(if (selected) c.accent else c.cardBg)
    if (!selected) modifier = modifier.border(stroke, c.cardDivider, shape)
    if (onClick != null) {
        modifier = modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onClick,
        )
    }
    Box(
        modifier = modifier.padding(horizontal = vdp(4), vertical = vdp(14)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) c.accentFg else c.fg,
            fontSize = 14.sp,
            maxLines = 1,
            softWrap = false,
            style = ViewText,
        )
    }
}

/**
 * "Diagnostic logs": the kit's "Share my ..." row with MirrorMsg's words
 * ([MsgDiagnostics.wording]), lined up with the chat's "Logs in bug reports"
 * row under it. Off by default, consent dialog to turn it on, "Delete my
 * logs" under it; on and locked for the owner's code. The kit draws it only
 * while a code is set, and the caller draws this only then.
 */
@Composable
private fun DiagnosticLogsRow() {
    Column(modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 4.dp)) {
        SessionSharingSection(recorder = MsgDiagnostics.recorder, wording = MsgDiagnostics.wording)
    }
}

/** Shown only while no owner code is set: saving one hides it. */
@Composable
private fun OwnerCodeCard(c: KitColors) {
    var editing by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .padding(start = 16.dp, end = 16.dp, top = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(c.cardBg)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { editing = true }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Owner code", color = c.fg, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(
                    "Test builds only. Your access code: sends photos and voice, marks reports as yours",
                    color = c.helpFg,
                    fontSize = 11.sp,
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text("Not set", color = c.accent, fontSize = 14.sp)
        }
    }

    if (editing) {
        OwnerCodeDialog(
            onSave = {
                MsgFeedback.setOwnerCode(it)
                editing = false
            },
            onDismiss = { editing = false },
        )
    }
}

@Composable
private fun OwnerCodeDialog(onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Owner code") },
        text = {
            Column {
                Text(
                    "Paste your access code. It's stored encrypted on this phone and only " +
                        "sent with your Feedback messages.",
                    fontSize = 13.sp,
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    placeholder = { Text("Access code") },
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) { Text("Save") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
