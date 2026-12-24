package com.carlink.core.connection

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import androidx.core.location.LocationManagerCompat
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.WifiDetails
import com.carlink.core.settings.WifiEnvironment
import com.carlink.core.settings.WirelessPath
import com.carlink.core.settings.isValid

/**
 * The checks both engines need before a session, done by CarLink so the driver gets a one-tap fix
 * on Home instead of an engine failing later or a system dialog over the projection
 * (DP F3/F16, DA§10.8, DA§11.2). Engine-specific checks (CarPlay authentication, VPN consent)
 * live with each engine. Reads only; never opens anything.
 */
object DevicePreflight {
    /** What the checks read, so they can be tested without a device. */
    data class Facts(
        val bluetoothOn: Boolean,
        /** Null when unknown (no permission to read bonds). */
        val phoneBonded: Boolean?,
        val wifiOn: Boolean,
        val locationOn: Boolean,
        val missingPermissions: List<String>,
        val canDrawOverlays: Boolean,
        /** Android 16+ reported this phone's Bluetooth key missing (detect/PairingLoss). */
        val pairingLost: Boolean = false,
    )

    /**
     * [bluetoothViaModule]: wireless Android Auto goes through the stereo's own Bluetooth module
     * (DeviceEnvironment.moduleRoute), so Android's Bluetooth switch and bonds do not matter.
     */
    /**
     * [request] on [path] runs over this screen's Wi-Fi client (#167): Wi-Fi Direct, the head unit
     * server and the Same Wi-Fi. Not the car hotspot (#32), nor CarPlay's Same Wi-Fi over Ethernet ([sameWifiWired], #87).
     */
    fun needsWifiClient(request: SessionRequest, path: WirelessPath?, sameWifiWired: Boolean): Boolean = when (path) {
        WirelessPath.WIFI_DIRECT, WirelessPath.HEADUNIT_SERVER -> true
        WirelessPath.SAME_WIFI -> !(request.engine == Engine.CARPLAY && sameWifiWired)
        WirelessPath.CAR_HOTSPOT, null -> false
    }

    fun check(request: SessionRequest, path: WirelessPath?, facts: Facts, settings: UnifiedSettings, wifi: WifiEnvironment,
              bluetoothViaModule: Boolean = false): List<Problem> =
        buildList {
            // A cable needs none of the radio permissions (the setup's "Use a cable instead" must work with them denied).
            if (facts.missingPermissions.isNotEmpty() && request.transport == Transport.WIRELESS) add(Problem.PERMISSIONS)
            // No overlay check: a session always starts with CarLink in front (Connect, Home, the
            // USB router), and without the permission only the floating switcher degrades to its
            // in-app prompt. Blocking here stopped phones whose OEM hides the setting (issue #2).
            if (request.transport != Transport.WIRELESS) return@buildList
            // The head unit server needs only this screen's Wi-Fi: no Bluetooth, and no network
            // names to read, so Location does not matter either (#70).
            if (path == WirelessPath.HEADUNIT_SERVER) {
                if (!facts.wifiOn) add(Problem.WIFI_OFF)
                return@buildList
            }
            if (bluetoothViaModule) Unit
            else if (!facts.bluetoothOn) add(Problem.BLUETOOTH_OFF)
            else if (request.phoneAddress != null && facts.phoneBonded == false) add(Problem.PHONE_NOT_PAIRED)
            else if (request.phoneAddress != null && facts.pairingLost) add(Problem.PAIRING_LOST)
            // Wi-Fi Direct and the same Wi-Fi need the radio; DiAuto aborts its P2P path silently
            // when it is off (DA§10.8). Not the car hotspot: many stereos turn the Wi-Fi client
            // off while their hotspot is on, and CAR_HOTSPOT_OFF covers the hotspot (#32).
            // CarPlay's Same Wi-Fi over Ethernet (#87): this screen's Wi-Fi and the joined name do not matter;
            // CarPlayPreflight checks the wired link.
            val wired = path == WirelessPath.SAME_WIFI && request.engine == Engine.CARPLAY && settings.sameWifiWired
            if (!facts.wifiOn && path != WirelessPath.CAR_HOTSPOT && !wired) add(Problem.WIFI_OFF)
            // Android hides SSIDs/BSSIDs and P2P details with the Location switch off (DA§10.8).
            if (!facts.locationOn && !wired) add(Problem.LOCATION_OFF)
            when (path) {
                WirelessPath.SAME_WIFI -> if (!wired) {
                    val problem = sameWifi(com.carlink.core.settings.SameWifiNetworks.pick(settings, wifi.joinedSsid), wifi, facts)
                    if (problem != null) add(problem)
                    // Only when it is certain: in doubt the start goes ahead, and a failure names it (possibleOwnHotspot).
                    else if (PhoneHotspot.sign(request.engine, request.phoneName, wifi) == PhoneHotspot.Sign.CERTAIN) add(Problem.SAME_WIFI_PHONE_HOTSPOT)
                }
                WirelessPath.CAR_HOTSPOT -> when {
                    wifi.carHotspotOn == false -> add(Problem.CAR_HOTSPOT_OFF)
                    !WirelessPolicy.hotspotUsable(settings, wifi) -> add(Problem.CAR_HOTSPOT_DETAILS)
                }
                WirelessPath.WIFI_DIRECT, WirelessPath.HEADUNIT_SERVER, null -> Unit
            }
        }

    /**
     * Same Wi-Fi, said precisely: the saved details are missing (no network, or no password for a
     * secured one), or this device is not on the saved network. With Wi-Fi or Location off, or
     * Location not allowed, Android hides the joined network's name; that problem is named on its
     * own, so nothing is added for the name then (it read as "add your password" before).
     * Android 11 and older never say whether the joined network is open: the driver's own "no password" counts then.
     */
    private fun sameWifi(saved: WifiDetails, wifi: WifiEnvironment, facts: Facts): Problem? = when {
        !saved.isValid() || (saved.password.isEmpty() && !(wifi.joinedOpen ?: (saved.security == WifiDetails.OPEN))) -> Problem.SAME_WIFI_DETAILS
        !facts.wifiOn || !facts.locationOn || facts.missingPermissions.isNotEmpty() -> null
        // Exact: both engines hand the saved name to the phone (saving aligns it, WifiDetails.matchedTo).
        wifi.joinedSsid != saved.ssid -> Problem.SAME_WIFI_NOT_JOINED
        else -> null
    }

    @SuppressLint("MissingPermission") // bondedDevices is only read with BLUETOOTH_CONNECT granted.
    fun facts(context: Context, phoneAddress: String?): Facts {
        val app = context.applicationContext
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
        val canReadBonds = Build.VERSION.SDK_INT < 31 ||
            app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        val bonded = if (phoneAddress == null || adapter == null || !canReadBonds) null else runCatching {
            adapter.bondedDevices.any { it.address.equals(phoneAddress, ignoreCase = true) }
        }.getOrNull()
        val location = app.getSystemService(LocationManager::class.java)
        return Facts(
            bluetoothOn = adapter?.isEnabled == true,
            phoneBonded = bonded,
            wifiOn = app.getSystemService(WifiManager::class.java)?.isWifiEnabled == true,
            locationOn = location != null && LocationManagerCompat.isLocationEnabled(location),
            missingPermissions = requiredPermissions().filter { app.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED },
            canDrawOverlays = Build.VERSION.SDK_INT < 29 || Settings.canDrawOverlays(app),
            pairingLost = phoneAddress != null && com.carlink.core.detect.PairingLoss.has(app, phoneAddress),
        )
    }

    /** Whether [phoneAddress] is paired with this screen's own Bluetooth; null when that cannot be read, as with Bluetooth off. */
    fun pairedHere(context: Context, phoneAddress: String): Boolean? {
        if (context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled != true) return null
        return facts(context, phoneAddress).phoneBonded
    }

    /**
     * Runtime permissions a wireless session needs to find and link the phone; only these block one.
     * Microphone and notifications are [laterPermissions]: both engines start without them (the
     * foreground-service microphone type is added only when it is granted).
     */
    fun requiredPermissions(sdk: Int = Build.VERSION.SDK_INT): List<String> = buildList {
        if (sdk >= 31) {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_SCAN)
        }
        if (sdk >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        // Android 17 drops local-network traffic without it; wireless Android Auto is local traffic too (#38).
        if (sdk >= 37) add(CarPlayPreflight.ACCESS_LOCAL_NETWORK)
    }

    /** Permissions that make a session better but never block it: the microphone (Siri, Assistant, calls) and notifications. */
    fun laterPermissions(sdk: Int = Build.VERSION.SDK_INT): List<String> = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (sdk >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }
}
