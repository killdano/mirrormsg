package com.dano.mirrormsg

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import kotlinx.coroutines.launch

/** The single-pane editor keeps Save pinned below the scrolling list. */
class QuickRepliesActivity : Activity() {
    private lateinit var editor: QuickRepliesEditor

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Mirror.loadQuickReplies(this)
        val ui = HomeViews(this)
        val root = ui.column().apply { setBackgroundColor(ui.bg) }
        ui.insets(root)
        root.addView(ui.row().apply {
            setPadding(ui.dp(5), ui.dp(6), ui.dp(16), 0)
            addView(ui.action(R.drawable.mm_arrow_left, "Back") { finish() })
            addView(ui.label("Quick replies", 24, ui.text, true))
        })

        val initial = savedInstanceState?.getStringArrayList(QuickRepliesEditor.DRAFT)
            ?: intent.getStringArrayListExtra(QuickRepliesEditor.DRAFT) ?: Mirror.quickReplies
        editor = QuickRepliesEditor(this, ui, initial)
        val pad = ui.dp(16)
        editor.content.setPadding(pad, pad, pad, pad)
        root.addView(ScrollView(this).apply { addView(editor.content) },
            LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(editor.saveButton { finish() }, LinearLayout.LayoutParams(-1, -2).apply {
            setMargins(pad, ui.dp(8), pad, pad)
        })
        setContentView(root)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(QuickRepliesEditor.DRAFT, editor.values())
    }
}

/** Shared by the phone page and the inline tablet section. Only Save changes watch replies. */
internal class QuickRepliesEditor(private val host: Activity, private val ui: HomeViews, initial: List<String>) {
    companion object {
        const val DRAFT = "reply_draft"
    }

    private val rows = ArrayList<EditText>()
    private val fields = ui.column()
    val content = ui.column()

    init {
        content.addView(ui.label("These appear in the reply menu on the watch. They sync next time the watch connects.",
            13, ui.muted).apply { setPadding(0, ui.dp(10), 0, ui.dp(12)) })
        content.addView(fields)
        initial.forEach(::addRow)
        content.addView(Button(host).apply {
            text = "+ Add reply"
            isAllCaps = false
            background = ui.round(ui.card, 10, ui.line)
            setTextColor(ui.accent)
            setOnClickListener { addRow("") }
        })
    }

    fun values() = rows.mapTo(ArrayList()) { it.text.toString() }

    fun reset() {
        rows.clear()
        fields.removeAllViews()
        Mirror.quickReplies.forEach(::addRow)
    }

    private fun addRow(value: String) {
        val row = ui.row()
        val edit = EditText(host).apply {
            setText(value)
            setTextColor(ui.text)
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            background = ui.round(if (ui.wide) ui.surface else ui.card, 10, ui.line)
            val pad = ui.dp(14)
            setPadding(pad, pad, pad, pad)
            minHeight = ui.dp(48)
        }
        rows.add(edit)
        row.addView(edit, ui.space())
        row.addView(Button(host).apply {
            text = "\u2715"
            contentDescription = "Delete reply"
            setTextColor(ui.muted)
            background = null
            setOnClickListener {
                rows.remove(edit)
                fields.removeView(row)
            }
        }, ui.box(48))
        fields.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ui.dp(8) })
    }

    fun saveButton(onSaved: () -> Unit) = Button(host).apply {
        text = "Save"
        isAllCaps = false
        textSize = 16f
        setTextColor(Color.WHITE)
        background = ui.round(ui.solid)
        setOnClickListener {
            Mirror.setQuickReplies(host, values())
            try {
                PebbleListenerService.instance?.scope?.launch {
                    PebbleListenerService.instance?.refreshConversationList()
                }
            } catch (_: Exception) {}
            onSaved()
        }
    }
}
