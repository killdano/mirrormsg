package com.dano.mirrormsg

/** Process-local watch lifecycle. A packet can supply the missing initial open after a restart. */
internal class WatchSession {
    @Volatile var isOpen = false
        private set
    @Volatile var opens = 0
        private set
    @Volatile var closes = 0
        private set
    private var inferredWatch: String? = null

    @Synchronized fun recoverFromMessage(watch: String): Boolean {
        // After an explicit close, a late packet must not restart list pushes.
        if (opens != 0 || closes != 0) return false
        inferredWatch = watch
        markOpen()
        return true
    }

    @Synchronized fun opened(watch: String): Boolean {
        val alreadyCounted = inferredWatch == watch
        inferredWatch = null
        if (alreadyCounted) return false
        markOpen()
        return true
    }

    private fun markOpen() {
        opens++
        isOpen = true
    }

    @Synchronized fun closed() {
        inferredWatch = null
        closes++
        isOpen = false
    }
}
