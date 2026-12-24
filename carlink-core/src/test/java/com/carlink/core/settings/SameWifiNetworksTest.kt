package com.carlink.core.settings

import android.app.Application
import com.carlink.core.connection.DevicePreflight
import com.carlink.core.connection.Problem
import com.carlink.core.connection.SessionRequest
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SameWifiNetworksTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val home = WifiDetails("Home", "homepassword")
    private val fiveG = WifiDetails("5G", "fiveGpassword")
    private val two = SameWifiNetworks.add(SameWifiNetworks.add(UnifiedSettings(), home), fiveG)
    private val prefs get() = app.getSharedPreferences("carlink_unified", 0)

    @Test fun theSingleEntryOfAnOlderVersionBecomesTheFirstSavedNetwork() {
        prefs.edit().putString("home_wifi_ssid", "Home").putString("home_wifi_password", "homepassword").commit()
        val loaded = UnifiedSettingsStore(app).load()
        assertEquals(home, loaded.homeWifi)
        assertTrue(loaded.moreWifis.isEmpty())
    }

    @Test fun savedNetworksRoundTripAndTheFirstStaysInTheOldKeys() {
        val store = UnifiedSettingsStore(app)
        store.save(two)
        assertEquals(two, store.load())
        assertEquals(listOf("Home", "5G"), SameWifiNetworks.all(store.load()).map { it.ssid })
        assertEquals("Home", prefs.getString("home_wifi_ssid", null))
    }

    @Test fun anOldBackupRestoredOverTheListWinsForItsNetworkAndKeepsTheOthers() {
        val store = UnifiedSettingsStore(app)
        store.save(two)
        prefs.edit().putString("home_wifi_password", "changed-pass").commit()
        val loaded = store.load()
        assertEquals("changed-pass", loaded.homeWifi.password)
        assertEquals("5G", loaded.moreWifis.single().ssid)
    }

    @Test fun theJoinedNetworkPicksItsOwnEntryIgnoringCaseAndSpaces() {
        assertEquals("fiveGpassword", SameWifiNetworks.pick(two, "5G").password)
        assertEquals("Home", SameWifiNetworks.pick(two, "Home").ssid)
        val near = SameWifiNetworks.pick(two, "home ")
        assertEquals("home ", near.ssid)
        assertEquals("homepassword", near.password)
    }

    private val facts = DevicePreflight.Facts(bluetoothOn = true, phoneBonded = true, wifiOn = true, locationOn = true,
        missingPermissions = emptyList(), canDrawOverlays = true)

    private fun check(settings: UnifiedSettings, joined: String?) = DevicePreflight.check(
        SessionRequest(Engine.ANDROID_AUTO, Transport.WIRELESS, "AA:BB", "Pixel"), WirelessPath.SAME_WIFI, facts, settings,
        WifiEnvironment(1, joined, null))

    @Test fun eitherSavedNetworkStartsAndAnUnsavedOneIsBlocked() {
        assertEquals(emptyList<Problem>(), check(two, "Home"))
        assertEquals(emptyList<Problem>(), check(two, "5G"))
        assertEquals(listOf(Problem.SAME_WIFI_NOT_JOINED), check(two, "Office"))
    }

    @Test fun aCorrectedNameTakesTheOldEntrysPlace() {
        val typo = SameWifiNetworks.add(SameWifiNetworks.add(UnifiedSettings(), WifiDetails("Hme", "")), fiveG)
        val fixed = SameWifiNetworks.replace(typo, "Hme", home)
        assertEquals(listOf("Home", "5G"), SameWifiNetworks.all(fixed).map { it.ssid })
        assertEquals("homepassword", fixed.homeWifi.password)
        // Corrected to a network that is saved already: one entry, with the new password.
        val merged = SameWifiNetworks.replace(two, "Home", WifiDetails("5g", "newpassword"))
        assertEquals(listOf("newpassword"), SameWifiNetworks.all(merged).map { it.password })
        // Nothing to correct: a plain add, and the others stay.
        assertEquals(listOf("Home", "5G", "Office"), SameWifiNetworks.all(
            SameWifiNetworks.replace(two, "Unsaved", WifiDetails("Office", "officepassword"))).map { it.ssid })
        assertEquals(listOf("Home", "5G"), SameWifiNetworks.all(SameWifiNetworks.replace(two, "Home", home)).map { it.ssid })
    }

    @Test fun aNetworkSavedWithoutAPasswordStaysOpenAfterALoad() {
        val store = UnifiedSettingsStore(app)
        store.save(SameWifiNetworks.add(UnifiedSettings(), WifiDetails("Cafe", "")))
        assertEquals(WifiDetails.OPEN, store.load().homeWifi.security)
    }

    @Test fun removingANetworkKeepsTheOthersAndTheRemovedOneIsBlockedAgain() {
        val no5g = SameWifiNetworks.remove(two, "5g")
        assertEquals(listOf("Home"), SameWifiNetworks.all(no5g).map { it.ssid })
        assertEquals(listOf(Problem.SAME_WIFI_NOT_JOINED), check(no5g, "5G"))
        val noHome = SameWifiNetworks.remove(two, "Home")
        assertEquals("5G", noHome.homeWifi.ssid)
        assertEquals(emptyList<Problem>(), check(noHome, "5G"))
        assertEquals(UnifiedSettings(), SameWifiNetworks.remove(noHome, "5G"))
    }

    @Test fun addingTheSameNameReplacesItsPassword() {
        val changed = SameWifiNetworks.add(two, WifiDetails("5G", "anotherpass"))
        assertEquals(listOf("Home", "5G"), SameWifiNetworks.all(changed).map { it.ssid })
        assertEquals("anotherpass", SameWifiNetworks.pick(changed, "5G").password)
    }

    @Test fun refusalMemoryFollowsEachNetworksOwnNameAndPassword() {
        app.getSharedPreferences("carlink_wireless_refusals", 0).edit()
            .putString("5G", WirelessRefusals.fingerprint("fiveGpassword")).commit()
        val refusals = WirelessRefusals(app)
        assertFalse(refusals.isRefused(Engine.ANDROID_AUTO, "Home", SameWifiNetworks.pick(two, "Home").password))
        assertTrue(refusals.isRefused(Engine.ANDROID_AUTO, "5G", SameWifiNetworks.pick(two, "5G").password))
        // A new password for 5G is not refused.
        val fixed = SameWifiNetworks.add(two, WifiDetails("5G", "newpassword"))
        assertFalse(refusals.isRefused(Engine.ANDROID_AUTO, "5G", SameWifiNetworks.pick(fixed, "5G").password))
    }
}
