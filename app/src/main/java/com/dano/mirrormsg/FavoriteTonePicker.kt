package com.dano.mirrormsg

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import kotlin.concurrent.thread

/** Shared by the notification sound page and its expanded tablet setting. */
internal class FavoriteTonePicker(private val host: Activity, private val ui: HomeViews) {
    val content = ui.column()
    private val pad = ui.dp(20)

    init {
        content.setPadding(0, ui.dp(12), 0, ui.dp(6))
        refresh()
    }

    private fun appName(svc: MessagingService) =
        if (svc is BeeperServiceBase) "${svc.displayName} · Beeper" else svc.displayName

    private fun appName(id: String) = ServiceRegistry.byId(host, id)?.let { appName(it) } ?: id
    private fun toneName(id: Int) = if (id == 0) "Default" else Mirror.TONE_NAMES[id]

    fun refresh() {
        val people = Mirror.favoriteTones.people
        content.removeAllViews()
        content.addView(ui.copy("Favorite sounds · ${people.size} of ${FavoriteTones.LIMIT}",
            "Choose a sound for each person’s in-app notifications on Pebble. Link their chats across apps to use one spot."))
        people.forEachIndexed { index, person ->
            val first = person.chats.first()
            val apps = person.chats.map { it.serviceId }.distinct().joinToString { appName(it) }
            content.addView(ui.destination(first.name, "${toneName(person.tone)} · $apps",
                ui.brand(first.serviceId)) { edit(index, person) })
        }
        if (people.size < FavoriteTones.LIMIT) {
            content.addView(ui.link("Add favorite", R.drawable.mm_plus) {
                pickChat(null, emptyList()) { edit(people.size, ToneFavorite(listOf(it))) }
            })
        }
    }

    private fun save(index: Int, person: ToneFavorite?) {
        val next = Mirror.favoriteTones.edit(index, person)
        if (next != null) Mirror.saveFavorites(host, next)
        else Toast.makeText(host, "Favorites changed. Please try again.", Toast.LENGTH_SHORT).show()
    }

    // Only Save commits the draft. A preview never changes the watch's sound switch.
    private fun edit(index: Int, initial: ToneFavorite) {
        val new = index == Mirror.favoriteTones.people.size
        var draft = initial
        val body = ui.column().apply { setPadding(pad, ui.dp(8), pad, 0) }
        val links = ui.column()
        body.addView(links)
        fun renderLinks() {
            links.removeAllViews()
            for (chat in draft.chats) {
                val row = ui.row().apply { minimumHeight = ui.dp(52) }
                row.addView(ui.brand(chat.serviceId))
                row.addView(ui.copy(chat.name, appName(chat.serviceId)), ui.space())
                if (draft.chats.size > 1) {
                    val unlink = ui.label("Unlink", 14, ui.danger, true).apply {
                        gravity = android.view.Gravity.CENTER
                        minHeight = ui.dp(48)
                        contentDescription = "Unlink ${chat.name} from ${appName(chat.serviceId)}"
                    }
                    ui.clickable(unlink) {
                        draft = draft.copy(chats = draft.chats - chat)
                        renderLinks()
                    }
                    row.addView(unlink)
                }
                links.addView(row)
            }
        }
        renderLinks()
        body.addView(ui.link("Link another chat", R.drawable.mm_link) {
            pickChat(index, draft.chats) {
                draft = draft.copy(chats = draft.chats + it)
                renderLinks()
            }
        })
        val tones = Mirror.tones
        val hint = if (tones.enabled) "Tap a tone with MirrorMsg open on Pebble to hear it."
            else "Sound is off. Favorites will play when you turn it back on."
        body.addView(ui.copy("Notification sound", hint))
        val choices = RadioGroup(host)
        for (tone in listOf(0) + tones.regularIds + tones.christmasIds) {
            val button = RadioButton(host).apply {
                id = View.generateViewId()
                text = toneName(tone)
                setTextColor(ui.text)
                minHeight = ui.dp(48)
                setOnClickListener {
                    draft = draft.choose(tone, tones)
                    PebbleListenerService.instance?.sendSound(play = true, previewId = tone)
                }
            }
            choices.addView(button)
            if (tone == draft.tone) choices.check(button.id)
        }
        body.addView(choices)
        val dialog = AlertDialog.Builder(host)
            .setTitle(if (new) "Add favorite" else "Edit favorite")
            .setView(ScrollView(host).apply { addView(body) })
            .setPositiveButton("Save") { _, _ -> save(index, draft) }
            .setNegativeButton("Cancel", null)
        if (!new) dialog.setNeutralButton("Remove") { _, _ ->
            AlertDialog.Builder(host).setTitle("Remove this favorite?")
                .setMessage("All of their linked chats will use the default sound.")
                .setPositiveButton("Remove") { _, _ -> save(index, null) }
                .setNegativeButton("Cancel", null).show()
        }
        dialog.show()
    }

    // Queries can hit a provider or the network. Cancel closes the loading dialog
    // and discards the result, even when the adapter is still finishing a request.
    private fun <T> load(message: String, query: () -> List<T>, show: (List<T>) -> Unit) {
        val wait = AlertDialog.Builder(host).setMessage(message).setNegativeButton("Cancel", null).show()
        thread(name = "favorite-chats") {
            val rows = try { query() } catch (_: Exception) { emptyList() }
            host.runOnUiThread {
                if (!host.isDestroyed && !host.isFinishing && wait.isShowing) {
                    wait.dismiss()
                    show(rows)
                }
            }
        }
    }

    private fun pickChat(index: Int?, draft: List<ToneChat>, picked: (ToneChat) -> Unit) {
        val app = host.applicationContext
        load("Loading apps…", { ServiceRegistry.loggedIn(app) }) { services ->
            val dialog = AlertDialog.Builder(host).setTitle("Choose an app").setNegativeButton("Cancel", null)
            if (services.isEmpty()) dialog.setMessage("Connect a messaging app in MirrorMsg first.")
            else dialog.setItems(services.map { appName(it) }.toTypedArray()) { _, which ->
                val svc = services[which]
                load("Loading recent chats…", { CamChats.chatsOf(svc) }) { chats ->
                    val favorites = Mirror.favoriteTones
                    val available = chats.map { ToneChat(it.serviceId, it.convoId, it.name) }.filter { chat ->
                        val owner = favorites.owner(chat.serviceId, chat.convoId)
                        (owner == -1 || owner == index) && draft.none { it.key == chat.key }
                    }
                    showChats(appName(svc), available, picked)
                }
            }
            dialog.show()
        }
    }

    private fun showChats(app: String, chats: List<ToneChat>, picked: (ToneChat) -> Unit) {
        val builder = AlertDialog.Builder(host).setTitle(app).setNegativeButton("Cancel", null)
        if (chats.isEmpty()) {
            builder.setMessage("No unlinked recent chats available. Check the connection or try another app.").show()
            return
        }
        val body = ui.column().apply { setPadding(pad, ui.dp(8), pad, 0) }
        val search = EditText(host).apply {
            hint = "Search recent chats"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = true
        }
        body.addView(search)
        body.addView(ui.label("For groups, the sound applies to the whole chat.", 13, ui.muted))
        val empty = ui.label("No matching chats.", 14, ui.muted)
        body.addView(empty)
        val list = ListView(host)
        body.addView(list)
        list.emptyView = empty
        var visible = chats
        fun filter(query: String) {
            visible = chats.filter { People.score(it.name, "", query) > 0 }
            list.adapter = ArrayAdapter(host, android.R.layout.simple_list_item_1, visible.map { it.name })
        }
        filter("")
        search.doAfterTextChanged { filter(it.toString()) }
        val dialog = builder.setView(body).show()
        list.setOnItemClickListener { _, _, position, _ ->
            dialog.dismiss()
            picked(visible[position])
        }
    }
}
