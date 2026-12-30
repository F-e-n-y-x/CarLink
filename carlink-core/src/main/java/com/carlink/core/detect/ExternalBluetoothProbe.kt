package com.carlink.core.detect

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.andrerinas.openheadunit.aap.ExternalBtPolicy
import com.carlink.core.core.PhoneKind
import com.carlink.core.diagnostics.EventLog
import java.io.File
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * What [ExternalBluetoothProbe] concluded about this head unit's Bluetooth
 * (design/EXTERNAL_BLUETOOTH.md says which future port each one points to).
 */
enum class StereoBluetooth {
    /** No sign of an external module: Android's Bluetooth is the one the phone pairs with. */
    NONE,

    /** A ZLink-type module daemon (`gocsdk_zj`) answers on 127.0.0.1:3152 (upstream's ZBT route). */
    ZLINK_DAEMON,

    /**
     * ZLink-type markers, nothing on 3152, but the ZJ daemon's `/dev/socket/zj_bt_socket` accepts a
     * connect (Unisoc UIS7862 units; upstream's ZJ socket route, open-headunit PR #1168).
     */
    ZJ_SOCKET,

    /** FYT's DUDUAUTO module: `sys.fyt.bluetooth_type` > 0 or `/dev/auto_serial` (upstream's BLINK route). */
    FYT_MODULE,

    /** ZLink-type markers (the ones DiAuto's ExternalBtPolicy uses) but no daemon answers. */
    EXTERNAL_UNKNOWN,

    /**
     * Markers are present, but a known phone is bonded to Android's own adapter and that adapter
     * has a real address: Android's Bluetooth probably works here after all.
     */
    LIKELY_FALSE_POSITIVE,
    ;

    /** CarLink does not start wireless sessions here (unless the driver overrides it). */
    val blocksWireless: Boolean get() = this == ZLINK_DAEMON || this == ZJ_SOCKET || this == FYT_MODULE || this == EXTERNAL_UNKNOWN

    /** Any sign of an external module was found, even a doubtful one. */
    val hasSignals: Boolean get() = this != NONE
}

/** One piece of evidence, so a screen can name it in plain words. */
enum class StereoBluetoothSignal {
    /** Something accepts connections on the ZLink module daemon's port. */
    MODULE_SERVICE_ANSWERS,
    /** `sys.fyt.bluetooth_type` names an external FYT module. */
    FYT_SETTING,
    /** `/dev/auto_serial`, the FYT module's serial port. */
    FYT_SERIAL_PORT,
    /** `/dev/rf_serial` or `/dev/zj_bt_serial`, a ZLink module's serial port. */
    MODULE_SERIAL_PORT,
    /** `rw.zlink.bt.type` or `rw.zj.bt.type` is `extra`. */
    MODULE_SETTING,
}

/**
 * Whether a TCP port or Unix socket accepted a connection. DENIED: it exists, but Android
 * (SELinux) keeps apps from connecting to it (#154: Topway's `zj_bt_socket` belongs to `gocsdk`).
 */
enum class PortState { OPEN, CLOSED, DENIED, TIMEOUT, ERROR, NOT_CHECKED }

/** An installed app that matters for the module routes: its name, version and whether it is enabled (null: unknown). */
data class InstalledApp(val packageName: String, val versionName: String?, val versionCode: Long, val enabled: Boolean? = null,
                        /** Force-stopped: not running until something opens it. */
                        val stopped: Boolean = false) {
    fun describe() = "$packageName ${versionName ?: "?"} ($versionCode)" + when (enabled) { true -> " enabled"; false -> " disabled"; null -> "" } +
        if (stopped) ", force-stopped" else ""
}

/** Android's own Bluetooth adapter (never its address, only whether the address is a real one). */
data class AdapterFacts(
    val present: Boolean,
    val enabled: Boolean?,
    /** Null when unknown; false for Android's privacy placeholder 02:00:00:00:00:00. */
    val addressReal: Boolean?,
)

/**
 * The stereo maker's own Bluetooth behind Android's (HCT/Microntek units with a GOC module, #258): there
 * `BluetoothSocket.connect()` hands the phone's address to the module's daemon and reports success after a
 * fixed second, whether or not the phone was reached. Report only; it changes no route.
 */
data class VendorBluetooth(
    /** Android's `BluetoothSocket` carries HCT's extra `connectRfcom()` (null: could not be read, or hidden from apps, which Android 9+ answers like a missing one). */
    val socketBridge: Boolean?,
    /** HCT's Bluetooth service in a few words (version, enabled, exported, permission); null when it isn't there. */
    val hctService: String?,
)

/** A phone CarLink knows, and whether Android's adapter lists it as bonded (null: unreadable). */
data class KnownPhoneBond(val kind: PhoneKind?, val bondedToAndroid: Boolean?)

/** Everything the probe collected, and its [classification]. */
data class StereoBluetoothReport(
    val classification: StereoBluetooth,
    val signals: List<StereoBluetoothSignal>,
    /** DiAuto's own [ExternalBtPolicy.detect] answer. */
    val diAutoEvidence: String?,
    /** System properties read (null: unset or unreadable). */
    val properties: Map<String, String?>,
    /** Device nodes and whether each exists. */
    val nodes: Map<String, Boolean>,
    val daemonPort: PortState,
    val packages: List<InstalledApp>,
    val adapter: AdapterFacts,
    /** Number of devices Android's adapter lists as bonded; null when unreadable. */
    val bondedCount: Int?,
    val knownPhones: List<KnownPhoneBond>,
    val hardware: String? = null,
    val tookMillis: Long = 0,
    /** False for the quick, main-thread-safe version (no port check, no package scan). */
    val complete: Boolean = true,
    /** Whether `/dev/socket/zj_bt_socket` accepted a connect; checked only with ZLink markers and 3152 closed. */
    val zjSocket: PortState = PortState.NOT_CHECKED,
    /** The probe's clock when it started (on a device [SystemClock.elapsedRealtime]), to say how old a cached report is. */
    val takenAtMillis: Long = 0,
    /** Null in the quick version, or when it could not be read. */
    val vendorBluetooth: VendorBluetooth? = null,
) {
    /**
     * Taken before the stereo finished starting: module markers but no daemon yet, or Android's
     * Bluetooth not on (so no bond could be seen). Cached for the process, it blocked wireless
     * CarPlay on every power-up until the app was restarted (a contributor's log, 2026-11-10), so
     * it is taken again ([ExternalBluetoothProbe.settled]).
     */
    val provisional: Boolean get() = signals.isNotEmpty() && (classification == StereoBluetooth.EXTERNAL_UNKNOWN ||
        ExternalBluetoothProbe.classify(signals, adapter, emptyList(), zjSocket) == StereoBluetooth.EXTERNAL_UNKNOWN ||
        adapter.enabled != true)

    /**
     * What the module markers alone say, without the "a known phone is bonded to Android" rule: the
     * module's own type where [classification] is [StereoBluetooth.LIKELY_FALSE_POSITIVE].
     */
    val moduleOnly: StereoBluetooth get() = ExternalBluetoothProbe.classify(signals, adapter, emptyList(), zjSocket)

    /** The module's Bluetooth socket (`zj_bt_socket`) is there, but Android blocks apps from it (#154). */
    val socketDenied: Boolean get() = zjSocket == PortState.DENIED

    /** One structured block for carlink.log and the shared log. Never holds a hardware address. */
    fun format(): String = buildString {
        append("External Bluetooth probe: classification=").append(classification)
        append(" complete=").append(complete).append(" took=").append(tookMillis).append("ms\n")
        append("  signals=").append(signals.joinToString(",").ifEmpty { "none" }).append('\n')
        append("  diauto.evidence=").append(diAutoEvidence ?: "none").append('\n')
        hardware?.let { append("  hardware=").append(it).append('\n') }
        properties.forEach { (k, v) -> append("  prop ").append(k).append('=').append(v ?: "<unset>").append('\n') }
        nodes.forEach { (k, v) -> append("  node ").append(k).append('=').append(if (v) "exists" else "absent").append('\n') }
        append("  port 127.0.0.1:").append(ExternalBluetoothProbe.DAEMON_PORT).append('=').append(daemonPort).append('\n')
        append("  socket ").append(ExternalBluetoothProbe.ZJ_SOCKET_PATH).append('=').append(zjSocket).append('\n')
        append("  vendor Bluetooth: ").append(vendorBluetooth?.let {
            "connectRfcom=${it.socketBridge ?: "unknown"} hctService=${it.hctService ?: "absent"}"
        } ?: "not checked").append('\n')
        append("  packages=").append(
            if (!complete) "not checked"
            else packages.joinToString(", ") { it.describe() }.ifEmpty { "none" },
        ).append('\n')
        append("  adapter present=").append(adapter.present).append(" enabled=").append(adapter.enabled ?: "unknown")
            .append(" realAddress=").append(adapter.addressReal ?: "unknown").append('\n')
        append("  bonded=").append(bondedCount ?: "unreadable").append('\n')
        append("  knownPhones=").append(knownPhonesText())
    }.let(com.carlink.core.diagnostics.LogMasking::mask)

    /** The cheap facts on one line ([ExternalBluetoothProbe.live]): adapter, bonds, CarLink's phones and the stock apps' state. */
    fun formatLive(): String = ("adapter enabled=${adapter.enabled ?: "unknown"} bonded=${bondedCount ?: "unreadable"} " +
        "knownPhones=${knownPhonesText()}; stock apps " + packages.joinToString(", ") { it.describe() }.ifEmpty { "none" })
        .let(com.carlink.core.diagnostics.LogMasking::mask)

    private fun knownPhonesText() = knownPhones.mapIndexed { i, p ->
        "phone${i + 1}(${p.kind ?: "UNKNOWN"}) bondedToAndroid=${p.bondedToAndroid ?: "unknown"}"
    }.joinToString(", ").ifEmpty { "none" }
}

/**
 * Collects the evidence about this head unit's Bluetooth that the app itself can see (there is no
 * adb on the user's stereos), so a shared log says which upstream route a port needs
 * (design/EXTERNAL_BLUETOOTH.md), and classifies it ([StereoBluetooth]).
 *
 * [probe] and [classify] are pure over the small [Sources] interfaces; [start]/[await]/[current]
 * run them on a device, off the main thread, once per process. The TCP check only connects to
 * 127.0.0.1:[DAEMON_PORT] and closes at once; nothing is sent.
 */
object ExternalBluetoothProbe {
    const val DAEMON_PORT = 3152
    const val PORT_TIMEOUT_MILLIS = 300
    const val FYT_TYPE_PROPERTY = "sys.fyt.bluetooth_type"
    const val ZLINK_TYPE_PROPERTY = "rw.zlink.bt.type"
    const val ZJ_TYPE_PROPERTY = "rw.zj.bt.type"
    const val AUTO_SERIAL = "/dev/auto_serial"
    const val ZJ_SOCKET_PATH = com.andrerinas.openheadunit.connection.zjsocket.ZjSocketPolicy.SOCKET_PATH
    /** A GOC module's serial line and its daemon's sockets (HCT PX5, #258). Recorded, but decide nothing. */
    val GOC_NODES = listOf("/dev/goc_serial", "/dev/socket/goc_spp", "/dev/socket/goc_rfcom")
    val NODES = listOf(AUTO_SERIAL, "/dev/BT_serial", "/dev/rf_serial", "/dev/zj_bt_serial") + GOC_NODES
    private val ZLINK_NODES = setOf("/dev/rf_serial", "/dev/zj_bt_serial")
    /** Whether the module's daemon runs (`gocsdk`, or `sdsdk` on other HCT units). Recorded, but decide nothing. */
    val DAEMON_PROPERTIES = listOf("init.svc.gocsdk", "init.svc.sdsdk")
    val PROPERTIES = listOf(FYT_TYPE_PROPERTY, ZLINK_TYPE_PROPERTY, ZJ_TYPE_PROPERTY) + DAEMON_PROPERTIES
    const val HCT_PACKAGE = "android.microntek.mtcser"
    const val HCT_SERVICE = "android.microntek.mtcser.BlueToothService"

    /**
     * Apps named outright: FYT's stock projection app (BLINK must disable it), ZLink's, Car Link 2.0 (#109), and the
     * Android Auto and CarPlay apps of AC8227L (Jancar) firmware. The Android Auto one starts at boot and listens on
     * the Bluetooth service CarLink needs, as read from the firmware (github.com/ndoo/navifly-od9); not tried with a phone.
     */
    val KNOWN_PACKAGES = listOf("com.syu.carlink", "com.zjinnova.zlink", "com.heytap.opluscarlink",
        "com.google.android.projection.sink", "com.autochips.carplayapp")

    /** Package-name fragments of vendor projection and module apps (ZLink/zjinnova, FYT, others). */
    val PACKAGE_PATTERNS = listOf(
        "zlink", "zjinnova", "carlink", "carplay", "androidauto", "easyconn", "autokit", "phonelink",
        "carbit", "speedplay", "gocsdk", "tlink",
    )

    fun interface FileCheck { fun exists(path: String): Boolean }
    fun interface PropertyReader { fun get(key: String): String? }
    fun interface PortCheck { fun check(host: String, port: Int, timeoutMillis: Int): PortState }
    /** Whether a Unix socket accepts a connect (OPEN), refuses (CLOSED), is kept from apps (DENIED) or does not answer (TIMEOUT). */
    fun interface SocketCheck { fun check(path: String): PortState }
    fun interface PackageSource { fun installed(): List<InstalledApp> }
    interface BluetoothSource {
        fun adapter(): AdapterFacts
        /** Addresses of Android's bonded devices; null when unreadable (no permission, no adapter). */
        fun bondedAddresses(): List<String>?
    }
    fun interface VendorBluetoothSource { fun read(): VendorBluetooth? }
    fun interface KnownPhoneSource { fun phones(): Map<String, PhoneKind> }

    class Sources(
        val files: FileCheck,
        val properties: PropertyReader,
        val port: PortCheck,
        val packages: PackageSource,
        val bluetooth: BluetoothSource,
        val knownPhones: KnownPhoneSource,
        val hardware: String? = null,
        val ownPackages: Set<String> = emptySet(),
        val zjSocket: SocketCheck = SocketCheck { PortState.NOT_CHECKED },
        val vendorBluetooth: VendorBluetoothSource = VendorBluetoothSource { null },
    )

    /** Collects the evidence. [complete] = false skips the port check and the package scan. */
    fun probe(sources: Sources, complete: Boolean = true, clock: () -> Long = { 0L }): StereoBluetoothReport {
        val started = clock()
        val diAuto = ExternalBtPolicy.detect({ runCatching { sources.files.exists(it) }.getOrDefault(false) },
            { runCatching { sources.properties.get(it) }.getOrNull() })
        val properties = PROPERTIES.associateWith { key -> runCatching { sources.properties.get(key) }.getOrNull()?.trim()?.ifEmpty { null } }
        val nodes = NODES.associateWith { runCatching { sources.files.exists(it) }.getOrDefault(false) }
        val port = if (complete) runCatching { sources.port.check("127.0.0.1", DAEMON_PORT, PORT_TIMEOUT_MILLIS) }
            .getOrDefault(PortState.ERROR) else PortState.NOT_CHECKED
        val packages = if (complete) runCatching { relevantPackages(sources.packages.installed(), sources.ownPackages) }
            .getOrDefault(emptyList()) else emptyList()
        val adapter = runCatching { sources.bluetooth.adapter() }.getOrDefault(AdapterFacts(false, null, null))
        val bonded = runCatching { sources.bluetooth.bondedAddresses() }.getOrNull()?.map(::normalize)?.toSet()
        val known = runCatching { sources.knownPhones.phones() }.getOrDefault(emptyMap())
            .map { (address, kind) -> KnownPhoneBond(kind, bonded?.contains(normalize(address))) }
        val signals = signals(properties, nodes, port)
        // Asked only where ZBT has nothing to talk to, as upstream does after ZBT's refusal.
        val zjSocket = if (complete && wantsZjSocket(signals)) {
            runCatching { sources.zjSocket.check(ZJ_SOCKET_PATH) }.getOrDefault(PortState.ERROR)
        } else PortState.NOT_CHECKED
        return StereoBluetoothReport(
            classification = classify(signals, adapter, known, zjSocket), zjSocket = zjSocket,
            signals = signals, diAutoEvidence = diAuto, properties = properties, nodes = nodes, daemonPort = port,
            packages = packages, adapter = adapter, bondedCount = bonded?.size, knownPhones = known,
            hardware = sources.hardware, tookMillis = clock() - started, complete = complete, takenAtMillis = started,
            vendorBluetooth = if (complete) runCatching { sources.vendorBluetooth.read() }.getOrNull() else null,
        )
    }

    /**
     * The signals behind a classification, strongest first. The ZLink markers are the ones DiAuto's
     * [ExternalBtPolicy] checks (its answer is also kept in the report, as `diauto.evidence`).
     */
    fun signals(properties: Map<String, String?>, nodes: Map<String, Boolean>, port: PortState): List<StereoBluetoothSignal> =
        buildList {
            if (port == PortState.OPEN) add(StereoBluetoothSignal.MODULE_SERVICE_ANSWERS)
            if (fytType(properties[FYT_TYPE_PROPERTY]) > 0) add(StereoBluetoothSignal.FYT_SETTING)
            if (nodes[AUTO_SERIAL] == true) add(StereoBluetoothSignal.FYT_SERIAL_PORT)
            if (nodes.any { (node, exists) -> exists && node in ZLINK_NODES }) add(StereoBluetoothSignal.MODULE_SERIAL_PORT)
            if (listOf(ZLINK_TYPE_PROPERTY, ZJ_TYPE_PROPERTY).any { properties[it].equals("extra", ignoreCase = true) }) {
                add(StereoBluetoothSignal.MODULE_SETTING)
            }
        }

    /** ZLink markers, no daemon on 3152 and no FYT signal: the only case the ZJ socket can decide. */
    fun wantsZjSocket(signals: List<StereoBluetoothSignal>): Boolean =
        StereoBluetoothSignal.MODULE_SERVICE_ANSWERS !in signals &&
            StereoBluetoothSignal.FYT_SETTING !in signals && StereoBluetoothSignal.FYT_SERIAL_PORT !in signals &&
            (StereoBluetoothSignal.MODULE_SERIAL_PORT in signals || StereoBluetoothSignal.MODULE_SETTING in signals)

    /**
     * The rule: no signal → [StereoBluetooth.NONE]; a known phone bonded to Android's adapter that
     * has a real address → [StereoBluetooth.LIKELY_FALSE_POSITIVE] (Android's radio reaches the
     * phone, so the markers may describe a second, unused module); a daemon on 3152 →
     * [StereoBluetooth.ZLINK_DAEMON]; FYT signals → [StereoBluetooth.FYT_MODULE]; ZLink markers
     * and a [zjSocket] that accepted a connect → [StereoBluetooth.ZJ_SOCKET]; ZLink markers
     * alone → [StereoBluetooth.EXTERNAL_UNKNOWN]. `/dev/BT_serial` is recorded but decides nothing.
     */
    fun classify(
        signals: List<StereoBluetoothSignal>,
        adapter: AdapterFacts,
        knownPhones: List<KnownPhoneBond>,
        zjSocket: PortState = PortState.NOT_CHECKED,
    ): StereoBluetooth = when {
        signals.isEmpty() -> StereoBluetooth.NONE
        adapter.addressReal == true && knownPhones.any { it.bondedToAndroid == true } -> StereoBluetooth.LIKELY_FALSE_POSITIVE
        StereoBluetoothSignal.MODULE_SERVICE_ANSWERS in signals -> StereoBluetooth.ZLINK_DAEMON
        StereoBluetoothSignal.FYT_SETTING in signals || StereoBluetoothSignal.FYT_SERIAL_PORT in signals -> StereoBluetooth.FYT_MODULE
        zjSocket == PortState.OPEN && wantsZjSocket(signals) -> StereoBluetooth.ZJ_SOCKET
        else -> StereoBluetooth.EXTERNAL_UNKNOWN
    }

    /** `sys.fyt.bluetooth_type` as a number (0 when unset or not a number). */
    fun fytType(value: String?): Int = value?.trim()?.toIntOrNull() ?: 0

    /** The installed apps worth naming: [KNOWN_PACKAGES] and names matching [PACKAGE_PATTERNS], never CarLink itself. */
    fun relevantPackages(installed: List<InstalledApp>, own: Set<String>): List<InstalledApp> = installed
        .filter { app ->
            val name = app.packageName.lowercase(Locale.ROOT)
            app.packageName !in own && !name.startsWith("com.carlink.app") &&
                (app.packageName in KNOWN_PACKAGES || PACKAGE_PATTERNS.any { it in name })
        }
        .distinctBy { it.packageName }
        .sortedBy { it.packageName }

    /** Android's privacy placeholder and an all-zero address are not real addresses. */
    fun isRealAddress(address: String?): Boolean {
        val a = address?.trim()?.uppercase(Locale.ROOT) ?: return false
        if (a == "02:00:00:00:00:00" || a == "00:00:00:00:00:00") return false
        return Regex("^([0-9A-F]{2}:){5}[0-9A-F]{2}$").matches(a)
    }

    private fun normalize(address: String) = address.trim().uppercase(Locale.ROOT)

    // --- On a device ------------------------------------------------------------------------------

    /** A [StereoBluetoothReport.provisional] report is taken again after this long... */
    private const val RECHECK_MILLIS = 3_000L
    /** ... but only this long after the process's first probe: the module's daemon is up by then. */
    private const val RECHECK_WINDOW_MILLIS = 180_000L

    // Observable, so Home follows a re-taken report (a boot-time EXTERNAL_UNKNOWN left Home on "cable only").
    private val latest = kotlinx.coroutines.flow.MutableStateFlow<StereoBluetoothReport?>(null)
    /** Every full report as it is taken (null before the first). */
    val reports: kotlinx.coroutines.flow.StateFlow<StereoBluetoothReport?> = latest
    private var cached: StereoBluetoothReport?
        get() = latest.value
        set(value) { latest.value = value }
    private var task: FutureTask<StereoBluetoothReport>? = null
    @Volatile private var firstAt = 0L
    private var lastAt = 0L

    /** The full report once it is known (null before [start] finished). */
    fun cached(): StereoBluetoothReport? = cached

    /** Whether the cached report is final: none yet, or a provisional one that may still be re-taken, is not. */
    fun settled(): Boolean = cached?.let { !it.provisional || SystemClock.uptimeMillis() - firstAt >= RECHECK_WINDOW_MILLIS } == true

    /**
     * Runs the full probe on its own thread and writes its block to carlink.log: once per process,
     * and again (at most every [RECHECK_MILLIS]) while the last report is not [settled]. Cheap to call again.
     */
    fun start(context: Context): FutureTask<StereoBluetoothReport> = synchronized(this) {
        val now = SystemClock.uptimeMillis()
        task?.takeUnless { it.isDone && !settled() && now - lastAt >= RECHECK_MILLIS } ?: FutureTask {
            val report = probe(deviceSources(context.applicationContext), complete = true, clock = SystemClock::elapsedRealtime)
            synchronized(this) { cached = report; lastAt = SystemClock.uptimeMillis() }
            EventLog.add("CarLink", report.format())
            report
        }.also { t ->
            if (firstAt == 0L) firstAt = now
            task = t
            Thread(t, "carlink-stereo-bt").apply { isDaemon = true }.start()
        }
    }

    /** The full report, waiting up to [timeoutMillis] for it; the quick one when it is late. Not on the main thread. */
    fun await(context: Context, timeoutMillis: Long = 2_000): StereoBluetoothReport =
        cached?.takeIf { settled() } ?: runCatching { start(context).get(timeoutMillis, TimeUnit.MILLISECONDS) }.getOrNull()
            ?: cached ?: quick(context)

    /**
     * The full report when known, else the quick one (files, properties, Bluetooth bonds; no
     * network, no package scan). Safe on the main thread: whether wireless is blocked does not
     * depend on the parts it skips except for a daemon with no other marker.
     */
    fun current(context: Context): StereoBluetoothReport = cached ?: quick(context)

    private fun quick(context: Context): StereoBluetoothReport =
        probe(deviceSources(context.applicationContext), complete = false, clock = SystemClock::elapsedRealtime)

    /**
     * Read now, for the shared log: the quick probe plus the [KNOWN_PACKAGES]' state. Stores and logs
     * nothing, so routing keeps the cached report, which may be from the process start (#109).
     */
    fun live(context: Context): StereoBluetoothReport =
        quick(context).copy(packages = namedApps(context.applicationContext))

    /** Test hook: a finished probe with this result. */
    internal fun use(report: StereoBluetoothReport) = synchronized(this) { cached = report }

    /** Test hook: forget the cached report. */
    internal fun reset() = synchronized(this) { cached = null; task = null; firstAt = 0L; lastAt = 0L }

    private fun deviceSources(app: Context) = Sources(
        files = FileCheck { path -> File(path).exists() },
        properties = PropertyReader(SystemProps::get),
        port = PortCheck(::checkPort),
        packages = PackageSource { installedApps(app) },
        bluetooth = DeviceBluetooth(app),
        knownPhones = KnownPhoneSource { KnownPhones(app).all() },
        hardware = "${Build.HARDWARE}/${Build.BOARD}",
        ownPackages = setOf(app.packageName),
        zjSocket = SocketCheck(::checkZjSocket),
        vendorBluetooth = VendorBluetoothSource { vendorBluetooth(app) },
    )

    /** Metadata only: nothing is called, bound or connected (the daemon's sockets serve one client at a time). */
    private fun vendorBluetooth(app: Context) = VendorBluetooth(
        socketBridge = hasMethod(android.bluetooth.BluetoothSocket::class.java, "connectRfcom"),
        hctService = runCatching {
            @Suppress("DEPRECATION")
            val service = app.packageManager.getServiceInfo(android.content.ComponentName(HCT_PACKAGE, HCT_SERVICE), PackageManager.GET_DISABLED_COMPONENTS)
            val version = runCatching { @Suppress("DEPRECATION") app.packageManager.getPackageInfo(HCT_PACKAGE, 0).versionName }.getOrNull()
            "${version ?: "?"} enabled=${service.enabled && service.applicationInfo.enabled} exported=${service.exported} permission=${service.permission ?: "none"}"
        }.getOrNull(),
    )

    /** Whether [type] has a public method [name] without arguments; null when Android does not say. */
    internal fun hasMethod(type: Class<*>, name: String, sdk: Int = Build.VERSION.SDK_INT): Boolean? = try {
        type.getMethod(name)
        true
    } catch (_: NoSuchMethodException) {
        if (sdk >= 28) null else false
    } catch (_: Throwable) {
        null
    }

    private fun checkPort(host: String, port: Int, timeoutMillis: Int): PortState = try {
        Socket().use { it.connect(InetSocketAddress(host, port), timeoutMillis) }
        PortState.OPEN
    } catch (e: ConnectException) {
        PortState.CLOSED
    } catch (e: SocketTimeoutException) {
        PortState.TIMEOUT
    } catch (e: SecurityException) {
        PortState.DENIED
    } catch (e: Exception) {
        if (e.message?.contains("Permission denied", ignoreCase = true) == true) PortState.DENIED else PortState.ERROR
    }

    /**
     * One connect with DiAuto's 2 s deadline, closed at once; nothing is sent. No `exists()` check
     * first: where SELinux hides the socket from apps it reads as absent, and only the connect
     * says "Permission denied" (a missing socket is refused, so it still reads CLOSED).
     */
    private fun checkZjSocket(path: String): PortState {
        val attempt = com.andrerinas.openheadunit.connection.zjsocket.ZjSocketConnector.connect(path)
        attempt.socket?.let(com.andrerinas.openheadunit.connection.zjsocket.ZjSocketConnector::close)
        return zjSocketState(attempt.outcome)
    }

    /** The connector's answer as the report says it: a denied connect is DENIED, not CLOSED (#154). */
    fun zjSocketState(outcome: com.andrerinas.openheadunit.connection.zjsocket.ZjSocketPolicy.Outcome): PortState = when (outcome) {
        com.andrerinas.openheadunit.connection.zjsocket.ZjSocketPolicy.Outcome.CONNECTS -> PortState.OPEN
        com.andrerinas.openheadunit.connection.zjsocket.ZjSocketPolicy.Outcome.DENIED -> PortState.DENIED
        com.andrerinas.openheadunit.connection.zjsocket.ZjSocketPolicy.Outcome.TIMED_OUT -> PortState.TIMEOUT
        com.andrerinas.openheadunit.connection.zjsocket.ZjSocketPolicy.Outcome.REFUSED,
        com.andrerinas.openheadunit.connection.zjsocket.ZjSocketPolicy.Outcome.MISSING -> PortState.CLOSED
    }

    @Suppress("DEPRECATION")
    private fun installedApps(app: Context): List<InstalledApp> {
        val pm = app.packageManager
        // GET_DISABLED_COMPONENTS: a disabled app is listed as disabled, not read as absent (as StockCarLink does).
        val visible = runCatching { pm.getInstalledPackages(PackageManager.GET_DISABLED_COMPONENTS).map { info(null, it) } }.getOrDefault(emptyList())
        // Android 11+ only lists what the manifest's <queries> make visible; ask for the named ones too.
        // First, so their exact enabled state wins relevantPackages' distinctBy.
        return namedApps(app) + visible
    }

    @Suppress("DEPRECATION")
    private fun namedApps(app: Context): List<InstalledApp> = KNOWN_PACKAGES.mapNotNull { name ->
        runCatching { info(app.packageManager, app.packageManager.getPackageInfo(name, PackageManager.GET_DISABLED_COMPONENTS)) }.getOrNull()
    }

    /** [pm] null: ApplicationInfo.enabled only (no binder call per installed app). */
    @Suppress("DEPRECATION")
    private fun info(pm: PackageManager?, p: android.content.pm.PackageInfo): InstalledApp {
        // As StockCarLink: "disabled until used" re-enables itself, so it counts as enabled.
        val enabled = runCatching {
            when (pm?.getApplicationEnabledSetting(p.packageName)) {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER -> false
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED -> true
                else -> p.applicationInfo?.enabled
            }
        }.getOrNull() ?: p.applicationInfo?.enabled
        return InstalledApp(p.packageName, p.versionName, if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong(), enabled,
            stopped = ((p.applicationInfo?.flags ?: 0) and android.content.pm.ApplicationInfo.FLAG_STOPPED) != 0)
    }

    private class DeviceBluetooth(private val app: Context) : BluetoothSource {
        private val adapter get() = app.getSystemService(BluetoothManager::class.java)?.adapter

        private fun canConnect() = Build.VERSION.SDK_INT < 31 ||
            app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

        @SuppressLint("MissingPermission", "HardwareIds") // Read only with the permission; the address is never kept.
        override fun adapter(): AdapterFacts {
            val a = adapter ?: return AdapterFacts(present = false, enabled = null, addressReal = null)
            val enabled = runCatching { a.isEnabled }.getOrNull()
            val fromAdapter = if (canConnect()) runCatching { a.address }.getOrNull() else null
            // Android 6+ answers 02:00:00:00:00:00 to apps; older firmware still keeps the real one here.
            val fromSettings = runCatching { Settings.Secure.getString(app.contentResolver, "bluetooth_address") }.getOrNull()
            val real = when {
                isRealAddress(fromAdapter) || isRealAddress(fromSettings) -> true
                fromAdapter == null && fromSettings == null -> null
                else -> false
            }
            return AdapterFacts(present = true, enabled = enabled, addressReal = real)
        }

        @SuppressLint("MissingPermission") // Only read with BLUETOOTH_CONNECT granted.
        override fun bondedAddresses(): List<String>? {
            val a = adapter ?: return null
            if (!canConnect()) return null
            return runCatching { a.bondedDevices.map { it.address } }.getOrNull()
        }
    }
}
