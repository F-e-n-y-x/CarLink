package com.carlink.core.connection

import android.app.Application
import com.carlink.core.settings.AudioDelay
import com.carlink.core.settings.DayNight
import com.carlink.core.settings.InterfaceSize
import com.carlink.core.settings.Picture
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.VehicleProfile
import com.carlink.core.settings.WifiDetails
import com.carlink.core.settings.WirelessPath
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.AppAppearance
import com.shilapi.xcertplay.CarPlayHostIntegration
import com.shilapi.xcertplay.hud.BydOutputSettings
import com.shilapi.xcertplay.media.HostAudio
import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class CarPlaySettingsTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @After fun restoreHooks() {
        CarPlayHostIntegration.vehicleIntegrations = true
        CarPlaySettingsPolicy.appearance = { CarLinkAppearance.DARK }
    }

    private fun map(settings: UnifiedSettings = UnifiedSettings(), path: WirelessPath? = null,
                    profile: VehicleProfile = VehicleProfile.GENERIC, location: Boolean = true) =
        CarPlaySettingsPolicy.map(settings, path, profile, location)

    @Test fun pathsMapToDiPlayBackends() {
        assertEquals(WirelessHotspotMode.EXISTING_WIFI, map(path = WirelessPath.SAME_WIFI).wirelessMode)
        assertEquals(WirelessHotspotMode.MANUAL, map(path = WirelessPath.CAR_HOTSPOT).wirelessMode)
        assertEquals(WirelessHotspotMode.WIFI_P2P, map(path = WirelessPath.WIFI_DIRECT).wirelessMode)
        assertNull(map(path = null).wirelessMode)
    }

    @Test fun pictureSizeAndNightKeepTheVerifiedMapping() {
        val best = map(UnifiedSettings(picture = Picture.BEST, interfaceSize = InterfaceSize.SMALL, dayNight = DayNight.SCHEDULE))
        assertEquals(100, best.displayScalePercent); assertEquals(60, best.fps); assertEquals(220, best.widthPhysicalMm)
        assertEquals("schedule", best.nightModeKey)
        val custom = map(UnifiedSettings(picture = Picture.CUSTOM, interfaceSize = InterfaceSize.CUSTOM))
        assertNull(custom.displayScalePercent); assertNull(custom.fps); assertNull(custom.widthPhysicalMm)
        assertEquals(75, map(UnifiedSettings(picture = Picture.LIGHT)).displayScalePercent)
        assertEquals("system", map().nightModeKey)
        assertEquals("system", map(UnifiedSettings(dayNight = DayNight.SYSTEM)).nightModeKey)
        assertEquals("Automatic asks the stereo's lights first", true, map().followStereoNight)
        assertEquals("System is Android's theme alone", false, map(UnifiedSettings(dayNight = DayNight.SYSTEM)).followStereoNight)
    }

    /** Every preset width is one the Advanced list offers, so choosing Advanced never shows an unknown value (#83). */
    @Test fun presetWidthsAreOnTheAdvancedList() {
        assertEquals(120, map(UnifiedSettings(interfaceSize = InterfaceSize.EXTRA_LARGE)).widthPhysicalMm)
        val offered = (com.carlink.core.settings.AdvancedSettings.all.first { it.id == "cp_width" }.control
            as com.carlink.core.settings.Control.Choice).options.map { it.value.toInt() }
        InterfaceSize.entries.mapNotNull(CarPlaySettingsPolicy::widthMm).forEach { assertTrue("$it mm", it in offered) }
    }

    @Test fun audioDelayMapsToDiPlaysMusicBuffers() {
        fun buffers(delay: AudioDelay) = map(UnifiedSettings(audioDelay = delay)).let { it.wiredMediaBufferMillis to it.wirelessMediaBufferMillis }
        assertEquals(100 to 300, buffers(AudioDelay.LOW))
        assertEquals(300 to 300, buffers(AudioDelay.NORMAL))
        assertEquals(500 to 1000, buffers(AudioDelay.HIGH))
        assertEquals(500 to 3000, buffers(AudioDelay.VERY_HIGH))
        // Every value is one DiPlay keeps (MediaAudioBuffer presets), and it reaches DiPlay's preferences.
        CarPlaySettingsPolicy.apply(app, map(UnifiedSettings(audioDelay = AudioDelay.LOW)))
        assertEquals(100, AirPlayPersistence.loadMediaBufferMillis(app, wireless = false))
        assertEquals(300, AirPlayPersistence.loadMediaBufferMillis(app, wireless = true))
        CarPlaySettingsPolicy.apply(app, map(UnifiedSettings(audioDelay = AudioDelay.HIGH)))
        assertEquals(500, AirPlayPersistence.loadMediaBufferMillis(app, wireless = false))
        assertEquals(1000, AirPlayPersistence.loadMediaBufferMillis(app, wireless = true))
        CarPlaySettingsPolicy.apply(app, map(UnifiedSettings(audioDelay = AudioDelay.VERY_HIGH)))
        assertEquals(500, AirPlayPersistence.loadMediaBufferMillis(app, wireless = false))
        assertEquals(3000, AirPlayPersistence.loadMediaBufferMillis(app, wireless = true))
    }

    @Test fun soundSettingsReachDiPlaysAudioHooks() {
        val values = map(UnifiedSettings(mediaLevelDb = 3, callAudioAsMedia = true, micGainDb = 6, resumeMusic = true))
        CarPlaySettingsPolicy.apply(app, values)
        assertNotNull(HostAudio.playbackPcm)
        assertNotNull(HostAudio.microphonePcm)
        assertTrue(AirPlayPersistence.loadCallMediaOutput(app))
        assertTrue(CarPlaySettingsPolicy.resumeMusic)
        assertTrue(HostAudio.duckMediaForPrompts) // on by default (#83)
        CarPlaySettingsPolicy.apply(app, map(UnifiedSettings(duckMusicForDirections = false)))
        assertFalse(HostAudio.duckMediaForPrompts)
        // Back to Normal: DiPlay's own audio path, untouched.
        CarPlaySettingsPolicy.apply(app, map())
        assertNull(HostAudio.playbackPcm)
        assertNull(HostAudio.microphonePcm)
        assertFalse(AirPlayPersistence.loadCallMediaOutput(app))
        assertFalse(CarPlaySettingsPolicy.resumeMusic)
    }

    /** The board chip is DiPlay's I2C target only once its path is known; off goes back to the offline identity. */
    @Test fun boardMfiSelectsTheI2cTargetOnceFound() {
        CarPlaySettingsPolicy.apply(app, map(UnifiedSettings(useBoardMfi = true, boardMfiPath = "/dev/i2c-3")))
        assertEquals(com.shilapi.xcertplay.orchestration.MfiTarget.I2C, AirPlayPersistence.loadMfiTarget(app))
        assertEquals("/dev/i2c-3", AirPlayPersistence.loadMfiI2cPath(app))
        CarPlaySettingsPolicy.apply(app, map())
        assertEquals(com.shilapi.xcertplay.orchestration.MfiTarget.LOCAL, AirPlayPersistence.loadMfiTarget(app))
    }

    /** The live size areas: every preset, the saved width and its neighbours 5 and 10 % either way. */
    @Test fun liveSizeAreasIncludeTheSavedWidth() {
        AirPlayPersistence.saveWidthPhysicalMm(app, 165)
        CarPlaySettingsPolicy.apply(app, map(UnifiedSettings(interfaceSize = InterfaceSize.CUSTOM)))
        assertEquals(listOf(220, 180, 150, 120, 165, 179, 172, 159, 154), CarPlayHostIntegration.liveSizeWidthsMm)
    }

    @Test fun androidAutosSizeDoesNotReachCarPlay() { // #97
        assertEquals(150, map(UnifiedSettings(interfaceSize = InterfaceSize.LARGE, androidAutoSize = InterfaceSize.SMALL)).widthPhysicalMm)
    }

    @Test fun customSizePercentRoundTrips() {
        assertEquals(100, CarPlaySettingsPolicy.percentForWidth(220))
        assertEquals(220, CarPlaySettingsPolicy.widthForPercent(100))
        assertEquals(55..220, CarPlaySettingsPolicy.CUSTOM_PERCENT_RANGE)
        assertEquals(400, CarPlaySettingsPolicy.widthForPercent(40))
        for (p in CarPlaySettingsPolicy.CUSTOM_PERCENT_RANGE) {
            // Whole millimetres: near the top a percent comes back at most one off.
            assertTrue(kotlin.math.abs(p - CarPlaySettingsPolicy.percentForWidth(CarPlaySettingsPolicy.widthForPercent(p))) <= 1)
        }
    }

    /** Joying: CarPlay's channels on the streams CarService sorts sources by; other stereos keep DiPlay's routing. */
    @Test fun stereoStreamTypesReachDiPlay() {
        val streams = mapOf("NAVIGATION" to 4, "ASSISTANT" to 7, "PHONE" to 2)
        CarPlaySettingsPolicy.apply(app, CarPlaySettingsPolicy.map(UnifiedSettings(), null, VehicleProfile.GENERIC, true, audioStreams = streams))
        assertEquals(streams, HostAudio.legacyStreamTypes)
        CarPlaySettingsPolicy.apply(app, map())
        assertEquals(emptyMap<String, Int>(), HostAudio.legacyStreamTypes)
    }

    /** #83: directions over USB came at 8 kHz; CarLink turns DiPlay's wider offer on once and then leaves the driver's choice. */
    @Test fun clearNavigationVoiceIsOnByDefaultButCanBeTurnedOff() {
        assertFalse(AirPlayPersistence.loadSpeechWithout8And16Khz(app))
        CarPlaySettingsPolicy.apply(app, map())
        assertTrue(AirPlayPersistence.loadSpeechWithout8And16Khz(app))
        AirPlayPersistence.saveSpeechWithout8And16Khz(app, false)
        CarPlaySettingsPolicy.apply(app, map())
        assertFalse(AirPlayPersistence.loadSpeechWithout8And16Khz(app))
    }

    @Test fun locationOnlyWithThePermission() {
        // F17: CarLink defaults "send location" on; DiPlay would ask before every start without it.
        assertTrue(map(UnifiedSettings(sendCarLocation = true), location = true).locationReporting)
        assertFalse(map(UnifiedSettings(sendCarLocation = true), location = false).locationReporting)
        assertFalse(map(UnifiedSettings(sendCarLocation = false), location = true).locationReporting)
    }

    @Test fun genericProfileTurnsEveryBydItemOff() {
        // F5: UnifiedSettings and DiPlay both default the BYD output on.
        val generic = map(UnifiedSettings(bydDirections = true)).vehicle
        assertFalse(generic.integrations)
        assertFalse(generic.navigationOutput)
        assertTrue(generic.forceBydExtrasOff)
        assertEquals("CarLink", generic.oemLabel)
        val byd = map(UnifiedSettings(bydDirections = true), profile = VehicleProfile.BYD_DILINK).vehicle
        assertTrue(byd.integrations)
        assertTrue(byd.navigationOutput)
        assertFalse(byd.forceBydExtrasOff)
        assertEquals("BYD", byd.oemLabel)
        assertFalse(map(UnifiedSettings(bydDirections = false), profile = VehicleProfile.BYD_DILINK).vehicle.navigationOutput)
    }

    @Test fun applyWritesGenericValuesIntoDiPlay() {
        BydOutputSettings.setBatteryToIphone(app, true)
        AirPlayPersistence.saveClusterMapEnabled(app, true)
        AirPlayPersistence.saveManualHotspotBand(app, ManualHotspotBand.GHZ_5)
        val settings = UnifiedSettings(homeWifi = WifiDetails("HomeNet", "homepassword"),
            carHotspot = WifiDetails("Car-AP", ""))
        CarPlaySettingsPolicy.apply(app, map(settings, WirelessPath.SAME_WIFI))

        assertEquals(WirelessHotspotMode.EXISTING_WIFI, AirPlayPersistence.loadWirelessHotspotMode(app))
        assertEquals("HomeNet", AirPlayPersistence.loadExistingWifiSsid(app))
        assertEquals("homepassword", AirPlayPersistence.loadExistingWifiPassphrase(app))
        assertEquals("Car-AP", AirPlayPersistence.loadManualHotspotSsid(app))
        assertEquals(ManualHotspotSecurity.OPEN, AirPlayPersistence.loadManualHotspotSecurity(app))
        // F17: the driver's band is no longer forced to AUTO.
        assertEquals(ManualHotspotBand.GHZ_5, AirPlayPersistence.loadManualHotspotBand(app))
        assertFalse(BydOutputSettings.enabled(app))
        assertFalse(BydOutputSettings.batteryToIphone(app))
        assertFalse(AirPlayPersistence.loadClusterMapEnabled(app))
        assertFalse(CarPlayHostIntegration.vehicleIntegrations)
        assertEquals("CarLink", AirPlayPersistence.loadOemLabel(app))
    }

    @Test fun clearedSameWifiDetailsAreClearedInDiPlay() {
        AirPlayPersistence.saveExistingWifiCredentials(app, "OldNet", "oldpassword")
        CarPlaySettingsPolicy.apply(app, map(UnifiedSettings(homeWifi = WifiDetails()), WirelessPath.WIFI_DIRECT))
        assertEquals("", AirPlayPersistence.loadExistingWifiSsid(app))
        assertEquals("", AirPlayPersistence.loadExistingWifiPassphrase(app))
    }

    @Test fun aCarNameTheDriverTypedIsKept() {
        AirPlayPersistence.saveOemLabel(app, "Volvo")
        CarPlaySettingsPolicy.apply(app, map())
        assertEquals("Volvo", AirPlayPersistence.loadOemLabel(app))
        AirPlayPersistence.saveOemLabel(app, "CarLink")
        CarPlaySettingsPolicy.apply(app, map(profile = VehicleProfile.BYD_DILINK))
        assertEquals("BYD", AirPlayPersistence.loadOemLabel(app))
        assertTrue(CarPlayHostIntegration.vehicleIntegrations)
    }

    @Test fun diPlayChromeFollowsCarLinksTheme() {
        // DiPlay's menu was always dark: CarLink never wrote its appearance (default dark).
        val keys = CarLinkAppearance.entries.associateWith {
            CarPlaySettingsPolicy.map(UnifiedSettings(), null, VehicleProfile.GENERIC, true, appearance = it).appearanceKey
        }
        assertEquals(mapOf(CarLinkAppearance.FOLLOW_SYSTEM to "auto", CarLinkAppearance.DARK to "dark",
            CarLinkAppearance.LIGHT to "light"), keys)

        // Without an explicit argument the app's hook decides, and apply writes it into DiPlay.
        CarPlaySettingsPolicy.appearance = { CarLinkAppearance.LIGHT }
        CarPlaySettingsPolicy.apply(app, map())
        assertEquals(AppAppearance.LIGHT, AirPlayPersistence.loadAppAppearance(app))
        CarPlaySettingsPolicy.appearance = { CarLinkAppearance.FOLLOW_SYSTEM }
        CarPlaySettingsPolicy.apply(app, map())
        assertEquals(AppAppearance.AUTO, AirPlayPersistence.loadAppAppearance(app))
        // A failing hook falls back to DiPlay's own default rather than failing the session start.
        CarPlaySettingsPolicy.appearance = { error("no preferences") }
        assertEquals("dark", map().appearanceKey)
    }
}
