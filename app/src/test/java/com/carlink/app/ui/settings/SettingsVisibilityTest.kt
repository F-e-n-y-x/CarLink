package com.carlink.app.ui.settings

import com.carlink.core.core.Engine
import com.carlink.core.settings.AdvancedSettings
import com.carlink.core.settings.ConnectionMethod
import com.carlink.core.settings.Control
import com.carlink.core.settings.SettingsCategory
import com.carlink.core.settings.Tier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsVisibilityTest {

    @Test
    fun hotspotRowsOnlyForTheMethodsThatUseTheHotspot() {
        val uses = ConnectionMethod.entries.filter { SettingsVisibility.carHotspotSwitch(it) }
        assertEquals(listOf(ConnectionMethod.AUTOMATIC, ConnectionMethod.CAR_HOTSPOT), uses)
        assertEquals(uses, ConnectionMethod.entries.filter { SettingsVisibility.hotspotDetails(it) })
    }

    @Test
    fun sameWifiDetailsOnlyWhenChosen() {
        assertEquals(listOf(ConnectionMethod.SAME_WIFI), ConnectionMethod.entries.filter { SettingsVisibility.sameWifiDetails(it) })
    }

    @Test
    fun playAfterTheAssistantOnlyOnFceStereosWithTheSoundThroughCarLink() {
        assertTrue(SettingsVisibility.resumeAfterAssistant(fceStereo = true, soundThroughCarBluetooth = false))
        assertFalse(SettingsVisibility.resumeAfterAssistant(fceStereo = true, soundThroughCarBluetooth = true))
        assertFalse(SettingsVisibility.resumeAfterAssistant(fceStereo = false, soundThroughCarBluetooth = false))
    }

    @Test
    fun rootModeStaysWhileOnSoItCanBeTurnedOff() {
        assertFalse(SettingsVisibility.rootMode(on = false, suPresent = false))
        assertTrue(SettingsVisibility.rootMode(on = false, suPresent = true))
        assertTrue(SettingsVisibility.rootMode(on = true, suPresent = false))
    }

    @Test
    fun androidAutoOnThisScreenNeedsItsCarMode() {
        assertFalse(SettingsVisibility.androidAutoOnScreen(installed = true, canRunCar = false))
        assertFalse(SettingsVisibility.androidAutoOnScreen(installed = false, canRunCar = true))
        assertTrue(SettingsVisibility.androidAutoOnScreen(installed = true, canRunCar = true))
    }

    @Test
    fun segmentedChoicesExistAndAreShort() {
        SEGMENTED_IDS.forEach { id ->
            val control = AdvancedSettings.all.first { it.id == id }.control as Control.Choice
            assertTrue("$id has ${control.options.size} options", control.options.size in 2..3)
        }
    }

    @Test
    fun aSettingThatChangesAnotherSaysSoUntilThatIsCustom() {
        val fps = AdvancedSettings.all.first { it.id == "cp_fps" }
        val dpi = AdvancedSettings.all.first { it.id == "aa_dpi" }
        val focus = AdvancedSettings.all.first { it.id == "cp_focus" }
        val u = com.carlink.core.settings.UnifiedSettings()
        assertEquals(com.carlink.app.R.string.carlink_settings_overrides_picture, overrideNote(fps, u))
        assertEquals(com.carlink.app.R.string.carlink_settings_overrides_size, overrideNote(dpi, u))
        assertEquals(null, overrideNote(focus, u))
        assertEquals(null, overrideNote(fps, u.copy(picture = com.carlink.core.settings.Picture.CUSTOM)))
    }

    @Test
    fun noAdvancedScreenShowsMoreThanEighteenRows() {
        SettingsCategory.entries.forEach { category ->
            advancedEngines(category, lab = true).forEach { engine ->
                val rows = AdvancedSettings.all.count { it.category == category.onScreen && it.engine == engine }
                assertTrue("$category/$engine has $rows rows", rows <= 18)
            }
        }
    }

    @Test
    fun navigationFoldsIntoCarAndKeepsItsTabs() {
        assertFalse(SettingsCategory.NAVIGATION in categoryOrder)
        assertEquals(SettingsCategory.CAR, SettingsCategory.NAVIGATION.onScreen)
        assertEquals(listOf(Engine.CARPLAY, Engine.ANDROID_AUTO), advancedEngines(SettingsCategory.DISPLAY, lab = false))
        assertTrue(engineRows(SettingsCategory.DISPLAY, Tier.ADVANCED).isNotEmpty())
    }
}
