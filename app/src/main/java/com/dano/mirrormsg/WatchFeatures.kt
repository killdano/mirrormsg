package com.dano.mirrormsg

import android.content.SharedPreferences

/**
 * What a watch last said about itself on a thread open or an image request, saved so
 * the first chat pushed after a phone restart is built for it. Another [watch] starts
 * from the defaults until it reports its own.
 */
internal data class WatchFeatures(
    val watch: String? = null,
    val caps: Int = 0,
    val fullRoom: Int = 0,
    val animated: Boolean = false,
    val displayW: Int = 0
) {
    fun reported(
        watch: String, caps: Int? = null, fullRoom: Int? = null, animated: Boolean? = null, displayW: Int? = null
    ): WatchFeatures {
        // Saved by a build that didn't note which watch: taken as this one's.
        val previous = if (this.watch == null || watch == this.watch) this else WatchFeatures()
        return WatchFeatures(
            watch = watch,
            caps = caps ?: previous.caps,
            fullRoom = fullRoom ?: previous.fullRoom,
            animated = animated ?: previous.animated,
            displayW = displayW ?: previous.displayW
        )
    }

    fun save(prefs: SharedPreferences) {
        prefs.edit()
            .putString("lastFeatureWatch", watch)
            .putInt("lastWatchCaps", caps)
            .putInt("lastWatchFullRoom", fullRoom)
            .putBoolean("lastWatchAnimated", animated)
            .putInt("lastWatchDisplayW", displayW)
            .apply()
    }

    companion object {
        fun load(prefs: SharedPreferences) = WatchFeatures(
            watch = prefs.getString("lastFeatureWatch", null),
            caps = prefs.getInt("lastWatchCaps", 0),
            fullRoom = prefs.getInt("lastWatchFullRoom", 0),
            animated = prefs.getBoolean("lastWatchAnimated", false),
            // Before this key, the width was saved on its own (Mirror.lastWatchW).
            displayW = prefs.getInt("lastWatchDisplayW", prefs.getInt("lastWatchW", 0))
        )
    }
}
