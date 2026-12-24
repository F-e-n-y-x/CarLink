package com.andrerinas.openheadunit.location

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import com.andrerinas.openheadunit.utils.Settings
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** CarLink: every save rewrites the whole settings file, so a drive must not save once a second. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class SavedLocationTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE)
    private val settings by lazy { Settings(context) }
    private var now = 5_000L
    private val saved = SavedLocation { now }
    private var writes = 0
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == "last-loc-latitude") writes++ }

    @Before fun clean() {
        prefs.edit().clear().commit()
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    private fun fix(lat: Double, lon: Double = 77.0) = saved.onFix(settings, Location("gps").apply { latitude = lat; longitude = lon })

    @Test fun theFirstPositionIsSavedAtOnce() {
        fix(28.0)
        assertEquals(28.0, settings.lastKnownLocation.latitude, 0.0)
        assertEquals(1, writes)
    }

    @Test fun anHourOfCityDrivingSavesAFewTimesNotEverySecond() {
        // About 40 km/h around one town: a new position every second, never far from the start.
        repeat(3_600) { second ->
            fix(28.0 + (second % 600) * 0.0001)
            now += 1_000
        }
        assertEquals("one at the start, then one every 10 minutes", 6, writes)
    }

    @Test fun aLongMoveIsSavedWithoutWaiting() {
        fix(28.0)
        now += 1_000
        fix(28.05) // 5.5 km
        assertEquals(1, writes)
        now += 1_000
        fix(28.2) // 22 km
        assertEquals(2, writes)
        assertEquals(28.2, settings.lastKnownLocation.latitude, 0.0)
    }

    @Test fun aParkedCarSavesNothingMore() {
        fix(28.0)
        now += 3_600_000
        fix(28.0)
        assertEquals(1, writes)
    }

    @Test fun anEmptyPositionIsNeverSaved() {
        fix(0.0, 0.0)
        assertEquals(0, writes)
    }
}
