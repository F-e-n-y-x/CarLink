package com.carlink.core.connection

import com.carlink.core.core.Engine
import com.carlink.core.settings.ConnectionMethod
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.WifiDetails
import com.carlink.core.settings.WifiEnvironment
import com.carlink.core.settings.WirelessPath.CAR_HOTSPOT
import com.carlink.core.settings.WirelessPath.SAME_WIFI
import com.carlink.core.settings.WirelessPath.WIFI_DIRECT
import org.junit.Assert.assertEquals
import org.junit.Test

class WirelessPolicyTest {
    private val home = WifiDetails("Home", "homepassword")
    private val hotspot = WifiDetails("CarAP", "carpassword")
    private val onHome = WifiEnvironment(1, "Home", carHotspotOn = null, joinedBssid = "AA:BB:CC:DD:EE:FF", joinedInterface = "wlan0")

    private fun paths(engine: Engine, settings: UnifiedSettings, wifi: WifiEnvironment = onHome, headUnit: Boolean = false,
                      last: com.carlink.core.settings.WirelessPath? = null) =
        WirelessPolicy.candidates(WirelessPolicy.Inputs(engine, settings, wifi, headUnit, last))

    @Test fun automaticNeverPicksTheSharedRouter() {
        // Even with the router saved and joined: Same Wi-Fi is the driver's explicit choice only.
        Engine.entries.forEach { assertEquals(listOf(WIFI_DIRECT), paths(it, UnifiedSettings(homeWifi = home))) }
    }

    @Test fun headUnitHotspotComesFirstForCarPlayOnly() {
        val s = UnifiedSettings(carHotspot = hotspot)
        assertEquals(listOf(CAR_HOTSPOT, WIFI_DIRECT), paths(Engine.CARPLAY, s, headUnit = true))
        assertEquals(listOf(WIFI_DIRECT, CAR_HOTSPOT), paths(Engine.ANDROID_AUTO, s, headUnit = true))
        assertEquals(listOf(WIFI_DIRECT, CAR_HOTSPOT), paths(Engine.CARPLAY, s, headUnit = false))
    }

    @Test fun hotspotNeedsKnownDetailsAndNotOff() {
        assertEquals(listOf(WIFI_DIRECT), paths(Engine.CARPLAY, UnifiedSettings(carHotspot = hotspot), onHome.copy(carHotspotOn = false), headUnit = true))
        assertEquals(listOf(WIFI_DIRECT), paths(Engine.CARPLAY, UnifiedSettings(carHotspot = WifiDetails("Open", "")), headUnit = true))
        val readable = onHome.copy(carHotspotOn = true, systemHotspot = hotspot)
        assertEquals(listOf(CAR_HOTSPOT, WIFI_DIRECT), paths(Engine.CARPLAY, UnifiedSettings(), readable, headUnit = true))
    }

    @Test fun noWifiDirectLeavesTheHotspot() {
        // #11: Automatic skips Wi-Fi Direct; without hotspot details the hotspot is still listed,
        // so its pre-flight asks for them instead of Wi-Fi Direct failing again.
        fun noP2p(engine: Engine, s: UnifiedSettings, last: com.carlink.core.settings.WirelessPath? = null) =
            WirelessPolicy.candidates(WirelessPolicy.Inputs(engine, s, onHome, headUnit = true, lastWorking = last, wifiDirect = false))
        Engine.entries.forEach { assertEquals(listOf(CAR_HOTSPOT), noP2p(it, UnifiedSettings())) }
        assertEquals(listOf(CAR_HOTSPOT), noP2p(Engine.CARPLAY, UnifiedSettings(carHotspot = hotspot), last = WIFI_DIRECT))
        // The driver's explicit choice is honoured where Wi-Fi Direct only restarts the stereo (WifiDirectCrashGuard)...
        val byHand = UnifiedSettings(connectionMethod = ConnectionMethod.WIFI_DIRECT)
        assertEquals(listOf(WIFI_DIRECT), noP2p(Engine.CARPLAY, byHand))
        // ...but a screen that has none goes to the hotspot (#179).
        assertEquals(listOf(CAR_HOTSPOT, WIFI_DIRECT), WirelessPolicy.candidates(WirelessPolicy.Inputs(Engine.ANDROID_AUTO, byHand, onHome,
            headUnit = true, wifiDirect = false, wifiDirectMissing = true)))
    }

    @Test fun whatWorkedLastGoesFirst() {
        val s = UnifiedSettings(carHotspot = hotspot)
        assertEquals(listOf(CAR_HOTSPOT, WIFI_DIRECT), paths(Engine.ANDROID_AUTO, s, last = CAR_HOTSPOT))
        // A remembered path Automatic would not use is ignored.
        assertEquals(listOf(WIFI_DIRECT), paths(Engine.ANDROID_AUTO, UnifiedSettings(), last = SAME_WIFI))
    }

    @Test fun explicitMethodsAreHonoured() {
        assertEquals(listOf(SAME_WIFI), paths(Engine.CARPLAY, UnifiedSettings(connectionMethod = ConnectionMethod.SAME_WIFI)))
        assertEquals(listOf(CAR_HOTSPOT), paths(Engine.ANDROID_AUTO, UnifiedSettings(connectionMethod = ConnectionMethod.CAR_HOTSPOT)))
        assertEquals(listOf(WIFI_DIRECT), paths(Engine.CARPLAY, UnifiedSettings(connectionMethod = ConnectionMethod.WIFI_DIRECT)))
    }

    @Test fun headUnitServerIsAndroidAutoOnly() { // #70
        val s = UnifiedSettings(connectionMethod = ConnectionMethod.HEADUNIT_SERVER)
        assertEquals(listOf(com.carlink.core.settings.WirelessPath.HEADUNIT_SERVER), paths(Engine.ANDROID_AUTO, s))
        // CarPlay has no head unit server: it falls back to Automatic.
        assertEquals(listOf(WIFI_DIRECT), paths(Engine.CARPLAY, s))
        // A phone whose last path was the server is not sent there by Automatic.
        assertEquals(listOf(WIFI_DIRECT), paths(Engine.ANDROID_AUTO, UnifiedSettings(), last = com.carlink.core.settings.WirelessPath.HEADUNIT_SERVER))
    }
}
