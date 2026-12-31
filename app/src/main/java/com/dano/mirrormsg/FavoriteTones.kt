package com.dano.mirrormsg

/** A person is a set of chats explicitly linked by the user. Names are display-only. */
internal data class ToneChat(val serviceId: String, val convoId: String, val name: String) {
    val key get() = serviceId to convoId
    override fun toString() = "ToneChat($serviceId)"
}

internal data class ToneFavorite(
    val chats: List<ToneChat>,
    val tone: Int = 0,       // 0 follows the default
    val regular: Int = 0    // where a seasonal choice returns
) {
    fun choose(id: Int, sounds: NotificationTones) = when (id) {
        0 -> copy(tone = 0, regular = 0)
        in sounds.regularIds -> copy(tone = id, regular = id)
        in sounds.christmasIds -> copy(tone = id)
        else -> this
    }

    fun installed(sounds: NotificationTones): ToneFavorite {
        val base = regular.takeIf { it in sounds.regularIds } ?: 0
        return copy(tone = base, regular = base).choose(tone, sounds)
    }
}

internal data class FavoriteTones(val people: List<ToneFavorite> = emptyList()) {
    companion object { const val LIMIT = 5 }

    fun owner(serviceId: String, convoId: String): Int = people.indexOfFirst { person ->
        person.chats.any { it.serviceId == serviceId && it.convoId == convoId }
    }

    fun resolve(sounds: NotificationTones, serviceId: String, convoId: String): NotificationTones {
        if (!sounds.enabled) return sounds
        val id = people.getOrNull(owner(serviceId, convoId))?.tone ?: 0
        return if (id == 0) sounds else sounds.select(id)
    }

    // Append at size, replace in place, or remove. A chat has exactly one owner.
    fun edit(index: Int, person: ToneFavorite?): FavoriteTones? {
        if (index !in 0..people.size || index >= LIMIT) return null
        val next = people.toMutableList()
        if (person == null) {
            if (index == people.size) return null
            next.removeAt(index)
        } else {
            if (person.chats.isEmpty()) return null
            val seen = HashSet<Pair<String, String>>()
            for (chat in person.chats) {
                if (chat.serviceId.isBlank() || chat.convoId.isBlank() || !seen.add(chat.key)) return null
                val existing = owner(chat.serviceId, chat.convoId)
                if (existing >= 0 && existing != index) return null
            }
            if (index == people.size) next.add(person) else next[index] = person
        }
        return FavoriteTones(next)
    }

    fun installed(sounds: NotificationTones) = FavoriteTones(people.map { it.installed(sounds) })

    fun withoutService(id: String) = FavoriteTones(people.mapNotNull { person ->
        val keep = person.chats.filterNot { it.serviceId == id }
        if (keep.isEmpty()) null else person.copy(chats = keep)
    })
}
