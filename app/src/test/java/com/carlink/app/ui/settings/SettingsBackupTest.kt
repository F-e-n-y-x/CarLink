package com.carlink.app.ui.settings

import android.app.Application
import com.carlink.app.ui.UiPreferences
import com.carlink.app.ui.theme.RenderingMode
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfileMode
import com.carlink.core.ev.EvCarModel
import com.carlink.core.ev.EvPlugs
import com.carlink.core.settings.AdvancedSettings
import com.carlink.core.settings.AudioDelay
import com.carlink.core.settings.CarBrand
import com.carlink.core.settings.CarLinkPreferences
import com.carlink.core.settings.CarPlaySoftwareVideo
import com.carlink.core.settings.ConnectionMethod
import com.carlink.core.settings.Control
import com.carlink.core.settings.DayNight
import com.carlink.core.settings.EngineAccess
import com.carlink.core.settings.InterfaceSize
import com.carlink.core.settings.Picture
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.UnifiedSettingsStore
import com.carlink.core.settings.WheelAction
import com.carlink.core.settings.WifiDetails
import com.shilapi.xcertplay.media.HostVideo
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Back up and Restore: every value survives the round trip, passwords only on request, bad files change nothing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SettingsBackupTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()

    // Every unified value off its default, so a key the backup forgets fails the round trip.
    private val custom = UnifiedSettings(
        connectionMethod = ConnectionMethod.CAR_HOTSPOT,
        carHotspot = WifiDetails("Car", "hotspot-pass"), homeWifi = WifiDetails("Home", "home-pass"),
        moreWifis = listOf(WifiDetails("Office", "office-pass", "OPEN", lastUsed = 5)),
        picture = Picture.BEST, interfaceSize = InterfaceSize.LARGE, androidAutoSize = InterfaceSize.SMALL, dayNight = DayNight.SCHEDULE,
        nightStartMinute = 20 * 60, nightEndMinute = 6 * 60, rightHandDrive = true, soundThroughCarBluetooth = true,
        audioDelay = AudioDelay.HIGH, sendCarLocation = false, bydDirections = false, showAdvanced = true, labUnlocked = true,
        wheelKeys = mapOf(WheelAction.VOICE to 231), ignoredWheelKeys = setOf(87, 88), mediaLevelDb = -3, navigationLevelDb = 9, callLevelDb = 3,
        callAudioAsMedia = true, resumeMusic = true, duckMusicForDirections = false, sameWifiWired = true, micGainDb = 6,
        customSizePercent = 120, androidAutoBack = false, shareBattery = true, evModel = EvCarModel.DOLPHIN_45,
        chargingPlugs = EvPlugs.GB_T,
    )

    private fun setUp() {
        UnifiedSettingsStore(app).save(custom)
        UiPreferences(app).apply {
            themeMode = ThemeMode.LIGHT; uiProfileMode = UiProfileMode.CAR; renderingMode = RenderingMode.entries.last()
            interfaceScale = 1.3f; floatingSwitcher = false; autoCheckUpdates = !autoCheckUpdates
        }
        CarLinkPreferences(app).apply {
            autoConnectUsb = false; autoConnectBluetooth = !autoConnectBluetooth; startOnBoot = !startOnBoot; turnBluetoothOn = true
            wirelessOnExternalBluetooth = !wirelessOnExternalBluetooth; useAndroidBluetooth = !useAndroidBluetooth
            androidAutoOnScreen = !androidAutoOnScreen; rootMode = true
        }
    }

    private fun backupFile(advanced: String) = """{"format":"carlink-settings","version":1,"advanced":$advanced}"""

    private fun wipe() = listOf("carlink_unified", "carlink").forEach { app.getSharedPreferences(it, 0).edit().clear().commit() }

    @Test fun whatCarLinkSwitchedOnByItselfIsNotAChoiceToRestore() {
        val text = SettingsBackup.export(app, null, mapOf("cp_avc_sw" to Control.Toggle.AUTOMATIC), withPasswords = false)
        val backup = SettingsBackup.parse(text)
        assertEquals(emptyMap<String, String>(), backup.advanced)
        assertEquals(emptyList<String>(), backup.skipped)
    }

    @Test fun aBackupsOffKeepsWhatCarLinkSwitchedOnByItself() {
        CarPlaySoftwareVideo.remember(app, HostVideo.AvcMemory(softwareRuns = 1, serviceDied = true))
        val row = AdvancedSettings.all.first { it.id == "cp_avc_sw" }
        val access = EngineAccess(app)
        restoreEngineValue(access, row, "false")
        assertTrue(CarPlaySoftwareVideo.automatic(app))
        writeEngineValue(access, row, "false") // the driver's own switch
        assertFalse(CarPlaySoftwareVideo.automatic(app))
    }

    @Test fun everyValueSurvivesARoundTrip() {
        setUp()
        val toggle = AdvancedSettings.all.first { it.control is Control.Toggle }
        val text = SettingsBackup.export(app, CarBrand.HYUNDAI, mapOf(toggle.id to "true", "not-a-setting" to "x"), withPasswords = true)
        wipe()
        val backup = SettingsBackup.parse(text)
        assertEquals(CarBrand.HYUNDAI, backup.carBrand)
        assertEquals(mapOf(toggle.id to "true"), backup.advanced)
        SettingsBackup.applyPreferences(app, backup)
        assertEquals(custom, UnifiedSettingsStore(app).load())
        UiPreferences(app).apply {
            assertEquals(ThemeMode.LIGHT, themeMode)
            assertEquals(UiProfileMode.CAR, uiProfileMode)
            assertEquals(1.3f, interfaceScale)
            assertFalse(floatingSwitcher)
        }
        assertFalse(CarLinkPreferences(app).autoConnectUsb)
        // Every exported value is back as it was, in its own file.
        val settings = JSONObject(text).getJSONObject("settings")
        assertEquals("every CarLink screen and start preference set above", 13, settings.getJSONObject("carlink").length())
        settings.keys().forEach { file ->
            val stored = app.getSharedPreferences(file, 0).all
            val section = settings.getJSONObject(file)
            section.keys().forEach { key -> assertEquals(key, section.get(key).toString(), stored[key].toString()) }
        }
        assertFalse("root mode is this device's grant, never restored", CarLinkPreferences(app).rootMode)
    }

    @Test fun passwordsStayOutUnlessAskedAndTheSavedOnesAreKept() {
        setUp()
        val text = SettingsBackup.export(app, null, null, withPasswords = false)
        assertFalse(text.contains("hotspot-pass") || text.contains("home-pass"))
        UnifiedSettingsStore(app).save(custom.copy(homeWifi = WifiDetails("Home", "newer-pass"), interfaceSize = InterfaceSize.SMALL))
        SettingsBackup.applyPreferences(app, SettingsBackup.parse(text))
        val restored = UnifiedSettingsStore(app).load()
        assertEquals("newer-pass", restored.homeWifi.password)
        assertEquals(InterfaceSize.LARGE, restored.interfaceSize)
    }

    @Test fun aRestoreResetsValuesTheBackupDoesNotHold() {
        val text = SettingsBackup.export(app, null, null, withPasswords = false) // all defaults: nothing stored
        UiPreferences(app).themeMode = ThemeMode.DARK
        SettingsBackup.applyPreferences(app, SettingsBackup.parse(text))
        assertEquals(ThemeMode.FOLLOW_SYSTEM, UiPreferences(app).themeMode)
    }

    @Test fun badFilesAreRefusedBeforeAnythingIsWritten() {
        val good = """{"format":"carlink-settings","version":1,"settings":{}}"""
        SettingsBackup.parse(good)
        listOf(
            "not json",
            """{"format":"something-else","version":1}""",
            """{"format":"carlink-settings","version":99}""",
            """{"format":"carlink-settings","version":1,"settings":{"carlink_unified":"not a section"}}""",
        ).forEach { text ->
            try {
                SettingsBackup.parse(text)
                fail("accepted: $text")
            } catch (expected: IllegalArgumentException) {
                assertTrue(expected.message!!.isNotBlank())
            }
        }
    }

    /** The switcher's Custom size saves widths between the Advanced options (e.g. 235 mm); a backup holding one restores. */
    @Test fun aCustomWidthFromTheSwitcherRestoresAndShows() {
        val width = AdvancedSettings.all.first { it.id == "cp_width" }
        val backup = SettingsBackup.parse(backupFile("""{"cp_width":"235"}"""))
        assertEquals(mapOf("cp_width" to "235"), backup.advanced)
        assertEquals("235 mm", advancedValueLabel(width, "235")?.of(app))
        val choice = width.control as Control.Choice
        assertTrue("the sheet offers the current custom width", advancedOptions(choice, "235").any { it.value == "235" })
        assertEquals(choice.options, advancedOptions(choice, "180"))
        // DiPlay stores widths on its 5 mm grid within 100-400 mm: anything else is no width it can hold, so it is
        // left out, not written.
        listOf("232", "999", "95").forEach { mm ->
            assertEquals(mm, emptyMap<String, String>(), SettingsBackup.parse(backupFile("""{"cp_width":"$mm"}""")).advanced)
        }
    }

    /**
     * A unified value this version cannot take (another version's level, choice or brand) is skipped, not fatal:
     * the rest restores, and the skipped setting keeps what is stored now.
     */
    @Test fun aUnifiedValueThisVersionCannotTakeIsSkippedAndKept() {
        UnifiedSettingsStore(app).save(UnifiedSettings(mediaLevelDb = -3, interfaceSize = InterfaceSize.SMALL))
        val text = """{"format":"carlink-settings","version":1,"fields":2,"carBrand":"DELOREAN","settings":{"carlink_unified":
            {"media_level_db":5,"audio_delay":"HUGE","night_start":5000,"interface_size":"LARGE"},"carlink":{"start_on_boot":"yes"}}}"""
        val backup = SettingsBackup.parse(text)
        assertEquals(null, backup.carBrand)
        assertEquals(setOf("media_level_db", "audio_delay", "night_start", "start_on_boot", "carBrand"), backup.skipped.toSet())
        SettingsBackup.applyPreferences(app, backup)
        UnifiedSettingsStore(app).load().let {
            assertEquals(InterfaceSize.LARGE, it.interfaceSize)
            assertEquals("a skipped value keeps the stored one", -3, it.mediaLevelDb)
        }
    }

    /**
     * A backup made before the audio levels, audio delay and the rest were added (no "fields" marker) leaves them as
     * they are: it cannot say what they were, and resetting them would undo a driving side chosen here.
     */
    @Test fun anOlderBackupLeavesTheNewerSettingsAlone() {
        UnifiedSettingsStore(app).save(UnifiedSettings(rightHandDrive = true, mediaLevelDb = -3, navigationLevelDb = 9,
            callLevelDb = 3, micGainDb = 6, audioDelay = AudioDelay.HIGH, callAudioAsMedia = true, resumeMusic = true,
            customSizePercent = 120))
        UnifiedSettingsStore(app).let { it.save(it.load().copy(rightHandDrive = false)) } // chosen: left
        UnifiedSettingsStore(app).saveStereoDriveSide(true)
        val before = UnifiedSettingsStore(app).load()
        assertFalse(before.rightHandDrive)
        val older = """{"format":"carlink-settings","version":1,"settings":{"carlink_unified":
            {"right_hand_drive":false,"interface_size":"LARGE"}}}"""
        SettingsBackup.applyPreferences(app, SettingsBackup.parse(older))
        // Its one size was for both engines, so Android Auto gets it too.
        assertEquals(before.copy(interfaceSize = InterfaceSize.LARGE, androidAutoSize = InterfaceSize.LARGE),
            UnifiedSettingsStore(app).load())

        // A backup made with them ("fields": 2) and without a value still resets it, as every other field.
        val newer = """{"format":"carlink-settings","version":1,"fields":2,"settings":{"carlink_unified":{}}}"""
        SettingsBackup.applyPreferences(app, SettingsBackup.parse(newer))
        assertEquals(UnifiedSettings().mediaLevelDb, UnifiedSettingsStore(app).load().mediaLevelDb)
    }

    @Test fun anExportCarriesTheFieldsMarkerAndKeepsVersionOne() {
        val root = JSONObject(SettingsBackup.export(app, null, null, withPasswords = false))
        assertEquals(1, root.getInt("version"))
        assertEquals(SettingsBackup.FIELDS, root.getInt("fields"))
    }

    /** A backup from another version may name an Advanced setting this one lacks: skipped, the rest restores. */
    @Test fun unknownOrBadAdvancedValuesAreSkippedNotFatal() {
        val toggle = AdvancedSettings.all.first { it.control is Control.Toggle }
        val backup = SettingsBackup.parse(backupFile("""{"no-such-setting":"1","${toggle.id}":"maybe","cp_fps":"60"}"""))
        assertEquals(mapOf("cp_fps" to "60"), backup.advanced)
        assertEquals(setOf("no-such-setting", toggle.id), backup.skipped.toSet())
    }

    /** Without passwords, a backup naming another network never pairs it with this device's password for the old one. */
    @Test fun aPasswordlessRestoreNeverGivesOneNetworkAnothersPassword() {
        UnifiedSettingsStore(app).save(UnifiedSettings(carHotspot = WifiDetails("OldCar", "oldcar-pass"),
            homeWifi = WifiDetails("Home", "home-pass"), moreWifis = listOf(WifiDetails("Office", "office-pass"))))
        val text = """{"format":"carlink-settings","version":1,"passwords":false,"settings":{"carlink_unified":
            {"car_hotspot_ssid":"NewCar","home_wifi_ssid":"Cafe"}}}"""
        SettingsBackup.applyPreferences(app, SettingsBackup.parse(text))
        val restored = UnifiedSettingsStore(app).load()
        assertEquals(WifiDetails("NewCar", ""), restored.carHotspot)
        assertEquals("Cafe", restored.homeWifi.ssid)
        assertEquals("", restored.homeWifi.password)
        // The networks this device saved keep their own passwords.
        assertEquals(listOf("home-pass", "office-pass"), restored.moreWifis.map { it.password })

        // A network this device already saved gets its own password back.
        val again = """{"format":"carlink-settings","version":1,"passwords":false,"settings":{"carlink_unified":{"home_wifi_ssid":"Office"}}}"""
        SettingsBackup.applyPreferences(app, SettingsBackup.parse(again))
        UnifiedSettingsStore(app).load().let {
            assertEquals(WifiDetails("Office", "office-pass"), it.homeWifi.copy(security = "", lastUsed = 0))
            assertTrue(it.moreWifis.none { w -> w.ssid == "Office" })
            assertEquals("home-pass", it.moreWifis.first { w -> w.ssid == "Home" }.password)
        }
    }

    /** A restored left-hand drive stays left on a stereo that reports right. */
    @Test fun aRestoredDrivingSideOutlastsTheStereosReport() {
        UnifiedSettingsStore(app).save(UnifiedSettings(rightHandDrive = true))
        UnifiedSettingsStore(app).let { it.save(it.load().copy(rightHandDrive = false)) }
        val text = SettingsBackup.export(app, null, null, withPasswords = false)
        wipe()
        UnifiedSettingsStore(app).saveStereoDriveSide(true)
        SettingsBackup.applyPreferences(app, SettingsBackup.parse(text))
        assertFalse(UnifiedSettingsStore(app).load().rightHandDrive)
    }
}
