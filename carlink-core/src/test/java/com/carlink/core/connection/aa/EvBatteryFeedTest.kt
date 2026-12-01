package com.carlink.core.connection.aa

import android.app.Application
import android.content.Intent
import android.os.Handler
import android.os.Looper
import org.robolectric.RuntimeEnvironment
import com.carlink.core.ev.EvCarModel
import com.carlink.core.ev.EvDebugReading
import com.carlink.core.ev.EvReading
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.VehicleProfile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class EvBatteryFeedTest {
    private val app = RuntimeEnvironment.getApplication()
    private var settings = UnifiedSettings(shareBattery = true, evModel = EvCarModel.ATTO3_60)
    private var profile = VehicleProfile.BYD_DILINK
    private var reading: EvReading? = EvReading(64.0, 38_400, 310, false, 0)
    private var reads = 0
    private val feed = EvBatteryFeed(app, { settings }, { profile }, read = { reads++; reading }, lowPercent = { 15 },
        handler = Handler(Looper.getMainLooper()))

    @After fun tearDown() { feed.stop(); EvDebugReading.reading = null }

    private fun extras() = Intent().apply(feed.startExtras())

    @Test fun offOrNotBydAnnouncesNothing() {
        settings = settings.copy(shareBattery = false)
        assertNull(feed.capability())
        assertFalse(extras().hasExtra(AaProtocol.EXTRA_EV_CAPACITY_WH))
        settings = settings.copy(shareBattery = true)
        profile = VehicleProfile.GENERIC
        assertNull(feed.capability())
    }

    @Test fun theSwitchLeftOnOnAnotherCarNeverReadsIt() {
        profile = VehicleProfile.GENERIC // e.g. another car brand chosen later, or a BYD unit's backup restored
        val sent = mutableListOf<Intent>()
        assertFalse(extras().hasExtra(AaProtocol.EXTRA_EV_CAPACITY_WH))
        feed.start { extras -> sent += Intent().apply(extras) }
        shadowOf(Looper.getMainLooper()).idleFor(EvBatteryFeed.POLL_MILLIS * 3, TimeUnit.MILLISECONDS)
        assertEquals(0, reads)
        assertTrue(sent.isEmpty())
    }

    @Test fun aChosenModelAnnouncesWithoutAReading() {
        reading = null
        val intent = extras()
        assertEquals(60_480L, intent.getLongExtra(AaProtocol.EXTRA_EV_CAPACITY_WH, 0))
        assertEquals(EvCarModel.ATTO3_60.name, intent.getStringExtra(AaProtocol.EXTRA_EV_MODEL))
        assertEquals(15, intent.getIntExtra(AaProtocol.EXTRA_EV_LOW_PERCENT, 0))
        assertFalse(intent.hasExtra(AaProtocol.EXTRA_BATTERY_PERCENT))
    }

    @Test fun automaticLearnsThePackFirst() {
        settings = settings.copy(evModel = EvCarModel.AUTOMATIC)
        reading = EvReading(30.0, 18_000, 100, false, 0)
        assertFalse(extras().hasExtra(AaProtocol.EXTRA_EV_CAPACITY_WH)) // too low to learn from
        reading = EvReading(80.0, 48_000, 400, false, 0)
        extras() // learns 60 kWh, but this start was decided without it
        val next = extras()
        assertEquals(60_000L, next.getLongExtra(AaProtocol.EXTRA_EV_CAPACITY_WH, 0))
        assertEquals(80.0, next.getDoubleExtra(AaProtocol.EXTRA_BATTERY_PERCENT, 0.0), 0.0)
        assertEquals(60_000L, EvBatteryFeed.learnedCapacityWh(app))
    }

    @Test fun pollsUntilStopped() {
        val sent = mutableListOf<Intent>()
        feed.start { extras -> sent += Intent().apply(extras) }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, sent.size)
        shadowOf(Looper.getMainLooper()).idleFor(EvBatteryFeed.POLL_MILLIS, TimeUnit.MILLISECONDS)
        assertEquals(2, sent.size)
        feed.stop()
        shadowOf(Looper.getMainLooper()).idleFor(EvBatteryFeed.POLL_MILLIS * 3, TimeUnit.MILLISECONDS)
        assertEquals(2, sent.size)
        assertEquals(64.0, sent[0].getDoubleExtra(AaProtocol.EXTRA_BATTERY_PERCENT, 0.0), 0.0)
    }

    @Test fun theDebugReadingSkipsTheBydCheck() {
        settings = UnifiedSettings(evModel = EvCarModel.SEAL_82)
        profile = VehicleProfile.GENERIC
        EvDebugReading.reading = EvReading(55.0, null, 250, false, 0)
        val intent = extras()
        assertEquals(82_500L, intent.getLongExtra(AaProtocol.EXTRA_EV_CAPACITY_WH, 0))
        assertTrue(intent.hasExtra(AaProtocol.EXTRA_BATTERY_PERCENT))
    }
}
