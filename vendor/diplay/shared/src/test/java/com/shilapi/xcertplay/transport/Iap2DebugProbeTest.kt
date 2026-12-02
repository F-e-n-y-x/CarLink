package com.shilapi.xcertplay.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// CarLink: debug-only probe, see docs/VENDOR_CHANGES.md
class Iap2DebugProbeTest {
    private fun props(vararg p: Pair<String, String>) = p.toMap().let { m -> { k: String -> m[k] } }

    @Test fun parsesRawValues() {
        val probe = Iap2DebugProbe.parse(props(
            "debug.carlink.iap2.sec" to "5", "debug.carlink.iap2.omitbssid" to "1", "debug.carlink.iap2.channel" to "0"))
        assertEquals(Iap2DebugProbe(5, true, 0), probe)
    }

    @Test fun absentEmptyOrOutOfRangeMeansNoOverride() {
        assertEquals(Iap2DebugProbe.NONE, Iap2DebugProbe.parse(props()))
        assertEquals(Iap2DebugProbe.NONE, Iap2DebugProbe.parse(props(
            "debug.carlink.iap2.sec" to "", "debug.carlink.iap2.omitbssid" to "0", "debug.carlink.iap2.channel" to "256")))
        assertNull(Iap2DebugProbe.parse(props("debug.carlink.iap2.sec" to "x")).security)
        assertNull(Iap2DebugProbe.parse(props("debug.carlink.iap2.sec" to "-1")).security)
    }

    @Test fun releaseBuildIgnoresTheProperties() {
        val get = props("debug.carlink.iap2.sec" to "9")
        assertEquals(Iap2DebugProbe.NONE, Iap2DebugProbe.read(false, get))
        assertEquals(9, Iap2DebugProbe.read(true, get).security)
    }

    @Test fun overrideReachesTheWireAndTheLogLine() {
        fun endpoint(override: Int?, bssid: ByteArray?) = Iap2WirelessCarPlayEndpoint(
            "Home", "password1", 161, Iap2WirelessSecurity.WPA3_TRANSITION, listOf("192.168.10.103"), 7000,
            "B2:90:78:01:C5:73", "ab", "950.7.1", bssid, override)
        assertEquals(3, endpoint(null, null).securityWire)
        assertEquals(7, endpoint(7, null).securityWire)
        assertEquals("iap2 tx=0x5703 security=3 (override=no) bssid=omitted channel=161", endpoint(null, null).wifiConfigLine())
        assertEquals("iap2 tx=0x5703 security=7 (override=yes) bssid=sent channel=161",
            endpoint(7, ByteArray(6) { 0x10 }).wifiConfigLine())
        assertTrue(Iap2WirelessControlClient.accessoryWiFiConfiguration(endpoint(7, null)).messageId == 0x5703)
    }
}
