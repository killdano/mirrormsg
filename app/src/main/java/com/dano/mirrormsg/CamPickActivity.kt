package com.dano.mirrormsg

import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

/**
 * MirrorMap Dash's chat picker for Dash Cam (action [CamRules.ACTION_PICK], started for
 * a result). With `slot` it picks the one chat that person's link goes to; with
 * `multi=true` the standing list of chats for the public link; `clear=true` forgets
 * the slot's chat (or the list) without showing anything. The choice stays here
 * ([CamChats]); the result tells Dash only `count` and, for a single chat, `network`.
 *
 * Shown only to MirrorMap Dash with a pinned certificate ([CamCallers]); anyone else
 * gets RESULT_CANCELED before anything is drawn.
 */
class CamPickActivity : ComponentActivity() {

    private var multi = false
    private var slot: String? = null
    private val selected = LinkedHashMap<String, CamChats.Chat>()
    private val marks = HashMap<String, CompoundButton>()
    private val services = LinkedHashMap<String, MessagingService>()
    private val chatsByApp = HashMap<String, List<CamChats.Chat>>()
    private val loading = HashSet<String>()
    private val rows = ArrayList<Pair<CamChats.Chat, View>>()
    private var activeApp: String? = null
    private lateinit var search: EditText
    private lateinit var heading: TextView
    private lateinit var appsButton: Button
    private lateinit var scroll: ScrollView
    private lateinit var emptySearch: TextView
    private val backToApps = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() { showApps() }
    }

    private lateinit var list: LinearLayout
    private lateinit var done: Button

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val accent = Color.parseColor("#7C4DFF")
    private fun night() = (resources.configuration.uiMode and
        Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private val bg by lazy { if (night()) Color.parseColor("#0E0E10") else Color.parseColor("#F5F4F8") }
    private val card by lazy { if (night()) Color.parseColor("#1C1C1F") else Color.WHITE }
    private val border by lazy { if (night()) Color.parseColor("#2A2A2E") else Color.parseColor("#E2E0E8") }
    private val textColor by lazy { if (night()) Color.parseColor("#F2F2F5") else Color.parseColor("#1A1A1E") }
    private val sub by lazy { if (night()) Color.parseColor("#9A9AA2") else Color.parseColor("#6B6B73") }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The caller first: nothing is shown or changed for anyone but Dash.
        if (!CamCallers.isDash(this, callingPackage)) {
            LogStore.w(TAG, "Picker refused for another caller")
            setResult(RESULT_CANCELED)
            finish()
            return
        }
        multi = intent.getBooleanExtra(CamRules.EXTRA_MULTI, false)
        if (!multi) {
            slot = intent.getStringExtra(CamRules.EXTRA_SLOT)
            if (!CamRules.validSlot(slot)) {
                LogStore.w(TAG, "Picker: bad slot")
                setResult(RESULT_CANCELED)
                finish()
                return
            }
        }
        if (intent.getBooleanExtra(CamRules.EXTRA_CLEAR, false)) {
            CamChats.save(this, slot, emptyList())
            LogStore.i(TAG, "Picker: forgot the ${if (multi) "list" else "chat"}")
            finishWith(emptyList())
            return
        }
        CamChats.boot(this)
        for (c in CamChats.load(this, slot)) selected[c.key] = c
        setContentView(buildUi())
        onBackPressedDispatcher.addCallback(this, backToApps)
        loadApps()
    }

    @Suppress("DEPRECATION")   // the pre-Android 11 insets
    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(accent)
            setPadding(dp(20), dp(12), dp(20), dp(16))
            heading = TextView(this@CamPickActivity).apply {
                text = "Dash Cam"; textSize = 22f; setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
            }
            addView(heading)
            addView(TextView(this@CamPickActivity).apply {
                text = if (multi) "Pick the chats MirrorMap Dash sends your public Dash Cam link to."
                       else "Pick the chat MirrorMap Dash sends this person's Dash Cam link to."
                textSize = 13f; setTextColor(Color.WHITE); setPadding(0, dp(4), 0, 0)
            })
        }
        root.addView(header)

        appsButton = Button(this).apply {
            text = "‹  Messaging apps"
            isAllCaps = false
            visibility = View.GONE
            setOnClickListener { showApps() }
        }
        root.addView(appsButton)
        search = EditText(this).apply {
            visibility = View.GONE
            hint = "Search chats"
            setHintTextColor(sub); setTextColor(textColor); textSize = 16f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT
            background = rounded(card, border, dp(10))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { filterChats() }
            })
        }
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(dp(16), dp(12), dp(16), 0) })

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(16))
        }
        scroll = ScrollView(this).apply { addView(list) }
        root.addView(scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        done = Button(this).apply {
            isAllCaps = false; textSize = 16f
            setTextColor(Color.WHITE)
            background = rounded(accent, accent, dp(12))
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { save() }
        }
        root.addView(done, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(dp(16), dp(8), dp(16), dp(16)) })
        updateDone()

        // Edge to edge: the header under the status bar, Done above the navigation bar
        // and the keyboard.
        root.setOnApplyWindowInsetsListener { _, insets ->
            val top: Int
            val bottom: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                top = i.top; bottom = i.bottom
            } else {
                top = insets.systemWindowInsetTop
                bottom = insets.systemWindowInsetBottom
            }
            header.setPadding(dp(20), top + dp(12), dp(20), dp(16))
            root.setPadding(0, 0, 0, bottom)
            insets
        }

        return root
    }

    private fun loadApps() {
        list.addView(note("Loading messaging apps…"))
        val app = applicationContext
        thread(name = "cam-pick-apps") {
            val connected = try { ServiceRegistry.loggedIn(app) } catch (e: Throwable) { emptyList() }
            ui {
                for (svc in connected) services[svc.id] = svc
                showApps()
            }
        }
    }

    private fun appName(id: String): String = services[id]?.let(::label) ?: networkName(id) ?: id

    private fun clearRows() {
        rows.clear()
        marks.clear()
        list.removeAllViews()
    }

    private fun showApps() {
        activeApp = null
        backToApps.isEnabled = false
        heading.text = "Dash Cam"
        appsButton.visibility = View.GONE
        search.visibility = View.GONE
        search.setText("")
        clearRows()
        scroll.scrollTo(0, 0)
        val appIds = (services.keys + selected.values.map { it.serviceId }).sortedBy(::appName)
        for (id in appIds) {
            val count = selected.values.count { it.serviceId == id }
            val name = appName(id)
            list.addView(Button(this).apply {
                text = if (count == 0) name else "$name ($count picked)"
                isAllCaps = false
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setTextColor(textColor)
                background = rounded(card, border, dp(10))
                setPadding(dp(16), 0, dp(16), 0)
                minHeight = dp(52)
                setOnClickListener { openApp(id) }
            }, rowParams())
        }
        if (appIds.isEmpty())
            list.addView(note("No networks connected. Connect one in MirrorMsg first."))
    }

    private fun openApp(id: String) {
        activeApp = id
        backToApps.isEnabled = true
        heading.text = appName(id)
        appsButton.visibility = View.VISIBLE
        search.visibility = View.VISIBLE
        scroll.scrollTo(0, 0)
        val svc = services[id]
        renderChats(id)
        if (svc == null || id in chatsByApp || !loading.add(id)) return
        thread(name = "cam-pick-chats") {
            var chats = CamChats.chatsOf(svc)
            if (chats.isEmpty()) {
                Thread.sleep(3000)   // a newly connected service can take a moment
                chats = CamChats.chatsOf(svc)
            }
            ui {
                loading.remove(id)
                chatsByApp[id] = chats
                for (chat in chats) if (chat.key in selected) selected[chat.key] = chat
                if (activeApp == id) renderChats(id)
            }
        }
    }

    private fun renderChats(id: String) {
        clearRows()
        val chats = chatsByApp[id].orEmpty()
        val picked = selected.values.filter { it.serviceId == id }
        for (chat in (picked + chats).distinctBy { it.key }) addRow(chat)
        if (id in services && id !in chatsByApp) list.addView(note("Loading…"))
        else if (rows.isEmpty()) list.addView(note("No chats to show."))
        emptySearch = note("No matching chats.")
        list.addView(emptySearch)
        filterChats()
    }

    private fun rowParams() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(8) }

    private fun ui(block: () -> Unit) = runOnUiThread { if (!isFinishing && !isDestroyed) block() }

    private fun label(svc: MessagingService): String =
        if (svc is BeeperServiceBase) "${svc.displayName} · Beeper" else svc.displayName

    private fun networkName(serviceId: String): String? =
        try { ServiceRegistry.byId(this, serviceId)?.displayName } catch (e: Throwable) { null }

    private fun note(t: String) = TextView(this).apply {
        text = t; textSize = 14f; setTextColor(sub); setPadding(dp(4), dp(4), dp(4), dp(8))
    }

    private fun addRow(chat: CamChats.Chat) {
        val mark: CompoundButton = (if (multi) CheckBox(this) else RadioButton(this)).apply {
            isClickable = false; isFocusable = false
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
            isChecked = chat.key in selected
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(card, border, dp(10))
            setPadding(dp(14), dp(6), dp(6), dp(6))
            minimumHeight = dp(52)
            val name = TextView(this@CamPickActivity).apply {
                text = chat.name.ifEmpty { "(no name)" }; textSize = 16f; setTextColor(textColor)
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            }
            addView(name, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(mark)
            setOnClickListener { toggle(chat) }
        }
        list.addView(row, rowParams())
        marks[chat.key] = mark
        rows.add(chat to row)
    }

    private fun toggle(chat: CamChats.Chat) {
        if (chat.key in selected) {
            selected.remove(chat.key)
        } else {
            if (!multi) selected.clear()
            if (multi && selected.size >= CamRules.MAX_LIST_CHATS) {
                Toast.makeText(this, "Up to ${CamRules.MAX_LIST_CHATS} chats", Toast.LENGTH_SHORT).show()
                return
            }
            selected[chat.key] = chat
        }
        for ((k, m) in marks) m.isChecked = k in selected
        updateDone()
    }

    private fun updateDone() {
        done.text = when {
            selected.isEmpty() -> "Done (none picked)"
            multi -> "Done (${selected.size} picked)"
            else -> "Done"
        }
    }

    private fun filterChats() {
        if (activeApp == null || !::emptySearch.isInitialized) return
        val query = search.text.toString().trim()
        var matches = 0
        for ((chat, row) in rows) {
            val show = chat.name.contains(query, ignoreCase = true)
            row.visibility = if (show) View.VISIBLE else View.GONE
            if (show) matches++
        }
        emptySearch.visibility = if (rows.isNotEmpty() && matches == 0) View.VISIBLE else View.GONE
    }

    private fun save() {
        val chosen = selected.values.toList()
        CamChats.save(this, slot, chosen)
        LogStore.i(TAG, "Picker: ${chosen.size} ${if (multi) "chats in the list" else "chat"} picked")
        finishWith(chosen)
    }

    private fun finishWith(chosen: List<CamChats.Chat>) {
        val network = if (chosen.size == 1) networkName(chosen[0].serviceId) else null
        setResult(RESULT_OK, Intent()
            .putExtra(CamRules.EXTRA_COUNT, chosen.size)
            .putExtra(CamRules.EXTRA_NETWORK, network))
        finish()
    }

    private fun rounded(fill: Int, stroke: Int, radius: Int) = GradientDrawable().apply {
        setColor(fill); cornerRadius = radius.toFloat(); setStroke(dp(1), stroke)
    }

    companion object {
        private const val TAG = "CamPick"
    }
}
