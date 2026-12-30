package com.carlink.core.connection

import com.carlink.core.connection.PhoneHotspot.Sign
import com.carlink.core.core.Engine
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.WifiDetails
import com.carlink.core.settings.WifiEnvironment
import com.carlink.core.settings.WirelessPath
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

/** Same Wi-Fi on the phone's own hotspot cannot work; how sure CarLink is that it is one (#183). */
class PhoneHotspotTest {
    private fun wifi(ssid: String?, address: String? = null, metered: Boolean? = false) =
        WifiEnvironment(1, ssid, null, joinedAddress = address?.let(InetAddress::getByName), joinedMetered = metered)

    @Test fun anIphonesHotspotIsCertainOnlyWithItsOwnName() {
        val hotspot = "172.20.10.4"
        assertEquals(Sign.CERTAIN, PhoneHotspot.sign(Engine.CARPLAY, "Robin's iPhone", wifi("Robin’s iPhone", hotspot)))
        assertEquals("another person's iPhone works", Sign.MAYBE, PhoneHotspot.sign(Engine.CARPLAY, "Robin's iPhone", wifi("Kim’s iPhone", hotspot)))
        assertEquals("iOS hides the real name", Sign.MAYBE, PhoneHotspot.sign(Engine.CARPLAY, "iPhone", wifi("iPhone", hotspot)))
        assertEquals(Sign.MAYBE, PhoneHotspot.sign(Engine.CARPLAY, null, wifi("Kim’s iPhone", hotspot)))
    }

    @Test fun anotherNetworkIsNoIphonesHotspot() {
        assertEquals("a router named like the phone", Sign.NONE, PhoneHotspot.sign(Engine.CARPLAY, "Robin", wifi("Robin", "192.168.1.20")))
        assertEquals("an Android phone's hotspot", Sign.NONE, PhoneHotspot.sign(Engine.CARPLAY, "Robin", wifi("Pixel 8", "10.12.3.4", metered = true)))
        assertEquals("the address is not known", Sign.MAYBE, PhoneHotspot.sign(Engine.CARPLAY, "Robin", wifi("Robin")))
        assertEquals(Sign.NONE, PhoneHotspot.sign(Engine.CARPLAY, "Robin", wifi("Home", "172.20.10.40")))
    }

    @Test fun anAndroidHotspotIsNeverCertain() {
        assertEquals(Sign.MAYBE, PhoneHotspot.sign(Engine.ANDROID_AUTO, "Pixel 8", wifi("Pixel 8", "10.12.3.4", metered = true)))
        assertEquals(Sign.MAYBE, PhoneHotspot.sign(Engine.ANDROID_AUTO, "Pixel 8", wifi("Weekend", "10.12.3.4", metered = true)))
        assertEquals("Android 10 and older", Sign.MAYBE, PhoneHotspot.sign(Engine.ANDROID_AUTO, "Pixel 8", wifi("Weekend", "192.168.43.7")))
        assertEquals("an iPhone gives the network", Sign.NONE, PhoneHotspot.sign(Engine.ANDROID_AUTO, "Pixel 8", wifi("Kim’s iPhone", "172.20.10.4", metered = true)))
        assertEquals(Sign.NONE, PhoneHotspot.sign(Engine.ANDROID_AUTO, "Pixel 8", wifi("Home", "192.168.1.20")))
    }

    @Test fun nothingIsSaidWithoutOneReadableNetwork() {
        assertEquals(Sign.NONE, PhoneHotspot.sign(Engine.CARPLAY, "Robin", WifiEnvironment(2, null, null)))
        assertEquals(Sign.NONE, PhoneHotspot.sign(Engine.CARPLAY, "Robin", wifi(null, "172.20.10.4")))
    }

    // --- Before the start ---

    private val ready = DevicePreflight.Facts(bluetoothOn = true, phoneBonded = true, wifiOn = true, locationOn = true,
        missingPermissions = emptyList(), canDrawOverlays = true)
    private val saved = UnifiedSettings(homeWifi = WifiDetails("Robin’s iPhone", "hotspotpassword"))
    private fun check(path: WirelessPath, engine: Engine = Engine.CARPLAY, name: String = "Robin's iPhone", settings: UnifiedSettings = saved) =
        DevicePreflight.check(SessionRequest(engine, Transport.WIRELESS, "AA:BB", name), path, ready, settings, wifi("Robin’s iPhone", "172.20.10.4"))

    @Test fun onlyTheCertainCaseStopsSameWifiBeforeItStarts() {
        assertEquals(listOf(Problem.SAME_WIFI_PHONE_HOTSPOT), check(WirelessPath.SAME_WIFI))
        assertEquals("in doubt it starts", emptyList<Problem>(), check(WirelessPath.SAME_WIFI, name = "iPhone"))
        assertEquals("the phone joins another network by cable", emptyList<Problem>(),
            check(WirelessPath.SAME_WIFI, settings = saved.copy(sameWifiWired = true)))
        assertEquals(emptyList<Problem>(), check(WirelessPath.WIFI_DIRECT))
        assertEquals("uses the phone's hotspot on purpose", emptyList<Problem>(),
            check(WirelessPath.HEADUNIT_SERVER, Engine.ANDROID_AUTO))
    }
}
