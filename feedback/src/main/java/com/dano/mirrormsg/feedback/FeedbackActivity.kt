package com.dano.mirrormsg.feedback

import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
                FeedbackScreen(this@FeedbackActivity, tabs, ::showTab)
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
private fun FeedbackScreen(activity: FeedbackActivity, tabs: List<String>, onTab: (Int) -> Unit) {
    val c = MsgTheme.colors()
    val code by MsgFeedback.ownerCode.collectAsState()
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val settings: @Composable () -> Unit = {
        if (code == null) OwnerCodeCard(c) else DiagnosticLogsRow()
    }
    Column(modifier = Modifier.fillMaxSize().background(c.bg).safeDrawingPadding().imePadding()) {
        if (!typing) {
            Text("Feedback", color = c.fg, fontSize = 29.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 19.dp, top = 9.dp, bottom = 8.dp))
        }
        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val settingsHeight = maxHeight * 0.35f
            if (maxWidth >= 660.dp) {
                Row(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(0.4f).verticalScroll(rememberScrollState())) { settings() }
                    FeedbackPane(modifier = Modifier.weight(0.6f))
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    if (!typing) {
                        Column(Modifier.heightIn(max = settingsHeight).verticalScroll(rememberScrollState())) {
                            settings()
                        }
                    }
                    FeedbackPane(modifier = Modifier.weight(1f))
                }
            }
        }
        if (!typing) {
            AndroidView(
                factory = { MsgFeedback.navigation(activity, tabs, onTab) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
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
                    "Use your access code to attach photos and voice messages to chats.",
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
