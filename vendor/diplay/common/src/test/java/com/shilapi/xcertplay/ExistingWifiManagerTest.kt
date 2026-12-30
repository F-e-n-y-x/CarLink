package com.shilapi.xcertplay

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import com.shilapi.xcertplay.network.ExistingWifiManager
import com.shilapi.xcertplay.network.WirelessHotspotBackend
import com.shilapi.xcertplay.network.WirelessHotspotInfo
import com.shilapi.xcertplay.network.WirelessStartupException
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.orchestration.ConnectionFailureCause
import com.shilapi.xcertplay.network.existingWifiIap2Security
import com.shilapi.xcertplay.transport.Iap2WirelessSecurity
import java.io.IOException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.*
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class ExistingWifiManagerTest {
    private val context = mock(Context::class.java)
    private val connectivity = mock(ConnectivityManager::class.java)
    private val wifi = mock(WifiManager::class.java)
    private val info = mock(WifiInfo::class.java)
    private val network = mock(Network::class.java)
    private val iface = NetworkInterface.getNetworkInterfaces().toList().first { !it.isLoopback }
    private lateinit var properties: LinkProperties
    private lateinit var callback: ConnectivityManager.NetworkCallback
    @Volatile private var changes = 0 // CarLink: upstream PR #1479, also written by the waiting thread
    private val diagnostics = java.util.concurrent.CopyOnWriteArrayList<String>() // CarLink: as above

    @Before fun setup() {
        `when`(context.applicationContext).thenReturn(context)
        `when`(context.getSystemService(ConnectivityManager::class.java)).thenReturn(connectivity)
        `when`(context.getSystemService(WifiManager::class.java)).thenReturn(wifi)
        `when`(connectivity.allNetworks).thenReturn(arrayOf(network))
        // No INTERNET or VALIDATED capability: neither is a requirement for local CarPlay.
        doReturn(capabilities(NetworkCapabilities.TRANSPORT_WIFI)).`when`(connectivity).getNetworkCapabilities(network)
        properties = link("192.0.2.10/24")
        `when`(connectivity.getLinkProperties(network)).thenAnswer { properties }
        `when`(wifi.connectionInfo).thenReturn(info)
        `when`(info.ssid).thenReturn("\"Pocket Wi-Fi\"")
        `when`(info.frequency).thenReturn(5180)
        `when`(info.bssid).thenReturn("aa:bb:cc:dd:ee:ff")
        if (Build.VERSION.SDK_INT >= 31) `when`(info.currentSecurityType).thenReturn(WifiInfo.SECURITY_TYPE_PSK)
        doAnswer { callback = it.getArgument(1); null }.`when`(connectivity)
            .registerNetworkCallback(any(NetworkRequest::class.java), any(ConnectivityManager.NetworkCallback::class.java))
    }

    @Test fun usesStationAddressAndManualCredentialsWithoutChangingWifiOrDefaultRoute() {
        manager().use { manager ->
            val result = start(manager)
            assertEquals(WirelessHotspotBackend.EXISTING_WIFI, result.backend)
            assertEquals("192.0.2.10", result.hostAddress!!.hostAddress)
            assertEquals(iface.name, result.interfaceName)
            assertEquals(36, result.channel)
            assertEquals(Iap2WirelessSecurity.WPA_WPA2, result.security)
            assertEquals("pocket-password", result.passphrase)
            assertNull(result.bssid) // Router BSSID must never replace the receiver identity.
            assertArrayEquals(byteArrayOf(0xaa.toByte(), 0xbb.toByte(), 0xcc.toByte(), 0xdd.toByte(), 0xee.toByte(), 0xff.toByte()), result.accessPointBssid)
            assertTrue(diagnostics.none { it.contains("pocket-password") })
            assertTrue(diagnostics.any { DiagnosticRedactor.redact(it)?.contains("Existing Wi-Fi attached") == true })
            verify(wifi).connectionInfo
            verifyNoMoreInteractions(wifi)
            verify(connectivity, never()).bindProcessToNetwork(any())
            verify(connectivity, never()).requestNetwork(any(NetworkRequest::class.java), any(ConnectivityManager.NetworkCallback::class.java))
        }
        verify(connectivity).unregisterNetworkCallback(callback)
    }

    @Test fun ignoresCellularAndVpnNetworks() {
        val cellular = mock(Network::class.java)
        val vpn = mock(Network::class.java)
        `when`(connectivity.allNetworks).thenReturn(arrayOf(cellular, vpn, network))
        doReturn(capabilities(NetworkCapabilities.TRANSPORT_CELLULAR)).`when`(connectivity).getNetworkCapabilities(cellular)
        doReturn(capabilities(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_VPN)).`when`(connectivity).getNetworkCapabilities(vpn)
        manager().use { assertEquals("192.0.2.10", start(it).hostAddress!!.hostAddress) }
    }

    @Test fun publishesIpv4AndKeepsTheScopedLinkLocalAsSecondary() {
        properties.setLinkAddresses(properties.linkAddresses + linkAddress("fe80::1234/64"))
        manager().use {
            val result = start(it)
            assertEquals("192.0.2.10", result.hostAddress!!.hostAddress)
            assertEquals(listOf("192.0.2.10", "fe80:0:0:0:0:0:0:1234"),
                result.hostAddresses.map { host -> host.hostAddress!!.substringBefore('%') })
            val secondary = result.hostAddresses.last() as Inet6Address
            assertTrue(secondary.isLinkLocalAddress)
            assertEquals(iface.index, secondary.scopeId)
        }
    }

    @Test fun lossOfIpv4AddressRestartsEvenWhenLinkLocalRemains() {
        properties.setLinkAddresses(properties.linkAddresses + linkAddress("fe80::1234/64"))
        manager().use {
            start(it)
            properties.setLinkAddresses(listOf(linkAddress("fe80::1234/64")))
            callback.onLinkPropertiesChanged(network, properties)
            assertEquals(1, changes)
        }
    }

    @Test @Config(sdk = [33]) fun redactedCapabilitiesMustNotHideReadableStationIdentity() {
        val redacted = mock(WifiInfo::class.java)
        `when`(redacted.ssid).thenReturn(WifiManager.UNKNOWN_SSID)
        val caps = capabilities(NetworkCapabilities.TRANSPORT_WIFI)
        `when`(caps.transportInfo).thenReturn(redacted)
        doReturn(caps).`when`(connectivity).getNetworkCapabilities(network)
        manager().use {
            val result = start(it)
            assertNotNull(result.accessPointBssid)
            val line = diagnostics.single { line -> line.contains("Existing Wi-Fi attached") }
            val exported = DiagnosticRedactor.redact(line)!!
            assertTrue(exported.contains("networkNameReadable=true"))
            assertFalse(exported.contains("Pocket Wi-Fi"))
            assertFalse(exported.contains("pocket-password"))
            assertFalse(exported.contains("aa:bb:cc:dd:ee:ff"))
        }
        `when`(info.ssid).thenReturn("\"Different network\"")
        manager().use { assertThrows(IOException::class.java) { start(it) } }
    }

    @Test fun restrictedStationAndCapabilitiesKeepManualFallbackAndOmitPlaceholder() {
        `when`(info.ssid).thenReturn(WifiManager.UNKNOWN_SSID)
        `when`(info.bssid).thenReturn("02:00:00:00:00:00")
        manager().use {
            assertNull(start(it).accessPointBssid)
            val line = DiagnosticRedactor.redact(diagnostics.single { line -> line.contains("Existing Wi-Fi attached") })!!
            assertTrue(line.contains("networkNameReadable=false"))
        }
    }

    @Test fun invalidOrMulticastApAddressIsNeverAdvertised() {
        for (address in listOf("invalid", "00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "01:00:5e:00:00:fb")) {
            `when`(info.bssid).thenReturn(address)
            manager().use { assertNull(start(it).accessPointBssid) }
        }
    }

    @Test @Config(sdk = [33]) fun modernStationFallbackWorksWithObservedWpa2() {
        val redacted = mock(WifiInfo::class.java)
        `when`(redacted.ssid).thenReturn(WifiManager.UNKNOWN_SSID)
        val caps = capabilities(NetworkCapabilities.TRANSPORT_WIFI)
        `when`(caps.transportInfo).thenReturn(redacted)
        doReturn(caps).`when`(connectivity).getNetworkCapabilities(network)
        manager().use { assertEquals(Iap2WirelessSecurity.WPA_WPA2, start(it).security) }
        assertTrue(diagnostics.single { it.contains("Existing Wi-Fi attached") }.contains("security=PSK"))
    }

    // CarLink: WPA3 is named only for a router that offers nothing else. An iPhone told "WPA3" about a router that also
    // takes WPA2 stayed on that network but never opened the AirPlay connection; told "WPA2" it did so in 1.3 s
    // (Tbox Ambient, 2026-12-23). Told "WPA2" about a WPA3 router it left and never came back (Tab S9).
    @Test fun onlyARouterWithoutWpa2IsSentAsWpa3() {
        fun sent(type: Int, capabilities: String?) = existingWifiIap2Security(type, capabilities)
        assertEquals(Iap2WirelessSecurity.WPA3_TRANSITION, sent(WifiInfo.SECURITY_TYPE_SAE, "[RSN-SAE-CCMP][ESS][MFPR][MFPC]"))
        assertEquals(Iap2WirelessSecurity.WPA_WPA2, sent(WifiInfo.SECURITY_TYPE_SAE, "[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS][WPS][MFPC]"))
        assertEquals("not scanned", Iap2WirelessSecurity.WPA_WPA2, sent(WifiInfo.SECURITY_TYPE_SAE, null))
        for (type in listOf(WifiInfo.SECURITY_TYPE_PSK, WifiInfo.SECURITY_TYPE_UNKNOWN)) {
            assertEquals(Iap2WirelessSecurity.WPA_WPA2, sent(type, "[RSN-SAE-CCMP][ESS]"))
        }
    }

    @Test @Config(sdk = [33]) fun theJoinedRoutersOwnScanEntryDecides() {
        `when`(info.currentSecurityType).thenReturn(WifiInfo.SECURITY_TYPE_SAE)
        `when`(wifi.scanResults).thenReturn(listOf(
            scanned("11:22:33:44:55:66", "[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS]"), scanned("AA:BB:CC:DD:EE:FF", "[RSN-SAE-CCMP][ESS]")))
        manager().use { assertEquals(Iap2WirelessSecurity.WPA3_TRANSITION, start(it).security) }
        `when`(wifi.scanResults).thenReturn(listOf(scanned("aa:bb:cc:dd:ee:ff", "[RSN-PSK+SAE-CCMP][ESS]")))
        manager().use { assertEquals(Iap2WirelessSecurity.WPA_WPA2, start(it).security) }
        assertTrue(diagnostics.last { it.contains("Existing Wi-Fi attached") }.contains("security=SAE"))
    }

    @Test @Config(sdk = [33]) fun scanResultsThatMayNotBeReadDoNotStopTheConnection() {
        `when`(info.currentSecurityType).thenReturn(WifiInfo.SECURITY_TYPE_SAE)
        `when`(wifi.scanResults).thenThrow(SecurityException("location"))
        manager().use { assertEquals(Iap2WirelessSecurity.WPA_WPA2, start(it).security) }
        assertTrue(diagnostics.last { it.contains("Existing Wi-Fi attached") }.contains("security=SAE(not scanned)"))
    }

    /** WPA2 does not exist on 6 GHz, so no scan entry is needed there. */
    @Test @Config(sdk = [33]) fun a6GhzNetworkIsAlwaysWpa3() {
        `when`(info.currentSecurityType).thenReturn(WifiInfo.SECURITY_TYPE_SAE)
        `when`(info.frequency).thenReturn(5955)
        manager().use { assertEquals(Iap2WirelessSecurity.WPA3_TRANSITION, start(it).security) }
    }

    // #1232: an iPhone told to use an open network never opens the AirPlay connection, while the same
    // router with WPA2 connects in seconds. Retrying cannot help, so the attempt stops with the reason.
    @Test @Config(sdk = [33]) fun aSecuredNetworkWithNoSavedPasswordStopsWithoutBeingCalledOpen() {
        `when`(info.currentSecurityType).thenReturn(WifiInfo.SECURITY_TYPE_PSK)
        val failure = manager("").use { assertNeedsPassword { start(it) } }
        assertTrue(failure.message!!.startsWith("No Existing Wi-Fi password is saved;"))
    }

    @Test @Config(sdk = [33]) fun anObservedOpenNetworkStopsEvenWithASavedPassword() {
        `when`(info.currentSecurityType).thenReturn(WifiInfo.SECURITY_TYPE_OPEN)
        val failure = manager().use { assertNeedsPassword { start(it) } }
        assertTrue(failure.message!!.startsWith("Existing Wi-Fi is open;"))
    }

    @Test @Config(sdk = [33]) fun rejectsAnObservedEnterpriseNetwork() {
        `when`(info.currentSecurityType).thenReturn(WifiInfo.SECURITY_TYPE_EAP)
        manager().use { assertThrows(IOException::class.java) { start(it) } }
    }

    @Test fun redactedSsidAllowsManualConfigurationAndUnknownChannelStaysZero() {
        `when`(info.ssid).thenReturn(WifiManager.UNKNOWN_SSID)
        `when`(info.frequency).thenReturn(-1)
        manager().use {
            val result = start(it)
            assertEquals("Pocket Wi-Fi", result.ssid)
            assertEquals(0, result.channel)
            assertEquals(Iap2WirelessSecurity.WPA_WPA2, result.security)
        }
    }

    @Test fun rejectsWrongNetworkAndMissingConnection() {
        `when`(info.ssid).thenReturn("\"Different network\"")
        manager().use { assertTrue(assertThrows(IOException::class.java) { start(it) }.message!!.contains("does not match")) }
        `when`(connectivity.allNetworks).thenReturn(emptyArray())
        manager().use { assertTrue(assertThrows(IOException::class.java) { start(it, 1) }.message!!.contains("not connected")) }
    }

    @Test fun restrictedWifiInfoStillUsesManuallyConfiguredNetwork() {
        `when`(wifi.connectionInfo).thenThrow(SecurityException("Wi-Fi information restricted"))
        manager().use {
            val result = start(it)
            assertEquals("Pocket Wi-Fi", result.ssid)
            assertEquals(0, result.channel)
            assertEquals("192.0.2.10", result.hostAddress!!.hostAddress)
        }
    }

    @Test fun reactsOnceToLossOrAddressChangeButIgnoresDnsChangeAndClose() {
        manager().use {
            start(it)
            properties.setDnsServers(listOf(InetAddress.getByName("192.0.2.1")))
            callback.onLinkPropertiesChanged(network, properties)
            assertEquals(0, changes)
            callback.onLinkPropertiesChanged(network, link("192.0.2.11/24"))
            callback.onLost(network)
            assertEquals(1, changes)
        }
        callback.onLost(network)
        assertEquals(1, changes)
        assertTrue(diagnostics.any { it.contains("address changed") })
    }

    // CarLink: upstream PR #1479, down to lossWithoutReplacementRestartsAfterTheGrace
    @Test fun transientLossWithSameLinkReturningKeepsSession() {
        val replacement = mock(Network::class.java)
        doReturn(capabilities(NetworkCapabilities.TRANSPORT_WIFI)).`when`(connectivity)
            .getNetworkCapabilities(replacement)
        `when`(connectivity.getLinkProperties(replacement)).thenAnswer { properties }
        manager().use {
            start(it)
            it.onCarPlayConfirmed() // CarLink
            `when`(connectivity.allNetworks).thenReturn(arrayOf(replacement))
            callback.onLost(network)
            awaitRecovery()
            assertEquals(0, changes)
            assertTrue(diagnostics.any { line -> line.contains("transient loss recovered") })
            // The replacement is adopted: losing it restarts the session.
            `when`(connectivity.allNetworks).thenReturn(emptyArray())
            callback.onLost(replacement)
            awaitChanges(1)
        }
    }

    @Test fun lossWithDifferentLinkReturningRestartsSession() {
        val replacement = mock(Network::class.java)
        doReturn(capabilities(NetworkCapabilities.TRANSPORT_WIFI)).`when`(connectivity)
            .getNetworkCapabilities(replacement)
        val otherLink = link("192.0.2.99/24")
        `when`(connectivity.getLinkProperties(replacement)).thenReturn(otherLink)
        manager().use {
            start(it)
            it.onCarPlayConfirmed() // CarLink
            `when`(connectivity.allNetworks).thenReturn(arrayOf(replacement))
            callback.onLost(network)
            awaitChanges(1)
        }
    }

    @Test fun lossWithoutReplacementRestartsAfterTheGrace() {
        manager().use {
            start(it)
            it.onCarPlayConfirmed() // CarLink
            `when`(connectivity.allNetworks).thenReturn(emptyArray())
            callback.onLost(network)
            awaitChanges(1)
            assertTrue(diagnostics.any { line -> line.contains("network lost") })
        }
    }

    // CarLink: there is no session to save yet, so the attempt must not wait.
    @Test fun aLossWhileConnectingRestartsAtOnce() {
        val replacement = mock(Network::class.java)
        doReturn(capabilities(NetworkCapabilities.TRANSPORT_WIFI)).`when`(connectivity)
            .getNetworkCapabilities(replacement)
        `when`(connectivity.getLinkProperties(replacement)).thenAnswer { properties }
        manager().use {
            start(it)
            `when`(connectivity.allNetworks).thenReturn(arrayOf(replacement))
            callback.onLost(network)
            assertEquals(1, changes)
        }
    }

    // CarLink: Android may still list the network it just reported lost, and no second loss follows.
    @Test fun theLostNetworkStillListedIsNoRecovery() {
        manager().use {
            start(it)
            it.onCarPlayConfirmed() // CarLink
            callback.onLost(network)
            awaitChanges(1)
            assertTrue(diagnostics.none { line -> line.contains("transient loss recovered") })
        }
    }

    // CarLink: the replacement can go before it is adopted, when its onLost is not ours yet.
    @Test fun aReplacementLostBeforeItIsAdoptedRestartsSession() {
        val replacement = mock(Network::class.java)
        doReturn(capabilities(NetworkCapabilities.TRANSPORT_WIFI)).`when`(connectivity)
            .getNetworkCapabilities(replacement)
        // Matches while the wait looks at it, gone at the check after it is adopted.
        `when`(connectivity.getLinkProperties(replacement)).thenReturn(properties).thenReturn(null)
        manager().use {
            start(it)
            it.onCarPlayConfirmed() // CarLink
            `when`(connectivity.allNetworks).thenReturn(arrayOf(replacement))
            callback.onLost(network)
            awaitChanges(1)
            assertTrue(diagnostics.none { line -> line.contains("transient loss recovered") })
        }
    }

    // CarLink: a session ended by the driver during the wait is not restarted.
    @Test fun closingDuringTheWaitRestartsNothing() {
        manager().use {
            start(it)
            it.onCarPlayConfirmed() // CarLink
            `when`(connectivity.allNetworks).thenReturn(emptyArray())
            callback.onLost(network)
        }
        Thread.sleep(200)
        assertEquals(0, changes)
    }

    @Test fun refusesAmbiguousWifiNetworksAndInvalidCredentials() {
        val other = mock(Network::class.java)
        `when`(connectivity.allNetworks).thenReturn(arrayOf(network, other))
        doReturn(capabilities(NetworkCapabilities.TRANSPORT_WIFI)).`when`(connectivity).getNetworkCapabilities(other)
        manager().use { assertTrue(assertThrows(IOException::class.java) { start(it) }.message!!.contains("Multiple")) }
        assertThrows(IllegalArgumentException::class.java) { manager("short") }
    }

    @Test fun explicitInterfaceAttachesWithoutWifiTransportOrWifiInfo() {
        // A USB NIC such as eth1 carries the LAN without a Wi-Fi transport and WifiInfo is unusable.
        doReturn(capabilities(NetworkCapabilities.TRANSPORT_ETHERNET)).`when`(connectivity).getNetworkCapabilities(network)
        `when`(wifi.connectionInfo).thenThrow(SecurityException("no Wi-Fi"))
        manager(preferredInterface = iface.name).use {
            val result = start(it)
            assertEquals("192.0.2.10", result.hostAddress!!.hostAddress)
            assertEquals(iface.name, result.interfaceName)
            assertEquals(0, result.channel)
            assertNull(result.accessPointBssid)
            assertEquals(Iap2WirelessSecurity.WPA_WPA2, result.security)
            val line = DiagnosticRedactor.redact(diagnostics.single { it.contains("Existing Wi-Fi attached") })!!
            assertTrue(line.contains("configuredInterface=${iface.name}"))
        }
        verify(wifi, never()).connectionInfo
    }

    @Test fun missingConfiguredInterfaceIsNamedInTheTimeoutFailure() {
        `when`(connectivity.allNetworks).thenReturn(emptyArray())
        manager(preferredInterface = "eth9").use {
            val error = assertThrows(IOException::class.java) { start(it, 1) }
            assertTrue(error.message!!.contains("eth9"))
        }
    }

    private fun manager(password: String = "pocket-password", preferredInterface: String? = null) =
        ExistingWifiManager(context, "Pocket Wi-Fi", password, diagnostics::add, { changes++ }, preferredInterface,
            lostGraceMillis = 60, lostPollMillis = 10) // CarLink: upstream PR #1479

    private fun awaitChanges(expected: Int, timeoutMillis: Long = 2000) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (changes != expected && System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertEquals(expected, changes)
    }

    private fun awaitRecovery(timeoutMillis: Long = 2000) {
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (diagnostics.none { it.contains("transient loss recovered") } &&
            System.currentTimeMillis() < deadline) Thread.sleep(10)
        assertTrue(diagnostics.any { it.contains("transient loss recovered") })
    }

    private fun link(address: String) = LinkProperties().apply {
        interfaceName = iface.name
        setLinkAddresses(listOf(linkAddress(address)))
    }

    @Suppress("DEPRECATION")
    private fun scanned(bssid: String, capabilities: String) = android.net.wifi.ScanResult().also {
        it.BSSID = bssid
        it.capabilities = capabilities
    }

    private fun linkAddress(address: String): LinkAddress = mock(LinkAddress::class.java).also {
        `when`(it.address).thenReturn(InetAddress.getByName(address.substringBefore('/')))
    }

    private fun capabilities(vararg transports: Int): NetworkCapabilities = mock(NetworkCapabilities::class.java).also {
        `when`(it.hasTransport(anyInt())).thenAnswer { call -> call.getArgument<Int>(0) in transports }
    }

    private fun assertNeedsPassword(attempt: () -> Unit): WirelessStartupException {
        val failure = assertThrows(WirelessStartupException::class.java) { attempt() }
        assertEquals(WirelessStartupFailure.HOTSPOT_CONFIGURATION, failure.reason)
        assertFalse(failure.reason.retryable)
        assertEquals(ConnectionFailureCause.EXISTING_WIFI_NEEDS_PASSWORD, failure.knownCause)
        assertTrue(diagnostics.none { it.contains("Existing Wi-Fi attached") })
        return failure
    }

    private fun start(manager: ExistingWifiManager, timeout: Long = 1000): WirelessHotspotInfo {
        val executor = Executors.newSingleThreadExecutor()
        try {
            return executor.submit<WirelessHotspotInfo> { manager.start(timeout) }.get(3, TimeUnit.SECONDS)
        } catch (error: ExecutionException) {
            throw error.cause!!
        } finally {
            executor.shutdownNow()
        }
    }
}
