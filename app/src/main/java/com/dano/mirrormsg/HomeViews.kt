package com.dano.mirrormsg

import android.app.Activity
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.Switch
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/** Shared phone/tablet controls. The chat also uses this exact navigation bar. */
internal class HomeViews(private val host: Activity) {
    private val res = host.resources
    private val dark = res.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
        Configuration.UI_MODE_NIGHT_YES
    val wide = res.configuration.screenWidthDp >= 660
    val compact = res.configuration.screenWidthDp < 370
    fun color(day: String, night: String) = Color.parseColor(if (dark) night else day)
    val bg = color("#F5F5FB", "#101017")
    val card = color("#FFFFFF", "#1D1D27")
    val line = color("#E0DEEA", "#343240")
    val text = color("#1A1827", "#FAF9FF")
    val muted = color("#605E72", "#AAA7BC")
    val accent = color("#6440C3", "#BEAAFF")
    val solid = Color.parseColor("#7851E6")
    val tint = color("#E8DFFF", "#322850")
    val surface = color("#EFEDF7", "#2A2937")
    val danger = color("#B52C46", "#FF9EA9")
    val success = color("#10755D", "#64E0B7")
    private val normal = res.getFont(R.font.mm_sans_480)
    private val bold = res.getFont(R.font.mm_sans_700)

    fun dp(n: Int) = (res.displayMetrics.density * n + 0.5f).toInt()
    fun space(weight: Float = 1f) = LayoutParams(0, WRAP_CONTENT, weight)
    fun box(w: Int, h: Int = w) = LayoutParams(dp(w), dp(h))
    fun round(fill: Int, radius: Int = 12, border: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (border != null) setStroke(dp(1), border)
    }
    fun row() = LinearLayout(host).apply { gravity = Gravity.CENTER_VERTICAL }
    fun column() = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }

    fun label(value: String, size: Int = 16, ink: Int = text, heavy: Boolean = false) =
        TextView(host).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(ink)
            typeface = if (heavy) bold else normal
            includeFontPadding = false
            if (heavy) letterSpacing = -0.022f
        }

    fun copy(title: String, description: String, ink: Int = text) = column().apply {
        addView(label(title, if (compact) 14 else 16, ink, true))
        if (description.isNotEmpty()) addView(label(description, 13, muted).apply {
            setPadding(0, dp(2), 0, 0)
        })
    }

    fun icon(id: Int, ink: Int = accent) = ImageView(host).apply {
        setImageResource(id)
        setColorFilter(ink)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun badge(id: Int) = icon(id).apply {
        background = round(tint)
        setPadding(dp(9), dp(9), dp(9), dp(9))
        layoutParams = box(38).apply { marginEnd = dp(12) }
    }

    fun brand(key: String, active: Boolean = true, size: Int = 38): ImageView {
        val (symbol, fill) = when (key) {
            "google" -> R.drawable.mm_net_googlemessages to "#237CF0"
            "discord", "dcbeeper" -> R.drawable.mm_net_discord to "#5965F4"
            "facebook", "fbmessenger" -> R.drawable.mm_net_messenger to "#276CF0"
            "whatsapp", "wabeeper" -> R.drawable.mm_net_whatsapp to "#18B964"
            "tgnative", "tgbeeper" -> R.drawable.mm_net_telegram to "#199DDE"
            "signalnative", "signal" -> R.drawable.mm_net_signal to "#386CF5"
            "instagram", "igbeeper" -> R.drawable.mm_net_instagram to "#C6358B"
            "xnative", "x" -> R.drawable.mm_net_x to "#050508"
            "googlechat" -> R.drawable.mm_net_googlechat to "#20836E"
            "linkedin" -> R.drawable.mm_net_linkedin to "#0A66C2"
            "line" -> R.drawable.mm_net_line to "#20BC5E"
            "slack" -> R.drawable.mm_net_slack to "#631D60"
            "imessage" -> R.drawable.mm_net_imessage to "#20BC5E"
            else -> R.drawable.mm_messages_square to "#7851E6"
        }
        return icon(symbol, if (active) Color.WHITE else muted).apply {
            background = round(if (active) Color.parseColor(fill) else surface, size / 3).apply {
                if (active && (key == "instagram" || key == "igbeeper" || key == "facebook" || key == "fbmessenger")) {
                    orientation = GradientDrawable.Orientation.BL_TR
                    colors = if (symbol == R.drawable.mm_net_instagram)
                        intArrayOf(0xFFF9A54C.toInt(), 0xFFDF326C.toInt(), 0xFF9042DB.toInt())
                    else intArrayOf(0xFF157CFF.toInt(), 0xFFA242FD.toInt(), 0xFFFC6C69.toInt())
                }
            }
            val pad = dp(size / 5)
            setPadding(pad, pad, pad, pad)
            layoutParams = box(size).apply { marginEnd = dp(if (compact) 8 else 12) }
        }
    }

    fun clickable(view: View, action: () -> Unit) {
        view.isFocusable = true
        view.foreground = RippleDrawable(ColorStateList.valueOf(0x337851E6), null, round(Color.WHITE))
        view.setOnClickListener { action() }
    }

    fun action(id: Int, title: String, action: () -> Unit) = icon(id).apply {
        contentDescription = title
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        setPadding(dp(12), dp(12), dp(12), dp(12))
        layoutParams = box(48)
        clickable(this, action)
    }

    fun link(title: String, symbol: Int, ink: Int = accent, action: () -> Unit) = row().apply {
        gravity = Gravity.CENTER
        minimumHeight = dp(48)
        addView(icon(symbol, ink), box(18).apply { marginEnd = dp(6) })
        addView(label(title, 14, ink, true))
        clickable(this, action)
    }

    private fun entry(leading: View, words: View, arrow: View) = row().apply {
        minimumHeight = dp(62)
        setPadding(dp(2), dp(8), 0, dp(8))
        addView(leading)
        addView(words, space())
        addView(arrow, box(19))
    }

    fun destination(title: String, detail: String, leading: View, action: () -> Unit) =
        entry(leading, copy(title, detail), icon(R.drawable.mm_chevron_right, muted))
            .also { clickable(it, action) }

    /** Keep the header and controls in the same card. Only the header toggles the panel. */
    inner class SettingRow(parent: LinearLayout, title: String, detail: String, symbol: Int,
                           expanded: Boolean, private val changed: (Boolean) -> Unit, open: () -> Unit) {
        val content = column()
        val summary = label(detail, 13, muted).apply { setPadding(0, dp(2), 0, 0) }
        private val arrow = icon(R.drawable.mm_chevron_right, muted)
        private val header = entry(badge(symbol), copy(title, "").apply { addView(summary) }, arrow)

        init {
            parent.addView(header)
            if (wide) {
                parent.addView(content)
                content.addView(View(host).apply { setBackgroundColor(line) }, LayoutParams(MATCH_PARENT, dp(1)))
                show(expanded)
                clickable(header) { expand(content.visibility != View.VISIBLE) }
            } else clickable(header, open)
        }

        private fun show(expanded: Boolean) {
            content.visibility = if (expanded) View.VISIBLE else View.GONE
            arrow.rotation = if (expanded) -90f else 90f
            arrow.setColorFilter(if (expanded) accent else muted)
            ViewCompat.setStateDescription(header, if (expanded) "Expanded" else "Collapsed")
        }

        fun expand(expanded: Boolean) {
            if (!expanded && content.hasFocus()) {
                host.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(content.windowToken, 0)
                content.clearFocus()
            }
            show(expanded)
            changed(expanded)
        }
    }

    fun toggle(title: String, on: Boolean, change: (Boolean) -> Unit) = Switch(host).apply {
        contentDescription = title
        minimumHeight = dp(48)
        minimumWidth = dp(48)
        showText = false
        switchMinWidth = dp(44)
        thumbTintList = ColorStateList.valueOf(Color.WHITE)
        trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(solid, color("#868298", "#737085"))
        )
        isChecked = on
        setOnCheckedChangeListener { _, value -> change(value) }
    }

    /** Repaint a selection without firing its action on an incoming watch update. */
    fun choices(parent: LinearLayout, titles: List<String>, initial: Int, small: Boolean = false,
                pick: (Int) -> Unit): (Int) -> Unit {
        val group = row().apply {
            background = round(surface, 14)
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        val buttons = titles.map { title ->
            label(title, if (small) 12 else 14, muted, true).apply {
                gravity = Gravity.CENTER
                minHeight = dp(if (small) 40 else 44)
                setPadding(dp(2), dp(3), dp(2), dp(3))
                group.addView(this, space(if (small && title.startsWith("@")) 1.4f else 1f))
            }
        }
        fun show(value: Int) {
            buttons.forEachIndexed { index, button ->
                button.isSelected = index == value
                button.setTextColor(if (button.isSelected) accent else muted)
                button.background = if (button.isSelected) round(tint, 11) else null
            }
        }
        buttons.forEachIndexed { index, button ->
            clickable(button) { if (!button.isSelected) { show(index); pick(index) } }
        }
        parent.addView(group)
        show(initial)
        return ::show
    }

    fun navigation(labels: List<String>, selected: Int, choose: (Int) -> Unit) = column().apply {
        setBackgroundColor(bg)
        addView(View(host).apply { setBackgroundColor(line) }, LayoutParams(MATCH_PARENT, dp(1)))
        val tabs = row().apply { setPadding(dp(4), dp(5), dp(4), dp(5)) }
        val icons = listOf(R.drawable.mm_layers, R.drawable.mm_activity, R.drawable.mm_settings,
            R.drawable.mm_messages_square)
        labels.forEachIndexed { index, title ->
            val active = selected == index
            val ink = if (active) accent else muted
            tabs.addView(column().apply {
                gravity = Gravity.CENTER
                minimumHeight = dp(60)
                isSelected = active
                contentDescription = title
                addView(icon(icons[index], ink).apply {
                    setPadding(dp(16), dp(5), dp(16), dp(5))
                    if (active) background = round(tint, 18)
                }, box(54, 32))
                addView(label(title, if (compact) 11 else 12, ink, true).apply {
                    setPadding(0, dp(3), 0, 0)
                    gravity = Gravity.CENTER
                })
                if (!active || index < 3) clickable(this) { choose(index) }
            }, space())
        }
        addView(tabs)
    }

    fun insets(root: View) {
        WindowCompat.getInsetsController(host.window, host.window.decorView).isAppearanceLightStatusBars = !dark
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
    }
}
