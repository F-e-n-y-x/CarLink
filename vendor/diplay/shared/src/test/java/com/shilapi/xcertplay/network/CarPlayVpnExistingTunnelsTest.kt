package com.shilapi.xcertplay.network

import com.shilapi.xcertplay.network.CarPlayVpnService.Companion.TunnelCandidate
import com.shilapi.xcertplay.network.CarPlayVpnService.Companion.existingTunnelsLine
import java.net.Inet6Address
import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

/** CarLink #175: a tun left from an earlier wired attempt, still carrying fe80::2, must show in the report. */
class CarPlayVpnExistingTunnelsTest {
    private val wired = InetAddress.getByName("fe80::2") as Inet6Address

    @Test fun noTunnelsBeforeTheFirstAttempt() {
        assertEquals(
            "wired tun before establish: none",
            existingTunnelsLine("fe80::2", listOf(TunnelCandidate("wlan0", 3, listOf(InetAddress.getByName("fe80::2"))))),
        )
    }

    @Test fun aLeftoverTunCarryingTheWiredAddressIsMarked() {
        assertEquals(
            "wired tun before establish: tun0#12 has fe80::2, tun1#14",
            existingTunnelsLine("fe80::2", listOf(
                TunnelCandidate("tun0", 12, listOf(Inet6Address.getByAddress(null, wired.address, 12))),
                TunnelCandidate("usb0", 5, listOf(InetAddress.getByName("fe80::2"))),
                TunnelCandidate("tun1", 14, listOf(InetAddress.getByName("fe80::1234"))),
            )),
        )
    }
}
