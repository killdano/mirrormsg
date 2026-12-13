package com.dano.mirrormsg

/** The persisted eye values are shared with older versions. No filter changes a connection. */
internal object HomeOptions {
    const val CLOSED = 0
    const val ALL = 1
    const val PARTIAL = 2

    // A network selected beside the list is a pane, not a page on the back stack.
    fun hasDetailBack(wide: Boolean, networks: Boolean, detail: String) =
        detail.isNotEmpty() && !(wide && networks)

    fun next(filter: Int) = (filter + 1) % 3

    fun showBeeper(filter: Int, present: Boolean, enabled: Boolean) = when (filter) {
        ALL -> true
        PARTIAL -> present
        else -> present && enabled
    }

    fun showGroup(filter: Int, enabled: Boolean) =
        filter == ALL || (filter == PARTIAL && enabled)

    fun beeperStatus(present: Boolean, enabled: Boolean, direct: Boolean, muted: Boolean) = when {
        !present -> "Not detected in Beeper"
        enabled && muted -> "Connected · Muted"
        enabled -> "Connected"
        direct -> "Already connected directly"
        else -> "Disconnected"
    }

    const val ADD = "@add"
    const val BEEPER = "@beeper"
    const val IMAGES = "@images"
    const val SOUND = "@sound"
}
