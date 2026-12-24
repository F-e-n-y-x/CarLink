package com.andrerinas.openheadunit

import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import com.andrerinas.openheadunit.contract.LocationUpdateIntent
import com.andrerinas.openheadunit.utils.Settings
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** CarLink: a position that arrives is saved for sunrise/sunset, but not each one. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = AapBroadcastReceiverTest.QuietApp::class, sdk = [32], manifest = Config.NONE)
class AapBroadcastReceiverTest {
    /** The engine's application without its start-up. */
    class QuietApp : App() {
        override fun initializesAndroidAutoEngine() = false
    }

    @Test fun positionsAreSavedSeldom() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean("gps-navigation", false).commit()
        var writes = 0
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "last-loc-latitude") writes++ }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        val receiver = AapBroadcastReceiver()
        repeat(5) { n ->
            receiver.onReceive(app, LocationUpdateIntent(Location("gps").apply { latitude = 28.0 + n * 0.001; longitude = 77.0 }))
        }
        assertEquals(1, writes)
        assertEquals(28.0, Settings(app).lastKnownLocation.latitude, 0.0)
    }
}
