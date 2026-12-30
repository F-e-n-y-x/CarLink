package com.carlink.app.ui.home

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.carlink.app.R
import com.carlink.app.ui.CarLinkViewModel
import com.carlink.app.ui.ConnectionPrefs
import com.carlink.app.ui.HomeState
import com.carlink.app.ui.NetworkPreview
import com.carlink.app.ui.Route
import com.carlink.app.ui.components.engineName
import com.carlink.app.ui.components.isolate
import com.carlink.app.ui.components.phoneTitle
import com.carlink.app.ui.premium.GlassButton
import com.carlink.app.ui.premium.IonButton
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.core.connection.DETAIL_PHONE_NOT_ANSWERING
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.BluetoothAvailability
import com.carlink.core.detect.PairedPhone
import com.carlink.core.detect.StereoBluetooth
import com.carlink.core.connection.DeviceEnvironment
import com.carlink.core.settings.ConnectionMethod
import com.carlink.core.settings.WifiDetails
import com.carlink.core.settings.WirelessPath
import com.carlink.core.settings.isValid
import kotlinx.coroutines.launch

/** The modes of Home's stage (design/RESEARCH_PREMIUM_UX.md §7.3). */
internal enum class HomeMode {
    PERMISSION, BLUETOOTH_OFF, READY_EMPTY, READY_PHONE,
    /** Idle on a stereo where wireless cannot start for this phone (external Bluetooth module): the cable is the way. */
    CABLE_ONLY,
    CONNECTING,
    /** A wireless attempt the phone has not answered for a while: calm, caution, nothing animates. */
    NOT_ANSWERING,
    CONNECTED, FAILED,
}

internal fun homeMode(home: HomeState, permissionsNeeded: Boolean, cableOnly: Boolean = false,
                      bluetoothViaModule: Boolean = false): HomeMode = when {
    home.link.stage == LinkStage.CONNECTED -> HomeMode.CONNECTED
    phoneSilent(home.link) -> HomeMode.NOT_ANSWERING
    home.link.stage == LinkStage.WAITING || home.link.stage == LinkStage.CONNECTING -> HomeMode.CONNECTING
    home.link.stage == LinkStage.FAILED -> HomeMode.FAILED
    permissionsNeeded -> HomeMode.PERMISSION
    // Before "Bluetooth is off" and "Pair a phone": neither helps when apps cannot use this stereo's Bluetooth.
    cableOnly -> HomeMode.CABLE_ONLY
    // The stereo's module carries wireless Android Auto, so Android's own Bluetooth switch does not matter.
    home.bluetooth == BluetoothAvailability.OFF && !bluetoothViaModule -> HomeMode.BLUETOOTH_OFF
    home.defaultPhone != null -> HomeMode.READY_PHONE
    else -> HomeMode.READY_EMPTY
}

/** Wireless Android Auto through the phone's head unit server (#70): no Bluetooth, the phone's developer setting instead. */
internal fun headUnitServer(ui: HomeUi): Boolean = ui.home.link.engine == Engine.ANDROID_AUTO &&
    ui.home.link.transport == Transport.WIRELESS && ui.network?.path == com.carlink.core.settings.WirelessPath.HEADUNIT_SERVER

/** The phone has not answered for a while (wireless or USB), and the attempt is still on its first step. */
private fun phoneSilent(link: LinkState): Boolean =
    (link.stage == LinkStage.WAITING || link.stage == LinkStage.CONNECTING) && link.step <= 1 &&
        (link.detail == DETAIL_PHONE_NOT_ANSWERING || link.notice?.kind == com.carlink.core.core.LinkNoticeKind.NOT_ANSWERING)

/** Everything Home needs, so previews and the screenshot gallery can render it without a ViewModel. */
internal data class HomeUi(
    val home: HomeState,
    val connection: ConnectionPrefs,
    val network: NetworkPreview?,
    val permissionsNeeded: Boolean,
    /** How the default phone usually connects (from its connection record), or null before it has one. */
    val usual: PhoneUsual? = null,
    /** What this stereo's Bluetooth is (null until the probe finished). */
    val stereo: StereoBluetooth? = null,
    /** The same for CarPlay, where the two engines last connected over different Bluetooths. */
    val stereoCarPlay: StereoBluetooth? = stereo,
    /**
     * After a failure: the prefilled GitHub report, shown as a QR code to scan with a phone (the quick
     * link small, the fullest link that still scans in the large view, and its plain text with a log excerpt).
     */
    val report: com.carlink.app.diagnostics.GitHubIssueReport.Report? = null,
    /** The wireless path each known phone connected on last (by address), for the phone rows. */
    val lastPaths: Map<String, WirelessPath> = emptyMap(),
    /** The address of the phone used last, marked "last used". */
    val lastUsed: String? = null,
    /** elapsedRealtime when the current attempt started, for the live steps' timer. */
    val attemptStartedAt: Long? = null,
    /** A failure's [report] is being built (a placeholder shows meanwhile). */
    val reportPending: Boolean = false,
    /** Skipped or refused setup items Home's "Finish setup" card counts; 0 hides it. */
    val finishCount: Int = 0,
    /** The stereo's module socket exists but Android blocks apps from it (#154; StereoBluetoothReport.socketDenied). */
    val stereoSocketDenied: Boolean = false,
    /** Ask for "Display over other apps": the floating button is on but cannot show (OverlayAsk). */
    val overlayAsk: Boolean = false,
    /** Something to know, in the notice box until it is closed ([HomeMessages]). */
    val message: HomeMessage? = null,
    /** The Picture setting is Light already. */
    val lightPicture: Boolean = false,
    /** An FYT stereo's own Car Link app is here and enabled ([CAR_LINK_APP]). */
    val carLinkApp: Boolean = false,
    /** That app is being frozen right now. */
    val freezingCarLink: Boolean = false,
) {
    /** This attempt used Wi-Fi Direct for once, while another connection type is saved. */
    val directOnce: Boolean get() = home.link.directOnce && network?.method != ConnectionMethod.WIFI_DIRECT

    /**
     * Wireless cannot start for the default phone's engine here (for either engine when no phone is
     * known), so Home offers the cable instead of a Connect that can only fail.
     */
    val cableOnly: Boolean get() = stereo != null && (home.defaultPhone?.kind?.engine?.let(::listOf) ?: Engine.entries)
        .all(::wirelessUnavailable)

    /** This stereo blocks wireless [engine] (DeviceEnvironment.wirelessUnavailable); false until the probe finished. */
    fun wirelessUnavailable(engine: Engine): Boolean = (if (engine == Engine.CARPLAY) stereoCarPlay else stereo)?.let {
        DeviceEnvironment.wirelessUnavailable(it, connection.wirelessOnExternalBluetooth,
            network?.method == com.carlink.core.settings.ConnectionMethod.HEADUNIT_SERVER, engine)
    } == true

    /** Wireless Android Auto goes through the stereo's Bluetooth module (the driver's experimental opt-in). */
    val bluetoothViaModule: Boolean get() =
        stereo != null && DeviceEnvironment.moduleRoute(stereo, connection.wirelessOnExternalBluetooth) != null

    /** The failed wireless start went over the stereo's module, so this screen's own Bluetooth is another way. */
    val failedOverModule: Boolean get() = home.link.transport == Transport.WIRELESS && home.link.path != WirelessPath.HEADUNIT_SERVER &&
        when (home.link.engine) {
            Engine.CARPLAY -> stereoCarPlay != null && DeviceEnvironment.moduleCarPlayKind(stereoCarPlay, connection.wirelessOnExternalBluetooth) != null
            Engine.ANDROID_AUTO -> bluetoothViaModule
            null -> false
        }
}

internal interface HomeActions {
    fun requestPermissions() {}
    fun openBluetoothSettings() {}
    /** The Bluetooth chip: a chooser when the stereo has its own module, else Android's settings. */
    fun chooseBluetooth() = openBluetoothSettings()
    /** Guided first-time pairing (the setup's pairing step); Android's Bluetooth settings where there is none. */
    fun pairPhone() = openBluetoothSettings()
    fun connect(phone: PairedPhone) {}
    fun switchTo(phone: PairedPhone) {}
    fun setPhoneKind(phone: PairedPhone, kind: PhoneKind) {}
    /** The driver says what [phone] is, and it connects with that engine. */
    fun connectAs(phone: PairedPhone, kind: PhoneKind) {
        setPhoneKind(phone, kind)
        connect(phone.copy(kind = kind))
    }
    fun forgetPhone(phone: PairedPhone) {}
    /** "Forget and re-pair": CarLink forgets the phone's pairing and paths, then opens Bluetooth settings. */
    fun forgetAndRepair(phone: PairedPhone) {}
    /** A phone not known yet (paired with the stereo's module): connect it through the module. */
    fun connectNew(kind: PhoneKind) {}
    /** Opens the Phones sheet (Home's own sheet state). */
    fun openPhones() {}
    /** Opens the Network sheet (Home's own sheet state). */
    fun openNetwork() {}
    fun retry() {}
    fun disconnect() {}
    /** "Back" on a failure or a blocked start: clears it without connecting again. */
    fun dismissFailure() {}
    fun returnToProjection() {}
    fun resumeAutoConnect() {}
    /** [replaces]: the saved name the driver corrected. */
    fun saveSameWifi(ssid: String, password: String, replaces: String?) {}
    fun saveCarHotspot(ssid: String, password: String) {}
    fun setConnectionMethod(method: ConnectionMethod) {}
    /** The one-tap fix for [problem]: turn a radio on, open a permission screen, switch path. */
    fun fix(problem: LinkProblem) {}
    fun navigate(route: Route) {}
    /** "Report a problem on GitHub", offered on the failure states. */
    fun reportProblem() {}
    /** CarPlay sound but no picture ([LinkNoticeKind.NO_PICTURE]): turn on Direct video output and reconnect. */
    fun turnOnDirectVideo() {}
    /** "Run Android Auto on this screen" (experimental Self Mode). */
    fun startSelf() {}
    /** Home's "Connect automatically" switch: known phones connect over Bluetooth as they come near. */
    fun setAutoConnect(on: Boolean) {}
    /** "Not now" on the overlay ask (its Allow is [fix] with LinkProblem.OVERLAY). */
    fun dismissOverlayAsk() {}
    /** Home itself, for what only it can do (CarPlay's waiting view shows this screen too). */
    fun openHome() {}
    /** Wi-Fi Direct for this attempt; the saved connection type stays. */
    fun connectDirectOnce() = openHome()
    /** After that failed: the saved connection type again. */
    fun retryUsualWay() = openHome()
    /** Closes the Wi-Fi Direct connection something else left open on this screen, then connects. */
    fun freeWifiDirect() = openHome()
    /** "Keep using it": Wi-Fi Direct becomes the connection type. */
    fun keepWifiDirect() = openHome()
    /** The connection type together with the Wi-Fi it needs; then the usual phone connects. */
    fun useWifi(method: ConnectionMethod, ssid: String, password: String, replaces: String?) = openHome()
    /** Picture becomes Light, and the phone connects again. */
    fun useLightPicture() = openHome()
    fun openPictureSettings() = openHome()
    /** Freezes the FYT stereo's own Car Link 2.0 (connection/StereoCarLink), then connects again. */
    fun freezeCarLink() = openHome()
    /** Android's page of CarLink, with its permissions. */
    fun openAppPage() = openHome()
    /** Android's page of the Android Auto app: Force stop for its stuck head unit server (#221). */
    fun openAndroidAutoInfo() = openHome()
    /** How fast an iPhone charges on the cable; then it connects again. */
    fun setUsbCharging(current: com.shilapi.xcertplay.UsbChargingCurrent) = openHome()
    /** The notice box's close button. */
    fun closeMessage() = HomeMessages.close()
}

/** Home's idle modes, where "Run Android Auto on this screen" is offered when switched on. */
internal fun HomeMode.isIdle(): Boolean =
    this == HomeMode.READY_EMPTY || this == HomeMode.READY_PHONE || this == HomeMode.CABLE_ONLY || this == HomeMode.BLUETOOTH_OFF

@Composable
fun HomeScreen(vm: CarLinkViewModel, navigate: (Route) -> Unit,
               openSettings: (com.carlink.core.settings.SettingsCategory) -> Unit = { navigate(Route.SETTINGS) }) {
    val home by vm.home.collectAsStateWithLifecycle()
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        HomeMessages.homeShowing = true
        onPauseOrDispose { HomeMessages.homeShowing = false }
    }
    val connection by vm.connection.collectAsStateWithLifecycle()
    val network by vm.network.collectAsStateWithLifecycle()
    val permissionsNeeded by vm.permissionsNeeded.collectAsStateWithLifecycle()
    val finishCount by vm.finishCount.collectAsStateWithLifecycle()
    val overlayAsk by vm.overlayAsk.collectAsStateWithLifecycle()
    val usual by vm.usual.collectAsStateWithLifecycle()
    val stereo by vm.stereoBluetooth.collectAsStateWithLifecycle()
    val fixProblem = rememberProblemFix(vm)
    val appPage = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.recheckAfterFix() }
    val reportProblem = com.carlink.app.ui.diagnostics.rememberReportProblem(vm)
    // A failure gets its report ready at once, so the driver only scans the code on Home.
    val reportContext = androidx.compose.ui.platform.LocalContext.current
    var failureReport by remember { mutableStateOf<com.carlink.app.diagnostics.GitHubIssueReport.Report?>(null) }
    var reportPending by remember { mutableStateOf(false) }
    LaunchedEffect(home.link.stage, home.link.problem, home.link.detail) {
        val failed = home.link.stage == com.carlink.core.core.LinkStage.FAILED
        reportPending = failed
        failureReport = if (!failed) null
        else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                com.carlink.app.diagnostics.IssueReporter.build(reportContext, com.carlink.app.diagnostics.IssueReporter.Inputs(
                    vm.lastSessions(), vm.health.value, vm.carBrandName(), vm.savedSecrets(), vm.reportSettings()))
            }.getOrNull()
        }
        reportPending = false
    }
    var choosingBluetooth by remember { mutableStateOf(false) }
    // The module's own markers, so the choice is offered where a phone bonded to Android made the
    // probe call the module a likely false positive.
    val moduleDetected by rememberUpdatedState(stereo?.moduleOnly?.blocksWireless == true)
    // Read again as a session moves on: it may have shown which Bluetooth reaches the phone.
    // For the session's phone, or the one Home offers: two phones may be on different Bluetooths.
    fun effective(engine: Engine) = stereo?.let { report ->
        val phone = if (home.link.engine == engine) home.link.phoneAddress else home.defaultPhone?.takeIf { it.kind.engine == engine }?.address
        DeviceEnvironment.effective(reportContext, engine, report, phone)
    }
    val effectiveStereo = remember(stereo, connection, home.link, home.defaultPhone) { effective(Engine.ANDROID_AUTO) }
    val effectiveStereoCarPlay = remember(stereo, connection, home.link, home.defaultPhone) { effective(Engine.CARPLAY) }
    val actions = remember(vm) {
        object : HomeActions {
            override fun chooseBluetooth() = if (moduleDetected) choosingBluetooth = true else vm.openBluetoothSettings()
            override fun requestPermissions() = fixProblem(LinkProblem.PERMISSIONS)
            override fun openBluetoothSettings() = vm.openBluetoothSettings()
            override fun pairPhone() = navigate(Route.SETUP_PAIR)
            override fun connect(phone: PairedPhone) = vm.connect(phone)
            override fun switchTo(phone: PairedPhone) = vm.switchTo(phone)
            override fun setPhoneKind(phone: PairedPhone, kind: PhoneKind) = vm.setPhoneKind(phone, kind)
            override fun forgetPhone(phone: PairedPhone) = vm.forgetPhone(phone)
            override fun forgetAndRepair(phone: PairedPhone) = vm.forgetAndRepair(phone)
            override fun connectNew(kind: PhoneKind) = vm.connectNew(kind)
            override fun retry() = vm.retry()
            override fun disconnect() = vm.disconnect()
            override fun dismissFailure() = vm.dismissFailure()
            override fun returnToProjection() = vm.returnToProjection()
            override fun resumeAutoConnect() = vm.resumeAutoConnect()
            override fun saveSameWifi(ssid: String, password: String, replaces: String?) = vm.saveSameWifi(ssid, password, replaces)
            override fun saveCarHotspot(ssid: String, password: String) = vm.saveCarHotspot(ssid, password)
            override fun setConnectionMethod(method: ConnectionMethod) = vm.updateSettings { it.copy(connectionMethod = method) }
            override fun fix(problem: LinkProblem) = fixProblem(problem)
            override fun navigate(route: Route) = navigate(route)
            override fun reportProblem() = reportProblem()
            override fun turnOnDirectVideo() = vm.turnOnDirectVideo()
            override fun startSelf() = vm.startSelf()
            override fun setAutoConnect(on: Boolean) = vm.setAutoConnectBluetooth(on)
            override fun dismissOverlayAsk() = vm.dismissOverlayAsk()
            override fun connectDirectOnce() = vm.connectDirectOnce()
            override fun retryUsualWay() = vm.retryUsualWay()
            override fun freeWifiDirect() = vm.freeWifiDirect()
            override fun keepWifiDirect() = vm.keepWifiDirect()
            override fun useWifi(method: ConnectionMethod, ssid: String, password: String, replaces: String?) = vm.useWifi(method, ssid, password, replaces)
            override fun useLightPicture() = vm.useLightPicture()
            override fun openPictureSettings() = openSettings(com.carlink.core.settings.SettingsCategory.DISPLAY)
            override fun freezeCarLink() = vm.freezeCarLink()
            override fun openAndroidAutoInfo() = vm.openAndroidAutoInfo()
            override fun openAppPage() { runCatching { appPage.launch(vm.appPageIntent()) }.onFailure { vm.openAppSettings() } }
            override fun setUsbCharging(current: com.shilapi.xcertplay.UsbChargingCurrent) = vm.setUsbCharging(current)
        }
    }
    val attemptStartedAt by vm.attemptStartedAt.collectAsStateWithLifecycle()
    // Read-only, from what the session layer remembers: each phone's last working path, and the phone used last.
    val lastPaths = remember(home.phones) {
        val memory = com.carlink.core.connection.PathMemory(reportContext)
        home.phones.mapNotNull { p -> p.kind.engine?.let { memory.lastWorking(it, p.address) }?.let { p.address to it } }.toMap()
    }
    val lastUsed = remember(home.phones, home.link.stage) { DeviceEnvironment.lastPhoneAddress(reportContext) }
    HomeContent(HomeUi(home, connection, network, permissionsNeeded, usual, effectiveStereo, effectiveStereoCarPlay, failureReport, lastPaths, lastUsed,
        attemptStartedAt, reportPending && failureReport == null, finishCount, stereo?.socketDenied == true, overlayAsk,
        HomeMessages.current.collectAsStateWithLifecycle().value,
        lightPicture = vm.unified.collectAsStateWithLifecycle().value.picture == com.carlink.core.settings.Picture.LIGHT,
        // Read again with each attempt: the driver may just have disabled it.
        carLinkApp = remember(home.link) { home.link.problem == LinkProblem.EXTERNAL_MODULE && carLinkAppEnabled(reportContext) },
        freezingCarLink = vm.freezingCarLink.collectAsStateWithLifecycle().value), actions,
        openSheet = vm.homeSheet.collectAsStateWithLifecycle().value, onSheetOpened = { vm.homeSheet.value = null })
    val frozen by vm.stereoCarLinkResult.collectAsStateWithLifecycle()
    frozen?.let { result ->
        com.carlink.app.ui.settings.StereoCarLinkDialog(result, off = connection.stereoCarLinkOff == true, onDismiss = vm::closeStereoCarLinkResult,
            onOpenApp = { vm.closeStereoCarLinkResult(); actions.fix(LinkProblem.EXTERNAL_MODULE) })
    }
    // A second USB phone: the floating overlay asks over any screen; without the overlay
    // permission Home asks itself.
    val pendingSwitch by vm.pendingSwitch.collectAsStateWithLifecycle()
    pendingSwitch?.let { request ->
        val context = androidx.compose.ui.platform.LocalContext.current
        if (android.os.Build.VERSION.SDK_INT < 23 || !android.provider.Settings.canDrawOverlays(context)) {
            SwitchPhoneDialog(request.phoneName ?: "", home.link.engine,
                stringResource(R.string.carlink_switch_how, engineName(request.engine), stringResource(
                    if (request.transport == Transport.USB) R.string.carlink_switch_via_usb else R.string.carlink_switch_via_wireless)),
                onSwitch = vm::acceptSwitch, onKeep = vm::declineSwitch)
        }
    }
    val pendingChoice by vm.pendingChoice.collectAsStateWithLifecycle()
    pendingChoice?.let { phones -> ChoosePhoneDialog(phones, onPick = vm::choosePhone, onDismiss = vm::dismissChoice) }
    if (choosingBluetooth) BluetoothSheet(effectiveStereo?.blocksWireless != true, onPick = vm::setUseAndroidBluetooth,
        onSettings = vm::openBluetoothSettings, onDismiss = { choosingBluetooth = false })
    // The stereo's system died under a Wi-Fi Direct session (WifiDirectCrashGuard): offer the car hotspot once.
    val directRestarted by vm.directRestarted.collectAsStateWithLifecycle()
    if (directRestarted) WifiDirectRestartedDialog(
        onUseHotspot = {
            vm.dismissDirectRestarted()
            // Only a hand-picked Wi-Fi Direct is changed: Automatic stays Automatic, so lifting the block brings Wi-Fi Direct back.
            vm.updateSettings { if (it.connectionMethod == ConnectionMethod.WIFI_DIRECT) it.copy(connectionMethod = ConnectionMethod.CAR_HOTSPOT) else it }
            openSettings(com.carlink.core.settings.SettingsCategory.CONNECTION)
        },
        onLater = vm::dismissDirectRestarted,
    )
}

/** The failure report's QR code, as large as the screen allows. */
@Composable
internal fun ReportQrDialog(report: com.carlink.app.diagnostics.GitHubIssueReport.Report?, onOpenHere: () -> Unit,
                           onDismiss: () -> Unit) = com.carlink.app.ui.flow.FlowMaterial {
    // The link opens the issue page; the text code carries the whole report and log to copy, since
    // the GitHub app keeps only a link's title.
    var asText by rememberSaveable { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // A driver whose CarLink runs on the phone or tablet itself cannot scan its own screen.
    val browser = remember(report) { report != null && com.carlink.app.diagnostics.IssueReporter.browserAvailable(context, report.url) }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val wide = configuration.screenWidthDp > configuration.screenHeightDp
    @Composable fun Code(modifier: Modifier) = androidx.compose.foundation.layout.BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // As large as the dialog allows: a larger code carries more of the report at the same module size.
        val size = minOf(maxWidth, maxHeight, 520.dp)
        if (report == null) return@BoxWithConstraints Text(stringResource(R.string.carlink_home_report_preparing))
        val shown = if (asText) report.qrText else report.qrUrlFor(size.value)
        com.carlink.app.ui.components.QrCode(shown, size, stringResource(R.string.carlink_report_qr_a11y), Modifier.clickable(onClick = onDismiss))
    }
    @Composable fun Words() = Text(stringResource(R.string.carlink_report_qr_log), style = MaterialTheme.typography.bodyMedium)
    @Composable fun ShareLog() = IonButton(stringResource(R.string.carlink_diag_log_share),
        { scope.launch { com.carlink.app.ui.diagnostics.shareConnectionLog(context) } }, icon = R.drawable.carlink_ic_ios_share)
    // Shows first what the public issue will hold, as in Diagnostics.
    @Composable fun OpenHere() { if (browser) GlassButton(stringResource(R.string.carlink_report_open_here), onOpenHere, icon = R.drawable.carlink_ic_open_in_new) }
    @Composable fun TextOrLink() = GlassButton(stringResource(if (asText) R.string.carlink_report_qr_simple else R.string.carlink_report_qr_with_log),
        { asText = !asText })
    @Composable fun Close() = GlassButton(stringResource(R.string.carlink_home_cable_ok), onDismiss)
    val color = MaterialTheme.colorScheme.surfaceContainerHigh
    val properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    // A stereo is low: the code gets the whole height, and everything else stands beside it.
    if (wide) androidx.compose.ui.window.Dialog(onDismiss, properties) {
        androidx.compose.material3.Surface(Modifier.padding(16.dp).widthIn(max = 1100.dp), shape = MaterialTheme.shapes.extraLarge, color = color) {
            Row(Modifier.padding(20.dp), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                Code(Modifier.weight(1f))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.carlink_report_qr_title), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                        androidx.compose.material3.IconButton(onDismiss, Modifier.size(com.carlink.app.ui.theme.CarLinkTokens.dimens.minTouch)) {
                            androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(R.drawable.carlink_ic_close),
                                stringResource(R.string.carlink_home_cable_ok), Modifier.size(28.dp))
                        }
                    }
                    Column(Modifier.weight(1f, fill = false).verticalScroll(androidx.compose.foundation.rememberScrollState())) { Words() }
                    Spacer(Modifier.height(12.dp))
                    ShareLog()
                    OpenHere()
                    TextOrLink()
                }
            }
        }
    } else AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.carlink_report_qr_title)) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Code(Modifier.fillMaxWidth().weight(1f, fill = false))
                Spacer(Modifier.height(12.dp))
                Words()
            }
        },
        dismissButton = { OpenHere(); TextOrLink() },
        confirmButton = { Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { ShareLog(); Close() } },
        containerColor = color,
        properties = properties,
        modifier = Modifier.padding(24.dp).widthIn(max = 600.dp),
    )
}

/** An iPhone and an Android phone could both connect: the driver picks, CarLink does not guess. */
@Composable
private fun ChoosePhoneDialog(phones: List<com.carlink.core.connection.PhoneOption>,
                              onPick: (com.carlink.core.connection.PhoneOption) -> Unit, onDismiss: () -> Unit) = com.carlink.app.ui.flow.FlowMaterial {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.carlink_choose_phone_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.carlink_choose_phone_body), style = MaterialTheme.typography.bodyLarge)
                phones.forEach { phone ->
                    val engine = phone.kind.engine
                    val label = (phone.name?.let { phoneTitle(it) } ?: phone.address) + (engine?.let { " · " + engineName(it) } ?: "")
                    IonButton(label, { onPick(phone) },
                        icon = if (phone.kind == PhoneKind.IPHONE) R.drawable.carlink_ic_phone_iphone else R.drawable.carlink_ic_phone_android)
                }
            }
        },
        confirmButton = {},
        dismissButton = { GlassButton(stringResource(R.string.carlink_choose_phone_later), onDismiss) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

/**
 * The one-tap fix for a [LinkProblem], shared by Home and the setup's pairing step: the
 * permission dialog, Android's VPN consent (which only stays open when started for a result from
 * an activity), or the system screen from [CarLinkViewModel.fixIntent]. Coming back checks again,
 * so the driver does not have to tap Try again after fixing it.
 */
@Composable
internal fun rememberProblemFix(vm: CarLinkViewModel): (LinkProblem) -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.refreshPhones()
        vm.recheckAfterFix()
    }
    val screen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { vm.recheckAfterFix() }
    return remember(vm) {
        { problem: LinkProblem ->
            when (problem) {
                LinkProblem.PERMISSIONS -> permissions.launch(vm.missingPermissions().toTypedArray())
                LinkProblem.VPN_CONSENT -> android.net.VpnService.prepare(context)?.let { screen.launch(it) } ?: vm.retry()
                else -> vm.fixIntent(problem)?.let { intent -> runCatching { screen.launch(intent) }.onFailure { vm.fix(problem) } }
                    ?: vm.fix(problem)
            }
        }
    }
}

/** The label and icon of [problem]'s one-tap fix (a switch, a permission, a system screen), or null when it has none. */
internal fun oneTapFix(problem: LinkProblem?): Pair<Int, Int>? = when (problem) {
    LinkProblem.BLUETOOTH_OFF, LinkProblem.WIFI_OFF -> R.string.carlink_home_fix_turn_on to R.drawable.carlink_ic_check
    LinkProblem.PERMISSIONS, LinkProblem.OVERLAY, LinkProblem.VPN_CONSENT -> R.string.carlink_home_fix_allow to R.drawable.carlink_ic_check
    LinkProblem.LOCATION_OFF, LinkProblem.MIC_PRIVACY, LinkProblem.CAMERA_PRIVACY -> R.string.carlink_home_fix_open_settings to R.drawable.carlink_ic_settings
    LinkProblem.SAME_WIFI_NOT_JOINED, LinkProblem.SAME_WIFI_PHONE_HOTSPOT -> R.string.carlink_home_fix_open_wifi to R.drawable.carlink_ic_wifi
    LinkProblem.CAR_HOTSPOT_OFF -> R.string.carlink_home_fix_open_hotspot to R.drawable.carlink_ic_wifi
    else -> null
}

/** The one question before another phone takes over, wherever it was picked: [how] it would connect, when known, and what stops. */
@Composable
internal fun SwitchPhoneDialog(phoneName: String, running: Engine?, how: String?, onSwitch: () -> Unit, onKeep: () -> Unit) =
    com.carlink.app.ui.flow.FlowMaterial {
    AlertDialog(
        onDismissRequest = onKeep,
        title = { Text(stringResource(R.string.carlink_home_switch_title, isolate(phoneTitle(phoneName)))) },
        text = {
            Text(listOfNotNull(how, stringResource(R.string.carlink_home_switch_body, running?.let { engineName(it) } ?: "")).joinToString("\n"),
                style = MaterialTheme.typography.bodyLarge)
        },
        confirmButton = { IonButton(stringResource(R.string.carlink_home_switch_action), onSwitch) },
        dismissButton = { GlassButton(stringResource(R.string.carlink_switch_keep), onKeep) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

/** After the stereo's system restarted under Wi-Fi Direct: the car hotspot, in one tap. */
@Composable
internal fun WifiDirectRestartedDialog(onUseHotspot: () -> Unit, onLater: () -> Unit) = com.carlink.app.ui.flow.FlowMaterial {
    AlertDialog(
        onDismissRequest = onLater,
        icon = { Icon(painterResource(R.drawable.carlink_ic_wifi_tethering), null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(stringResource(R.string.carlink_home_direct_restarted_title)) },
        text = { Text(stringResource(R.string.carlink_home_direct_restarted_body), style = MaterialTheme.typography.bodyLarge) },
        confirmButton = { IonButton(stringResource(R.string.carlink_home_direct_restarted_use_hotspot), onUseHotspot) },
        dismissButton = { GlassButton(stringResource(R.string.carlink_home_direct_restarted_later), onLater) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

/** The cable, step by step; [onlyWay]: and why it is the way on this stereo. */
@Composable
private fun CableHelpDialog(onlyWay: Boolean, onDismiss: () -> Unit) = com.carlink.app.ui.flow.FlowMaterial {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(painterResource(R.drawable.carlink_ic_usb), null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(stringResource(R.string.carlink_home_cable_title)) },
        text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(stringResource(R.string.carlink_home_cable_body), style = MaterialTheme.typography.bodyLarge)
                if (onlyWay) Text(stringResource(R.string.carlink_home_cable_why), style = MaterialTheme.typography.bodyLarge)
            }
        },
        confirmButton = { IonButton(stringResource(R.string.carlink_home_cable_ok), onDismiss) },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

/**
 * Home, Concept E "Flow Pro" ([FlowHome]). Its dialogs and sheets are hoisted here, so a layout
 * change (rotation, split screen) keeps an open dialog. Without [ownSheets] (CarPlay's waiting
 * view) the Phones and Network statuses call [HomeActions.openPhones] and [HomeActions.openNetwork],
 * which open Home on that sheet ([openSheet]) instead.
 */
@Composable
internal fun HomeContent(ui: HomeUi, actions: HomeActions, ownSheets: Boolean = true, openSheet: HomeSheet? = null,
                         onSheetOpened: () -> Unit = {}) = com.carlink.app.ui.flow.FlowMaterial {
    var phonesOpen by rememberSaveable { mutableStateOf(false) }
    var networkOpen by rememberSaveable { mutableStateOf(false) }
    var cableHelp by rememberSaveable { mutableStateOf(false) }
    var reportOpen by rememberSaveable { mutableStateOf(false) }
    var wifiPassword by rememberSaveable { mutableStateOf(false) }
    var repair by rememberSaveable { mutableStateOf(false) }
    var chooseType by rememberSaveable { mutableStateOf(false) }
    var charging by rememberSaveable { mutableStateOf(false) }
    var serverSteps by rememberSaveable { mutableStateOf(false) }
    // A connection type that needs a Wi-Fi password CarLink does not have: it is asked for first.
    var wifiFor by rememberSaveable { mutableStateOf<ConnectionMethod?>(null) }
    var switchTo by remember { mutableStateOf<PairedPhone?>(null) }
    val probed = ui.stereo != null
    LaunchedEffect(openSheet, probed) {
        // One sheet at a time: the one just asked for replaces the other.
        when (openSheet ?: return@LaunchedEffect) {
            HomeSheet.PHONES -> { phonesOpen = true; networkOpen = false }
            HomeSheet.NETWORK -> { networkOpen = true; phonesOpen = false }
            HomeSheet.BLUETOOTH -> {
                // Home was just started for this: which Bluetooths there are is known a moment later (it runs again then).
                if (!probed) kotlinx.coroutines.delay(PROBE_WAIT_MILLIS)
                actions.chooseBluetooth()
            }
        }
        onSheetOpened()
    }
    val withSheets = remember(actions, ownSheets) {
        if (!ownSheets) actions else object : HomeActions by actions { override fun openPhones() { phonesOpen = true } }
    }
    val reportHere by rememberUpdatedState(ui.report != null || ui.reportPending)
    val local = remember(actions, ownSheets) {
        // Questions whose answers only Home can carry out are asked there.
        fun ask(open: () -> Unit): () -> Unit = if (ownSheets) open else actions::openHome
        HomeLocal(cableHelp = { cableHelp = true }, report = { if (reportHere) reportOpen = true else actions.reportProblem() },
            charging = ask { charging = true }, serverSteps = { serverSteps = true }, wifiPassword = ask { wifiPassword = true },
            repair = ask { repair = true }, chooseType = ask { chooseType = true }, switchTo = { switchTo = it },
            network = if (ownSheets) ({ networkOpen = true }) else actions::openNetwork)
    }
    FlowHome(ui, withSheets, local)
    if (phonesOpen) PhonesSheet(ui, withSheets, onSwitch = { switchTo = it }, onDismiss = { phonesOpen = false })
    if (networkOpen) NetworkSheet(ui, withSheets, onAskWifi = { networkOpen = false; wifiFor = it }, onDismiss = { networkOpen = false })
    wifiFor?.let { method ->
        val hotspot = method == ConnectionMethod.CAR_HOTSPOT
        val known = knownWifi(hotspot, ui.network)
        WifiPasswordDialog(hotspot, known, onSave = { ssid, password -> wifiFor = null; actions.useWifi(method, ssid, password, known) },
            onDismiss = { wifiFor = null })
    }
    if (cableHelp) CableHelpDialog(ui.cableOnly || ui.home.link.problem == LinkProblem.EXTERNAL_BLUETOOTH ||
        ui.home.link.problem == LinkProblem.EXTERNAL_MODULE) { cableHelp = false }
    if (serverSteps) ServerStepsDialog(ui.home.link.problem == LinkProblem.HEAD_UNIT_SERVER_STUCK,
        onAppInfo = { serverSteps = false; actions.openAndroidAutoInfo() }) { serverSteps = false }
    if (charging) ChargingSheet(onPick = { charging = false; actions.setUsbCharging(it) }, onDismiss = { charging = false })
    val report = ui.report
    // Also while it is still being built, so the tap is answered at once.
    if (reportOpen && reportHere) ReportQrDialog(report, onOpenHere = { reportOpen = false; actions.reportProblem() }) { reportOpen = false }
    if (wifiPassword) MissingWifiDialog(ui.home.link.problem, ui.home.link.path, ui.network, onSave = { hotspot, ssid, password, replaces ->
        if (hotspot) actions.saveCarHotspot(ssid, password) else actions.saveSameWifi(ssid, password, replaces)
        wifiPassword = false
    }, onDismiss = { wifiPassword = false })
    if (repair) failedPhone(ui)?.let { phone ->
        ForgetRepairDialog(listOf(phone), phone, { repair = false; actions.forgetAndRepair(it) }, { repair = false })
    }
    if (chooseType) attemptPhone(ui.home.link, ui.home.phones)?.let { phone ->
        PhoneTypeDialog(phone, onPick = { chooseType = false; actions.connectAs(phone, it) }, onDismiss = { chooseType = false })
    }
    switchTo?.let { phone ->
        SwitchPhoneDialog(phone.name, ui.home.link.engine, how = null, onSwitch = { switchTo = null; actions.switchTo(phone) },
            onKeep = { switchTo = null })
    }
}

/** How long an asked-for Bluetooth sheet waits for the stereo's Bluetooth to be read; without it Android's settings open. */
private const val PROBE_WAIT_MILLIS = 5_000L

@Composable
internal fun stepNames() = listOf(
    stringResource(R.string.carlink_home_step_reaching), stringResource(R.string.carlink_home_step_answered),
    stringResource(R.string.carlink_home_step_linking), stringResource(R.string.carlink_home_step_picture),
)

/** The hero's question and its one sentence, per mode. */
@Composable
internal fun heroCopy(mode: HomeMode, ui: HomeUi): Pair<String, String> {
    val link = ui.home.link
    val engine = link.engine?.let { engineName(it) } ?: ""
    val phone = ui.home.usualPhone
    val phoneName = isolate((link.phoneName ?: phone?.name)?.let { phoneTitle(it) } ?: stringResource(
        if (link.engine == Engine.ANDROID_AUTO) R.string.carlink_home_kind_android else R.string.carlink_home_kind_iphone))
    return when (mode) {
        HomeMode.PERMISSION -> stringResource(R.string.carlink_home_permission_title) to stringResource(R.string.carlink_home_permission_body)
        HomeMode.BLUETOOTH_OFF -> stringResource(R.string.carlink_home_bt_off_title) to stringResource(R.string.carlink_home_bt_off_body)
        HomeMode.READY_EMPTY -> stringResource(R.string.carlink_home_ready_title) to
            stringResource(if (ui.bluetoothViaModule) R.string.carlink_home_ready_module_body else R.string.carlink_home_ready_body)
        HomeMode.CABLE_ONLY -> stringResource(R.string.carlink_home_cable_only_title) to stringResource(cableOnlyBodyRes(ui.stereoSocketDenied))
        HomeMode.READY_PHONE -> stringResource(R.string.carlink_home_ready_phone_title, phoneName) to
            stringResource(R.string.carlink_home_ready_phone_body, phone?.kind?.engine?.let { engineName(it) } ?: "",
                pathName(ui.network?.path, Transport.WIRELESS))
        HomeMode.CONNECTING -> stringResource(R.string.carlink_home_connecting_title, engine) to
            // Android phones only start wireless Android Auto when their Bluetooth connects.
            when {
                // Its hint takes this sentence's place, not a box below: a short screen shows it whole (#97).
                link.notice?.kind == com.carlink.core.core.LinkNoticeKind.USB_DROPPING -> stringResource(R.string.carlink_notice_usb_dropping)
                headUnitServer(ui) -> stringResource(R.string.carlink_home_server_waiting, phoneName)
                !androidWaiting(ui) -> stringResource(R.string.carlink_home_connecting_body, phoneName)
                // Apps cannot open a phone's Bluetooth link; the driver connects it once.
                !sessionPhoneConnected(ui) -> stringResource(R.string.carlink_home_connecting_connect_bluetooth, phoneName)
                else -> stringResource(R.string.carlink_home_connecting_android_wireless, phoneName)
            }
        HomeMode.NOT_ANSWERING -> {
            val usb = link.transport == Transport.USB
            stringResource(if (!usb && link.engine == Engine.CARPLAY) R.string.carlink_home_not_answering_title_iphone
                else R.string.carlink_home_not_answering_title) to stringResource(when {
                usb -> R.string.carlink_home_not_answering_body_usb
                headUnitServer(ui) -> R.string.carlink_home_server_waiting
                link.engine == Engine.ANDROID_AUTO -> R.string.carlink_home_not_answering_body_android
                else -> R.string.carlink_home_not_answering_body_iphone
            }, phoneName)
        }
        // "Sara's iPhone · Wi-Fi Direct": what runs and how (the panel has the time).
        HomeMode.CONNECTED -> stringResource(R.string.carlink_home_connected_title, engine) to
            listOfNotNull(phoneName, sessionPathLabel(ui)).joinToString(" · ")
        HomeMode.FAILED -> failureCopy(link, ui.network, ui.wirelessUnavailable(Engine.ANDROID_AUTO), ui.stereoSocketDenied, ui.carLinkApp, ui.lightPicture,
            failureActionsFor(ui).first())
    }
}

/**
 * Home's headline and sentence for a failure, as string resources (the issue report quotes them
 * too). The engine sentence takes the engine's name as its argument. A stereo that blocks wireless
 * names CarPlay alone when Android Auto still has a way ([androidAutoBlocked] false;
 * ZLink-type stereos whose daemon has not answered, #129). A blocked Android Auto request always means CarPlay is blocked too.
 */
internal fun failureCopyRes(problem: LinkProblem?, engine: Engine? = null, androidAutoBlocked: Boolean = false,
                            socketDenied: Boolean = false): Pair<Int, Int> = when (problem) {
    // #154: the module's socket exists, but Android blocks apps from it; say so.
    LinkProblem.EXTERNAL_BLUETOOTH if engine == Engine.CARPLAY && !androidAutoBlocked && socketDenied ->
        R.string.carlink_home_error_external_bt_carplay_title to R.string.carlink_home_error_external_bt_carplay_denied_body
    LinkProblem.EXTERNAL_BLUETOOTH if engine == Engine.CARPLAY && !androidAutoBlocked ->
        R.string.carlink_home_error_external_bt_carplay_title to R.string.carlink_home_error_external_bt_carplay_body
    LinkProblem.EXTERNAL_BLUETOOTH if socketDenied ->
        R.string.carlink_home_error_external_bt_title to R.string.carlink_home_error_external_bt_denied_body
    LinkProblem.WRONG_PHONE_TYPE -> if (engine == Engine.ANDROID_AUTO) R.string.carlink_home_error_is_iphone_title to R.string.carlink_home_error_is_iphone_body
        else R.string.carlink_home_error_is_android_title to R.string.carlink_home_error_is_android_body
    LinkProblem.PHONE_DID_NOT_JOIN if engine != Engine.CARPLAY ->
        R.string.carlink_home_error_not_joined_phone_title to R.string.carlink_home_error_not_joined_body
    LinkProblem.OVERLAY if engine != null -> R.string.carlink_home_error_overlay_title to R.string.carlink_home_error_overlay_engine_body
    LinkProblem.CARPLAY_AUTH_MISSING -> R.string.carlink_home_error_auth_title to R.string.carlink_home_error_auth_body
    LinkProblem.NO_IPHONE_SELECTED -> R.string.carlink_home_error_iphone_title to R.string.carlink_home_error_iphone_body
    LinkProblem.CAR_HOTSPOT_DETAILS_MISSING -> R.string.carlink_home_error_hotspot_details_title to R.string.carlink_home_error_hotspot_details_body
    LinkProblem.CAR_HOTSPOT_OFF -> R.string.carlink_home_error_hotspot_off_title to R.string.carlink_home_error_hotspot_off_body
    LinkProblem.SAME_WIFI_DETAILS_MISSING -> R.string.carlink_home_error_wifi_details_title to R.string.carlink_home_error_wifi_details_body
    LinkProblem.SAME_WIFI_NOT_JOINED -> R.string.carlink_home_error_wifi_not_joined_title to R.string.carlink_home_error_wifi_not_joined_body
    LinkProblem.SAME_WIFI_PHONE_HOTSPOT -> R.string.carlink_home_error_own_hotspot_title to R.string.carlink_home_error_own_hotspot_body
    LinkProblem.BLUETOOTH_OFF -> R.string.carlink_home_error_bt_off_title to R.string.carlink_home_error_bt_off_body
    LinkProblem.PHONE_NOT_PAIRED -> R.string.carlink_home_error_not_paired_title to R.string.carlink_home_error_not_paired_body
    LinkProblem.PAIRING_LOST -> R.string.carlink_home_error_pairing_lost_title to R.string.carlink_home_error_pairing_lost_body
    LinkProblem.WIFI_OFF -> R.string.carlink_home_error_wifi_off_title to R.string.carlink_home_error_wifi_off_body
    LinkProblem.LOCATION_OFF -> R.string.carlink_home_error_location_off_title to R.string.carlink_home_error_location_off_body
    LinkProblem.MIC_PRIVACY -> R.string.carlink_home_error_mic_privacy_title to R.string.carlink_home_error_mic_privacy_body
    LinkProblem.CAMERA_PRIVACY -> R.string.carlink_home_error_camera_privacy_title to R.string.carlink_home_error_camera_privacy_body
    LinkProblem.PERMISSIONS -> R.string.carlink_home_error_permissions_title to R.string.carlink_home_error_permissions_body
    LinkProblem.OVERLAY -> R.string.carlink_home_error_overlay_title to R.string.carlink_home_error_overlay_body
    LinkProblem.VPN_CONSENT -> R.string.carlink_home_error_vpn_title to R.string.carlink_home_error_vpn_body
    LinkProblem.PHONE_REFUSED_WIFI -> R.string.carlink_home_error_refused_title to R.string.carlink_home_error_refused_body
    LinkProblem.PHONE_NEVER_REACHED_CAR -> R.string.carlink_home_error_unreached_title to R.string.carlink_home_error_unreached_body
    LinkProblem.PHONE_DID_NOT_JOIN -> R.string.carlink_home_error_not_joined_title to R.string.carlink_home_error_not_joined_body
    LinkProblem.CAR_WIFI_SETUP_FAILED -> R.string.carlink_home_error_car_wifi_title to R.string.carlink_home_error_car_wifi_body
    LinkProblem.WIFI_DIRECT_TAKEN -> R.string.carlink_home_error_direct_taken_title to R.string.carlink_home_error_direct_taken_body
    LinkProblem.CARPLAY_AUTH_FAILED -> R.string.carlink_home_error_auth_failed_title to R.string.carlink_home_error_auth_failed_body
    LinkProblem.MFI_CHIP_SILENT -> R.string.carlink_home_error_mfi_chip_title to R.string.carlink_home_error_mfi_chip_body
    LinkProblem.LINK_TOO_WEAK -> R.string.carlink_home_error_weak_title to R.string.carlink_home_error_weak_body
    LinkProblem.PICTURE_DECODER -> R.string.carlink_home_error_decoder_title to R.string.carlink_home_error_decoder_body
    LinkProblem.PHONE_DID_NOT_ANSWER -> R.string.carlink_home_error_no_answer_title to R.string.carlink_home_error_no_answer_body
    LinkProblem.BLUETOOTH -> R.string.carlink_home_error_bluetooth_title to R.string.carlink_home_error_bluetooth_body
    LinkProblem.BLUETOOTH_UNUSABLE -> R.string.carlink_home_error_bt_unusable_title to R.string.carlink_home_error_bt_unusable_body
    LinkProblem.USB -> R.string.carlink_home_error_usb_title to R.string.carlink_home_error_usb_body
    LinkProblem.EXTERNAL_BLUETOOTH -> R.string.carlink_home_error_external_bt_title to R.string.carlink_home_error_external_bt_body
    LinkProblem.EXTERNAL_MODULE -> R.string.carlink_home_error_external_module_title to R.string.carlink_home_error_external_module_body
    LinkProblem.HEAD_UNIT_SERVER_OFF -> R.string.carlink_home_error_hu_server_title to R.string.carlink_home_error_hu_server_body
    LinkProblem.HEAD_UNIT_SERVER_STUCK -> R.string.carlink_home_error_hu_server_stuck_title to R.string.carlink_home_error_hu_server_stuck_body
    LinkProblem.ENGINE, null -> R.string.carlink_home_error_engine_title to R.string.carlink_home_error_engine_body
}

/** "Plug in your phone"'s sentence; names the blocked socket where that is the reason (#154). */
internal fun cableOnlyBodyRes(socketDenied: Boolean): Int =
    if (socketDenied) R.string.carlink_home_cable_only_denied_body else R.string.carlink_home_cable_only_body

@Composable
internal fun failureCopy(link: LinkState, network: com.carlink.app.ui.NetworkPreview? = null,
                         androidAutoBlocked: Boolean = false, socketDenied: Boolean = false, carLinkApp: Boolean = false,
                         lightPicture: Boolean = false, main: FailureAction? = null): Pair<String, String> {
    if (link.problem == LinkProblem.SAME_WIFI_NOT_JOINED) wifiMismatch(network)?.let { (joined, saved) ->
        return stringResource(R.string.carlink_home_error_wifi_other_title, isolate(saved)) to
            stringResource(R.string.carlink_home_error_wifi_other_body, isolate(joined), isolate(saved))
    }
    if (suggestsLessCharging(link)) return stringResource(R.string.carlink_home_error_usb_drop_title) to
        stringResource(R.string.carlink_home_error_usb_drop_body)
    val (title, copyBody) = failureCopyRes(link.problem, link.engine, androidAutoBlocked, socketDenied)
    link.ownHotspot?.takeIf { main != FailureAction.ENTER_WIFI }?.let { ssid ->
        return stringResource(title) to stringResource(if (main == FailureAction.DIRECT_ONCE) R.string.carlink_home_error_maybe_own_hotspot_body_try_direct
            else R.string.carlink_home_error_maybe_own_hotspot_body, isolate(ssid))
    }
    if (carLinkApp && link.problem == LinkProblem.EXTERNAL_MODULE)
        return stringResource(R.string.carlink_home_error_car_link_title) to stringResource(R.string.carlink_home_error_car_link_freeze_body)
    if (needsWifiDetails(link.problem)) knownWifi(link.problem == LinkProblem.CAR_HOTSPOT_DETAILS_MISSING, network)?.let {
        return stringResource(R.string.carlink_home_error_wifi_details_title_named, isolate(it)) to stringResource(copyBody)
    }
    // A screen with no Wi-Fi Direct (#11): the hotspot is the only wireless way.
    val body = when {
        link.problem == LinkProblem.CAR_HOTSPOT_OFF && wifiDirectCrashesStereo() -> R.string.carlink_home_error_hotspot_off_body_direct_crashes
        link.problem == LinkProblem.CAR_HOTSPOT_OFF && !wifiDirectHere() -> R.string.carlink_home_error_hotspot_off_body_no_direct
        // Picked by hand here (#179): turning Wi-Fi off and on cannot help.
        link.problem == LinkProblem.CAR_WIFI_SETUP_FAILED && link.path == WirelessPath.WIFI_DIRECT && !link.directOnce &&
            !wifiDirectHere() && !wifiDirectCrashesStereo() -> R.string.carlink_home_error_hotspot_off_body_no_direct
        // Wi-Fi Direct has no password to check.
        link.problem == LinkProblem.PHONE_REFUSED_WIFI && link.path == WirelessPath.WIFI_DIRECT -> R.string.carlink_home_error_refused_body_direct
        // The cable has no Bluetooth or Wi-Fi to blame.
        link.problem == LinkProblem.PHONE_DID_NOT_ANSWER && link.transport == Transport.USB -> R.string.carlink_home_error_no_answer_body_usb
        link.problem == LinkProblem.LINK_TOO_WEAK && link.transport == Transport.USB -> R.string.carlink_home_error_weak_body_usb
        link.problem == LinkProblem.PICTURE_DECODER && lightPicture -> R.string.carlink_home_error_decoder_body_light
        else -> main?.let { bodyFor(it, link.problem) } ?: copyBody
    }
    // Only the pairing-lost title takes an argument (the phone); the others ignore it.
    val phone = link.phoneName?.let { phoneTitle(it) } ?: stringResource(R.string.carlink_home_error_pairing_lost_phone)
    val shownTitle = if (link.problem == LinkProblem.PHONE_DID_NOT_ANSWER && link.engine == Engine.CARPLAY) R.string.carlink_home_error_no_answer_title_iphone else title
    return stringResource(shownTitle, phone) to stringResource(body, link.engine?.let { engineName(it) } ?: stringResource(R.string.app_name))
}

/** The sentence that explains the blue button [main], where [problem]'s usual one is about another fix. */
@androidx.annotation.StringRes
private fun bodyFor(main: FailureAction, problem: LinkProblem?): Int? = when (main) {
    FailureAction.DIRECT_ONCE -> when (problem) {
        LinkProblem.SAME_WIFI_PHONE_HOTSPOT -> R.string.carlink_home_error_own_hotspot_body_try_direct
        LinkProblem.PHONE_REFUSED_WIFI -> R.string.carlink_home_error_refused_body_try_direct
        LinkProblem.PHONE_NEVER_REACHED_CAR -> R.string.carlink_home_error_unreached_body_try_direct
        LinkProblem.PHONE_DID_NOT_JOIN -> R.string.carlink_home_error_not_joined_body_try_direct
        LinkProblem.CAR_WIFI_SETUP_FAILED -> R.string.carlink_home_error_car_wifi_body_try_direct
        else -> null
    }
    FailureAction.ENTER_WIFI -> R.string.carlink_home_error_password_missing_body.takeUnless { needsWifiDetails(problem) }
    FailureAction.RETRY -> when (problem) {
        LinkProblem.PHONE_REFUSED_WIFI -> R.string.carlink_home_error_refused_body_retry
        LinkProblem.PHONE_NEVER_REACHED_CAR -> R.string.carlink_home_error_unreached_body_retry
        else -> null
    }
    else -> null
}

@Composable
internal fun wifiDirectHere(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    return androidx.compose.runtime.remember { com.carlink.core.connection.WifiDirectSupport.supported(context) }
}

/** True when this stereo's system died during Wi-Fi Direct sessions, so Automatic skips it (WifiDirectCrashGuard). */
@Composable
internal fun wifiDirectCrashesStereo(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    return androidx.compose.runtime.remember { com.carlink.core.connection.WifiDirectCrashGuard.blocks(context) }
}

@Composable
private fun pathName(path: WirelessPath?, transport: Transport?): String = stringResource(when {
    transport == Transport.USB -> R.string.carlink_home_path_usb
    path == WirelessPath.SAME_WIFI -> R.string.carlink_home_path_same_wifi
    path == WirelessPath.CAR_HOTSPOT -> R.string.carlink_home_path_hotspot
    path == WirelessPath.HEADUNIT_SERVER -> R.string.carlink_home_path_server
    else -> R.string.carlink_home_path_direct
})

/** The name to ask a password for: the saved hotspot, or the Wi-Fi this screen is on (else the saved one). */
internal fun knownWifi(hotspot: Boolean, network: com.carlink.app.ui.NetworkPreview?): String? =
    (if (hotspot) network?.savedHotspot else network?.joinedSsid ?: network?.savedSameWifi)?.ifBlank { null }

/** [WifiPasswordDialog] for a failure, with the name CarLink knows (Home and the setup). */
@Composable
internal fun MissingWifiDialog(problem: LinkProblem?, path: WirelessPath?, network: com.carlink.app.ui.NetworkPreview?,
                               onSave: (hotspot: Boolean, ssid: String, password: String, replaces: String?) -> Unit, onDismiss: () -> Unit) {
    val hotspot = problem == LinkProblem.CAR_HOTSPOT_DETAILS_MISSING || !needsWifiDetails(problem) && path == WirelessPath.CAR_HOTSPOT
    val known = knownWifi(hotspot, network)
    WifiPasswordDialog(hotspot, known, onSave = { ssid, password -> onSave(hotspot, ssid, password, known) }, onDismiss = onDismiss)
}

/**
 * What the Wi-Fi dialog may save: a real name and password. Same Wi-Fi may be an open network
 * (DevicePreflight checks that it is); the car hotspot always needs its password.
 */
internal fun canSaveWifi(hotspot: Boolean, ssid: String, password: String): Boolean =
    WifiDetails(ssid, password).isValid() && ssid.isNotBlank() && (password.isNotEmpty() || !hotspot)

/** Lower than this (7-inch stereos, a phone on its side), a keyboard hides most of a dialog. */
private const val LOW_SCREEN_DP = 600

/** Whether [WifiPasswordDialog] shows its fields and buttons only. */
internal fun typingHidesWords(typing: Boolean, screenHeightDp: Int): Boolean = typing && screenHeightDp <= LOW_SCREEN_DP

/**
 * The password (and the network's name, when CarLink does not know it or the driver changes it) a
 * wireless connection needs, asked right on Home: [hotspot] for the car hotspot, else Same Wi-Fi.
 * Saving it makes the blocked start check again, so the connection goes ahead without another tap.
 */
@Composable
internal fun WifiPasswordDialog(hotspot: Boolean, knownSsid: String?, onSave: (ssid: String, password: String) -> Unit,
                               onDismiss: () -> Unit) = com.carlink.app.ui.flow.FlowMaterial {
    val scheme = MaterialTheme.colorScheme
    var ssid by rememberSaveable { mutableStateOf(knownSsid.orEmpty()) }
    var password by rememberSaveable { mutableStateOf("") }
    var reveal by rememberSaveable { mutableStateOf(false) }
    var editName by rememberSaveable { mutableStateOf(knownSsid == null) }
    val showError = password.isNotEmpty() && password.length !in 8..63
    // On a low screen the keyboard leaves room for the field and the buttons only: the words go while one types.
    // isFocused, not hasFocus: a knob on a button (Show sits inside the password field) is not typing.
    var typingName by remember { mutableStateOf(false) }
    var typingPassword by remember { mutableStateOf(false) }
    val fieldOnly = typingHidesWords(typingName || typingPassword, androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp)
    @Suppress("DEPRECATION") // shortcut: SecureTextField needs a TextFieldState, these fields are String-based; migrate when they move to TextFieldState.
    val mask = if (reveal) VisualTransformation.None else PasswordVisualTransformation()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = if (fieldOnly) null else ({
            Text(when {
                hotspot -> stringResource(R.string.carlink_home_error_hotspot_details_title)
                !editName && knownSsid != null -> stringResource(R.string.carlink_home_same_wifi_title, isolate(knownSsid))
                else -> stringResource(R.string.carlink_home_wifi_dialog_title)
            })
        }),
        text = {
            // Scrolls: the keyboard takes half of a 7-inch screen.
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(CarLinkTokens.dimens.targetGap)) {
                if (!fieldOnly) Text(stringResource(R.string.carlink_home_wifi_dialog_body), color = scheme.onSurfaceVariant)
                if (editName) {
                    OutlinedTextField(value = ssid, onValueChange = { ssid = it }, singleLine = true,
                        label = { Text(stringResource(R.string.carlink_settings_wifi_name)) },
                        shape = RoundedCornerShape(20.dp),
                        modifier = Modifier.onFocusChanged { typingName = it.isFocused }.fillMaxWidth())
                }
                OutlinedTextField(
                    value = password, onValueChange = { password = it }, singleLine = true,
                    label = { Text(stringResource(R.string.carlink_home_same_wifi_password)) },
                    isError = showError,
                    supportingText = when {
                        showError -> {{ Text(stringResource(R.string.carlink_home_same_wifi_invalid)) }}
                        !hotspot && password.isEmpty() -> {{ Text(stringResource(R.string.carlink_home_same_wifi_open)) }}
                        else -> null
                    },
                    visualTransformation = mask,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        TextButton(onClick = { reveal = !reveal }) {
                            Text(stringResource(if (reveal) R.string.carlink_settings_wifi_hide else R.string.carlink_settings_wifi_show))
                        }
                    },
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.onFocusChanged { typingPassword = it.isFocused }.fillMaxWidth(),
                )
                if (!editName) GlassButton(stringResource(R.string.carlink_home_wifi_change_name), { editName = true })
            }
        },
        confirmButton = {
            IonButton(stringResource(R.string.carlink_home_same_wifi_save), { onSave(ssid, password) },
                icon = R.drawable.carlink_ic_check, enabled = canSaveWifi(hotspot, ssid, password))
        },
        dismissButton = { GlassButton(stringResource(R.string.carlink_home_cancel), onDismiss) },
        containerColor = scheme.surfaceContainerHigh,
    )
}

/** Wireless Android Auto waiting for the phone to start it (it only does when its Bluetooth connects). */
internal fun androidWaiting(ui: HomeUi): Boolean {
    val link = ui.home.link
    // Not on a module stereo: the phone connects through the module, not Android's Bluetooth settings.
    return link.engine == Engine.ANDROID_AUTO && link.transport == Transport.WIRELESS && link.step <= 1 && !ui.bluetoothViaModule
}

/** Whether the phone of the current attempt has a Bluetooth link to this head unit right now. */
internal fun sessionPhoneConnected(ui: HomeUi): Boolean =
    ui.home.phones.firstOrNull { com.carlink.core.detect.PhonesRepository.isSessionPhone(it, ui.home.link) }?.connected ?: false
