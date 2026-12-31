package com.dano.mirrormsg

/** IDs are saved and sent to Pebble. A picker position is never a sound ID. */
internal data class NotificationTones(
    val mask: Int = ORIGINAL,
    val last: Int = 1,
    val regular: Int = 1,
    val enabled: Boolean = true
) {
    companion object {
        // Leave the retired positions empty. Existing installations store these IDs.
        val names = listOf("Off", "Saucer", "", "Zap", "", "Neon", "Beacon",
            "Orbit", "First Contact", "Flyby", "Carol of the Bells", "Santa’s UFO")
        const val ORIGINAL = 0x6a // Saucer, Zap, Neon and Beacon
        private val yearRound = 1..9
        private val christmas = 10..11
    }

    val active get() = if (enabled) last else 0
    // An older watch ignores the extra ID. It still gets a sound it can play.
    val fallback get() = when {
        active in 0..6 -> active
        regular in 1..6 -> regular
        else -> 1
    }
    // Sending the cached mask on each roster only costs a reply after an update.
    val packValue get() = (mask shl 8) or (if (active == fallback) 0 else active)
    val regularIds get() = yearRound.filter(::available)
    val christmasIds get() = christmas.filter(::available)

    private fun available(id: Int) = id in 1..names.lastIndex && names[id].isNotEmpty() &&
        mask and (1 shl id) != 0

    fun select(id: Int) = when {
        id == 0 -> copy(enabled = false)
        !available(id) -> this
        else -> copy(last = id, regular = if (id in yearRound) id else regular, enabled = true)
    }

    // Restore the previous year-round choice even if the seasonal sound was
    // switched off. Reinstalling the pack next year won't turn it back on.
    fun installed(bits: Int): NotificationTones {
        val pack = copy(mask = bits or ORIGINAL)
        val base = regular.takeIf { it in yearRound && pack.available(it) } ?: 1
        val selected = last.takeIf(pack::available) ?: base
        return pack.copy(last = selected, regular = if (selected in yearRound) selected else base)
    }
}
