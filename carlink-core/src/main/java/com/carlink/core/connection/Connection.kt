package com.carlink.core.connection

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.carlink.core.core.Engine
import com.carlink.core.settings.WifiEnvironmentReader
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.UnifiedSettingsStore
import com.carlink.core.settings.CarBrand
import com.carlink.core.settings.CarBrandStore
import com.carlink.core.settings.VehicleProfile
import com.carlink.core.settings.WifiEnvironment
import com.carlink.core.settings.WirelessPath
import com.carlink.core.settings.isValid
import com.carlink.core.connection.aa.AaSessionSettings
import com.carlink.core.perf.Perf
import java.util.concurrent.Executors
import kotlinx.coroutines.launch

/**
 * CarLink's single [SessionManager] with the real engines (main process). Everything that starts,
 * stops or watches a session goes through [get].
 */
object Connection {
    private const val TAG = "CarLink-Connection"

    @Volatile private var instance: SessionManager? = null

    fun get(context: Context): SessionManager = instance ?: synchronized(this) {
        instance ?: create(context.applicationContext).also {
            instance = it
            watchRadios(context.applicationContext, it)
            watchConnectedForCarKeys(context.applicationContext, it)
        }
    }

    /**
     * Whether this stereo has the FCE firmware's source service (Changan CS75 Plus 2023): Settings offers
     * what only works there. A service lookup: call it off the main thread.
     */
    fun hasFceSourceService(): Boolean = FceWheelKeys.present()

    /**
     * The wheel keys of FCE head units (Changan CS75 Plus 2023, [FceWheelKeys]) while a projection is
     * connected: started when a session reaches Connected, stopped when it leaves. Nothing happens on
     * stereos without the FCE source service.
     */
    private fun watchConnectedForCarKeys(app: Context, sessions: SessionManager) {
        runCatching {
            kotlinx.coroutines.MainScope().launch {
                var wasConnected = false
                sessions.state.collect { current ->
                    val connected = current is SessionState.Active && current.phase == SessionState.Phase.Connected
                    if (connected && !wasConnected) runCatching { FceWheelKeys.start(app, (current as SessionState.Active).request.engine) }
                    if (!connected && wasConnected) runCatching { FceWheelKeys.stop() }
                    wasConnected = connected
                }
            }
        }
    }

    /**
     * Location, Bluetooth or Wi-Fi switched on from anywhere (quick settings included): a start
     * blocked on it checks again at once. Only returning through Home's own fix button did, so a
     * driver who turned Location on from the panel stayed blocked (Galaxy Tab, 2026-10-27).
     */
    private fun watchRadios(app: Context, sessions: SessionManager) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: android.content.Intent) {
                // Wi-Fi's state is a sticky broadcast: registering replays the current one, which is not a change.
                if (isInitialStickyBroadcast) return
                // Android Auto's kept Wi-Fi Direct group (grace after Disconnect) goes with its radios and phone.
                when (intent.action) {
                    android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED ->
                        if (intent.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1) == android.bluetooth.BluetoothAdapter.STATE_TURNING_OFF)
                            sessions.releaseKeptGroup("Bluetooth off")
                    android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION ->
                        when (intent.getIntExtra(android.net.wifi.WifiManager.EXTRA_WIFI_STATE, -1)) {
                            android.net.wifi.WifiManager.WIFI_STATE_DISABLING, android.net.wifi.WifiManager.WIFI_STATE_DISABLED -> {
                                sessions.releaseKeptGroup("Wi-Fi off")
                                // A wireless session waits for Wi-Fi instead of failing (stereos turn it off at ACC off, #167).
                                sessions.onWifiOff()
                            }
                            // A session held for Wi-Fi starts again; any other blocked start checks again at once.
                            android.net.wifi.WifiManager.WIFI_STATE_ENABLED -> sessions.onWifiOn()
                        }
                    android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED ->
                        androidx.core.content.IntentCompat.getParcelableExtra(intent, android.bluetooth.BluetoothDevice.EXTRA_DEVICE, android.bluetooth.BluetoothDevice::class.java)
                            ?.address?.let { sessions.releaseKeptGroup("phone Bluetooth disconnected", it) }
                }
                val turnedOn = when (intent.action) {
                    android.location.LocationManager.MODE_CHANGED_ACTION ->
                        app.getSystemService(android.location.LocationManager::class.java)
                            ?.let(androidx.core.location.LocationManagerCompat::isLocationEnabled) == true
                    android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED ->
                        intent.getIntExtra(android.bluetooth.BluetoothAdapter.EXTRA_STATE, -1) == android.bluetooth.BluetoothAdapter.STATE_ON
                    else -> false
                }
                if (turnedOn) sessions.onSettingsChanged()
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(android.location.LocationManager.MODE_CHANGED_ACTION)
            addAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        androidx.core.content.ContextCompat.registerReceiver(app, receiver, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        // The Microphone/Camera switch changes the app-op of this package; shortcut: not verified on a device, Home's resume re-checks too.
        runCatching {
            val ops = app.getSystemService(android.app.AppOpsManager::class.java)
            val listener = android.app.AppOpsManager.OnOpChangedListener { _, _ ->
                android.os.Handler(android.os.Looper.getMainLooper()).post { sessions.onPrivacyMayHaveChanged() }
            }
            listOf(android.app.AppOpsManager.OPSTR_RECORD_AUDIO, android.app.AppOpsManager.OPSTR_CAMERA)
                .forEach { ops?.startWatchingMode(it, app.packageName, listener) }
        }
    }

    /**
     * Starts Android Auto's ":aa" process ahead of time (reading one setting starts the process
     * but not the engine), so a phone plugged in later does not wait for a cold process start:
     * 4.5 s from plug-in to the engine on the tablet (2026-10-09). Cheap when it already runs.
     * Skipped on a memory-tight unit that knows no Android phone ([EnginePrewarmPolicy]).
     */
    fun prewarm(context: Context) {
        val app = context.applicationContext
        // App start and Home's resume both ask within milliseconds of each other on a cold start.
        if (!prewarming.compareAndSet(false, true)) return
        Thread({
            try {
                val known = runCatching { com.carlink.core.detect.KnownPhones(app).all().values }.getOrDefault(emptyList())
                if (!EnginePrewarmPolicy.shouldPrewarm(DeviceCapabilities.signals(app), known)) {
                    logPrewarmSkipped()
                    return@Thread
                }
                val started = android.os.SystemClock.uptimeMillis()
                runCatching { com.carlink.core.engine.AndroidAutoSettings.read(app, listOf("wifi-connection-mode")) }
                    .onFailure { com.carlink.core.diagnostics.EventLog.add("CarLink", "Android Auto engine warm-up failed: ${it.javaClass.simpleName}: ${it.message}") }
                val took = android.os.SystemClock.uptimeMillis() - started
                if (took > 300) com.carlink.core.diagnostics.EventLog.add("CarLink", "Android Auto engine process warmed in $took ms")
            } finally {
                prewarming.set(false)
            }
        }, "carlink-prewarm").start()
    }

    private val prewarming = java.util.concurrent.atomic.AtomicBoolean(false)
    private val prewarmSkipLogged = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun logPrewarmSkipped() {
        if (prewarmSkipLogged.compareAndSet(false, true)) {
            com.carlink.core.diagnostics.EventLog.add("CarLink",
                "Android Auto engine not prewarmed: no Android phone known (it starts when one connects)")
        }
    }

    /** Home is in front: start the last-used phone wirelessly when the rules allow (see [SessionManager.onHomeShown]). */
    @android.annotation.SuppressLint("MissingPermission") // The name is read only when the permission allows.
    fun onHomeShown(context: Context) {
        val app = context.applicationContext
        afterProbe(app) { homeShown(app) }
        get(app).onPrivacyMayHaveChanged() // the driver comes back from Quick settings
    }

    /**
     * The stereo reported ACC on ([HeadUnitSignals]): Home's automatic start, as if Home were shown,
     * once Bluetooth is back (FYT turns it off at ACC off and on again at ACC on), at most 15 s later.
     */
    fun onCarStarted(context: Context) {
        val app = context.applicationContext
        com.carlink.core.entry.UsbWatcher.get(app).start() // a phone left on the cable can be listed seconds late
        val main = Handler(Looper.getMainLooper())
        val deadline = android.os.SystemClock.uptimeMillis() + CAR_START_BLUETOOTH_WAIT_MILLIS
        main.post(object : Runnable {
            override fun run() {
                val on = runCatching {
                    app.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled == true
                }.getOrDefault(false)
                if (!on && android.os.SystemClock.uptimeMillis() < deadline) {
                    main.postDelayed(this, 1_000)
                    return
                }
                afterProbe(app) {
                    get(app).onCarStarted()
                    homeShown(app)
                }
            }
        })
    }

    private const val CAR_START_BLUETOOTH_WAIT_MILLIS = 15_000L

    /** A known phone's Bluetooth connected and Home is in front ([SessionManager.onBluetoothPhone]). */
    fun onBluetoothPhone(context: Context, address: String, kind: com.carlink.core.core.PhoneKind, name: String?) {
        val app = context.applicationContext
        afterProbe(app) { get(app).onBluetoothPhone(address, kind, name) }
    }

    /**
     * Before the stereo-Bluetooth probe is final, a module stereo looks "wireless unavailable" and
     * the first start of the drive was dropped (a probe taken while the stereo was still starting
     * blocked it until the app restarted, 2026-11-10): decide once a fresh probe is in (≤ 2 s).
     */
    private fun afterProbe(app: Context, then: () -> Unit) {
        if (com.carlink.core.detect.ExternalBluetoothProbe.settled()) return then()
        Thread({
            runCatching { com.carlink.core.detect.ExternalBluetoothProbe.await(app) }
                .onFailure { com.carlink.core.diagnostics.EventLog.add("CarLink", "stereo Bluetooth probe failed (${it.javaClass.simpleName}: ${it.message}); deciding without it") }
            android.os.Handler(android.os.Looper.getMainLooper()).post(then)
        }, "carlink-home-probe").start()
    }

    private fun homeShown(app: Context) {
        val known = com.carlink.core.detect.KnownPhones(app)
        val bonded = runCatching {
            app.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.bondedDevices
                ?.associate { com.carlink.core.detect.KnownPhones.normalize(it.address) to it.name }
        }.getOrNull().orEmpty()
        // Every phone CarLink knows, with whether its Bluetooth is connected now (PhoneChoice). On an
        // ordinary stereo a phone no longer paired with Android cannot start: it failed "not paired"
        // on every Home (issue #18), so only paired phones are candidates there.
        val options = known.all().filter { (address, kind) -> DeviceEnvironment.mayStartFromHome(app, address, kind, paired = address in bonded) }.map { (address, kind) ->
            PhoneOption(address, known.label(address, bonded[address]) ?: known.nameOf(address), kind,
                present = address in bonded && BluetoothWarmup.linked(app, address))
        }
        get(app).onHomeShown(options, DeviceEnvironment.lastPhoneAddress(app))
    }

    /**
     * What the engines may do in this car: the chosen [carBrand]'s profile (only BYD is
     * [VehicleProfile.BYD_DILINK]), or what this device looks like when the driver never chose.
     */
    fun vehicleProfile(context: Context): VehicleProfile = CarBrandStore(context).profile()

    /** The driver's car brand, or null when they never chose (then [CarBrand.detect] may still say BYD). */
    fun carBrand(context: Context): CarBrand? = CarBrandStore(context).chosen()

    /**
     * Stores the driver's car brand. Only its [CarBrand.profile] reaches the engines; the brand is
     * never sent to the phone (see [CarBrand]). Android Auto reads the profile at each session
     * start; CarPlay's hooks read it at app start, so they are installed again here when the
     * profile changes ([CarPlayAdapter.install] only sets DiPlay's host fields, so a second call is
     * safe). The driver is told it applies from the next connection: Android Auto's session keeps
     * its profile, and DiPlay reads the BYD switch each time it uses a BYD feature, so a running
     * CarPlay session is consistent only after a reconnect.
     */
    fun setCarBrand(context: Context, brand: CarBrand) {
        val app = context.applicationContext
        if (CarBrandStore(app).set(brand)) CarPlayAdapter.install(app, brand.profile)
    }

    /**
     * Before car brands: [VehicleProfile.BYD_DILINK] stores [CarBrand.BYD]; [VehicleProfile.GENERIC]
     * keeps a chosen non-BYD brand and otherwise stores [CarBrand.OTHER].
     */
    @Deprecated("Choose a car brand; its profile follows from it.", ReplaceWith("Connection.setCarBrand(context, brand)"))
    fun setVehicleProfile(context: Context, profile: VehicleProfile) {
        val current = carBrand(context)
        val brand = if (current != null && current.profile == profile) current else CarBrand.fromProfile(profile)
        setCarBrand(context, brand)
    }

    private fun create(app: Context): SessionManager {
        val unified = UnifiedSettingsStore(app)
        val adapters = mapOf(
            Engine.CARPLAY to CarPlayAdapter(app),
            Engine.ANDROID_AUTO to AndroidAutoAdapter(app) { vehicleProfile(app) },
        )
        val environment = DeviceEnvironment(app) { request, path -> enginePreflight(app, unified.load(), request, path) }
        com.carlink.core.detect.PairingLoss.watch(app)
        return SessionManager(
            adapters = adapters,
            environment = environment,
            applySettings = { plan -> applySession(app, plan) },
            worker = Executors.newSingleThreadExecutor { Thread(it, "carlink-session") },
            main = Handler(Looper.getMainLooper()),
            profiles = ConnectionProfiles.sharedPreferences(app),
            startPerfSession = { Perf.experiments?.startSession { Perf.facts(app) } },
        )
    }

    /** Settings with the car's own hotspot filled in where the firmware lets CarLink read it. */
    fun effectiveSettings(settings: UnifiedSettings, wifi: WifiEnvironment): UnifiedSettings =
        com.carlink.core.settings.SameWifiNetworks.forJoined(settings, wifi.joinedSsid).let {
            if (!it.carHotspot.isValid() && wifi.systemHotspot != null) it.copy(carHotspot = wifi.systemHotspot) else it
        }

    /** Writes the session's settings into its engine (worker thread; IPC to ":aa" for Android Auto). */
    private fun applySession(app: Context, plan: SessionPlan) {
        val started = android.os.SystemClock.uptimeMillis()
        try {
            // Never alongside an Advanced edit or the Automatic→Custom seed (#126).
            EngineWrites.exclusive { writeSession(app, plan) }
        } catch (e: Exception) {
            // The engine keeps whatever the last successful write gave it, which may be another arm.
            com.carlink.core.diagnostics.EventLog.add(Perf.TAG,
                "exp settings write failed (${e.javaClass.simpleName}); the engine keeps the previous experiment set")
            throw e
        } finally {
            com.carlink.core.diagnostics.EventLog.add("CarLink",
                "${plan.engine} settings written in ${android.os.SystemClock.uptimeMillis() - started} ms")
        }
    }

    /** Why the FYT module port must stay closed this session, in the words BlinkRefusal uses for Android Auto. */
    private fun stockCarLinkRefusal(app: Context): String? {
        val stock = com.andrerinas.openheadunit.connection.blink.StockCarLink
        return when (stock.state(app.packageManager)) {
            com.andrerinas.openheadunit.connection.blink.StockCarLink.State.ENABLED -> com.andrerinas.openheadunit.connection.blink.BlinkRefusal.STOCK_CLIENT_ENABLED.message
            com.andrerinas.openheadunit.connection.blink.StockCarLink.State.DISABLED_PERSISTENT -> com.andrerinas.openheadunit.connection.blink.BlinkRefusal.STOCK_CLIENT_RUNNING.message
            else -> null
        }
    }

    private fun writeSession(app: Context, plan: SessionPlan) {
        val stored = UnifiedSettingsStore(app).load()
        val wifi = WifiEnvironmentReader.read(app, stored)
        val settings = effectiveSettings(stored, wifi)
        val profile = vehicleProfile(app)
        // Every start, so the HEVC fallback knows whether this attempt sends HEVC (presets: never).
        val picture = CarPlayHevcMemory(app).apply(automaticPicture(app, settings))
        // The session's performance experiments (docs/perf/): decided once per connection request in
        // SessionManager.start (every attempt of it reuses the set), handed to the engine with its
        // other settings.
        val perf = Perf.experiments?.current
        when (plan.engine) {
            Engine.CARPLAY -> {
                // CarLink: wireless CarPlay's iAP2 link through the stereo's module (opt-in).
                val route = com.shilapi.xcertplay.transport.ModuleIap2Route
                val kind = DeviceEnvironment.carPlayRoute(app, plan)
                route.enabled = kind != null
                kind?.let { route.kind = it }
                // FYT's own Car Link app reads the same port; two readers split the iPhone's bytes.
                route.refusal = if (kind == com.shilapi.xcertplay.transport.ModuleIap2Route.Kind.FYT_RF_SERIAL) {
                    stockCarLinkRefusal(app)
                } else null
                if (kind != null) {
                    com.carlink.core.diagnostics.EventLog.add("CarLink", "CarPlay Bluetooth through the stereo's module: $kind (experimental)" +
                        (route.refusal?.let { "; refused: $it" } ?: ""))
                }
                val fineLocation = app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                CarPlaySettingsPolicy.apply(app, CarPlaySettingsPolicy.map(settings, plan.path, profile, fineLocation,
                    brandName = CarLinkCore.config.accessoryName, picture = picture, audioStreams = QzdHeadUnit.audioStreams(app),
                    decoder = presetDecoder(app, settings),
                    customPicture = if (settings.picture == com.carlink.core.settings.Picture.CUSTOM) {
                        CustomPictureSeed.storedCarPlay(app)
                    } else null))
            }
            Engine.ANDROID_AUTO -> {
                val moduleRoute = DeviceEnvironment.androidAutoRoute(app, plan)
                if (moduleRoute != null && plan.transport == com.carlink.core.core.Transport.WIRELESS) {
                    com.carlink.core.diagnostics.EventLog.add("CarLink", "Android Auto Bluetooth through the stereo's module: $moduleRoute (experimental)")
                }
                val values = AaSessionSettings.values(settings, plan.transport, plan.path, profile,
                    carName = CarLinkCore.config.accessoryName, panelDensityDpi = app.resources.displayMetrics.densityDpi, wifi = wifi,
                    picture = picture, moduleRoute = moduleRoute,
                    bydHeadUnit = VehicleProfile.detect(app) == VehicleProfile.BYD_DILINK,
                    stereoLights = HeadUnitSignals.lightsNight(app) != null, audioStreams = QzdHeadUnit.audioStreams(app),
                    perf = perf)
                values.problem?.let { Log.w(TAG, "Android Auto settings: $it") }
                AaSessionSettings.apply(app, values)
            }
        }
    }

    /** This device's decoders for a Picture preset or Custom, which are cut to what they carry ([PicturePolicy.fitCarPlay], #126). */
    private fun presetDecoder(app: Context, settings: UnifiedSettings): DeviceCapabilities? = when (settings.picture) {
        com.carlink.core.settings.Picture.AUTOMATIC -> null
        else -> runCatching { DeviceCapabilities.read(app) }.getOrNull()
    }

    /**
     * An Advanced picture edit is turning Automatic into Custom: stores Automatic's current choice for
     * this device in both engines first, so Custom starts from what worked, not from values an older
     * preset left (#126). Call off the main thread, before the edit is written.
     */
    fun keepAutomaticPicture(app: Context) {
        val settings = UnifiedSettingsStore(app).load().copy(picture = com.carlink.core.settings.Picture.AUTOMATIC)
        val values = CustomPictureSeed.values(automaticPicture(app, settings), CarPlayHevcMemory(app).failed)
        CustomPictureSeed.write(app, values)
        com.carlink.core.diagnostics.EventLog.add("CarLink", "Picture custom: starts from Automatic's " +
            "CarPlay ${values.carPlayScalePercent}% ${values.carPlayFps} fps" +
            (values.carPlayHevc?.let { if (it) " HEVC" else " H.264" } ?: "") +
            (if (values.carPlayDirectVideo == true) " direct video output" else "") +
            ", Android Auto ${values.androidAuto}")
    }

    /** Automatic picture from this device's decoders ([PicturePolicy]); probed once, on the session worker. */
    private fun automaticPicture(app: Context, settings: UnifiedSettings): PictureChoice {
        if (settings.picture != com.carlink.core.settings.Picture.AUTOMATIC) return PicturePolicy.ENGINE_DEFAULTS
        var choice = runCatching { PicturePolicy.choose(DeviceCapabilities.read(app)) }.getOrDefault(PicturePolicy.ENGINE_DEFAULTS)
        com.carlink.core.diagnostics.EventLog.add("CarLink", "Automatic picture: ${choice.summary}")
        // A known stereo's overrides, only under Automatic: a driver's Picture choice is never overridden.
        StereoQuirks.current()?.let { quirk ->
            choice = quirk.apply(choice)
            com.carlink.core.diagnostics.EventLog.add("CarLink", "Stereo quirk profile ${quirk.id}: ${quirk.describe()} (${quirk.evidence})")
        }
        return choice
    }

    /** Each engine's own checks, in [Problem] terms. */
    internal fun enginePreflight(app: Context, settings: UnifiedSettings, request: SessionRequest, path: WirelessPath?): List<Problem> {
        if (request.engine != Engine.CARPLAY) return emptyList()
        // Before the authentication check, which reads the chosen target: writeSession only runs once it passed.
        BoardMfi.select(app, settings.useBoardMfi, settings.boardMfiPath)
        val plan = SessionPlan(request.engine, request.transport, path, request.phoneAddress, request.phoneName, request.usbAttach)
        return CarPlayPreflight.check(app, plan, settings).map { problem ->
            when (problem) {
                CarPlayProblem.AuthenticationMissing -> Problem.CARPLAY_AUTH_MISSING
                CarPlayProblem.VpnConsentNeeded -> Problem.VPN_CONSENT
                is CarPlayProblem.PermissionsMissing -> Problem.PERMISSIONS
                CarPlayProblem.BluetoothOff -> Problem.BLUETOOTH_OFF
                CarPlayProblem.NoIphoneSelected -> Problem.NO_IPHONE_SELECTED
                is CarPlayProblem.IphoneNotBonded -> Problem.PHONE_NOT_PAIRED
                CarPlayProblem.WifiOff -> Problem.WIFI_OFF
                is CarPlayProblem.SameWifiNameUnreadable ->
                    if (problem.needsLocationOn) Problem.LOCATION_OFF
                    else if (problem.needsLocationPermission) Problem.PERMISSIONS else Problem.SAME_WIFI_NOT_JOINED
                CarPlayProblem.SameWifiDetailsMissing -> Problem.SAME_WIFI_DETAILS
                CarPlayProblem.SameWifiNotConnected, CarPlayProblem.SameWifiMultipleNetworks,
                is CarPlayProblem.SameWifiDifferentNetwork -> Problem.SAME_WIFI_NOT_JOINED
                CarPlayProblem.CarHotspotDetailsMissing -> Problem.CAR_HOTSPOT_DETAILS
                CarPlayProblem.CarHotspotOff -> Problem.CAR_HOTSPOT_OFF
            }
        }
    }
}
