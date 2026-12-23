package com.carlink.core.connection

import android.app.Application
import com.carlink.core.connection.aa.AaProtocol
import com.carlink.core.core.Engine
import com.carlink.core.settings.UnifiedSettingsStore
import com.shilapi.xcertplay.CarPlayHostIntegration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class HeadUnitSignalsTest {
    private val app: Application = org.robolectric.RuntimeEnvironment.getApplication()

    @Test fun carModeReadsAsNightOrDay() {
        assertEquals(true, HeadUnitSignals.nightFromCarMode("1"))
        assertEquals(false, HeadUnitSignals.nightFromCarMode(" 0"))
        assertNull(HeadUnitSignals.nightFromCarMode(null))
        assertNull(HeadUnitSignals.nightFromCarMode("dark"))
    }

    @Test fun noFytOrJoyingFirmwareMeansNoLightsSignal() {
        android.provider.Settings.System.putInt(app.contentResolver, "car_mode", 1)
        assertNull("an ordinary device keeps its own day/night", HeadUnitSignals.lightsNight(app))
    }

    private fun lights(value: String?) {
        android.provider.Settings.System.putString(app.contentResolver, ScreenIll.KEY, value)
        app.contentResolver.notifyChange(android.provider.Settings.System.getUriFor(ScreenIll.KEY), null)
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }
    private fun pass(millis: Long) = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(millis))
    @org.junit.After fun noLights() { lights(null); pass(3_000) }

    /** A stereo whose lights have been seen both on and off. */
    private fun knownLights() { lights("0"); HeadUnitSignals.install(app); lights("1"); lights("0"); pass(3_000) }

    @Test fun aScreenIllUnitsLightsReachCarPlayAndCarLinksOwnScreens() { // #125
        knownLights()
        lights("1")
        HeadUnitSignals.install(app)
        assertEquals("a start at night is dark at once", true, HeadUnitSignals.night.value)
        lights("0")
        assertEquals("CarPlay's Automatic", false, CarPlayHostIntegration.stereoNight)
        pass(1_500)
        assertEquals("settling, with no screen needed", true, HeadUnitSignals.night.value)
        pass(1_000)
        assertEquals("CarLink's own screens", false, HeadUnitSignals.night.value)
        lights("1"); pass(1_000); lights("0"); pass(3_000)
        assertEquals("a tunnel", false, HeadUnitSignals.night.value)
    }

    @Test fun aStereoThatRepeatsItsValueStillSettles() {
        knownLights()
        lights("1"); pass(3_000)
        lights("0")
        repeat(4) { pass(600); lights("0") }
        assertEquals(false, HeadUnitSignals.night.value)
    }

    @Test fun theLightsAreTrustedOnlyOnceBothValuesWereSeen() {
        for (stuck in listOf("0", "1")) { // may be a key the firmware never changes: Android's own mode decides, as before
            lights(stuck)
            repeat(2) { HeadUnitSignals.install(app) } // also at the next start
            assertNull(stuck, HeadUnitSignals.night.value)
            assertEquals("CarPlay's own rule is unchanged", stuck == "1", CarPlayHostIntegration.stereoNight)
            app.getSharedPreferences("carlink_head_unit_signals", 0).edit().clear().commit()
        }
        lights("0"); pass(3_000) // the first drive began at night; now the lights go off
        lights("1"); pass(3_000)
        assertEquals(true, HeadUnitSignals.night.value)
        lights("0"); pass(3_000)
        assertEquals(false, HeadUnitSignals.night.value)
        HeadUnitSignals.install(app) // the next app start, by day
        assertEquals(false, HeadUnitSignals.night.value)
        lights("1"); HeadUnitSignals.install(app)
        assertEquals("and at night", true, HeadUnitSignals.night.value)
    }

    @Test fun joyingCallbackGivesTheDriverSideOnlyForItsId() {
        assertEquals(true, QzdHeadUnit.driverOnRight("canbus.driverOnRight", 1))
        assertEquals(false, QzdHeadUnit.driverOnRight("canbus.driverOnRight", 0))
        assertNull(QzdHeadUnit.driverOnRight("main.accState", 1))
        assertNull(QzdHeadUnit.driverOnRight("canbus.driverOnRight", null))
    }

    @Test fun theStereoDriverSideIsOnlyADefault() {
        assertTrue("stereo says right, never chosen", UnifiedSettingsStore.driveSide(false, false, true))
        assertFalse("no stereo signal", UnifiedSettingsStore.driveSide(false, false, null))
        assertFalse("the driver chose left", UnifiedSettingsStore.driveSide(true, false, true))
        assertTrue("right stored before the marker was the driver's", UnifiedSettingsStore.driveSide(false, true, false))
    }

    @Test fun theStoreFollowsTheStereoUntilTheDriverChangesTheSide() {
        val store = UnifiedSettingsStore(app)
        store.save(store.load().copy(sendCarLocation = false)) // an earlier save wrote right_hand_drive=false
        store.saveStereoDriveSide(true)
        assertTrue(store.load().rightHandDrive)
        store.save(store.load().copy(resumeMusic = true)) // saving another setting keeps it a default
        store.saveStereoDriveSide(false)
        assertFalse(store.load().rightHandDrive)
        store.saveStereoDriveSide(true)
        store.save(store.load().copy(rightHandDrive = false)) // the driver picks left
        assertFalse(store.load().rightHandDrive)
    }

    @Test fun androidAutoVoiceKeyGoesToTheEngineProcess() {
        assertTrue(StereoVoiceKey.press(app, Engine.ANDROID_AUTO))
        val sent = shadowOf(app).broadcastIntents.last()
        assertEquals(AaProtocol.ACTION_COMMAND, sent.action)
        assertEquals(AaProtocol.COMMAND_VOICE, sent.getStringExtra(AaProtocol.EXTRA_COMMAND))
        assertFalse("no CarPlay session: no Siri", StereoVoiceKey.press(app, Engine.CARPLAY))
    }
}
