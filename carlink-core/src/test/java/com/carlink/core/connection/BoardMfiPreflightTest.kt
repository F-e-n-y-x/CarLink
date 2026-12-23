package com.carlink.core.connection

import android.app.Application
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.WirelessPath
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.orchestration.MfiTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The board chip must be selected before the authentication check. Selected only when the session's
 * settings are written, a build without an offline identity stayed blocked on CARPLAY_AUTH_MISSING:
 * the check ran against the offline target and the start never got as far as choosing the chip.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class BoardMfiPreflightTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val request = SessionRequest(Engine.CARPLAY, Transport.WIRELESS, "AA:BB:CC:DD:EE:01", "iPhone")

    @Test fun theFirstStartChecksAgainstTheBoardChip() {
        val settings = UnifiedSettings(useBoardMfi = true, boardMfiPath = "/dev/i2c-0")
        val problems = Connection.enginePreflight(app, settings, request, WirelessPath.WIFI_DIRECT)
        assertFalse("$problems", Problem.CARPLAY_AUTH_MISSING in problems)
        assertEquals(MfiTarget.I2C, AirPlayPersistence.loadMfiTarget(app))
        assertEquals("/dev/i2c-0", AirPlayPersistence.loadMfiI2cPath(app))
    }

    /** Another device can answer at the chip's address; its path must not be kept as the chip's. */
    @Test fun onlyApplesProtocolVersionsAreTheChip() {
        assertEquals(listOf(2, 3), (0..0xff).filter(BoardMfi::isAuthenticationProtocol))
    }

    @Test fun switchedOffTheOfflineIdentityIsChecked() {
        AirPlayPersistence.saveMfiTarget(app, MfiTarget.I2C)
        Connection.enginePreflight(app, UnifiedSettings(), request, WirelessPath.WIFI_DIRECT)
        assertEquals(MfiTarget.LOCAL, AirPlayPersistence.loadMfiTarget(app))
    }
}
