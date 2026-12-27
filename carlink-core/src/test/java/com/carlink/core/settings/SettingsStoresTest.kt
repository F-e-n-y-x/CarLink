package com.carlink.core.settings

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SettingsStoresTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    @Test fun emptyUnifiedStoreLoadsTheDefaults() {
        assertEquals(UnifiedSettings(), UnifiedSettingsStore(app).load())
    }

    @Test fun unifiedSettingsRoundTripEveryField() {
        val settings = UnifiedSettings(
            connectionMethod = ConnectionMethod.CAR_HOTSPOT,
            carHotspot = WifiDetails("BYD-Car ☀", "carpassword"),
            homeWifi = WifiDetails("Home \"Net\"", ""),
            picture = Picture.LIGHT,
            interfaceSize = InterfaceSize.CUSTOM,
            androidAutoSize = InterfaceSize.SMALL,
            dayNight = DayNight.SCHEDULE,
            nightStartMinute = 21 * 60 + 15,
            nightEndMinute = 5 * 60 + 45,
            rightHandDrive = true,
            soundThroughCarBluetooth = true,
            sendCarLocation = false,
            bydDirections = false,
            showAdvanced = true,
            labUnlocked = true,
            wheelKeys = mapOf(WheelAction.VOICE to 84, WheelAction.HANG_UP to 3002),
            mediaLevelDb = -3,
            navigationLevelDb = 6,
            callLevelDb = -12,
            callAudioAsMedia = true,
            resumeMusic = true,
            resumeAfterAssistant = true,
            duckMusicForDirections = false,
            micGainDb = 9,
            androidAutoBack = false,
            useBoardMfi = true,
        )
        UnifiedSettingsStore(app).save(settings)
        // A new instance reads what the old one wrote.
        assertEquals(settings, UnifiedSettingsStore(app).load())
    }

    /** First launch: the screen loaded its copy (left) before the stereo reported right; saving that copy is no choice. */
    @Test fun aCopyLoadedBeforeTheStereoReportedItsSideDoesNotChooseASide() {
        val store = UnifiedSettingsStore(app)
        val shown = store.load()
        assertFalse(shown.rightHandDrive)
        store.saveStereoDriveSide(true)
        store.save(shown.copy(showAdvanced = true), shown = shown)
        assertTrue("the stereo's right side still applies", store.load().rightHandDrive)
        // The driver picking left from what was shown is a choice, and outlasts the stereo's report.
        val now = store.load()
        store.save(now.copy(rightHandDrive = false), shown = now)
        store.saveStereoDriveSide(true)
        assertFalse(store.load().rightHandDrive)
    }

    @Test fun everyEnumValueRoundTrips() {
        val store = UnifiedSettingsStore(app)
        ConnectionMethod.entries.forEach { store.save(UnifiedSettings(connectionMethod = it)); assertEquals(it, store.load().connectionMethod) }
        Picture.entries.forEach { store.save(UnifiedSettings(picture = it)); assertEquals(it, store.load().picture) }
        InterfaceSize.entries.forEach { store.save(UnifiedSettings(interfaceSize = it)); assertEquals(it, store.load().interfaceSize) }
        DayNight.entries.forEach { store.save(UnifiedSettings(dayNight = it)); assertEquals(it, store.load().dayNight) }
        AudioDelay.entries.forEach { store.save(UnifiedSettings(audioDelay = it)); assertEquals(it, store.load().audioDelay) }
    }

    @Test fun androidAutoStartsWithTheSizeBothEnginesSharedBefore() {
        app.getSharedPreferences("carlink_unified", Context.MODE_PRIVATE).edit().putString("interface_size", "LARGE").commit()
        val store = UnifiedSettingsStore(app)
        assertEquals(InterfaceSize.LARGE, store.load().androidAutoSize)
        store.save(store.load().withSize(com.carlink.core.core.Engine.ANDROID_AUTO, InterfaceSize.SMALL))
        assertEquals(InterfaceSize.SMALL, store.load().androidAutoSize)
        assertEquals(InterfaceSize.LARGE, store.load().interfaceSize)
    }

    @Test fun noEngineSetsBothSizes() { // #170 follow-up
        val both = UnifiedSettings(interfaceSize = InterfaceSize.SMALL, androidAutoSize = InterfaceSize.LARGE)
            .withSize(null, InterfaceSize.EXTRA_LARGE)
        assertEquals(InterfaceSize.EXTRA_LARGE, both.interfaceSize)
        assertEquals(InterfaceSize.EXTRA_LARGE, both.androidAutoSize)
    }

    @Test fun anAndroidAutoDpiEditLeavesCarPlaysSizeAlone() { // #170 follow-up
        val dpi = AdvancedSettings.all.single { it.id == "aa_dpi" }
        assertEquals(com.carlink.core.core.Engine.ANDROID_AUTO, dpi.engine)
        assertEquals(Overrides.INTERFACE_SIZE, dpi.overrides)
        // What Settings does when a setting that overrides the size is edited (SettingsScreen).
        val edited = UnifiedSettings(interfaceSize = InterfaceSize.LARGE, androidAutoSize = InterfaceSize.LARGE)
            .withSize(dpi.engine, InterfaceSize.CUSTOM)
        assertEquals(InterfaceSize.LARGE, edited.interfaceSize)
        assertEquals(InterfaceSize.CUSTOM, edited.androidAutoSize)
    }

    @Test fun setupSetsBothSizesWhileTheyAreTheSamePreset() { // #170 follow-up
        val carPlay = com.carlink.core.core.Engine.CARPLAY
        val fresh = UnifiedSettings()
        val only = fresh.setupSizeEngineOnly(carPlay)
        assertEquals(null, only)
        val chosen = fresh.withSize(only, InterfaceSize.LARGE)
        assertEquals(InterfaceSize.LARGE, chosen.interfaceSize)
        assertEquals("a fresh install's Android Auto follows", InterfaceSize.LARGE, chosen.androidAutoSize)
    }

    @Test fun setupSetsOnlyTheConnectedPhonesSizeWhenTheyDiffer() { // #170 follow-up
        val androidAuto = com.carlink.core.core.Engine.ANDROID_AUTO
        val apart = UnifiedSettings(interfaceSize = InterfaceSize.LARGE, androidAutoSize = InterfaceSize.SMALL)
        assertEquals(androidAuto, apart.setupSizeEngineOnly(androidAuto))
        assertEquals("no phone: both", null, apart.setupSizeEngineOnly(null))
    }

    @Test fun twoCustomSizesAreNeverShared() { // #182 review: Setup would have dropped the aa_dpi value
        val carPlay = com.carlink.core.core.Engine.CARPLAY
        val custom = UnifiedSettings(interfaceSize = InterfaceSize.CUSTOM, androidAutoSize = InterfaceSize.CUSTOM)
        assertEquals(carPlay, custom.setupSizeEngineOnly(carPlay))
        val chosen = custom.withSize(custom.setupSizeEngineOnly(carPlay), InterfaceSize.LARGE)
        assertEquals(InterfaceSize.LARGE, chosen.interfaceSize)
        assertEquals(InterfaceSize.CUSTOM, chosen.androidAutoSize)
    }

    @Test fun aTapThatMakesTheSizesEqualDoesNotLinkTheNextTap() { // #182 review
        val carPlay = com.carlink.core.core.Engine.CARPLAY
        var settings = UnifiedSettings(interfaceSize = InterfaceSize.LARGE, androidAutoSize = InterfaceSize.SMALL)
        val only = settings.setupSizeEngineOnly(carPlay) // decided once, not on each tap
        settings = settings.withSize(only, InterfaceSize.SMALL)
        assertEquals("now equal", settings.interfaceSize, settings.androidAutoSize)
        settings = settings.withSize(only, InterfaceSize.MEDIUM)
        assertEquals(InterfaceSize.MEDIUM, settings.interfaceSize)
        assertEquals("Android Auto keeps its Small", InterfaceSize.SMALL, settings.androidAutoSize)
    }

    @Test fun aPhoneThatDropsAndComesBackKeepsSetupsDecision() { // #182 review
        val carPlay = com.carlink.core.core.Engine.CARPLAY
        var settings = UnifiedSettings(interfaceSize = InterfaceSize.LARGE, androidAutoSize = InterfaceSize.SMALL)
        var scope = settings.setupSizeScope(null, carPlay)
        assertEquals(carPlay, scope.engineOnly)
        settings = settings.withSize(scope.engineOnly, InterfaceSize.SMALL) // now equal
        scope = settings.setupSizeScope(scope, null) // the iPhone drops
        scope = settings.setupSizeScope(scope, carPlay) // and comes back
        assertEquals("still CarPlay's only", carPlay, scope.engineOnly)
        settings = settings.withSize(scope.engineOnly, InterfaceSize.MEDIUM)
        assertEquals(InterfaceSize.SMALL, settings.androidAutoSize)
    }

    @Test fun aDifferentPhoneDecidesAgain() {
        val carPlay = com.carlink.core.core.Engine.CARPLAY
        val androidAuto = com.carlink.core.core.Engine.ANDROID_AUTO
        val settings = UnifiedSettings(interfaceSize = InterfaceSize.LARGE, androidAutoSize = InterfaceSize.SMALL)
        val noPhone = settings.setupSizeScope(null, null)
        assertNull("no phone: both", noPhone.engineOnly)
        val iPhone = settings.setupSizeScope(noPhone, carPlay)
        assertEquals("a phone connected: decided for it", carPlay, iPhone.engineOnly)
        assertEquals(androidAuto, settings.setupSizeScope(iPhone, androidAuto).engineOnly)
    }

    @Test fun audioDelayFollowsTheMusicBufferAnEarlierVersionSetUntilSaved() {
        com.shilapi.xcertplay.AirPlayPersistence.saveMediaBufferMillis(app, wireless = true, millis = 1000)
        assertEquals(AudioDelay.HIGH, UnifiedSettingsStore(app).load().audioDelay)
        UnifiedSettingsStore(app).save(UnifiedSettings(audioDelay = AudioDelay.LOW))
        assertEquals(AudioDelay.LOW, UnifiedSettingsStore(app).load().audioDelay)
    }

    @Test fun savingDefaultsAgainClearsEarlierValues() {
        val store = UnifiedSettingsStore(app)
        store.save(UnifiedSettings(carHotspot = WifiDetails("Car", "carpassword"), rightHandDrive = true))
        store.save(UnifiedSettings())
        assertEquals(UnifiedSettings(), store.load())
    }

    @Test fun unknownEnumNamesFromAnotherVersionFallBackToDefaults() {
        app.getSharedPreferences("carlink_unified", Context.MODE_PRIVATE).edit()
            .putString("connection_method", "BLUETOOTH_ONLY")
            .putString("picture", "ULTRA")
            .putString("interface_size", "")
            .putString("day_night", "dusk")
            .commit()
        val loaded = UnifiedSettingsStore(app).load()
        assertEquals(ConnectionMethod.AUTOMATIC, loaded.connectionMethod)
        assertEquals(Picture.AUTOMATIC, loaded.picture)
        assertEquals(InterfaceSize.MEDIUM, loaded.interfaceSize)
        assertEquals(DayNight.AUTOMATIC, loaded.dayNight)
    }

    @Test fun carLinkPreferencesDefaults() {
        val prefs = CarLinkPreferences(app)
        assertTrue(prefs.autoConnectUsb)
        assertTrue(prefs.autoConnectBluetooth)
        assertFalse(prefs.startOnBoot)
        assertFalse(prefs.autoConnectPaused)
    }

    @Test fun carLinkPreferencesPersistAcrossInstances() {
        CarLinkPreferences(app).apply {
            autoConnectUsb = false
            autoConnectBluetooth = false
            startOnBoot = true
            autoConnectPaused = true
        }
        CarLinkPreferences(app).apply {
            assertFalse(autoConnectUsb)
            assertFalse(autoConnectBluetooth)
            assertTrue(startOnBoot)
            assertTrue(autoConnectPaused)
        }
    }
}
