package com.shilapi.xcertplay.location

import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** CarLink: upstream PR #1480 with our clock: a stereo whose clock is wrong still sends its position. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29], manifest = Config.NONE)
class AndroidCarPlayLocationClockTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val manager = context.getSystemService(LocationManager::class.java)

    private fun location(timeMillis: Long, latitude: Double = 48.0) = Location(LocationManager.GPS_PROVIDER).apply {
        this.latitude = latitude
        longitude = 11.0
        accuracy = 5f
        time = timeMillis
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    }

    private fun running(check: (AndroidCarPlayLocationProvider) -> Unit) {
        shadowOf(manager).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val provider = AndroidCarPlayLocationProvider(context)
        provider.start()
        try { check(provider) } finally { provider.stop() }
    }

    private fun receive(location: Location) {
        shadowOf(manager).simulateLocation(location)
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun aLivePositionIsSentWhenTheClockIsAhead() = running { provider ->
        receive(location(System.currentTimeMillis() - Duration.ofDays(400).toMillis()))
        assertNotNull(provider.latestNmea())
    }

    @Test fun anOldPositionIsDroppedWhenTheClockIsBehind() = running { provider ->
        receive(location(System.currentTimeMillis() + Duration.ofDays(400).toMillis()))
        assertNotNull(provider.latestNmea())
        ShadowSystemClock.advanceBy(Duration.ofSeconds(31))
        assertNull(provider.latestNmea())
    }

    @Test fun aPositionFromBeforeDeepSleepIsNotFreshOnWaking() = running { provider ->
        receive(location(System.currentTimeMillis()))
        ShadowSystemClock.simulateDeepSleep(Duration.ofMinutes(10))
        assertNull(provider.latestNmea())
    }

    @Test fun aFixTheDriverKeepsRepeatingGrowsOld() = running { provider ->
        val stuck = location(System.currentTimeMillis())
        repeat(4) {
            receive(stuck)
            assertNotNull(provider.latestNmea())
            ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        }
        receive(stuck)
        assertNull(provider.latestNmea())
        receive(location(System.currentTimeMillis()))
        assertNotNull(provider.latestNmea())
    }

    @Test fun aFixWithoutAUsableTimeOfItsOwnIsJudgedByItsArrival() {
        val now = 100_000_000_000L
        assertFalse(isRepeatedOldFix(0, now, 30_000))
        assertFalse(isRepeatedOldFix(now + 1, now, 30_000))
        assertFalse(isRepeatedOldFix(now - 30_000_000_000L, now, 30_000))
        assertTrue(isRepeatedOldFix(now - 31_000_000_000L, now, 30_000))
    }

    @Test fun seededPositionsAreComparedByTheirOwnTimeAndGiveWayToALiveOne() {
        val seededGps = RecordedLocationFix(location(20_000, 1.0), receivedAtNanos = 1, liveUpdate = false)
        val seededNetwork = RecordedLocationFix(location(10_000, 2.0), receivedAtNanos = 2, liveUpdate = false)
        val live = RecordedLocationFix(location(0, 3.0), receivedAtNanos = 3, liveUpdate = true)
        fun freshest(vararg fixes: RecordedLocationFix) = freshestLocationFix(fixes.toList(), 4, 25_000, 30_000)?.latitude
        assertEquals(1.0, freshest(seededGps, seededNetwork))
        assertEquals(3.0, freshest(seededGps, seededNetwork, live))
    }
}
