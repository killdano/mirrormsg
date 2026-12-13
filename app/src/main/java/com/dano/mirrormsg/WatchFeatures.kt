package com.dano.mirrormsg

import android.content.SharedPreferences

internal data class WatchFeatures(
    val watch: String? = null,
    val caps: Int = 0,
    val fullRoom: Int = 0,
    val animated: Boolean = false
) {
    fun reported(watch: String, caps: Int?, fullRoom: Int?, animated: Boolean?): WatchFeatures {
        val previous = if (watch == this.watch) this else WatchFeatures(watch)
        return previous.copy(
            caps = caps ?: previous.caps,
            fullRoom = fullRoom ?: previous.fullRoom,
            animated = animated ?: previous.animated
        )
    }

    fun save(prefs: SharedPreferences) {
        prefs.edit()
            .putString("lastFeatureWatch", watch)
            .putInt("lastWatchCaps", caps)
            .putInt("lastWatchFullRoom", fullRoom)
            .putBoolean("lastWatchAnimated", animated)
            .apply()
    }

    companion object {
        fun load(prefs: SharedPreferences) = WatchFeatures(
            watch = prefs.getString("lastFeatureWatch", null),
            caps = prefs.getInt("lastWatchCaps", 0),
            fullRoom = prefs.getInt("lastWatchFullRoom", 0),
            animated = prefs.getBoolean("lastWatchAnimated", false)
        )
    }
}
