package com.shilapi.xcertplay.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Looper
import com.shilapi.xcertplay.orchestration.ConnectionFailureCause
import com.shilapi.xcertplay.orchestration.ManualHotspotValidation
import com.shilapi.xcertplay.transport.Iap2WirelessSecurity
import java.io.IOException
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

/** Attaches to an existing station network. Never creates an AP, joins Wi-Fi or changes routing. */
class ExistingWifiManager(
    context: Context,
    private val ssid: String,
    private val passphrase: String,
    private val onDiagnostic: (String) -> Unit = {},
    private val onNetworkChanged: () -> Unit = {},
    private val preferredInterface: String? = null,
    private val lostGraceMillis: Long = LOST_GRACE_MILLIS, // CarLink: upstream PR #1479
    private val lostPollMillis: Long = LOST_POLL_MILLIS, // CarLink: upstream PR #1479
) : WirelessHotspotManager {
    companion object { // CarLink: upstream PR #1479
        /** How long a lost network may come back on the same link before the session restarts. */
        const val LOST_GRACE_MILLIS = 3_000L
        /** Poll interval while waiting for the lost network to come back. */
        const val LOST_POLL_MILLIS = 200L
    }
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        ?: throw IllegalStateException("ConnectivityManager is unavailable")
    private val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        ?: throw IllegalStateException("WifiManager is unavailable")
    private val lock = Any()
    private val invalidated = AtomicBoolean()
    private val lossGracePending = AtomicBoolean() // CarLink: upstream PR #1479
    @Volatile private var confirmed = false // CarLink: CarPlay's picture is up on this network
    @Volatile private var closed = false
    @Volatile private var selected: Network? = null
    @Volatile private var host: InetAddress? = null
    @Volatile private var hosts: List<InetAddress> = emptyList()
    private var interfaceIndex = 0
    @Volatile private var interfaceName: String? = null
    @Volatile private var matchByInterfaceOnly = false // CarLink: upstream PR #1479
    private var callbackRegistered = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) {
            if (network != selected) return // CarLink: upstream PR #1479
            if (confirmed) onSelectedNetworkLost(network) else invalidate("network lost") // CarLink: no wait while connecting
        }

        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
            // With an explicit interface the platform network may be discovered only after
            // attaching, so track the interface name until a network is selected.
            val tracked = network == selected ||
                (selected == null && properties.interfaceName == interfaceName)
            if (tracked && !sameLink(properties)) invalidate("interface or address changed")
        }
    }

    init {
        require(ManualHotspotValidation.error(ssid, passphrase) == null) {
            "Invalid existing Wi-Fi credentials"
        }
    }

    override fun start(timeoutMillis: Long): WirelessHotspotInfo {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "ExistingWifiManager.start must not run on the main thread"
        }
        require(timeoutMillis > 0) { "timeoutMillis must be positive" }
        check(selected == null) { "ExistingWifiManager has already started" }
        if (passphrase.isEmpty()) throw needsPassword("No Existing Wi-Fi password is saved")
        val started = System.nanoTime()
        // An explicit interface covers units whose station LAN runs on an interface Android never
        // reports as Wi-Fi, such as a USB NIC presenting itself as eth1 (#573 family). The SSID and
        // security checks below read WifiInfo, which such an interface cannot provide.
        val configured = preferredInterface?.trim()?.takeIf { it.isNotEmpty() }
        while (!closed) {
            // INTERNET/VALIDATED and the default route do not identify the CarPlay LAN.
            val network: Network? = if (configured != null) {
                connectivity.allNetworks.firstOrNull {
                    connectivity.getLinkProperties(it)?.interfaceName == configured
                }
            } else {
                val networks = connectivity.allNetworks.filter { candidate ->
                    connectivity.getNetworkCapabilities(candidate)?.let {
                        it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                            !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    } == true
                }
                if (networks.size > 1) {
                    throw IOException("Multiple Wi-Fi networks are active; keep one existing Wi-Fi connection")
                }
                networks.singleOrNull()
            }
            val properties = network?.let(connectivity::getLinkProperties)
            val name = properties?.interfaceName ?: configured
            val iface = name?.let { runCatching { NetworkInterface.getByName(it) }.getOrNull() }
            val linkAddresses: List<InetAddress> = when {
                properties != null -> properties.linkAddresses.map { it.address }
                iface != null -> Collections.list(iface.inetAddresses)
                else -> emptyList()
            }
            val address = if (iface == null) null else wirelessHostAddress(linkAddresses, iface.index)
            if (iface != null && name != null && address != null) {
                val addresses = existingWifiHostAddresses(linkAddresses, iface.index)
                var frequency: Int? = null
                var channel = 0
                var apBssid: ByteArray? = null
                var networkNameReadable = false
                var observedSecurity = "unread"
                var iap2Security = Iap2WirelessSecurity.WPA_WPA2
                if (configured == null) {
                    val capabilities = connectivity.getNetworkCapabilities(network)
                    val networkInfo = if (Build.VERSION.SDK_INT >= 31) capabilities?.transportInfo as? WifiInfo else null
                    // On-demand capabilities can redact SSID/BSSID even when the legacy station
                    // snapshot can supply them. A non-null redacted object must not hide that input.
                    @Suppress("DEPRECATION")
                    val stationInfo = try { wifi.connectionInfo } catch (_: SecurityException) { null }
                    val info = listOfNotNull(networkInfo, stationInfo).firstOrNull { readableSsid(it) != null }
                        ?: networkInfo ?: stationInfo
                    val liveSsid = readableSsid(info)
                    networkNameReadable = liveSsid != null
                    if (liveSsid != null && liveSsid != ssid) {
                        throw IOException("Configured Wi-Fi does not match the connected network; check Wi-Fi settings and saved details")
                    }
                    frequency = info?.frequency?.takeIf { it > 0 }
                    channel = frequency?.let(::wifiFrequencyMhzToChannel) ?: 0
                    apBssid = accessPointAddress(info?.bssid)
                    if (Build.VERSION.SDK_INT >= 31 && info != null) {
                        val type = info.currentSecurityType
                        observedSecurity = when (type) {
                            WifiInfo.SECURITY_TYPE_OPEN -> throw needsPassword("Existing Wi-Fi is open")
                            WifiInfo.SECURITY_TYPE_PSK -> "PSK"
                            WifiInfo.SECURITY_TYPE_SAE -> "SAE"
                            WifiInfo.SECURITY_TYPE_UNKNOWN -> "UNKNOWN"
                            else -> throw IOException("Existing Wi-Fi uses an unsupported security type ($type); use a WPA2 or WPA3 personal network")
                        }
                        // CarLink: a WPA3-only router is not WPA2 for the iPhone; every other one is.
                        val offered = joinedCapabilities(info.bssid) ?: "[RSN-SAE-CCMP]".takeIf { (frequency ?: 0) >= FIRST_6_GHZ }
                        if (offered == null && type == WifiInfo.SECURITY_TYPE_SAE) observedSecurity += "(not scanned)"
                        iap2Security = existingWifiIap2Security(type, offered)
                    }
                }
                synchronized(lock) {
                    check(!closed) { "ExistingWifiManager is closed" }
                    selected = network
                    host = address
                    hosts = addresses
                    interfaceIndex = iface.index
                    interfaceName = name
                    matchByInterfaceOnly = configured != null // CarLink: upstream PR #1479
                    // With an explicit interface the network may lack the Wi-Fi transport (or not be
                    // visible at all), so the request drops the transport and matches by name.
                    val request = requestWithoutDefaultCapabilities()
                    if (configured == null) request.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    connectivity.registerNetworkCallback(
                        request.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(), callback)
                    callbackRegistered = true
                }
                // Close the gap between reading the link and registering the callback. With an
                // explicit interface that the platform does not expose as a Network there is no
                // LinkProperties to compare, so only the invalidation flag is checked.
                val current = if (network == null) null else connectivity.getLinkProperties(network)
                if ((current != null && !sameLink(current)) || invalidated.get()) {
                    throw IOException("Existing Wi-Fi changed during startup; connect again")
                }
                onDiagnostic("Existing Wi-Fi attached iface=$name host=${address.hostAddress} " +
                    "networkNameReadable=$networkNameReadable channel=$channel security=$observedSecurity " +
                    "receiverIdentity=saved" + if (configured != null) " configuredInterface=$configured" else "")
                return WirelessHotspotInfo(ssid, passphrase, iap2Security, channel, frequency,
                    // The router's BSSID is not this receiver's AirPlay device identity.
                    null, name, address, when {
                        frequency == null -> "Auto"
                        frequency < 2500 -> "2.4 GHz"
                        frequency < 5955 -> "5 GHz"
                        else -> "6 GHz"
                    }, WirelessHotspotBackend.EXISTING_WIFI, hostAddresses = addresses, accessPointBssid = apBssid)
            }
            if ((System.nanoTime() - started) / 1_000_000 >= timeoutMillis) {
                val interfaceMissing = configured != null &&
                    runCatching { NetworkInterface.getByName(configured) }.getOrNull() == null
                throw IOException(
                    if (interfaceMissing) {
                        "Existing Wi-Fi interface $configured was not found; check the interface setting"
                    } else {
                        "Existing Wi-Fi is not connected or has no usable address. Connect both devices to the same Wi-Fi in system settings"
                    },
                )
            }
            Thread.sleep(200)
        }
        throw IOException("Existing Wi-Fi attachment was cancelled")
    }

    private fun sameLink(properties: LinkProperties): Boolean =
        properties.interfaceName == interfaceName && properties.linkAddresses.any { it.address == host } &&
            existingWifiHostAddresses(properties.linkAddresses.map { it.address }, interfaceIndex).toSet() == hosts.toSet()

    // An iPhone told to use an open network never opens the AirPlay connection, while the same router
    // with WPA2 connects within seconds (#1232), so retrying cannot help.
    private fun needsPassword(detail: String) = WirelessStartupException(
        WirelessStartupFailure.HOTSPOT_CONFIGURATION,
        "$detail; iPhones start wireless CarPlay only on a network with a password",
        ConnectionFailureCause.EXISTING_WIFI_NEEDS_PASSWORD,
    )

    private fun readableSsid(info: WifiInfo?): String? = info?.ssid?.removeSurrounding("\"")
        ?.takeUnless { it == WifiManager.UNKNOWN_SSID || it.isEmpty() }

    // CarLink: what the joined access point offers, from the last scan; null when it is not there or may not be read.
    @Suppress("DEPRECATION")
    private fun joinedCapabilities(bssid: String?): String? = try {
        wifi.scanResults.firstOrNull { it.BSSID.equals(bssid, ignoreCase = true) }?.capabilities
    } catch (_: SecurityException) {
        null
    }

    private fun accessPointAddress(text: String?): ByteArray? {
        if (text == null || !text.matches(Regex("(?i)[0-9a-f]{2}(:[0-9a-f]{2}){5}"))) return null
        val bytes = text.split(':').map { it.toInt(16).toByte() }.toByteArray()
        if (bytes.all { it == 0.toByte() } || bytes[0].toInt() and 1 != 0 ||
            text.equals("02:00:00:00:00:00", ignoreCase = true)) return null
        return bytes
    }

    /**
     * CarLink: upstream PR #1479, with two changes marked below. A lost network is not always a dead LAN. A portable
     * hotspot, USB-shared or wired network can drop and recreate its [Network] object transiently while
     * the iPhone never leaves the LAN and the head unit keeps the same address,
     * so restarting the session on the first loss turns a sub-second blip into
     * a visible CarPlay drop and a reconnect loop. Wait out a short grace period
     * and re-check: when the same link (interface, host address and address set)
     * is back, adopt the replacement network and keep the session; only a loss
     * that outlasts the grace restarts it.
     */
    private fun onSelectedNetworkLost(lost: Network) {
        if (closed || invalidated.get() || !lossGracePending.compareAndSet(false, true)) return
        Thread({
            val replacement = awaitEquivalentLink(lost)
            // CarLink: cleared before the replacement is adopted, so its own loss starts a new wait.
            lossGracePending.set(false)
            if (replacement == null) {
                invalidate("network lost")
                return@Thread
            }
            selected = replacement
            // CarLink: lost again before it was adopted, so onLost did not know it yet.
            if (!isEquivalentLink(replacement)) {
                onSelectedNetworkLost(replacement)
                return@Thread
            }
            onDiagnostic("Existing Wi-Fi transient loss recovered iface=$interfaceName; same link returned, session kept")
        }, "diplay-existing-wifi-loss-grace").apply { isDaemon = true; start() }
    }

    /**
     * CarLink: the network that replaces [lost] on the same link, or null after the grace. [lost] itself never counts:
     * Android can still list it right after onLost, and no second loss would follow. A network that comes back
     * is always a new one.
     */
    private fun awaitEquivalentLink(lost: Network): Network? {
        val deadlineNs = System.nanoTime() + lostGraceMillis * 1_000_000L
        while (!closed && !invalidated.get()) {
            val networks = runCatching { connectivity.allNetworks }.getOrNull().orEmpty()
            networks.firstOrNull { it != lost && isEquivalentLink(it) }?.let { return it }
            if (System.nanoTime() >= deadlineNs) return null
            Thread.sleep(lostPollMillis)
        }
        return null
    }

    /** CarLink: upstream PR #1479: a live network on the same transport whose link matches the attached one. */
    private fun isEquivalentLink(network: Network): Boolean = runCatching {
        val capabilities = connectivity.getNetworkCapabilities(network) ?: return false
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        if (!matchByInterfaceOnly && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return false
        connectivity.getLinkProperties(network)?.let(::sameLink) == true
    }.getOrDefault(false)

    private fun invalidate(reason: String) {
        if (!closed && invalidated.compareAndSet(false, true)) {
            onDiagnostic("Existing Wi-Fi $reason; restarting wireless session")
            onNetworkChanged()
        }
    }

    // CarLink
    override fun onCarPlayConfirmed() { confirmed = true }

    override fun connectionDiagnosticSnapshot(): String =
        "existingWifiLink=${if (closed || invalidated.get()) "lost" else "attached"}"

    override fun close() {
        synchronized(lock) {
            closed = true
            if (callbackRegistered) {
                connectivity.unregisterNetworkCallback(callback)
                callbackRegistered = false
            }
        }
    }

    // NetworkRequest.Builder.clearCapabilities needs API 30; before that, drop the defaults one by one.
    private fun requestWithoutDefaultCapabilities(): NetworkRequest.Builder =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            NetworkRequest.Builder().clearCapabilities()
        } else {
            NetworkRequest.Builder()
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_TRUSTED)
        }
}

// CarLink
private const val FIRST_6_GHZ = 5925

// CarLink: Android reports SAE both on WPA3-only and on WPA2/WPA3 routers; the router's scan entry tells them apart.
// An iPhone told "WPA3 transition" about a WPA2/WPA3 router never opened the AirPlay connection, told "WPA2" it did in
// 1.3 s (Tbox Ambient, 2026-12-23); told "WPA2" about a WPA3 one it left (Tab S9). Not scanned: WPA2, as routers
// that offer both are far more common; 6 GHz has no WPA2, so there it needs no scan.
fun existingWifiIap2Security(currentSecurityType: Int, capabilities: String?): Iap2WirelessSecurity =
    if (currentSecurityType == WifiInfo.SECURITY_TYPE_SAE && capabilities != null && "PSK" !in capabilities) {
        Iap2WirelessSecurity.WPA3_TRANSITION
    } else {
        Iap2WirelessSecurity.WPA_WPA2
    }
