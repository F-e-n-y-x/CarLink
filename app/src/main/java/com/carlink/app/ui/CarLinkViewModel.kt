package com.carlink.app.ui

import android.app.Application
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.andrerinas.openheadunit.aap.AapProjectionActivity
import com.carlink.app.ui.home.HomeMessage
import com.carlink.app.ui.home.HomeMessages
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.BluetoothAvailability
import com.carlink.core.detect.PairedPhone
import com.carlink.core.detect.PhonesRepository
import com.carlink.core.connection.Connection
import com.carlink.core.connection.SessionState
import com.carlink.core.connection.WirelessPolicy
import com.carlink.core.connection.WiredDrops
import com.carlink.core.connection.toLinkState
import com.shilapi.xcertplay.AirPlayPersistence
import kotlinx.coroutines.flow.map
import com.carlink.core.settings.CarLinkPreferences
import com.carlink.core.settings.ConnectionMethod
import com.carlink.core.settings.WifiEnvironmentReader
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.UnifiedSettingsStore
import com.carlink.core.settings.WirelessPath
import com.carlink.core.settings.isValid
import com.carlink.core.settings.matchedTo
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfileMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import com.carlink.app.ui.theme.RenderingMode
import com.carlink.app.ui.theme.RenderingPolicy

/** CarLink's own preferences as the UI renders them. */
data class DisplayPrefs(
    val themeMode: ThemeMode,
    val uiProfileMode: UiProfileMode,
    val interfaceScale: Float,
    val renderingMode: RenderingMode = RenderingMode.AUTO,
    /** What [RenderingMode.AUTO] resolves to on this device. */
    val autoLite: Boolean = false,
) {
    val liteRendering: Boolean get() = when (renderingMode) {
        RenderingMode.AUTO -> autoLite
        RenderingMode.FULL -> false
        RenderingMode.LITE -> true
    }
}

data class ConnectionPrefs(
    val autoConnectUsb: Boolean,
    val autoConnectBluetooth: Boolean,
    val startOnBoot: Boolean,
    val autoConnectPaused: Boolean,
    /** "Turn on Bluetooth" (#255); null where Android does not let an app do it, and the row is hidden. */
    val turnBluetoothOn: Boolean? = null,
    /** The floating switcher over the projection (Settings › General). */
    val floatingSwitcher: Boolean = true,
    /** "Wireless through the stereo's Bluetooth module (experimental)" (Settings › Connection, advanced). */
    val wirelessOnExternalBluetooth: Boolean = false,
    /** Home's Bluetooth chooser: this screen's own Bluetooth instead of the stereo's module. */
    val useAndroidBluetooth: Boolean = false,
    /** Home's Bluetooth chooser / Settings: the stereo's module, even where the probe judged it a false positive. */
    val useStereoBluetooth: Boolean = false,
    /** Settings › Connection › Root mode (advanced). */
    val rootMode: Boolean = false,
    /** Settings › Connection › "Switch the car hotspot on" (advanced, #36). */
    val autoCarHotspot: Boolean = false,
    /** "Android Auto on this screen (experimental)" (Settings › Connection, advanced). */
    val androidAutoOnScreen: Boolean = false,
    /** Android Auto (Gearhead) is installed on this device: Self Mode needs it. */
    val androidAutoInstalled: Boolean = false,
    /**
     * Android Auto can run a car session here (its car-setup activity is enabled). On devices Google
     * does not support as phones, e.g. a Samsung tablet, it is off and Self Mode can only fail.
     */
    val androidAutoCanRunCar: Boolean = false,
    /** The stereo's zLink is installed and enabled: Settings › Connection offers to pause it. */
    val zLinkInstalled: Boolean = false,
    /** "Pause the stereo's zLink" (CarLinkPreferences.pauseZLink). */
    val pauseZLink: Boolean = false,
    /** An FYT unit with MainServer: Settings › Connection offers "Act as zLink for the stereo". */
    val zLinkBridgeOffered: Boolean = false,
    /** "Act as zLink for the stereo" (CarLinkPreferences.actAsZLink, on by default). */
    val actAsZLink: Boolean = true,
    /** The stereo's own Car Link 2.0 is switched off (connection/StereoCarLink); null where the stereo has none. */
    val stereoCarLinkOff: Boolean? = null,
)

/** Home's "Run Android Auto on this screen": the switch is on, Android Auto is here, and Home is idle. */
fun ConnectionPrefs.offersAndroidAutoOnScreen(idle: Boolean): Boolean =
    androidAutoOnScreen && androidAutoInstalled && androidAutoCanRunCar && idle

/** The wireless path the next session would use, for Home's Network chip. */
data class NetworkPreview(
    val path: WirelessPath,
    val ssid: String?,
    /** The car's current Wi-Fi when exactly one is joined and its name is readable. */
    val joinedSsid: String? = null,
    /** The saved Same Wi-Fi and car hotspot names ("" when none): Home's password prompt shows them. */
    val savedSameWifi: String = "",
    val savedHotspot: String = "",
    /** Same Wi-Fi is saved without a password and Android does not confirm that it is open. */
    val passwordUnsure: Boolean = false,
    /** Same Wi-Fi is saved without its password, and neither Android nor the driver called it open (as DevicePreflight checks). */
    val passwordMissing: Boolean = false,
    /** The driver's choice; [path] is what it resolves to right now. */
    val method: ConnectionMethod = ConnectionMethod.AUTOMATIC,
    /** The car hotspot's name and password are neither saved nor readable from the car. */
    val hotspotMissing: Boolean = false,
) {
    /** [method] cannot connect before the driver gives a Wi-Fi name or password. */
    fun missesWifi(method: ConnectionMethod): Boolean = when (method) {
        ConnectionMethod.SAME_WIFI -> savedSameWifi.isBlank() || passwordMissing
        ConnectionMethod.CAR_HOTSPOT -> hotspotMissing
        else -> false
    }
}

/** [settings] with [method] and the Wi-Fi it uses; [replaces]: the saved name the driver corrected. */
internal fun withWifi(settings: UnifiedSettings, method: ConnectionMethod, details: com.carlink.core.settings.WifiDetails, replaces: String?): UnifiedSettings =
    (if (method == ConnectionMethod.CAR_HOTSPOT) settings.copy(carHotspot = details)
    else com.carlink.core.settings.SameWifiNetworks.replace(settings, replaces, details)).copy(connectionMethod = method)

/**
 * The car-brand setting: the driver's [brand] (null until they choose) and what this screen was
 * [detected] as (BYD on a BYD DiLink unit, else null). [profile] is what the engines see.
 */
data class VehicleChoice(
    val brand: com.carlink.core.settings.CarBrand?,
    val detected: com.carlink.core.settings.CarBrand?,
) {
    val profile: com.carlink.core.settings.VehicleProfile
        get() = (brand ?: detected)?.profile ?: com.carlink.core.settings.VehicleProfile.GENERIC
}

/** What Home's hero shows (DESIGN_SPEC §6.1.1 hero states). */
data class HomeState(
    val link: LinkState,
    val phones: List<PairedPhone>,
    val bluetooth: BluetoothAvailability,
    /** The phone the primary button connects: the connected one, else the first known one. */
    val defaultPhone: PairedPhone?,
    /** elapsedRealtime when the current session reached CONNECTED, or null. */
    val connectedSince: Long?,
    /** UI only: the kinds of phone plugged in by USB right now, for "Plugged in (USB)" labels. */
    val usbKinds: Set<PhoneKind> = emptySet(),
) {
    /**
     * [defaultPhone], unless the session runs the other engine: a phone without a name in an Android Auto
     * session was shown as the driver's iPhone (#97).
     */
    val usualPhone: PairedPhone? get() = defaultPhone?.takeIf { link.engine == null || it.kind.engine == link.engine }
}

/**
 * The single source of truth for every CarLink screen. Screens read the StateFlows and call
 * the intent methods; none of them talks to an engine directly.
 */
class CarLinkViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application
    private val session = Connection.get(app)
    private val preferences = CarLinkPreferences(app)
    private val uiPreferences = UiPreferences(app)
    private val phonesRepository = PhonesRepository(app)

    /** A second USB phone waiting for the driver's "Switch to …?" answer. */
    val pendingSwitch = session.pendingSwitch
    fun acceptSwitch() { HomeMessages.onDriverRequest(); session.acceptSwitch() }
    /** Home asks which phone connects when an iPhone and an Android phone both could (PhoneChoice). */
    val pendingChoice = session.pendingChoice
    fun choosePhone(phone: com.carlink.core.connection.PhoneOption) { HomeMessages.onDriverRequest(); session.choosePhone(phone) }
    fun dismissChoice() = session.dismissChoice()
    fun declineSwitch() = session.declineSwitch()

    val link: StateFlow<LinkState> = combine(session.state, WiredDrops.changes) { state, _ ->
        state.toLinkState(AirPlayPersistence.loadDirectVideoOutput(app)) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, session.state.value.toLinkState(AirPlayPersistence.loadDirectVideoOutput(app)))

    /** The current or last session of each engine in this process (Idle never replaces one): the issue report describes them. */
    private val lastSessions = HashMap<Engine, com.carlink.app.diagnostics.LastSession>()
    fun lastSessions(): Map<Engine, com.carlink.app.diagnostics.LastSession> = HashMap(lastSessions)

    /** The car brand's name for the issue report ("Other / Generic" until one is chosen). */
    fun carBrandName(): String? = vehicle.value.let { it.brand ?: it.detected }?.displayName

    /** The phone's model and OS version from the engines' logs, kept for later issue reports. */
    private fun rememberPhone(request: com.carlink.core.connection.SessionRequest) = kotlin.concurrent.thread(name = "carlink-remember-phone") {
        // A full log parse: background priority, so it never competes with the first frames' decode.
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
        Thread.sleep(5_000) // the engines' files are written a moment after the picture
        runCatching {
            val log = com.carlink.app.diagnostics.ConnectionLog.read(app)
            val start = com.carlink.app.diagnostics.GitHubIssueReport.lastStart(log, request.engine) ?: return@runCatching
            com.carlink.app.diagnostics.IssueReporter.rememberPhone(app, request.engine, request.phoneName, start.timeMillis, log)
        }
    }

    /** One line of the settings that shape a session, for the issue report. */
    fun reportSettings(): String {
        val u = _unified.value
        val c = _connection.value
        val d = _display.value
        val v = _vehicle.value
        fun on(b: Boolean) = if (b) "on" else "off"
        val overlay = android.os.Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(app)
        val vpn = runCatching { android.net.VpnService.prepare(app) == null }.getOrDefault(false)
        return listOf(
            "connection ${u.connectionMethod}",
            "picture ${u.picture}",
            "Direct video output ${on(AirPlayPersistence.loadDirectVideoOutput(app))}",
            "root mode ${on(c.rootMode)}",
            "Android Auto on this screen ${on(c.androidAutoOnScreen)}",
            "overlay ${if (overlay) "granted" else "not granted"}",
            "VPN consent ${if (vpn) "granted" else "not granted"}",
            "auto-connect USB ${on(c.autoConnectUsb)}, Bluetooth ${on(c.autoConnectBluetooth)}, on boot ${on(c.startOnBoot)}",
            "car ${(v.brand ?: v.detected)?.name ?: "not chosen"} (${v.profile})",
            "UI profile ${d.uiProfileMode}, scale ${d.interfaceScale}",
            com.carlink.core.connection.DeviceEnvironment.bluetoothChoice(app),
        ).joinToString("; ")
    }

    /** Saved Wi-Fi and hotspot passwords, which the issue report removes wherever they appear. */
    fun savedSecrets(): List<String> = _unified.value.let { listOf(it.carHotspot.password) + com.carlink.core.settings.SameWifiNetworks.all(it).map { w -> w.password } } +
        listOfNotNull(runCatching { WifiEnvironmentReader.read(app, _unified.value).systemHotspot?.password }.getOrNull())

    private val _connectedSince = MutableStateFlow<Long?>(null)
    /** When the current attempt started (for the Connecting timer), or null. */
    private val _attemptStartedAt = MutableStateFlow<Long?>(null)
    val attemptStartedAt: StateFlow<Long?> = _attemptStartedAt.asStateFlow()

    /** UI only: which kinds of phone are plugged in by USB, refreshed on attach and detach. */
    private val _usbKinds = MutableStateFlow(com.carlink.app.ui.premium.usbPhoneKinds(app))
    private val usbReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            _usbKinds.value = com.carlink.app.ui.premium.usbPhoneKinds(app)
        }
    }

    val home: StateFlow<HomeState> = combine(
        link, phonesRepository.phones, phonesRepository.availability, _connectedSince, _usbKinds,
    ) { link, phones, bluetooth, since, usb ->
        HomeState(link, phones, bluetooth, defaultPhone(phones), since, usb)
    }.stateIn(viewModelScope, SharingStarted.Eagerly,
        HomeState(LinkState.Idle, emptyList(), BluetoothAvailability.READY, null, null))

    /** Each known phone's connection health (Diagnostics › Phones). */
    val health: StateFlow<List<com.carlink.core.connection.PhoneHealth>> = session.health

    /** How Home's default phone usually connects, from its record; null before it has one. */
    val usual: StateFlow<com.carlink.app.ui.home.PhoneUsual?> = combine(session.health, home) { health, home ->
        com.carlink.app.ui.home.usualFor(home.defaultPhone, health)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _vehicle = MutableStateFlow(readVehicle())
    /** Settings › Car › Car brand, and the setup's car step. */
    val vehicle: StateFlow<VehicleChoice> = _vehicle.asStateFlow()

    /** Stores the car brand; a change to or from BYD applies from the next connection (the CarPlay hooks are re-installed at once). */
    fun setCarBrand(brand: com.carlink.core.settings.CarBrand) {
        Connection.setCarBrand(app, brand)
        _vehicle.value = readVehicle()
    }

    private fun readVehicle() = VehicleChoice(Connection.carBrand(app), com.carlink.core.settings.CarBrand.detect(app))

    /**
     * First-time setup runs at launch until it is finished or skipped once. A device that already
     * knows a phone (an update from before the setup existed) counts as set up.
     */
    fun setupNeeded(): Boolean {
        if (uiPreferences.setupDone) return false
        val knowsPhone = com.carlink.core.connection.DeviceEnvironment.lastPhoneAddress(app) != null ||
            home.value.phones.any { it.kind != PhoneKind.UNKNOWN } || session.health.value.isNotEmpty()
        if (knowsPhone) uiPreferences.setupDone = true
        return !knowsPhone
    }

    /** The setup was finished or skipped; it is not shown at launch again (Settings can re-run it). */
    fun finishSetup() { uiPreferences.setupDone = true }

    /** The wizard ended (not Home's "Pair a phone"): what it skipped becomes Home's "Finish setup" card. */
    fun endSetupWizard() { uiPreferences.finishCard = true; refreshHomeCards() }

    /** The finish-up list was left: the card goes away even with items still open. */
    fun dismissFinishCard() { uiPreferences.finishCard = false; refreshHomeCards() }

    /** What the setup's device step saved, or null. */
    fun deviceType(): String? = uiPreferences.deviceType
    fun setDeviceType(type: String) { uiPreferences.deviceType = type }

    private val _directRestarted = MutableStateFlow(com.carlink.core.connection.WifiDirectCrashGuard.noticePending(app))
    /** Home's "Wi-Fi Direct restarted this stereo" question is open (WifiDirectCrashGuard). */
    val directRestarted: StateFlow<Boolean> = _directRestarted.asStateFlow()

    /** The driver answered it; it does not come back until the next restart under Wi-Fi Direct. */
    fun dismissDirectRestarted() {
        _directRestarted.value = false
        com.carlink.core.connection.WifiDirectCrashGuard.dismissNotice(app)
    }

    private val _finishCount = MutableStateFlow(0)
    /** How many skipped or refused items Home's "Finish setup" card counts; 0 hides the card. */
    val finishCount: StateFlow<Int> = _finishCount.asStateFlow()

    private val _overlayAsk = MutableStateFlow(false)
    /** Home asks for "Display over other apps" so the floating button can show (ui/home/OverlayAsk). */
    val overlayAsk: StateFlow<Boolean> = _overlayAsk.asStateFlow()

    /** Home's "Finish setup" card and its overlay ask, re-read on resume (a permission may have changed meanwhile). */
    private fun refreshHomeCards() {
        val messages = com.carlink.app.ui.home.HomeMessages
        val back = com.carlink.app.ui.home.HomeMessage.STEREO_CAR_LINK_BACK
        val stereoApp = com.carlink.core.connection.StereoCarLink
        if (stereoApp.cameBack(app)) {
            if (messages.current.value == null) messages.post(back) { stereoApp.seen(app) }
        } else messages.drop(back) // off again, or the driver switched it on here
        val ask = com.carlink.app.ui.home.OverlayAsk.shouldShow(uiPreferences.floatingSwitcher,
            android.os.Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(app), uiPreferences.projectionConnected,
            uiPreferences.overlayAskDismissed)
        val deferred = if (!uiPreferences.finishCard) emptyList()
            else com.carlink.app.ui.setup.SetupPermissions.deferred(com.carlink.app.ui.setup.SetupPermissions.read(app))
        _overlayAsk.value = ask
        _finishCount.value = com.carlink.app.ui.home.OverlayAsk.finishCount(deferred.size,
            com.carlink.app.ui.setup.SetupItem.OVERLAY in deferred, ask)
    }

    /** "Not now" on Home's overlay ask: remembered, so Home does not ask again (Settings › General still offers it). */
    fun dismissOverlayAsk() { uiPreferences.overlayAskDismissed = true; refreshHomeCards() }

    /**
     * The size the driver picks on the first picture: saved for [engineOnly], or for both engines when it is
     * null (Setup decides which when it first draws or a different phone connects,
     * [com.carlink.core.settings.UnifiedSettings.setupSizeScope]),
     * and applied to the running session when it can take it live (the switcher's rules: CarPlay up to the width
     * it started with, Android Auto on a turning screen).
     */
    fun setInterfaceSizeLive(size: com.carlink.core.settings.InterfaceSize, engineOnly: Engine?) {
        val engine = link.value.engine
        updateSettings { it.withSize(engineOnly, size) }
        when (engine) {
            Engine.CARPLAY -> com.carlink.core.connection.CarPlaySettingsPolicy.widthMm(size)
                ?.let { com.shilapi.xcertplay.CarPlayHostIntegration.setInterfaceSizeLive(it) }
            Engine.ANDROID_AUTO -> com.carlink.core.connection.aa.AaLiveSize.request(app,
                com.carlink.core.connection.aa.AaSessionSettings.sizePercent(size)) { }
            null -> Unit
        }
    }

    private val _display = MutableStateFlow(readDisplay())
    val display: StateFlow<DisplayPrefs> = _display.asStateFlow()

    private val _connection = MutableStateFlow(readConnection())
    val connection: StateFlow<ConnectionPrefs> = _connection.asStateFlow()

    private val unifiedStore = UnifiedSettingsStore(app)
    private val _unified = MutableStateFlow(unifiedStore.load())
    /** The one set of settings both engines use. */
    val unified: StateFlow<UnifiedSettings> = _unified.asStateFlow()

    private val _stereoBluetooth = MutableStateFlow(com.carlink.core.detect.ExternalBluetoothProbe.cached())
    /** What this stereo's Bluetooth is (Diagnostics, Settings, the setup); null until the probe finished. */
    val stereoBluetooth: StateFlow<com.carlink.core.detect.StereoBluetoothReport?> = _stereoBluetooth.asStateFlow()

    /** Wireless cannot start on this stereo (external Bluetooth module, and the driver did not override it). */
    val wirelessUnavailable: StateFlow<Boolean> = combine(_stereoBluetooth, _connection) { report, prefs ->
        // Setup's pairing step: the module setting only ever unblocks Android Auto.
        report != null && com.carlink.core.connection.DeviceEnvironment.wirelessBlocked(
            com.carlink.core.connection.DeviceEnvironment.effective(app, com.carlink.core.core.Engine.ANDROID_AUTO, report),
            prefs.wirelessOnExternalBluetooth, com.carlink.core.core.Engine.ANDROID_AUTO)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _network = MutableStateFlow<NetworkPreview?>(null)
    val network: StateFlow<NetworkPreview?> = _network.asStateFlow()

    private val _permissionsNeeded = MutableStateFlow(missingPermissions().isNotEmpty())
    /** True until the runtime permissions CarLink needs to find phones are granted. */
    val permissionsNeeded: StateFlow<Boolean> = _permissionsNeeded.asStateFlow()

    init {
        // Root mode re-applies its grants once per run (an update or a reinstall resets some of them).
        if (preferences.rootMode) viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            com.carlink.core.settings.RootMode.grant(app, com.carlink.app.ui.setup.SetupPermissions.runtimePermissions())
        }
        if (_stereoBluetooth.value == null) viewModelScope.launch {
            _stereoBluetooth.value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.carlink.core.detect.ExternalBluetoothProbe.await(app)
            }
            phonesRepository.refresh() // a module stereo lists the phones CarLink knows
        }
        // A probe re-taken later (the module's daemon came up after boot) must reach Home too.
        viewModelScope.launch {
            com.carlink.core.detect.ExternalBluetoothProbe.reports.collect { report ->
                if (report != null && report != _stereoBluetooth.value) {
                    _stereoBluetooth.value = report
                    phonesRepository.refresh()
                }
            }
        }
        phonesRepository.start()
        // A session reports its phone (name, model, Bluetooth id) while it runs: list it without waiting for a Bluetooth broadcast.
        viewModelScope.launch { session.state.phoneListChanges().collect { phonesRepository.refresh() } }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(app, usbReceiver, android.content.IntentFilter().apply {
                addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED)
                addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED)
            }, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        viewModelScope.launch {
            session.state.collect { state ->
                HomeMessages.onSession(state)
                state.engine?.let { lastSessions[it] = com.carlink.app.diagnostics.LastSession(state, System.currentTimeMillis()) }
                if (state is SessionState.Active && state.phase == SessionState.Phase.Connected) rememberPhone(state.request)
            }
        }
        viewModelScope.launch {
            link.collect { state ->
                when (state.stage) {
                    // Core's time of the picture (uptime), so a Home opened mid-session shows the real duration.
                    LinkStage.CONNECTED -> _connectedSince.value = state.connectedAt
                        ?.let { it + SystemClock.elapsedRealtime() - SystemClock.uptimeMillis() }
                        ?: _connectedSince.value ?: SystemClock.elapsedRealtime()
                    LinkStage.WAITING, LinkStage.CONNECTING ->
                        if (_attemptStartedAt.value == null) _attemptStartedAt.value = SystemClock.elapsedRealtime()
                    LinkStage.IDLE, LinkStage.FAILED -> {
                        _connectedSince.value = null
                        if (state.stage == LinkStage.IDLE) _attemptStartedAt.value = null
                    }
                }
                if (state.stage == LinkStage.CONNECTED) { _attemptStartedAt.value = null; HomeMessages.onConnected() }
            }
        }
    }

    override fun onCleared() {
        phonesRepository.stop()
        runCatching { app.unregisterReceiver(usbReceiver) }
    }

    // ---- Connection intents -------------------------------------------------------------

    /** Connect this phone wirelessly (Home's phone list / primary button). */
    fun connect(phone: PairedPhone) {
        _connection.value = _connection.value.copy(autoConnectPaused = false)
        _attemptStartedAt.value = SystemClock.elapsedRealtime()
        HomeMessages.onDriverRequest()
        session.connect(phone.address, phone.kind, phone.name, Transport.WIRELESS)
    }

    /**
     * The driver chose another phone while one is projecting: end that session and start this
     * one. Unlike [disconnect], this does not pause automatic connection.
     */
    fun switchTo(phone: PairedPhone) = connect(phone)

    /** Wired start for a phone that is already plugged in but was not started automatically. */
    fun connectUsb(kind: PhoneKind) {
        _attemptStartedAt.value = SystemClock.elapsedRealtime()
        HomeMessages.onDriverRequest()
        session.connect(null, kind, null, Transport.USB)
    }

    /** Retry the last attempt with the same phone and transport. */
    fun retry() {
        val current = session.state.value
        if (current is SessionState.Blocked || current is SessionState.Failed) {
            _attemptStartedAt.value = SystemClock.elapsedRealtime()
            HomeMessages.onDriverRequest()
            return session.retry()
        }
        val state = link.value
        val phone = home.value.phones.firstOrNull { PhonesRepository.isSessionPhone(it, state) } ?: home.value.usualPhone
        when {
            state.transport == Transport.USB && state.engine != null ->
                connectUsb(if (state.engine == Engine.CARPLAY) PhoneKind.IPHONE else PhoneKind.ANDROID)
            phone != null -> connect(phone)
        }
    }

    /** Cancel an attempt or end a session; pauses automatic starts (DESIGN_SPEC §6.2.1). */
    fun disconnect() {
        session.disconnect()
        _connection.value = readConnection()
    }

    /** "Back" on a failure or blocked start: Home's normal screen returns; nothing connects by itself right away. */
    fun dismissFailure() {
        session.dismissFailure()
        _connection.value = readConnection()
    }

    /** CarPlay sound but no picture (iOS 27, DiPlay #249): Direct video output on, then a fresh start. */
    fun turnOnDirectVideo() {
        AirPlayPersistence.saveDirectVideoOutput(app, true)
        HomeMessages.post(HomeMessage.DIRECT_VIDEO_ON)
        _attemptStartedAt.value = SystemClock.elapsedRealtime()
        session.retry()
    }

    /** "Use Wi-Fi Direct once": this attempt only; the saved connection type stays. */
    fun connectDirectOnce() = again { session.connectDirectOnce() }

    /** After that failed: the saved connection type again. */
    fun retryUsualWay() = again { session.retryUsualWay() }

    private var freeingWifiDirect = false

    /**
     * Closes the Wi-Fi Direct connection something else left open on this screen, then connects again (#97).
     * On the driver's tap only: it may be another app's. Nothing is closed once a session runs.
     */
    fun freeWifiDirect() {
        if (freeingWifiDirect || link.value.isActive) return
        freeingWifiDirect = true
        viewModelScope.launch {
            try {
                val gone = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { com.carlink.core.engine.WifiDirectReset.removeGroup(app) }.getOrDefault(false)
                }
                com.carlink.core.diagnostics.EventLog.add("CarLink", "the driver closed the other Wi-Fi Direct connection: ${if (gone) "gone" else "still there"}")
                if (link.value.stage == LinkStage.FAILED) retry()
            } finally { freeingWifiDirect = false }
        }
    }

    /** "Keep using it": Wi-Fi Direct becomes the saved connection type, and Home says so. */
    fun keepWifiDirect() {
        updateSettings { it.copy(connectionMethod = ConnectionMethod.WIFI_DIRECT) }
        HomeMessages.post(HomeMessage.DIRECT_KEPT)
    }

    /** "Use Light picture" after a picture this screen could not show: set, said on Home, and connected again. */
    fun useLightPicture() {
        updateSettings { it.copy(picture = com.carlink.core.settings.Picture.LIGHT) }
        again { session.retry() }
        HomeMessages.post(HomeMessage.LIGHT_PICTURE)
    }

    /** How fast an iPhone charges on the cable, chosen on the failure itself (#97); then it connects again. */
    fun setUsbCharging(current: com.shilapi.xcertplay.UsbChargingCurrent) {
        AirPlayPersistence.saveUsbChargingCurrent(app, current)
        com.carlink.core.connection.WiredDrops.clear()
        retry()
    }

    private fun again(start: () -> Unit) {
        _attemptStartedAt.value = SystemClock.elapsedRealtime()
        HomeMessages.onDriverRequest()
        start()
    }

    /**
     * True from the car tile in CarPlay / Android Auto (HomeActivity page "settings") until the
     * driver leaves that Settings visit: Back from it returns to the projection.
     */
    val settingsFromCar = MutableStateFlow(false)

    /** The Home sheet CarPlay's waiting view asked for (HomeActivity sets it, Home opens it once). */
    val homeSheet = MutableStateFlow<com.carlink.app.ui.home.HomeSheet?>(null)

    /** The screen in front (CarLinkApp writes it): an update offer waits off Setup, Settings and Diagnostics. */
    val route = MutableStateFlow(Route.HOME)

    /** Bring the running engine's projection back to the front. [from]: the CarLink screen asking, for a launcher card (CarPlayScreenStart). */
    fun returnToProjection(from: android.app.Activity? = null) {
        val intent = when (link.value.engine) {
            Engine.CARPLAY -> {
                val start = com.carlink.core.connection.CarPlayScreenStart
                // Only a launcher card starts from the screen; everywhere else from the application, as always.
                val card = from?.takeIf { com.shilapi.xcertplay.AirPlayPersistence.loadCarPlaySameTask(app) }
                runCatching { start.open(app, start.intent(app), from = card) }.onFailure {
                    com.carlink.core.diagnostics.EventLog.add("CarLink", "CarPlay screen did not open: ${it.javaClass.simpleName}: ${it.message}")
                }
                return
            }
            Engine.ANDROID_AUTO -> Intent(app, AapProjectionActivity::class.java)
            null -> return
        }
        app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    /** Re-reads phones, permissions and the network path (Home calls this on resume). */
    fun refreshPhones() {
        // The floating switcher may have changed the connection type or paused automatic starts
        // while Home was in the background.
        unifiedStore.load().let { if (it != _unified.value) _unified.value = it }
        _connection.value = readConnection()
        phonesRepository.refresh()
        _permissionsNeeded.value = missingPermissions().isNotEmpty()
        refreshHomeCards()
        refreshNetwork()
        val method = _unified.value.connectionMethod
        if (method == ConnectionMethod.CAR_HOTSPOT ||
            (method == ConnectionMethod.AUTOMATIC && com.carlink.app.ui.theme.UiProfileDetector.looksLikeCarDisplay(app))) importCarHotspot()
    }

    private fun refreshNetwork() {
        val engine = home.value.defaultPhone?.kind?.engine ?: Engine.CARPLAY
        val settings = _unified.value
        val wifi = WifiEnvironmentReader.read(app, settings)
        val systemHotspot = wifi.systemHotspot
        val effective = if (!settings.carHotspot.isValid() && systemHotspot != null) {
            settings.copy(carHotspot = systemHotspot)
        } else settings
        val path = WirelessPolicy.candidates(WirelessPolicy.Inputs(engine, effective, wifi,
            headUnit = com.carlink.app.ui.theme.UiProfileDetector.looksLikeCarDisplay(app),
            wifiDirect = com.carlink.core.connection.WifiDirectSupport.supported(app),
            wifiDirectMissing = com.carlink.core.connection.WifiDirectSupport.missing(app))).first()
        val saved = com.carlink.core.settings.SameWifiNetworks.pick(settings, wifi.joinedSsid)
        _network.value = NetworkPreview(
            path = path,
            ssid = if (path == WirelessPath.SAME_WIFI) wifi.joinedSsid else null,
            joinedSsid = wifi.joinedSsid,
            savedSameWifi = saved.ssid,
            passwordUnsure = saved.ssid.isNotEmpty() && saved.password.isEmpty() && wifi.joinedOpen != true,
            passwordMissing = saved.ssid.isNotEmpty() && saved.password.isEmpty() &&
                !(wifi.joinedOpen ?: (saved.security == com.carlink.core.settings.WifiDetails.OPEN)),
            savedHotspot = effective.carHotspot.ssid,
            hotspotMissing = !effective.carHotspot.isValid(),
            method = settings.connectionMethod,
        )
    }

    /**
     * Saves a Same Wi-Fi network next to the others (a network of the same name, or [replaces] when the driver
     * corrected its name, is replaced); wireless CarPlay and Android Auto use the one the car has joined.
     */
    fun saveSameWifi(ssid: String, password: String, replaces: String? = null) {
        updateSettings { com.carlink.core.settings.SameWifiNetworks.replace(it, replaces, com.carlink.core.settings.WifiDetails(ssid, password)) }
        // A blocked start has checked again by itself; one that failed for want of the password connects again too.
        connectWithNewWifi()
    }

    /**
     * A connection type picked on Home together with the Wi-Fi it needs, so the type is never saved without
     * it. A wireless start that failed or waited for this goes on by itself; with nothing under way, it only saves.
     */
    fun useWifi(method: ConnectionMethod, ssid: String, password: String, replaces: String?) {
        val details = com.carlink.core.settings.WifiDetails(ssid, password)
        val newType = method != _unified.value.connectionMethod
        val hotspot = method == ConnectionMethod.CAR_HOTSPOT
        updateSettings(recheck = !hotspot) { withWifi(it, method, details, replaces) }
        if (hotspot) applyCarHotspot(details, newType) else connectWithNewWifi()
    }

    private fun connectWithNewWifi() {
        if (!session.onWifiDetailsSaved()) return
        _attemptStartedAt.value = SystemClock.elapsedRealtime()
        HomeMessages.onDriverRequest()
    }

    private var carHotspotImported = false

    /**
     * Copies the stereo's own hotspot name and password into Settings once per process, without
     * any prompt (app or approved local ADB). What the car broadcasts wins over a stale saved copy.
     */
    private fun importCarHotspot() {
        if (carHotspotImported) return
        carHotspotImported = true
        viewModelScope.launch {
            val system = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.carlink.core.settings.SystemWifi.readHotspot(app, allowRoot = false)
            } ?: return@launch
            updateSettings { it.copy(carHotspot = system) }
        }
    }

    /** The car hotspot read now for the Settings sheet; may show the superuser prompt. */
    suspend fun readCarHotspot(): com.carlink.core.settings.WifiDetails? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.carlink.core.settings.SystemWifi.readHotspot(app, allowRoot = true)
        }

    /** A saved Wi-Fi network's password (root only); may show the superuser prompt. */
    suspend fun readSavedWifiPassword(ssid: String): String? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.carlink.core.settings.SystemWifi.readSavedPassword(ssid)
        }

    /** Saves the car hotspot and, when it differs from what the car broadcasts, applies it to the car. */
    fun saveCarHotspot(details: com.carlink.core.settings.WifiDetails) {
        val named = details.ssid.isNotEmpty()
        updateSettings(recheck = !named) { it.copy(carHotspot = details) }
        if (named) applyCarHotspot(details, newType = false)
    }

    /**
     * Puts [details] on the stereo's hotspot where it broadcasts something else. A blocked or failed wireless start
     * goes on only after that, also when it did not work: the phone gets these details and must find them.
     */
    private fun applyCarHotspot(details: com.carlink.core.settings.WifiDetails, newType: Boolean) {
        viewModelScope.launch {
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val system = com.carlink.core.settings.SystemWifi.readHotspot(app, allowRoot = false)
                    if (system == details) null else com.carlink.core.settings.SystemWifi.writeHotspot(app, details)
                }.getOrDefault(com.carlink.core.settings.SystemWifi.Write.FAILED)
            }
            session.onSettingsChanged(connectionType = newType)
            connectWithNewWifi()
            if (result != null) android.widget.Toast.makeText(app, if (result == com.carlink.core.settings.SystemWifi.Write.APPLIED)
                com.carlink.app.R.string.carlink_settings_hotspot_applied else com.carlink.app.R.string.carlink_settings_hotspot_not_applied,
                android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Remembers the car hotspot's name and password typed on Home (Car hotspot). */
    fun saveCarHotspot(ssid: String, password: String) = saveCarHotspot(com.carlink.core.settings.WifiDetails(ssid, password))

    /**
     * An Advanced picture value replaces the Picture preset: Custom from now on. From Automatic, its
     * current choice is stored in both engines first (#126: Custom kept DiPlay's stale 100 % / HEVC from an
     * earlier preset, a black screen). The seed goes on [EngineWrites]' queue, where the edit and every
     * later one are submitted after it; true when it was queued.
     */
    fun overridePicture(): Boolean {
        val fromAutomatic = _unified.value.picture == com.carlink.core.settings.Picture.AUTOMATIC
        updateSettings { it.copy(picture = com.carlink.core.settings.Picture.CUSTOM) }
        if (fromAutomatic) com.carlink.core.connection.EngineWrites.submit { Connection.keepAutomaticPicture(app) }
        return fromAutomatic
    }

    /**
     * Saves a change to the unified settings and writes it into both engines. A blocked start
     * checks again, so a password or connection type the driver just gave takes effect at once.
     */
    fun updateSettings(change: (UnifiedSettings) -> UnifiedSettings) = updateSettings(recheck = true, change)

    /** Without [recheck] the caller lets a blocked start check again, once what it changed is in place. */
    private fun updateSettings(recheck: Boolean, change: (UnifiedSettings) -> UnifiedSettings) {
        val changed = change(_unified.value)
        val joined = _network.value?.joinedSsid
        val next = changed.copy(homeWifi = changed.homeWifi.matchedTo(joined), moreWifis = changed.moreWifis.map { it.matchedTo(joined) })
        if (next == _unified.value) return
        val before = _unified.value
        _unified.value = next
        // Against the copy shown: it may predate the stereo's reported driving side (not a choice of the old one).
        unifiedStore.save(next, shown = before)
        if (before.useBoardMfi != next.useBoardMfi) com.carlink.core.connection.BoardMfi.onSwitch(app, next.useBoardMfi)
        // One switch for both engines (#115): DiPlay's battery setting follows it before the next CarPlay start.
        if (_vehicle.value.profile == com.carlink.core.settings.VehicleProfile.BYD_DILINK && (before.shareBattery != next.shareBattery || before.chargingPlugs != next.chargingPlugs)) {
            // Off the main thread: DiPlay's setters commit() to disk.
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                com.carlink.core.connection.CarPlaySettingsPolicy.applyBattery(app, next.shareBattery, next.chargingPlugs)
            }
        }
        // Read at each navigation prompt, so it applies to a running CarPlay session at once (#83).
        com.shilapi.xcertplay.media.HostAudio.duckMediaForPrompts = next.duckMusicForDirections
        // Engines read their settings at the start of each session (SessionManager writes them).
        refreshNetwork()
        val newType = next.connectionMethod != before.connectionMethod
        if (newType) HomeMessages.closeDirectOnce()
        if (recheck) session.onSettingsChanged(connectionType = newType)
    }

    /** Share battery's check: may show the car's ADB approval dialog, then reads the battery once. */
    fun checkCarBattery(done: (com.shilapi.xcertplay.hud.BydAdbAccess.Status?) -> Unit) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread({
            val status = runCatching { com.shilapi.xcertplay.hud.BydAdbAccess.check(app, mayAsk = true) }.getOrNull()
            main.post { done(status) }
        }, "carlink-battery-check").start()
    }

    /**
     * Runtime permissions a wireless session cannot start without (Bluetooth, Wi-Fi, location, Local network on
     * Android 17): Home's Allow state. Microphone and notifications are asked later and never block.
     */
    fun missingPermissions(): List<String> = com.carlink.app.ui.setup.SetupPermissions.connectionPermissions()
        .filter { app.checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }

    /**
     * The system screen that fixes [problem]: a radio panel, Location, the overlay grant. Radios and
     * system switches can only be offered by Android's own screens; the screens launch it for a
     * result and check again when the driver comes back (home/rememberProblemFix).
     */
    fun fixIntent(problem: com.carlink.core.core.LinkProblem): Intent? = when (problem) {
        com.carlink.core.core.LinkProblem.BLUETOOTH_OFF -> Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)
        com.carlink.core.core.LinkProblem.WIFI_OFF, com.carlink.core.core.LinkProblem.SAME_WIFI_NOT_JOINED,
        com.carlink.core.core.LinkProblem.SAME_WIFI_PHONE_HOTSPOT, com.carlink.core.core.LinkProblem.CAR_WIFI_SETUP_FAILED ->
            Intent(if (android.os.Build.VERSION.SDK_INT >= 29) android.provider.Settings.Panel.ACTION_WIFI
                else android.provider.Settings.ACTION_WIFI_SETTINGS)
        com.carlink.core.core.LinkProblem.LOCATION_OFF -> Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        // Quick settings holds the switch; the privacy screen is its settings home (Android 12+).
        com.carlink.core.core.LinkProblem.MIC_PRIVACY, com.carlink.core.core.LinkProblem.CAMERA_PRIVACY ->
            Intent(android.provider.Settings.ACTION_PRIVACY_SETTINGS)
        // Android's hotspot screen has no public action; this one opens it on AOSP and most skins.
        com.carlink.core.core.LinkProblem.CAR_HOTSPOT_OFF -> Intent("android.settings.TETHER_SETTINGS")
        com.carlink.core.core.LinkProblem.OVERLAY -> Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            android.net.Uri.parse("package:${app.packageName}"))
        // Android Auto's own settings screen (the one DiAuto's Self Mode opens); its version row unlocks developer settings.
        com.carlink.core.core.LinkProblem.HEAD_UNIT_SERVER_OFF, com.carlink.core.core.LinkProblem.HEAD_UNIT_SERVER_STUCK -> Intent().setClassName(ANDROID_AUTO_PACKAGE,
            "$ANDROID_AUTO_PACKAGE.companion.settings.DefaultSettingsActivity")
        // An FYT stereo's own Car Link app holds the Bluetooth module: its page has Disable.
        com.carlink.core.core.LinkProblem.EXTERNAL_MODULE -> detailsIntent(com.carlink.app.ui.home.CAR_LINK_APP)
        else -> null
    }

    /**
     * The one-tap fix for a problem Home shows, where it needs no activity result:
     * [fixIntent]'s screen opened from the application. Permissions and the VPN consent are
     * launched by the screens for a result (started from here, Android closes the VPN dialog).
     */
    fun fix(problem: com.carlink.core.core.LinkProblem) {
        fixIntent(problem)?.let { intent ->
            runCatching { app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure {
                // No "turn on Bluetooth" dialog on this skin: its Bluetooth settings page has the switch.
                if (problem == com.carlink.core.core.LinkProblem.BLUETOOTH_OFF) openBluetoothSettings()
                // No overlay page on this stereo: CarLink's app details, as in the setup.
                if (problem == com.carlink.core.core.LinkProblem.OVERLAY) com.carlink.app.diagnostics.SystemScreens.openOverlaySettings(app)
                // No hotspot screen on this skin: the wireless settings hold it everywhere.
                if (problem == com.carlink.core.core.LinkProblem.CAR_HOTSPOT_OFF) runCatching {
                    app.startActivity(Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                // An Android Auto without that screen: its app info page still opens it.
                if (problem == com.carlink.core.core.LinkProblem.HEAD_UNIT_SERVER_OFF ||
                    problem == com.carlink.core.core.LinkProblem.HEAD_UNIT_SERVER_STUCK) runCatching {
                    app.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:$ANDROID_AUTO_PACKAGE")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
        }
    }

    /** Back from a fix (a system screen, a permission dialog): a failed or blocked start checks again. */
    fun recheckAfterFix() {
        if (link.value.stage == LinkStage.FAILED) retry()
    }

    fun setPhoneKind(phone: PairedPhone, kind: PhoneKind) = phonesRepository.setKind(phone.address, kind)
    /** Setup's own iPhone/Android choice for a phone that shows no evidence: a guess, not the driver's word on this phone. */
    fun assumePhoneKind(phone: PairedPhone, kind: PhoneKind) = phonesRepository.assumeKind(phone.address, kind)
    /** Connects a phone not known yet through the stereo's module (no address: the module finds it). */
    fun connectNew(kind: PhoneKind) { HomeMessages.onDriverRequest(); session.connect(null, kind, null) }

    /** Forgets [phone] and unpairs it; where Android refuses the unpair, its Bluetooth settings open. */
    fun forgetPhone(phone: PairedPhone) {
        session.forgetPhone(phone.address)
        if (!phonesRepository.forget(phone.address)) openBluetoothSettings()
    }

    /**
     * "Forget and re-pair" for wireless that keeps getting stuck: ends [phone]'s session, drops what
     * CarLink remembers about it (kind, last working path, connection record) and its Bluetooth
     * pairing, removes a leftover Wi-Fi Direct group when nothing runs, then opens Bluetooth settings.
     * DiPlay's own selected iPhone is left alone: CarLink sets it again at every start.
     */
    fun forgetAndRepair(phone: PairedPhone) {
        val current = link.value
        val busy = current.isActive
        // Ending a session on a guess is too heavy: with two same-named phones and a cable
        // session, forgetting either one leaves the cable session running.
        if (busy && PhonesRepository.isCertainlySessionPhone(phone, home.value.phones, current)) session.disconnect()
        session.forgetPhone(phone.address)
        phonesRepository.forget(phone.address)
        if (!busy) kotlin.concurrent.thread(name = "carlink-repair-p2p") {
            runCatching { com.carlink.core.engine.WifiDirectReset.removeGroup(app) }
        }
        com.carlink.core.diagnostics.EventLog.add("CarLink", "forget and re-pair: ${phone.kind} phone forgotten")
        openBluetoothSettings()
    }

    // ---- Preferences -------------------------------------------------------------------

    fun setThemeMode(mode: ThemeMode) { uiPreferences.themeMode = mode; _display.value = readDisplay() }
    fun setUiProfileMode(mode: UiProfileMode) { uiPreferences.uiProfileMode = mode; _display.value = readDisplay() }
    fun setInterfaceScale(scale: Float) { uiPreferences.interfaceScale = scale; _display.value = readDisplay() }
    fun setRenderingMode(mode: RenderingMode) { uiPreferences.renderingMode = mode; _display.value = readDisplay() }

    fun setAutoConnectUsb(on: Boolean) { preferences.autoConnectUsb = on; _connection.value = readConnection() }
    fun setAutoConnectBluetooth(on: Boolean) { preferences.autoConnectBluetooth = on; _connection.value = readConnection() }
    fun setStartOnBoot(on: Boolean) { preferences.startOnBoot = on; _connection.value = readConnection() }
    fun setTurnBluetoothOn(on: Boolean) {
        preferences.turnBluetoothOn = on
        _connection.value = readConnection()
        if (on) com.carlink.core.connection.BluetoothPower.turnOnIfWanted(app, "turning the setting on")
    }
    fun resumeAutoConnect() { preferences.autoConnectPaused = false; _connection.value = readConnection() }
    fun setWirelessOnExternalBluetooth(on: Boolean) {
        preferences.wirelessOnExternalBluetooth = on
        _connection.value = readConnection()
        phonesRepository.refresh()
        com.carlink.core.diagnostics.EventLog.add("CarLink", "Wireless through the stereo's Bluetooth module (experimental): ${if (on) "on" else "off"}" +
            if (preferences.useAndroidBluetooth) " (no effect: Home uses this screen's Bluetooth)" else "")
    }
    /** Home's Bluetooth chooser: the stereo's module, or this screen's own Bluetooth. */
    fun setUseAndroidBluetooth(on: Boolean) {
        preferences.useAndroidBluetooth = on
        preferences.useStereoBluetooth = !on
        _connection.value = readConnection()
        phonesRepository.refresh()
        com.carlink.core.diagnostics.EventLog.add("CarLink", "Bluetooth: ${if (on) "this screen's own" else "the stereo's module"}")
        // A start the other Bluetooth blocked or failed (picked from its failure card) goes ahead without another tap.
        session.onBluetoothChosen()
    }
    /** Settings' "Always use the stereo's Bluetooth": on pins the module; off goes back to CarLink's own judgement. */
    fun setUseStereoBluetooth(on: Boolean) {
        // Back to CarLink's own judgement: what the pinned module taught it goes too, or nothing would change.
        if (!on && preferences.useStereoBluetooth) com.carlink.core.connection.BluetoothRouteMemory(app).clear()
        preferences.useStereoBluetooth = on
        if (on) preferences.useAndroidBluetooth = false
        _connection.value = readConnection()
        phonesRepository.refresh()
        com.carlink.core.diagnostics.EventLog.add("CarLink", "Always use the stereo's Bluetooth: ${if (on) "on" else "off"}")
    }
    /**
     * "Switch the car hotspot on" (#36): Android's tethering call needs "Modify system settings",
     * so turning it on opens that page when it is not allowed yet.
     */
    fun setAutoCarHotspot(on: Boolean) {
        preferences.autoCarHotspot = on
        _connection.value = readConnection()
        if (on && !android.provider.Settings.System.canWrite(app)) runCatching {
            app.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS,
                android.net.Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** "Pause the stereo's zLink": sends zLink its own pause (on) or resume (off) command at once. */
    fun setPauseZLink(on: Boolean) {
        com.carlink.core.connection.ZLinkPause.setPaused(app, on)
        _connection.value = readConnection()
    }

    /** "Act as zLink for the stereo" (FYT units): withdraws at once when off, announces a running CarPlay session when on. */
    fun setActAsZLink(on: Boolean) {
        com.carlink.core.connection.FytZLinkBridge.setEnabled(app, on)
        _connection.value = readConnection()
    }

    private val _stereoCarLinkResult = MutableStateFlow<com.carlink.core.connection.StereoCarLink.Result?>(null)
    /** What came of the last [setStereoCarLinkOff] when there is something to say: Settings or Home shows it until it is closed. */
    val stereoCarLinkResult: StateFlow<com.carlink.core.connection.StereoCarLink.Result?> = _stereoCarLinkResult.asStateFlow()
    private var stereoCarLinkJob: kotlinx.coroutines.Job? = null
    private val _freezingCarLink = MutableStateFlow(false)
    /** [setStereoCarLinkOff] is at work, which takes seconds on a slow stereo and longer while the stereo asks. */
    val freezingCarLink: StateFlow<Boolean> = _freezingCarLink.asStateFlow()

    /** The failure screen's Freeze: Car Link 2.0 off, then the failed connection again, unless the driver left it meanwhile. */
    fun freezeCarLink() = setStereoCarLinkOff(true) { if (link.value.stage == LinkStage.FAILED) retry() }

    fun closeStereoCarLinkResult() { _stereoCarLinkResult.value = null }

    /** "Freeze the stereo's Car Link 2.0": over the stereo's own adb or root, one change at a time. [done] when it simply worked. */
    fun setStereoCarLinkOff(off: Boolean, done: () -> Unit = {}) {
        if (stereoCarLinkJob?.isActive == true) return
        stereoCarLinkJob = viewModelScope.launch {
            _freezingCarLink.value = true
            val result = try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    com.carlink.core.connection.StereoCarLink.set(app, off)
                }
            } finally { _freezingCarLink.value = false }
            _connection.value = readConnection()
            _stereoCarLinkResult.value = result.takeIf { it != com.carlink.core.connection.StereoCarLink.Result.DONE }
            if (result == com.carlink.core.connection.StereoCarLink.Result.DONE) done()
        }
    }

    /** Root mode: turning it on asks the root manager once and grants everything setup asks for. */
    fun setRootMode(on: Boolean) {
        preferences.rootMode = on
        _connection.value = readConnection()
        if (!on) {
            kotlin.concurrent.thread { com.carlink.core.settings.RootMode.projecting(false) }
            return
        }
        viewModelScope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.carlink.core.settings.RootMode.available() &&
                    com.carlink.core.settings.RootMode.grant(app, com.carlink.app.ui.setup.SetupPermissions.runtimePermissions())
            }
            if (!ok) {
                preferences.rootMode = false
                _connection.value = readConnection()
                android.widget.Toast.makeText(app, com.carlink.app.R.string.carlink_settings_root_unavailable, android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /**
     * Applies a checked settings backup (Settings › General › Restore) and refreshes every screen's view of it.
     * [writeAdvanced] writes the engine values (blocking IPC to ":aa"); it runs off the main thread right after the
     * preferences, so everything is written before the refresh and before [done].
     */
    fun restoreSettings(backup: com.carlink.app.ui.settings.SettingsBackup.Backup, writeAdvanced: () -> Unit = {},
                        done: () -> Unit = {}) = viewModelScope.launch {
        // Two commit()s to disk and the engine writes: off the main thread.
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.carlink.app.ui.settings.SettingsBackup.applyPreferences(app, backup)
            writeAdvanced()
        }
        backup.carBrand?.let(::setCarBrand)
        _unified.value = unifiedStore.load()
        _display.value = readDisplay()
        _connection.value = readConnection()
        com.carlink.app.switcher.SwitcherController.onSettingChanged()
        refreshNetwork()
        session.onSettingsChanged(connectionType = true)
        com.carlink.core.diagnostics.EventLog.add("CarLink", "settings restored from a backup (${backup.count} values)")
        if (backup.skipped.isNotEmpty()) com.carlink.core.diagnostics.EventLog.add("CarLink",
            "${backup.skipped.size} values from the backup were left out: ${backup.skipped.joinToString()}")
        done()
    }

    fun setFloatingSwitcher(on: Boolean) {
        uiPreferences.floatingSwitcher = on
        _connection.value = readConnection()
        refreshHomeCards()
        com.carlink.app.switcher.SwitcherController.onSettingChanged()
    }

    // ---- Other screens -----------------------------------------------------------------

    // Engine settings are edited natively in CarLink's Settings (ui/settings); the engines' own
    // settings screens are never opened.

    fun openBluetoothSettings() = start(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))

    fun openAppSettings() = start(appPageIntent())
    fun appPageIntent(): Intent = detailsIntent(app.packageName)

    /** Android's info screen of another app (disable or force-stop a vendor projection app). */
    fun openAppDetails(packageName: String) = start(detailsIntent(packageName))
    fun openAndroidAutoInfo() = openAppDetails(ANDROID_AUTO_PACKAGE)

    private fun detailsIntent(packageName: String) = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        android.net.Uri.fromParts("package", packageName, null))

    private fun start(intent: Intent) {
        runCatching { app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /**
     * The phone Home's main button offers: the one in the current session, else the one the
     * driver used last, else one whose Bluetooth is connected, else the first known phone.
     */
    private fun defaultPhone(phones: List<PairedPhone>): PairedPhone? {
        val known = phones.filter { it.kind != PhoneKind.UNKNOWN }
        fun byAddress(address: String?) = address?.let { a -> known.firstOrNull { it.address.equals(a, ignoreCase = true) } }
        val current = (session.state.value as? SessionState.Active)?.request?.phoneAddress
        return byAddress(current)
            ?: byAddress(com.carlink.core.connection.DeviceEnvironment.lastPhoneAddress(app))
            ?: known.firstOrNull { it.connected }
            ?: known.firstOrNull()
    }

    private fun readDisplay() = DisplayPrefs(uiPreferences.themeMode, uiPreferences.uiProfileMode, uiPreferences.interfaceScale,
        uiPreferences.renderingMode, RenderingPolicy.autoIsLite(app))

    // The short pause after a Disconnect is silent: Home shows its normal ready state, no "Resume".
    private fun readConnection() = ConnectionPrefs(
        preferences.autoConnectUsb, preferences.autoConnectBluetooth, preferences.startOnBoot, autoConnectPaused = false,
        turnBluetoothOn = preferences.turnBluetoothOn.takeIf { com.carlink.core.connection.BluetoothPower.possible() },
        floatingSwitcher = uiPreferences.floatingSwitcher, wirelessOnExternalBluetooth = preferences.wirelessOnExternalBluetooth,
        useAndroidBluetooth = preferences.useAndroidBluetooth, useStereoBluetooth = preferences.useStereoBluetooth, rootMode = preferences.rootMode, autoCarHotspot = preferences.autoCarHotspot,
        androidAutoOnScreen = preferences.androidAutoOnScreen,
        androidAutoInstalled = runCatching { app.packageManager.getPackageInfo(ANDROID_AUTO_PACKAGE, 0) }.isSuccess,
        // The check Android Auto itself fails on: it starts this activity when a head unit connects.
        androidAutoCanRunCar = runCatching {
            app.packageManager.queryIntentActivities(
                Intent("com.google.android.gms.carsetup.START_DUPLEX").setPackage(ANDROID_AUTO_PACKAGE), 0).isNotEmpty()
        }.getOrDefault(false),
        zLinkInstalled = com.carlink.core.connection.ZLinkPause.installed(app), pauseZLink = preferences.pauseZLink,
        zLinkBridgeOffered = com.carlink.core.detect.HeadUnitDetector.isFyt &&
            com.carlink.core.connection.FytZLinkBridge.mainServerPresent(app),
        actAsZLink = preferences.actAsZLink,
        stereoCarLinkOff = com.carlink.core.connection.StereoCarLink.run { off(state(app)) })

    fun setAndroidAutoOnScreen(on: Boolean) {
        preferences.androidAutoOnScreen = on
        _connection.value = readConnection()
        com.carlink.core.diagnostics.EventLog.add("CarLink", "Android Auto on this screen (experimental): ${if (on) "on" else "off"}")
    }

    /** Home's "Run Android Auto on this screen" (experimental Self Mode). */
    fun startSelf() {
        _connection.value = _connection.value.copy(autoConnectPaused = false)
        _attemptStartedAt.value = SystemClock.elapsedRealtime()
        HomeMessages.onDriverRequest()
        session.startSelf()
    }

    private companion object {
        const val ANDROID_AUTO_PACKAGE = "com.google.android.projection.gearhead"
    }
}
