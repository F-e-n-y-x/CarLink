package com.carlink.core.connection

import com.shilapi.xcertplay.transport.ModuleIap2Route
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.connection.ExternalBtTransportPolicy
import com.carlink.core.core.Engine
import com.carlink.core.core.PhoneKind
import com.carlink.core.detect.ExternalBluetoothProbe
import com.carlink.core.detect.HeadUnitDetector
import com.carlink.core.detect.StereoBluetooth
import com.carlink.core.detect.StereoBluetoothSignal
import com.carlink.core.detect.FactSource
import com.carlink.core.detect.KindEvidence
import com.carlink.core.detect.KnownPhones
import com.carlink.core.detect.PhoneClassifier
import com.carlink.core.detect.PhoneFacts
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.entry.UsbRouterActivity
import com.carlink.core.settings.CarLinkPreferences
import com.carlink.core.settings.ConnectionMethod
import com.carlink.core.settings.WifiEnvironmentReader
import com.carlink.core.settings.UnifiedSettingsStore
import com.carlink.core.settings.WirelessPath

/**
 * [SessionManager.Environment] on a real device. [enginePreflight] adds each engine's own checks
 * (CarPlay authentication, VPN consent for USB CarPlay) to [DevicePreflight].
 */
class DeviceEnvironment(
    context: Context,
    private val enginePreflight: (SessionRequest, WirelessPath?) -> List<Problem> = { _, _ -> emptyList() },
) : SessionManager.Environment {
    private val app = context.applicationContext
    private val preferences = CarLinkPreferences(app)
    private val unified = UnifiedSettingsStore(app)
    private val knownPhones = KnownPhones(app)
    private val paths = PathMemory(app)
    private val bluetoothRoutes = BluetoothRouteMemory(app)
    private val callMicrophone = CallMicrophoneWatch(app)
    private val fyt = FytHeadUnit.createIfFyt(app)
    private val qzd = QzdHeadUnit.createIfPresent(app)

    override val autoConnectUsb get() = preferences.autoConnectUsb
    override val autoConnectBluetooth get() = preferences.autoConnectBluetooth
    override var autoConnectPaused: Boolean
        get() = preferences.autoConnectPaused
        set(value) { preferences.autoConnectPaused = value }

    // The head unit server needs no Bluetooth, so a stereo whose Bluetooth CarLink cannot use still has it (#70).
    override fun wirelessUnavailable(engine: Engine, phoneAddress: String?): Boolean = wirelessUnavailable(effectiveStereo(app, engine, phoneAddress),
        preferences.wirelessOnExternalBluetooth, unified.load().connectionMethod == ConnectionMethod.HEADUNIT_SERVER, engine)

    private val rechecking = java.util.concurrent.atomic.AtomicBoolean(false)
    /** The latest blocked request's engine and callback: a second block while a recheck runs replaces the first. */
    @Volatile private var recheck: Pair<Engine, () -> Unit>? = null

    override fun recheckStereo(engine: Engine, changed: () -> Unit) {
        if (ExternalBluetoothProbe.settled()) return
        recheck = engine to changed
        if (!rechecking.compareAndSet(false, true)) return
        Thread({
            try {
                // The probe re-takes at most every 3 s and is final 180 s after the first one.
                while (!ExternalBluetoothProbe.settled() && recheck?.first?.let(::wirelessUnavailable) == true) {
                    Thread.sleep(3_000)
                    runCatching { ExternalBluetoothProbe.await(app) }
                }
            } finally {
                rechecking.set(false)
            }
            recheck?.second?.invoke()
        }, "carlink-stereo-recheck").apply { isDaemon = true }.start()
    }

    override fun watchNetworks(changed: () -> Unit): () -> Unit = NetworkArrival.watch(app, changed)

    override fun needsWifiClient(request: SessionRequest, path: WirelessPath?): Boolean =
        DevicePreflight.needsWifiClient(request, path, unified.load().sameWifiWired)

    override fun preflight(request: SessionRequest, path: WirelessPath?): List<Problem> {
        val settings = unified.load()
        val wifi = WifiEnvironmentReader.read(app, settings)
        val facts = DevicePreflight.facts(app, request.phoneAddress)
        val stereo = effectiveStereo(app, request.engine, request.phoneAddress)
        val moduleOn = preferences.wirelessOnExternalBluetooth
        val viaModule = when (request.engine) {
            Engine.ANDROID_AUTO -> moduleRoute(stereo, moduleOn) != null
            Engine.CARPLAY -> moduleCarPlay(stereo, moduleOn)
        }
        // The module carries Bluetooth and the phone pairs with it, so no check asks for Android's
        // radio or an Android pairing (CarPlay was blocked "not paired" on a module stereo, 2026-11-04).
        val engine = enginePreflight(request, path).filterNot { viaModule && it in MODULE_IRRELEVANT }
        // A USB phone Android would block silently (Microphone/Camera access off) is named before any Allow dialog.
        val privacy = UsbSensorPrivacy.problems(app, request)
        return (DevicePreflight.check(request, path, facts, settings, wifi, viaModule) + engine + privacy).distinct()
    }

    override fun possibleOwnHotspot(request: SessionRequest): String? {
        val settings = unified.load()
        // Over Ethernet the phone joins a router, not the network this screen's Wi-Fi is on (#87).
        if (request.engine == Engine.CARPLAY && settings.sameWifiWired) return null
        val wifi = WifiEnvironmentReader.read(app, settings)
        return wifi.joinedSsid?.takeIf { PhoneHotspot.sign(request.engine, request.phoneName, wifi) != PhoneHotspot.Sign.NONE }
    }

    override fun wirelessPaths(request: SessionRequest): List<WirelessPath> {
        val settings = unified.load()
        return WirelessPolicy.candidates(WirelessPolicy.Inputs(
            engine = request.engine,
            settings = settings,
            wifi = WifiEnvironmentReader.read(app, settings),
            headUnit = HeadUnitDetector.looksLikeCarDisplay(app),
            lastWorking = request.phoneAddress?.let { paths.lastWorking(request.engine, it) },
            wifiDirect = WifiDirectSupport.supported(app),
            wifiDirectMissing = WifiDirectSupport.missing(app),
        ))
    }

    override fun carPlayPictureNeverCame() {
        CarPlayHevcMemory(app).onNoPicture()
    }

    override fun carPlayPictureCame() {
        CarPlayHevcMemory(app).onPicture()
    }

    override fun rememberWorkingPath(engine: Engine, phoneAddress: String, path: WirelessPath, once: Boolean) {
        if (once) paths.rememberOnce(engine, phoneAddress) else paths.remember(engine, phoneAddress, path)
        if (path == WirelessPath.WIFI_DIRECT) {
            WifiDirectSupport.connected(app)
            WifiDirectCrashGuard.connected(app) // from here it can prove that this firmware copes
        }
        // It connected wirelessly, so its pairing works again.
        com.carlink.core.detect.PairingLoss.clear(app, phoneAddress)
    }

    override fun rememberPhone(phoneAddress: String, kind: PhoneKind?, name: String?) {
        kind?.let { knownPhones.remember(phoneAddress, it) }
        knownPhones.rememberName(phoneAddress, name)
        lastPhone(app).edit().putString(KEY_LAST_PHONE, phoneAddress).apply()
    }

    override fun phoneLabel(phoneAddress: String, name: String?): String? = knownPhones.label(phoneAddress, name)

    private val typeLines = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun bluetoothDevice(address: String): BluetoothDevice? = runCatching {
        app.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(KnownPhones.normalize(address))
    }.getOrNull() // not a Bluetooth address (a module phone's key)

    @SuppressLint("MissingPermission") // Without the permission the reads throw, and nothing is known.
    override fun wrongType(phoneAddress: String, engine: Engine): KindEvidence.WrongType? {
        val device = bluetoothDevice(phoneAddress)
        val name = runCatching { device?.name }.getOrNull() ?: knownPhones.nameOf(phoneAddress)
        val uuids = runCatching { device?.uuids?.map { it.uuid }?.toSet() }.getOrNull().orEmpty()
        val stored = knownPhones.kindFactOf(phoneAddress)
        val wrong = KindEvidence.wrongType(engine, stored, name, uuids, knownPhones.factsOf(phoneAddress).session)
        val line = "$engine got no answer; phone type: ${KindEvidence.decide(stored, name, uuids).describe()}" +
            (wrong?.let { "; may be ${it.likely} (${it.evidence}; ${if (it.strong) "strong" else "weak"}${if (it.explicit) ", the driver chose the type" else ""})" } ?: "")
        // Asked again at every retry: logged when something changed.
        if (typeLines.put(phoneAddress, line) != line) EventLog.add("CarLink", line)
        // What the phone shows now is kept with its own source; a stored guess gives way to it.
        knownPhones.learn(phoneAddress, PhoneFacts.fromBluetooth(name, uuids))
        return wrong
    }

    @SuppressLint("MissingPermission") // As above: the query throws, and nothing is waited for.
    override fun refreshServices(phoneAddress: String, done: () -> Unit): Boolean {
        val stored = knownPhones.kindFactOf(phoneAddress)
        // Proven: by USB, or by a session of the kind it is used as.
        if (stored?.source == FactSource.USB || stored != null && stored.value == knownPhones.factsOf(phoneAddress).session) return false
        val device = bluetoothDevice(phoneAddress) ?: return false
        if (runCatching { device.bondState }.getOrNull() != BluetoothDevice.BOND_BONDED) return false
        val handler = Handler(Looper.getMainLooper())
        lateinit var receiver: BroadcastReceiver
        val giveUp = Runnable { runCatching { app.unregisterReceiver(receiver) } }
        receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val answered = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                if (answered?.address?.equals(device.address, ignoreCase = true) != true) return
                handler.removeCallbacks(giveUp)
                giveUp.run()
                done()
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(BluetoothDevice.ACTION_UUID), ContextCompat.RECEIVER_EXPORTED)
        handler.postDelayed(giveUp, SessionManager.SERVICES_WAIT_MILLIS)
        val asked = runCatching { device.fetchUuidsWithSdp() }.getOrDefault(false)
        if (!asked) {
            handler.removeCallbacks(giveUp)
            giveUp.run()
        }
        return asked
    }

    override fun linked(phoneAddress: String): Boolean = BluetoothWarmup.linked(app, phoneAddress)

    override fun usbSerial(attach: android.content.Intent?): String? = runCatching {
        val device = if (android.os.Build.VERSION.SDK_INT >= 33)
            attach?.getParcelableExtra(UsbManager.EXTRA_DEVICE, android.hardware.usb.UsbDevice::class.java)
        else @Suppress("DEPRECATION") attach?.getParcelableExtra<android.hardware.usb.UsbDevice>(UsbManager.EXTRA_DEVICE)
        device?.serialNumber?.takeIf { it.isNotBlank() }
    }.getOrNull() // SecurityException without permission: unknown

    override fun modulePhoneWaitMillis(request: SessionRequest): Long? {
        if (request.transport != com.carlink.core.core.Transport.WIRELESS) return null
        val stereo = effectiveStereo(app, request.engine, request.phoneAddress)
        val moduleOn = preferences.wirelessOnExternalBluetooth
        return when (request.engine) {
            Engine.CARPLAY -> com.shilapi.xcertplay.transport.ModuleIap2Route.CONNECT_TIMEOUT_MILLIS.takeIf { moduleCarPlay(stereo, moduleOn) }
            Engine.ANDROID_AUTO -> MODULE_AA_WAIT_MILLIS.takeIf { moduleRoute(stereo, moduleOn) != null }
        }
    }

    override fun connectedPhones(): List<PhoneOption> = knownPhones.all()
        .filterKeys { BluetoothWarmup.linked(app, it) }
        .map { (address, kind) -> PhoneOption(address, knownPhones.nameOf(address), kind, present = true) }

    /** The iPhone the stereo's module reported for the last CarPlay link (address, name). */
    override fun modulePhone(engine: Engine): Pair<String, String?>? =
        if (engine == Engine.CARPLAY) com.shilapi.xcertplay.transport.ModuleIap2Route.lastPhone
        else androidModulePhone(effectiveStereo(app, engine), preferences.wirelessOnExternalBluetooth, com.carlink.core.detect.ModulePhone.current)

    override fun onReachedOverBluetooth(engine: Engine, phoneAddress: String?) {
        val route = BluetoothRouteMemory.written ?: return
        val phone = when {
            // Whichever phone was there: only the module's own report says which.
            route == BluetoothRoute.MODULE -> if (engine == Engine.CARPLAY) com.shilapi.xcertplay.transport.ModuleIap2Route.lastPhone?.first
                else com.carlink.core.detect.ModulePhone.current?.first
            // CarPlay dials the iPhone; Android Auto takes any phone that calls back, so it has to be linked here.
            engine == Engine.CARPLAY || phoneAddress != null && BluetoothWarmup.linked(app, phoneAddress) -> phoneAddress
            else -> null
        }
        val before = bluetoothRoutes.of(phone) ?: bluetoothRoutes.last(engine)
        bluetoothRoutes.remember(engine, route, phone, phoneAddress)
        // Only a stereo with a module has two to tell apart.
        if (before != route && ExternalBluetoothProbe.current(app).classification.hasSignals) {
            EventLog.add("CarLink", "$engine connected over ${if (route == BluetoothRoute.MODULE) "the stereo's module" else "this screen's own Bluetooth"}; " +
                "the next starts ${if (phone != null) "of this phone " else ""}use it")
        }
    }

    override fun tryOtherBluetooth(engine: Engine, phoneAddress: String?): BluetoothRoute? = routeWorthTrying(engine,
        preferences.useAndroidBluetooth, preferences.useStereoBluetooth, preferences.wirelessOnExternalBluetooth, ExternalBluetoothProbe.current(app),
        overModule = effectiveStereo(app, engine, phoneAddress).blocksWireless, reachedBefore = bluetoothRoutes.of(phoneAddress),
        pairedHere = phoneAddress?.let { DevicePreflight.pairedHere(app, it) })
        ?.also { BluetoothRouteMemory.trying = engine to it }

    override fun endBluetoothTry() { BluetoothRouteMemory.trying = null }

    override fun usbPhonePresent(engine: Engine): Boolean =
        app.getSystemService(UsbManager::class.java)?.deviceList?.values.orEmpty().any { device ->
            runCatching { PhoneClassifier.classifyUsb(UsbRouterActivity.describe(device)).engine == engine }.getOrDefault(false)
        }

    // A marker the next start checks: did the system die under this attempt? Another path ends a Wi-Fi Direct one.
    override fun onStarting(path: WirelessPath?) = WifiDirectCrashGuard.starting(app, path)

    /**
     * DiAuto's key and media receivers abort ordered key broadcasts; they are declared disabled
     * and enabled only while Android Auto is engaged, so CarPlay keeps the steering-wheel keys.
     */
    override fun onEngaged(engine: Engine?) = engage(engine, keepAudioSource = false)

    override fun onRecoveryPause(engine: Engine) = engage(null, keepAudioSource = true)

    private fun engage(engine: Engine?, keepAudioSource: Boolean) {
        if (engine == null) WifiDirectCrashGuard.ended(app)
        callMicrophone.setWatching(engine != null)
        fyt?.engaged(engine, keepSource = keepAudioSource)
        qzd?.engaged(engine != null)
        if (preferences.rootMode) kotlin.concurrent.thread(name = "carlink-root") { com.carlink.core.settings.RootMode.projecting(engine != null) }
        val state = if (engine == Engine.ANDROID_AUTO) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        ANDROID_AUTO_KEY_RECEIVERS.forEach { name ->
            val component = ComponentName(app, name)
            runCatching {
                if (app.packageManager.getComponentEnabledSetting(component) != state) {
                    app.packageManager.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
                }
            }.onFailure { Log.w(TAG, "could not set $name", it) }
        }
    }

    // #126: FYT's audio source is taken only once a session has its picture, and given back at its end.
    override fun onConnected(engine: Engine) { fyt?.connected(engine) }

    override fun onNoProjectionLeft() { fyt?.noProjectionLeft() }

    override fun warmUp(request: SessionRequest, done: () -> Unit): Boolean {
        // The stereo's module reaches the phone itself; paging it on Android's radio only cost 6 s.
        val stereo = effectiveStereo(app, request.engine, request.phoneAddress)
        val moduleOn = preferences.wirelessOnExternalBluetooth
        val viaModule = when (request.engine) {
            Engine.ANDROID_AUTO -> moduleRoute(stereo, moduleOn) != null
            Engine.CARPLAY -> moduleCarPlay(stereo, moduleOn)
        }
        if (viaModule && request.transport == com.carlink.core.core.Transport.WIRELESS) return false
        return request.phoneAddress?.let { BluetoothWarmup.start(app, it, done) } ?: false
    }

    // DiPlay's start: Android's own tethering call (needs "Modify system settings"), else the
    // head unit's shell through the local ADB the driver approved; never prompts.
    override fun turnOnCarHotspot(done: (Boolean) -> Unit): Boolean {
        if (!preferences.autoCarHotspot) return false
        if (!com.shilapi.xcertplay.network.CarHotspotTethering.permitted(app)) {
            EventLog.add("CarLink", "car hotspot: \"Modify system settings\" is not allowed")
            return false
        }
        kotlin.concurrent.thread(name = "carlink-hotspot") {
            val result = runCatching {
                com.shilapi.xcertplay.network.CarHotspotTethering.enable(app, isCancelled = { false }, log = { EventLog.add("CarLink", it) })
            }.getOrNull()
            done(result == com.shilapi.xcertplay.network.CarHotspotTethering.Result.READY)
        }
        return true
    }

    override fun onNewStart() = StuckHotspot.get(app).newStart()

    override fun returnHome() = CarLinkCore.config.host.openHome(app, CarLinkHost.OpenReason.UNPLUGGED)

    override fun screenOn(): Boolean = app.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false

    override fun log(message: String) = EventLog.add("CarLink", message)

    companion object {
        private const val TAG = "CarLink-Session"
        private const val KEY_LAST_PHONE = "address"
        /**
         * Android-Bluetooth problems that do not apply when the stereo's module carries Bluetooth.
         * No iPhone chosen too: the iPhone pairs with the module, which names it to the engine (#32).
         */
        private val MODULE_IRRELEVANT = setOf(Problem.BLUETOOTH_OFF, Problem.PHONE_NOT_PAIRED, Problem.PAIRING_LOST,
            Problem.NO_IPHONE_SELECTED)
        /** DiAuto's ZBT carrier repeats the wake while the module reports no phone and speaks first by 20 s. */
        private const val MODULE_AA_WAIT_MILLIS = 20_000L

        fun effective(context: Context, engine: Engine, report: com.carlink.core.detect.StereoBluetoothReport, phoneAddress: String? = null): StereoBluetooth =
            CarLinkPreferences(context).let {
                effective(it.useAndroidBluetooth, it.useStereoBluetooth, report, routeFor(context, engine, report, phoneAddress), ExternalBluetoothProbe.settled())
            }

        /**
         * The Bluetooth to use before the probe's guess: the one being tried, else what [provenFor] says. A phone
         * that is not paired with this screen cannot be reached here at all, so where the module would be tried
         * for it ([routeWorthTrying]), it is used at once.
         */
        private fun routeFor(context: Context, engine: Engine, report: com.carlink.core.detect.StereoBluetoothReport, phoneAddress: String?): BluetoothRoute? {
            BluetoothRouteMemory.trying?.let { (tried, route) -> if (tried == engine) return route }
            val proven = provenFor(context, engine, report, phoneAddress)
            if (proven == BluetoothRoute.MODULE || phoneAddress == null) return proven
            val preferences = CarLinkPreferences(context)
            // The pairing is read last: only a stereo whose module competes with a paired phone needs it.
            return routeWorthTrying(engine, preferences.useAndroidBluetooth, preferences.useStereoBluetooth, preferences.wirelessOnExternalBluetooth,
                report, overModule = false, reachedBefore = null, pairedHere = false)
                ?.takeIf { DevicePreflight.pairedHere(context, phoneAddress) == false } ?: proven
        }

        /**
         * The Bluetooth that last reached this phone, else the one [engine] last connected over. The module only
         * where its route is on for [engine]; otherwise remembering it blocked wireless on a stereo whose own
         * Bluetooth works.
         */
        private fun provenFor(context: Context, engine: Engine, report: com.carlink.core.detect.StereoBluetoothReport, phoneAddress: String?): BluetoothRoute? {
            val memory = BluetoothRouteMemory(context)
            val moduleOn = CarLinkPreferences(context).wirelessOnExternalBluetooth
            return (memory.of(phoneAddress) ?: memory.last(engine)).takeUnless {
                it == BluetoothRoute.MODULE && wirelessBlocked(report.moduleOnly, moduleOn, engine) &&
                    // Its daemon may still be starting.
                    (ExternalBluetoothProbe.settled() || !moduleOn)
            }
        }

        /**
         * The driver's pick wins over the probe: this screen's own Bluetooth ignores the module, as if
         * absent; the stereo's module is used even where a phone bonded to Android made the probe call
         * it a likely false positive.
         *
         * Without a choice, [last] (over which Bluetooth the phone was last reached) decides before
         * the probe's guess, which only sees that a phone is also paired with Android (#183). The module
         * is given up once the probe is [settled] and nothing of it answers any more; this screen's own
         * Bluetooth, once phones CarLink knows are no longer paired with it.
         */
        fun effective(useAndroidBluetooth: Boolean, useStereoBluetooth: Boolean, report: com.carlink.core.detect.StereoBluetoothReport,
                      last: BluetoothRoute? = null, settled: Boolean = true): StereoBluetooth =
            when {
                useAndroidBluetooth -> StereoBluetooth.NONE
                report.classification == StereoBluetooth.LIKELY_FALSE_POSITIVE && (useStereoBluetooth || last == BluetoothRoute.MODULE &&
                    (report.moduleOnly != StereoBluetooth.EXTERNAL_UNKNOWN || !settled)) -> report.moduleOnly
                !useStereoBluetooth && last == BluetoothRoute.OWN && report.classification.blocksWireless && ownBluetoothMayWork(report) ->
                    StereoBluetooth.LIKELY_FALSE_POSITIVE
                else -> report.classification
            }

        /** Android's Bluetooth is still starting, or a known phone may be paired with it. */
        private fun ownBluetoothMayWork(report: com.carlink.core.detect.StereoBluetoothReport): Boolean =
            report.adapter.enabled != true || report.knownPhones.any { it.bondedToAndroid != false }

        fun effectiveStereo(context: Context, engine: Engine, phoneAddress: String? = null): StereoBluetooth =
            effective(context, engine, ExternalBluetoothProbe.current(context), phoneAddress)

        /**
         * The Bluetooth CarLink uses because sessions last connected over it, for Diagnostics: null with a
         * driver's choice, without a module, before any session, or where the two engines differ.
         */
        fun provenRoute(context: Context, report: com.carlink.core.detect.StereoBluetoothReport): BluetoothRoute? {
            val prefs = CarLinkPreferences(context)
            if (prefs.useAndroidBluetooth || prefs.useStereoBluetooth || !report.classification.hasSignals) return null
            val memory = BluetoothRouteMemory(context)
            val engines = Engine.entries.filter { memory.last(it) != null }
            val route = engines.map { memory.last(it) }.distinct().singleOrNull() ?: return null
            return route.takeIf { engines.all { effective(context, it, report).blocksWireless == (route == BluetoothRoute.MODULE) } }
        }

        /**
         * The Bluetooth [engine]'s request is sent over once more after the first one did not reach the phone, or
         * null. Only where the two really compete: the driver chose none, the module shows, and a known phone is
         * also paired with Android.
         *
         * - From the module ([overModule], used only because it is remembered) to this screen's own, for a phone
         *   that may be [pairedHere].
         * - From this screen's own to the module, where the module answers and also shows in its own system
         *   property or device node (FYT's belong to another module): any app can answer on a local port, and the
         *   try hands whoever answers the Wi-Fi name and password. Not for a phone this screen [reachedBefore] and
         *   is still paired with: it is away or switched off, and would only be waited for twice.
         */
        fun routeWorthTrying(engine: Engine, useAndroidBluetooth: Boolean, useStereoBluetooth: Boolean, moduleOn: Boolean,
                             report: com.carlink.core.detect.StereoBluetoothReport, overModule: Boolean,
                             reachedBefore: BluetoothRoute?, pairedHere: Boolean?): BluetoothRoute? = when {
            useAndroidBluetooth || useStereoBluetooth || report.classification != StereoBluetooth.LIKELY_FALSE_POSITIVE -> null
            overModule -> BluetoothRoute.OWN.takeIf { pairedHere != false }
            reachedBefore == BluetoothRoute.OWN && pairedHere != false -> null
            else -> BluetoothRoute.MODULE.takeIf {
                report.moduleOnly.let { it == StereoBluetooth.ZLINK_DAEMON || it == StereoBluetooth.ZJ_SOCKET } &&
                    report.signals.any { it == StereoBluetoothSignal.MODULE_SETTING || it == StereoBluetoothSignal.MODULE_SERIAL_PORT } &&
                    !wirelessBlocked(report.moduleOnly, moduleOn, engine)
            }
        }

        /** The module route wireless Android Auto takes for [plan]'s phone, or null for this screen's own Bluetooth; noted for [onReachedOverBluetooth]. */
        internal fun androidAutoRoute(context: Context, plan: SessionPlan): ExternalBtTransportPolicy.Route? =
            moduleRoute(effectiveStereo(context, plan.engine, plan.phoneAddress), CarLinkPreferences(context).wirelessOnExternalBluetooth)
                .also { BluetoothRouteMemory.written = if (it != null) BluetoothRoute.MODULE else BluetoothRoute.OWN }

        /** The same for CarPlay; null over USB. */
        internal fun carPlayRoute(context: Context, plan: SessionPlan): com.shilapi.xcertplay.transport.ModuleIap2Route.Kind? =
            moduleCarPlayKind(effectiveStereo(context, plan.engine, plan.phoneAddress), CarLinkPreferences(context).wirelessOnExternalBluetooth)
                .takeIf { plan.transport == com.carlink.core.core.Transport.WIRELESS }
                .also {
                    BluetoothRouteMemory.written = if (it != null) BluetoothRoute.MODULE else BluetoothRoute.OWN
                    // Some modules never report the iPhone: an earlier session's must not stand for this one.
                    com.shilapi.xcertplay.transport.ModuleIap2Route.lastPhone = null
                }

        /**
         * Whether the module route is on for [stereo]: by itself where the ZLink daemon answers
         * ([StereoBluetooth.ZLINK_DAEMON], verified end to end 2026-11-04), otherwise only with the
         * driver's "Wireless through the stereo's Bluetooth module (experimental)" ([moduleOn]).
         */
        fun moduleEnabled(stereo: StereoBluetooth, moduleOn: Boolean): Boolean =
            moduleOn || stereo == StereoBluetooth.ZLINK_DAEMON

        /**
         * This stereo's module carries Bluetooth for at least one engine ([moduleEnabled]), or for [engine] and its
         * phone. Before the full probe finishes, the quick one decides: a start right after boot otherwise went
         * out over Android's Bluetooth although the driver chose the module.
         */
        fun moduleCarriesBluetooth(context: Context): Boolean = Engine.entries.any { moduleCarriesBluetooth(context, it) }

        fun moduleCarriesBluetooth(context: Context, engine: Engine, phoneAddress: String? = null): Boolean {
            // Only what is proven: an old phone that is merely not paired here must not start by itself.
            val report = ExternalBluetoothProbe.current(context)
            val preferences = CarLinkPreferences(context)
            val stereo = effective(preferences.useAndroidBluetooth, preferences.useStereoBluetooth, report,
                provenFor(context, engine, report, phoneAddress), ExternalBluetoothProbe.settled())
            return stereo.blocksWireless && moduleEnabled(stereo, preferences.wirelessOnExternalBluetooth)
        }

        /** A known phone can start when Home shows: paired with Android, or reached through the module, which only its own engine decides (#18). */
        internal fun mayStartFromHome(context: Context, address: String, kind: com.carlink.core.core.PhoneKind, paired: Boolean): Boolean =
            paired || kind.engine?.let { moduleCarriesBluetooth(context, it, address) } == true

        /**
         * Whether CarLink blocks wireless [engine] on a stereo classified [stereo]; [moduleOn] is the
         * driver's opt-in (see [moduleEnabled]). The module unblocks Android Auto only: neither module
         * route carries CarPlay's iAP2.
         */
        fun wirelessBlocked(stereo: StereoBluetooth, moduleOn: Boolean, engine: Engine): Boolean =
            stereo.blocksWireless && !(moduleEnabled(stereo, moduleOn) && engine == Engine.ANDROID_AUTO) &&
                !(engine == Engine.CARPLAY && moduleCarPlay(stereo, moduleOn))

        /** [wirelessBlocked], except Android Auto on the head unit server, which needs no Bluetooth (#70). */
        fun wirelessUnavailable(stereo: StereoBluetooth, moduleOn: Boolean, headUnitServer: Boolean, engine: Engine): Boolean =
            !(engine == Engine.ANDROID_AUTO && headUnitServer) && wirelessBlocked(stereo, moduleOn, engine)

        /**
         * Wireless CarPlay through the stereo's module (DiPlay's ModuleIap2Route), only with the
         * driver's opt-in: a ZLink-type daemon that answered the probe (verified only against an
         * emulated daemon, 2026-11-04; on EXTERNAL_UNKNOWN nothing listens on 3152, #24), or an FYT
         * module's /dev/rf_serial (protocol read from FYT's own CarPlay, #11; not yet tried on a unit), or
         * a ZJ daemon's /dev/socket/zj_bt_socket, the raw pipe that already carries wireless Android
         * Auto on such a unit (#97; CarPlay over it verified on that stereo, 2026-12-11).
         */
        fun moduleCarPlay(stereo: StereoBluetooth, moduleOn: Boolean): Boolean = moduleCarPlayKind(stereo, moduleOn) != null

        fun moduleCarPlayKind(stereo: StereoBluetooth, moduleOn: Boolean): ModuleIap2Route.Kind? = when {
            !moduleOn -> null
            stereo == StereoBluetooth.ZLINK_DAEMON -> ModuleIap2Route.Kind.ZBT_DAEMON
            stereo == StereoBluetooth.FYT_MODULE -> ModuleIap2Route.Kind.FYT_RF_SERIAL
            stereo == StereoBluetooth.ZJ_SOCKET -> ModuleIap2Route.Kind.ZJ_SOCKET
            else -> null
        }

        /**
         * The route wireless Android Auto takes through the stereo's Bluetooth module when it is on
         * ([moduleEnabled]), or null for Android's own Bluetooth (design/EXTERNAL_BLUETOOTH.md):
         * a ZLink-type daemon, or ZLink markers with no daemon seen yet, take ZBT; ZLink markers whose
         * `/dev/socket/zj_bt_socket` accepts a connect take ZJ_SOCKET; FYT's module takes BLINK.
         */
        fun moduleRoute(stereo: StereoBluetooth, moduleOn: Boolean): ExternalBtTransportPolicy.Route? = when {
            !moduleEnabled(stereo, moduleOn) -> null
            stereo == StereoBluetooth.ZLINK_DAEMON || stereo == StereoBluetooth.EXTERNAL_UNKNOWN -> ExternalBtTransportPolicy.Route.ZBT
            stereo == StereoBluetooth.ZJ_SOCKET -> ExternalBtTransportPolicy.Route.ZJ_SOCKET
            stereo == StereoBluetooth.FYT_MODULE -> ExternalBtTransportPolicy.Route.BLINK
            else -> null
        }

        /** [phone], only where the module carries Bluetooth: elsewhere it can't be connected again without an address (#97). */
        fun androidModulePhone(stereo: StereoBluetooth, moduleOn: Boolean, phone: Pair<String, String>?): Pair<String, String>? =
            phone?.takeIf { moduleRoute(stereo, moduleOn) != null }

        /**
         * One line for the shared log and the issue report: Home's Bluetooth choice, both module
         * switches and the route the next wireless session takes, with why (a reader had to infer
         * them, #109).
         */
        fun bluetoothChoice(useAndroidBluetooth: Boolean, useStereoBluetooth: Boolean, moduleOn: Boolean,
                            report: com.carlink.core.detect.StereoBluetoothReport,
                            last: (Engine) -> BluetoothRoute? = { null }, settled: Boolean = true): String {
            val proven = last(Engine.ANDROID_AUTO).takeIf { !useAndroidBluetooth && !useStereoBluetooth }
            val stereo = effective(useAndroidBluetooth, useStereoBluetooth, report, last(Engine.ANDROID_AUTO), settled)
            val carPlayStereo = effective(useAndroidBluetooth, useStereoBluetooth, report, last(Engine.CARPLAY), settled)
            val route = moduleRoute(stereo, moduleOn)
            val why = when {
                route != null && proven == BluetoothRoute.MODULE -> "a phone last connected over the module"
                route != null -> if (moduleOn) "module switch on" else "module daemon answers"
                useAndroidBluetooth && report.classification.hasSignals -> "Home: this screen's Bluetooth"
                stereo == StereoBluetooth.NONE -> "no module found"
                stereo == StereoBluetooth.LIKELY_FALSE_POSITIVE && proven == BluetoothRoute.OWN -> "a phone last connected over this screen's Bluetooth"
                stereo == StereoBluetooth.LIKELY_FALSE_POSITIVE -> "a known phone is bonded to this screen's Bluetooth"
                else -> "module switch off"
            }
            fun blocked(engine: Engine) = if (wirelessBlocked(if (engine == Engine.CARPLAY) carPlayStereo else stereo, moduleOn, engine)) ", wireless blocked" else ""
            val chip = when { useAndroidBluetooth -> "this screen's"; useStereoBluetooth -> "the stereo's"; else -> "not chosen" }
            val carPlay = moduleCarPlayKind(carPlayStereo, moduleOn)?.let { "module $it" } ?: "this screen's Bluetooth"
            // #132: Home's "this screen's Bluetooth" makes the module switch do nothing; say so.
            val module = when { !moduleOn -> "off"; useAndroidBluetooth -> "on (overridden by Home: this screen's Bluetooth)"; else -> "on" }
            return "Bluetooth: Home choice=$chip; Always use the stereo's Bluetooth=${if (useStereoBluetooth) "on" else "off"}; " +
                "Wireless through the stereo's module=$module; probe ${report.classification} -> $stereo; " +
                "next wireless Android Auto route=${(route ?: ExternalBtTransportPolicy.Route.NORMAL).name} ($why)${blocked(Engine.ANDROID_AUTO)}, " +
                "CarPlay=$carPlay${blocked(Engine.CARPLAY)}"
        }

        /** [bluetoothChoice] with the saved choices; [report] defaults to the main-thread-safe current one. */
        fun bluetoothChoice(context: Context, report: com.carlink.core.detect.StereoBluetoothReport = ExternalBluetoothProbe.current(context)): String =
            CarLinkPreferences(context).let { bluetoothChoice(it.useAndroidBluetooth, it.useStereoBluetooth, it.wirelessOnExternalBluetooth, report,
                { engine -> routeFor(context, engine, report, null) }, ExternalBluetoothProbe.settled()) }

        private fun lastPhone(context: Context) = context.getSharedPreferences("carlink_last_phone", Context.MODE_PRIVATE)

        /** The phone the driver last connected or asked for; Home's main button offers it first. */
        fun lastPhoneAddress(context: Context): String? = lastPhone(context).getString(KEY_LAST_PHONE, null)

        val ANDROID_AUTO_KEY_RECEIVERS = listOf(
            "com.andrerinas.openheadunit.connection.CarKeyReceiver",
            "com.andrerinas.openheadunit.app.RemoteControlReceiver",
            "androidx.media.session.MediaButtonReceiver",
        )
    }
}
