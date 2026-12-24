package com.andrerinas.openheadunit.location

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import com.andrerinas.openheadunit.contract.LocationUpdateIntent
import com.andrerinas.openheadunit.utils.Settings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** CarLink: with "Send car location" off, the GPS runs only until day/night has a position. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE)
class GpsLocationTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val manager get() = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val settings by lazy { Settings(app) }
    private val gps by lazy { GpsLocation(app, { settings }) }

    @Before fun setUp() {
        app.getSharedPreferences(Settings.PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(manager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
    }

    @After fun tearDown() = gps.stop()

    private fun listeners() = shadowOf(manager).getLocationUpdateListeners(LocationManager.GPS_PROVIDER).size
    private fun broadcasts() = shadowOf(app).broadcastIntents.count { i: Intent -> i.action == LocationUpdateIntent.action }

    private fun fix(lat: Double) {
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2))
        shadowOf(manager).simulateLocation(Location(LocationManager.GPS_PROVIDER).apply {
            latitude = lat; longitude = 77.0; accuracy = 5f
            time = System.currentTimeMillis(); elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        })
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun withTheSettingOnEveryPositionGoesOut() {
        settings.useGpsForNavigation = true
        gps.start()
        fix(28.0); fix(28.1); fix(28.2)
        assertEquals(1, listeners())
        assertEquals(3, broadcasts())
    }

    @Test fun withTheSettingOffTheGpsStopsAfterOnePosition() {
        settings.useGpsForNavigation = false
        gps.start()
        assertEquals("day/night by sunset still gets a position", 1, listeners())
        fix(28.0)
        assertEquals(1, broadcasts())
        assertEquals(0, listeners())
        fix(28.1)
        assertEquals(1, broadcasts())
    }

    @Test fun theNextConnectionTakesANewPosition() {
        settings.useGpsForNavigation = false
        gps.start()
        fix(28.0)
        gps.start()
        fix(28.1)
        assertEquals(2, broadcasts())
        assertEquals(0, listeners())
    }
}
