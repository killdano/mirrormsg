package com.dano.mirrormsg

import org.json.JSONArray
import org.json.JSONObject

/** Only the selected chats and sound IDs go into private phone preferences. */
internal object FavoriteTonePrefs {
    const val KEY = "favoriteTones"

    fun encode(favorites: FavoriteTones): String {
        val list = JSONArray()
        for (person in favorites.people) {
            val chats = JSONArray()
            for (chat in person.chats) {
                chats.put(JSONObject().put("service", chat.serviceId)
                    .put("id", chat.convoId).put("name", chat.name))
            }
            list.put(JSONObject().put("chats", chats).put("tone", person.tone).put("regular", person.regular))
        }
        return list.toString()
    }

    fun decode(raw: String?, sounds: NotificationTones): FavoriteTones {
        var result = FavoriteTones()
        if (raw.isNullOrBlank()) return result
        val list = runCatching { JSONArray(raw) }.getOrNull() ?: return result
        for (i in 0 until list.length()) {
            if (result.people.size == FavoriteTones.LIMIT) break
            val item = list.optJSONObject(i) ?: continue
            val rows = item.optJSONArray("chats") ?: continue
            val chats = (0 until rows.length()).mapNotNull { j ->
                val row = rows.optJSONObject(j) ?: return@mapNotNull null
                ToneChat(row.optString("service"), row.optString("id"), row.optString("name"))
            }
            val person = ToneFavorite(chats, item.optInt("tone", 0), item.optInt("regular", 0))
            result = result.edit(result.people.size, person.installed(sounds)) ?: result
        }
        return result
    }
}
