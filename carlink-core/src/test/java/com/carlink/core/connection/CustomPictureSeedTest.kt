package com.carlink.core.connection

import android.app.Application
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.CarPlayHostIntegration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #126: an Advanced edit that turns Automatic into Custom first stores Automatic's picture in DiPlay. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class CustomPictureSeedTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun automaticsValuesReplaceDiPlaysStaleOnes() {
        // Stale from an earlier Balanced: the full panel at 60 fps in HEVC, a TextureView.
        AirPlayPersistence.saveDisplayScalePercent(app, 100)
        AirPlayPersistence.saveFps(app, 60)
        AirPlayPersistence.saveHevcEnabled(app, true)
        AirPlayPersistence.saveDirectVideoOutput(app, false)
        val choice = PicturePolicy.ENGINE_DEFAULTS.copy(carPlayScalePercent = 75, carPlayFps = 30, carPlayHevc = false,
            carPlayDirectVideo = true)
        CustomPictureSeed.write(app, CustomPictureSeed.values(choice, hevcFailed = false))
        assertEquals(75, AirPlayPersistence.loadDisplayScalePercent(app))
        assertEquals(30, AirPlayPersistence.loadFps(app))
        assertFalse(AirPlayPersistence.loadHevcEnabled(app))
        assertTrue(AirPlayPersistence.loadDirectVideoOutput(app))
        // The seeded values are what Custom then reads, within the ceiling: nothing more is cut.
        assertEquals(StoredCarPlayPicture(75, 30, hevc = false), CustomPictureSeed.storedCarPlay(app))
    }

    @Test fun whatAutomaticLeavesToDiPlayIsNotWritten() {
        AirPlayPersistence.saveHevcEnabled(app, true)
        AirPlayPersistence.saveDirectVideoOutput(app, false)
        CustomPictureSeed.write(app, CustomPictureSeed.values(PicturePolicy.ENGINE_DEFAULTS, hevcFailed = false))
        assertEquals(100, AirPlayPersistence.loadDisplayScalePercent(app))
        assertEquals(30, AirPlayPersistence.loadFps(app))
        assertTrue("DiPlay's own codec choice stays", AirPlayPersistence.loadHevcEnabled(app))
        assertFalse(AirPlayPersistence.loadDirectVideoOutput(app))
    }

    @Test fun aSessionRunAtTheCutKeepsTheStoredCustom() {
        // The FYT unit (#126): 2000x1200, decoders that carry 75 %.
        AirPlayPersistence.saveDisplayScalePercent(app, 100)
        AirPlayPersistence.saveFps(app, 30)
        AirPlayPersistence.saveHevcEnabled(app, true)
        val panel = VideoSize(2000, 1200)
        val avc = DecoderInfo("OMX.sprd.h264.decoder", true, PicturePolicy.probeSizes(panel)
            .filter { it.pixels <= panel.scaled(75).pixels }.associateWith { 30 })
        val caps = DeviceCapabilities(panel, DeviceSignals(totalRamMb = 4_000, lowRamDevice = false, cpuCores = 8,
            supportedAbis = listOf("arm64-v8a")), avc, avc.copy(name = "OMX.sprd.hevc.decoder"))
        try {
            CarPlaySettingsPolicy.apply(app, CarPlaySettingsPolicy.map(
                com.carlink.core.settings.UnifiedSettings(picture = com.carlink.core.settings.Picture.CUSTOM),
                com.carlink.core.settings.WirelessPath.WIFI_DIRECT, com.carlink.core.settings.VehicleProfile.GENERIC, true,
                decoder = caps, customPicture = CustomPictureSeed.storedCarPlay(app)))
            assertEquals("this session runs at 75 %", 75, CarPlayHostIntegration.sessionPicture?.scalePercent)
            assertEquals("the driver's Custom stays 100 %", 100, AirPlayPersistence.loadDisplayScalePercent(app))
            assertEquals(30, AirPlayPersistence.loadFps(app))
            assertTrue(AirPlayPersistence.loadHevcEnabled(app))
            // The next session under a preset clears the cut.
            CarPlaySettingsPolicy.apply(app, CarPlaySettingsPolicy.map(com.carlink.core.settings.UnifiedSettings(),
                null, com.carlink.core.settings.VehicleProfile.GENERIC, true))
            assertNull(CarPlayHostIntegration.sessionPicture)
        } finally {
            CarPlayHostIntegration.sessionPicture = null
        }
    }
}
