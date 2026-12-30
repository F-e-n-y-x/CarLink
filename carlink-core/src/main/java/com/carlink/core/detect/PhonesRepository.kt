package com.carlink.core.detect

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.carlink.core.core.PhoneKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A phone paired with the car, as Home lists it (DESIGN_SPEC §4.3). */
data class PairedPhone(
    val address: String,
    val name: String,
    val kind: PhoneKind,
    /** Its Bluetooth is connected to the car right now (hands-free or media). */
    val connected: Boolean,
    /** "iPhone 12 mini · iOS 26.5.2", learned from a CarPlay session; null until one ran. */
    val detail: String? = null,
    /** What the phone itself clearly shows it is ([KindEvidence.looksLike]), whatever type is set; null when unclear. */
    val looksLike: PhoneKind? = null,
)

/** Whether CarLink can list phones at all. */
enum class BluetoothAvailability { READY, OFF, NO_PERMISSION, UNSUPPORTED }

/**
 * Bonded phones with their kind and presence, refreshed on Bluetooth broadcasts while
 * [start]ed. Main process only.
 *
 * On a stereo whose Bluetooth is an external module ([viaModule]), phones pair with the module,
 * not with Android, so the list also holds every phone CarLink knows ([KnownPhones]) and is
 * available with Android's Bluetooth off.
 */
class PhonesRepository(
    context: Context,
    private val viaModule: (com.carlink.core.core.Engine, String?) -> Boolean =
        { engine, phone -> com.carlink.core.connection.DeviceEnvironment.moduleCarriesBluetooth(context, engine, phone) },
) {
    private val app = context.applicationContext
    private val knownPhones = KnownPhones(app)
    private val paths = com.carlink.core.connection.PathMemory(app)
    private val bluetoothRoutes = com.carlink.core.connection.BluetoothRouteMemory(app)
    private val adapter: BluetoothAdapter? = app.getSystemService(BluetoothManager::class.java)?.adapter

    private val _phones = MutableStateFlow<List<PairedPhone>>(emptyList())
    val phones: StateFlow<List<PairedPhone>> = _phones.asStateFlow()

    private val _availability = MutableStateFlow(BluetoothAvailability.READY)
    val availability: StateFlow<BluetoothAvailability> = _availability.asStateFlow()

    private val connected = mutableSetOf<String>()
    private val proxies = mutableMapOf<Int, BluetoothProfile>()
    private var started = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> address(intent)?.let { connected += KnownPhones.normalize(it) }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> address(intent)?.let { connected -= KnownPhones.normalize(it) }
                BluetoothAdapter.ACTION_STATE_CHANGED -> if (adapter?.isEnabled == true) queryConnected() else connected.clear()
            }
            refresh()
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            proxies[profile] = proxy
            queryConnected()
            refresh()
        }

        override fun onServiceDisconnected(profile: Int) {
            proxies.remove(profile)
        }
    }

    fun start() {
        if (started) return
        started = true
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            // Fresh service records (an SDP answer): the types are decided again with them.
            addAction(BluetoothDevice.ACTION_UUID)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        if (hasPermission()) {
            runCatching {
                adapter?.getProfileProxy(app, profileListener, BluetoothProfile.HEADSET)
                adapter?.getProfileProxy(app, profileListener, BluetoothProfile.A2DP)
            }
        }
        refresh()
    }

    fun stop() {
        if (!started) return
        started = false
        runCatching { app.unregisterReceiver(receiver) }
        // closeProfileProxy can call onServiceDisconnected straight away, which removes from
        // proxies; closing a copy keeps that from throwing ConcurrentModificationException.
        val open = proxies.toMap()
        proxies.clear()
        open.forEach { (profile, proxy) -> runCatching { adapter?.closeProfileProxy(profile, proxy) } }
    }

    /**
     * The driver forgot this phone: CarLink drops its type, name and connection history and asks
     * Android to unpair it (hidden `removeBond`, allowed on most head units). Returns whether
     * Android's pairing is gone (true when there was none).
     */
    @SuppressLint("MissingPermission")
    fun forget(address: String): Boolean {
        knownPhones.forget(address)
        paths.forget(address)
        bluetoothRoutes.forget(address)
        val device = runCatching { adapter?.getRemoteDevice(address) }.getOrNull()
        val bonded = hasPermission() && device != null &&
            runCatching { device.bondState == BluetoothDevice.BOND_BONDED }.getOrDefault(false)
        val unpaired = !bonded || runCatching {
            BluetoothDevice::class.java.getMethod("removeBond").invoke(device) as? Boolean == true
        }.getOrDefault(false)
        refresh()
        return unpaired
    }

    /** The driver chose this phone's type (the phones list, a failure's fix, Setup's question): it stays until they change it. */
    fun setKind(address: String, kind: PhoneKind) {
        knownPhones.remember(address, kind, FactSource.DRIVER)
        refresh()
    }

    /**
     * Setup's "I use an iPhone / Android phone", for a paired phone that shows no evidence yet. Only an
     * assumption: its services, its name or a session replace it (a Galaxy paired in an iPhone setup
     * stayed an iPhone for good, 2026-12-23).
     */
    fun assumeKind(address: String, kind: PhoneKind) {
        knownPhones.remember(address, kind, FactSource.ASSUMED)
        refresh()
    }

    /** The last decision logged per phone, so a refresh logs only what changed. */
    private val logged = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun logDecision(address: String, decision: KindEvidence.Decision) {
        val line = decision.describe()
        if (logged.put(address, line) != line) com.carlink.core.diagnostics.EventLog.add("CarLink", "paired phone type: $line")
    }

    @SuppressLint("MissingPermission") // hasPermission() checked first.
    fun refresh() {
        _availability.value = when {
            adapter == null -> BluetoothAvailability.UNSUPPORTED
            !hasPermission() -> BluetoothAvailability.NO_PERMISSION
            !adapter.isEnabled -> BluetoothAvailability.OFF
            else -> BluetoothAvailability.READY
        }
        val module = runCatching { com.carlink.core.core.Engine.entries.any { viaModule(it, null) } }.getOrDefault(false)
        val androidReady = _availability.value == BluetoothAvailability.READY
        if (module) _availability.value = BluetoothAvailability.READY
        if (!androidReady && !module) {
            _phones.value = sessionPhones(emptySet())
            return
        }
        val bonded = if (androidReady) runCatching { adapter!!.bondedDevices }.getOrNull().orEmpty() else emptySet()
        val listed = bonded
            .filter { device -> isPhone(device) }
            .map { device ->
                val address = KnownPhones.normalize(device.address)
                val info = PhoneClassifier.BluetoothDeviceInfo(
                    address = address,
                    name = runCatching { device.name }.getOrNull(),
                    uuids = runCatching { device.uuids?.map { it.uuid }?.toSet() }.getOrNull().orEmpty(),
                    majorClass = runCatching { device.bluetoothClass?.majorDeviceClass }.getOrNull(),
                )
                // Before learning from it, so the log shows what the new evidence met.
                val decision = PhoneClassifier.decideBluetooth(info, knownPhones.kindFactOf(address))
                logDecision(address, decision)
                knownPhones.rememberName(address, info.name)
                knownPhones.learn(address, PhoneFacts.fromBluetooth(info.name, info.uuids))
                val btName = knownPhones.label(address, info.name?.takeIf { it.isNotBlank() }) ?: knownPhones.nameOf(address)
                PairedPhone(
                    address = address,
                    name = btName ?: address,
                    kind = decision.kind,
                    connected = address in connected,
                    detail = knownPhones.factsOf(address).detail(),
                    looksLike = KindEvidence.looksLike(info.name, info.uuids),
                )
            }
        val have = listed.map { it.address }.toSet()
        val extra = (if (module) modulePhones(have) else emptyList()).let { m -> m + sessionPhones(have + m.map { it.address }) }
        _phones.value = distinguishSameNames(listed + extra)
            .sortedWith(compareByDescending<PairedPhone> { it.connected }.thenBy { it.name.lowercase() })
    }

    /**
     * Phones CarLink knows that Android's paired list lacks (they paired with the stereo's module):
     * only those that connected wirelessly here before, or the last phone. Every phone ever seen
     * listed stale entries with the same name ("iPhone" twice, one that could not connect).
     */
    private fun modulePhones(listed: Set<String>): List<PairedPhone> = knownPhones.all()
        .filterKeys { it !in listed }
        // The other engine may be on Android's Bluetooth, which only reaches paired phones (#18).
        .filter { (address, kind) -> kind.engine?.let { viaModule(it, address) } == true }
        .filter { (address, kind) ->
            address.equals(com.carlink.core.connection.DeviceEnvironment.lastPhoneAddress(app), ignoreCase = true) ||
                kind.engine?.let { paths.wasWireless(it, address) } == true
        }
        .map { (address, kind) ->
            PairedPhone(address, knownPhones.nameOf(address) ?: PhoneIdentity.unnamed(kind),
                kind, connected = false, detail = knownPhones.factsOf(address).detail())
        }

    /**
     * Phones that ran a session here (whoever chose their type since) but are not in Android's paired
     * list: a wired iPhone with Bluetooth off or unbonded. Same address as a bonded phone = that entry, no duplicate.
     */
    private fun sessionPhones(listed: Set<String>): List<PairedPhone> {
        val last = com.carlink.core.connection.DeviceEnvironment.lastPhoneAddress(app)
        return knownPhones.allFacts()
            .filter { (address, f) -> address !in listed && !address.startsWith("USB:") && f.session != null }
            .map { (address, f) ->
                val kind = f.kind?.value ?: f.session!!
                val wireless = setOf(kind, f.session!!).any { k -> k.engine?.let { paths.wasWireless(it, address) } == true }
                val detail = listOfNotNull(f.detail(), if (!wireless) "USB" else null,
                    if (address.equals(last, ignoreCase = true)) app.getString(com.carlink.core.R.string.carlink_core_last_used) else null).joinToString(" · ").ifEmpty { null }
                PairedPhone(address, knownPhones.nameOf(address) ?: f.name?.value ?: f.modelLabel() ?: PhoneIdentity.unnamed(kind),
                    kind, connected = false, detail = detail)
            }
    }

    companion object {
        /** Phones sharing a name ("iPhone") get the end of their address, so the driver can tell them apart. */
        fun distinguishSameNames(phones: List<PairedPhone>): List<PairedPhone> {
            val counts = phones.groupingBy { it.name.trim().lowercase() }.eachCount()
            return phones.map { phone ->
                if ((counts[phone.name.trim().lowercase()] ?: 0) < 2) phone
                else phone.copy(name = "${phone.name}${sameNameSuffix(phone.address)}")
            }
        }

        private fun sameNameSuffix(address: String) = " · …${address.takeLast(5)}"

        /** [phone]'s name without the address ending [distinguishSameNames] added ("iPhone · …FA:43" → "iPhone"). */
        fun baseName(phone: PairedPhone): String = phone.name.removeSuffix(sameNameSuffix(phone.address))

        /**
         * Whether [phone] is the one a session for [address] and [name] on [engine] runs.
         *
         * A wireless session knows its phone's Bluetooth address: only that phone matches, so two
         * phones of the same name are told apart. A cable session has no address, so its name decides
         * (the session knows the phone's own name, never the address ending the list adds), and only a
         * phone of the session's kind matches. When two listed phones of that kind share the name, both
         * count as the running one: a cable session cannot tell which is on the cable, and treating the
         * plugged-in phone as another phone would end the working cable session for a wireless one.
         */
        fun isSessionPhone(phone: PairedPhone, address: String?, name: String?, engine: com.carlink.core.core.Engine?): Boolean {
            if (address != null) return phone.address.equals(address, ignoreCase = true)
            if (name.isNullOrBlank()) return false
            if (engine != null && phone.kind.engine != null && phone.kind.engine != engine) return false
            return phone.name == name || baseName(phone) == name
        }

        /** [isSessionPhone] for the session [link] shows. */
        fun isSessionPhone(phone: PairedPhone, link: com.carlink.core.core.LinkState): Boolean =
            isSessionPhone(phone, link.phoneAddress, link.phoneName, link.engine)

        /**
         * [isSessionPhone], but only when it is certain: the session's address matches, or [phone]
         * is the only one of [phones] that matches by name. Use it before a heavy step such as
         * ending the session; with two same-named phones and a cable session it is false for both.
         */
        fun isCertainlySessionPhone(
            phone: PairedPhone, phones: List<PairedPhone>, address: String?, name: String?, engine: com.carlink.core.core.Engine?,
        ): Boolean {
            if (!isSessionPhone(phone, address, name, engine)) return false
            if (address != null) return true
            return phones.count { isSessionPhone(it, address, name, engine) } == 1
        }

        /** [isCertainlySessionPhone] for the session [link] shows. */
        fun isCertainlySessionPhone(phone: PairedPhone, phones: List<PairedPhone>, link: com.carlink.core.core.LinkState): Boolean =
            isCertainlySessionPhone(phone, phones, link.phoneAddress, link.phoneName, link.engine)
    }

    @SuppressLint("MissingPermission")
    private fun queryConnected() {
        if (!hasPermission()) return
        proxies.values.forEach { proxy ->
            runCatching { proxy.connectedDevices }.getOrNull()?.forEach { connected += KnownPhones.normalize(it.address) }
        }
    }

    @SuppressLint("MissingPermission")
    private fun isPhone(device: BluetoothDevice): Boolean {
        // A Bluetooth Low Energy-only device (a car's "CAR-BT BLE" key, a tag) has no hands-free or
        // RFCOMM: it was listed and woken as the Android phone (issue #18).
        if (runCatching { device.type }.getOrNull() == BluetoothDevice.DEVICE_TYPE_LE) return false
        val major = runCatching { device.bluetoothClass?.majorDeviceClass }.getOrNull()
        return major == null || major == BluetoothClass.Device.Major.PHONE || major == BluetoothClass.Device.Major.UNCATEGORIZED
    }

    private fun hasPermission() = Build.VERSION.SDK_INT < 31 ||
        app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun address(intent: Intent): String? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)?.address
        else @Suppress("DEPRECATION") intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)?.address
    }.getOrNull()
}
