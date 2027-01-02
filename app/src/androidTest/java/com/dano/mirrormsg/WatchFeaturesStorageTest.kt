package com.dano.mirrormsg

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WatchFeaturesStorageTest {
    @Test fun savedFeaturesAreAvailableBeforeTheNextWatchPacket() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("watch_features_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        try {
            assertEquals(WatchFeatures(), WatchFeatures.load(prefs))
            val reported = WatchFeatures("watch-a", caps = 7, fullRoom = 2048, animated = true, displayW = 200)
            reported.save(prefs)
            assertEquals(reported, WatchFeatures.load(prefs))
            val older = WatchFeatures("watch-a")
            older.save(prefs)
            assertEquals(older, WatchFeatures.load(prefs))
        } finally {
            prefs.edit().clear().commit()
        }
    }
}
