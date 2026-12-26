package com.carlink.app.ui.setup

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.carlink.app.Languages
import com.carlink.app.R
import com.carlink.app.diagnostics.SystemScreens
import com.carlink.app.ui.CarLinkViewModel
import com.carlink.app.ui.components.CarLinkMark
import com.carlink.app.ui.components.engineName
import com.carlink.app.ui.components.isolate
import com.carlink.app.ui.components.phoneTitle
import com.carlink.app.ui.components.phoneIcon
import com.carlink.app.ui.flow.FlowMaterial
import com.carlink.app.ui.flow.FlowSegmented
import com.carlink.app.ui.flow.flowColors
import com.carlink.app.ui.flow.flowFocus
import com.carlink.app.ui.flow.flowSizes
import com.carlink.app.ui.flow.flowText
import com.carlink.app.ui.home.MissingWifiDialog
import com.carlink.app.ui.home.needsWifiDetails
import com.carlink.app.ui.home.passwordMayBeMissing
import com.carlink.app.ui.home.NoticeLine
import com.carlink.app.ui.home.FailureAction
import com.carlink.app.ui.home.FailureFacts
import com.carlink.app.ui.home.PhoneTypeDialog
import com.carlink.app.ui.home.failureActions
import com.carlink.app.ui.home.failureCopy
import com.carlink.app.ui.home.noticeIcon
import com.carlink.app.ui.home.noticeText
import com.carlink.app.ui.home.oneTapFix
import com.carlink.app.ui.home.otherKind
import com.carlink.app.ui.home.useEngineLabel
import com.carlink.app.ui.premium.Eyebrow
import com.carlink.app.ui.premium.GlassButton
import com.carlink.app.ui.premium.GlassCard
import com.carlink.app.ui.premium.IonButton
import com.carlink.app.ui.premium.TellTale
import com.carlink.app.ui.settings.ChoiceSheet
import com.carlink.app.ui.settings.GlassGroup
import com.carlink.app.ui.settings.GroupDivider
import com.carlink.app.ui.settings.Preset
import com.carlink.app.ui.settings.SettingsRow
import com.carlink.app.ui.settings.carBrandLabel
import com.carlink.app.ui.settings.interfaceSizeLabel
import com.carlink.app.ui.settings.isCar
import com.carlink.app.ui.settings.languageLabel
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.app.ui.theme.CarMotion
import com.carlink.app.ui.theme.LocalLiteRendering
import com.carlink.app.ui.theme.LocalReduceMotion
import com.carlink.app.ui.theme.WidthClass
import com.carlink.core.connection.AdbVpnConsent
import com.carlink.core.connection.PairingSession
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.HostFacts
import com.carlink.core.detect.KnownPhones
import com.carlink.core.detect.PairedPhone
import com.carlink.core.detect.PhonesRepository
import com.carlink.core.settings.AppLanguage
import com.carlink.core.settings.CarBrand
import com.carlink.core.settings.InterfaceSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * First-time setup (design setup-3d/ux-story/flow.md): Hello, what this screen is in, which phone,
 * one "find your phone" permission group, pairing, the first connection (overlay and cable-link
 * consent asked there, only when missing) and the first picture with an optional finish-up. Anything
 * skipped or refused becomes Home's "Finish setup" card ([SetupStep.DONE] as [start] opens just that list).
 *
 * The very first run asks the driver's language before all of this ([SetupFlow.firstStep]).
 *
 * Runs at launch until finished or skipped once ([CarLinkViewModel.setupNeeded]); Settings › General ›
 * Set up again re-runs it, and Home's "Pair a phone" opens it at [SetupStep.PAIR].
 */
@Composable
fun SetupScreen(vm: CarLinkViewModel, start: SetupStep, onExit: () -> Unit) {
    val context = LocalContext.current
    val pairOnly = start == SetupStep.PAIR
    val finishOnly = start == SetupStep.DONE
    val opening = rememberSaveable { SetupFlow.firstStep(start, vm.setupDone(), Languages.offered) }
    var step by rememberSaveable { mutableStateOf(opening) }
    // Lit on the language screen: the choice already stored, else English.
    var pickedLanguage by rememberSaveable {
        mutableStateOf(AppLanguage.current(context).takeIf { it != AppLanguage.SYSTEM } ?: "en")
    }
    var cable by rememberSaveable { mutableStateOf(false) }
    var found by rememberSaveable(stateSaver = phoneSaver) { mutableStateOf<PairedPhone?>(null) }
    var connectedFor by rememberSaveable { mutableStateOf<String?>(null) }
    var pairedEvidence by rememberSaveable { mutableStateOf<String?>(null) }
    var visibleUntil by rememberSaveable { mutableLongStateOf(0L) }
    var askedVisible by rememberSaveable { mutableStateOf(false) }
    var lastCarName by rememberSaveable { mutableStateOf<String?>(null) }
    // What is already known answers the first two questions; the driver can still change either.
    var deviceType by rememberSaveable {
        mutableStateOf((vm.deviceType()?.let { runCatching { DeviceType.valueOf(it) }.getOrNull() }
            ?: SetupFlow.deviceFrom(HostFacts.read(context)) ?: DeviceType.CAR).name)
    }
    var phoneKind by rememberSaveable {
        mutableStateOf(SetupFlow.phoneKindFrom(KnownPhones(context).allFacts().values)?.name)
    }
    var askedFind by rememberSaveable { mutableStateOf(false) }
    var refused by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var blocked by rememberSaveable { mutableStateOf(false) }
    var declined by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    var otherAppsAck by rememberSaveable { mutableStateOf(false) }
    var noPhoneYet by remember { mutableStateOf(false) }

    // Permissions are re-read on every resume: most are granted on Android's own screens.
    var reads by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { reads++; onPauseOrDispose { } }
    val permissions = remember(reads) { SetupPermissions.read(context) }
    // A vendor projection app (ZLink, FYT's Car Link) that takes the phone first: warned about before pairing.
    var otherApps by remember { mutableStateOf<com.carlink.app.diagnostics.CheckResult?>(null) }
    LaunchedEffect(reads) {
        otherApps = withContext(Dispatchers.IO) {
            runCatching { com.carlink.app.diagnostics.Checks.competingApps(context.applicationContext) }.getOrNull()
        }
    }

    val vehicle by vm.vehicle.collectAsStateWithLifecycle()
    val unified by vm.unified.collectAsStateWithLifecycle()
    val wirelessUnavailable by vm.wirelessUnavailable.collectAsStateWithLifecycle()
    val home by vm.home.collectAsStateWithLifecycle()
    val pairing = remember { PairingSession(context) }
    val scope = rememberCoroutineScope()
    // Pairing keeps watching through the connection, so the bond that found the phone stays seen.
    val watching = step == SetupStep.PAIR || step == SetupStep.CONNECT
    DisposableEffect(watching) {
        if (watching) pairing.start()
        onDispose { pairing.close() }
    }
    val pairState by pairing.state.collectAsStateWithLifecycle()
    (pairState as? PairingSession.State.Waiting)?.carName?.let { if (it != lastCarName) lastCarName = it }

    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        reads++
        vm.refreshPhones()
        if (askedFind) {
            val missing = SetupPermissions.read(context).filter { it.item.group == SetupGroup.FIND && !it.granted }
            refused = missing.map { it.item.name }
            // Android stops showing its dialog after a second refusal: no rationale, though we just asked.
            val activity = context.findActivity()
            blocked = activity != null && missing.any { p -> p.permissions.any { activity.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED &&
                !activity.shouldShowRequestPermissionRationale(it) } }
        }
    }
    val system = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { reads++ }
    val discover = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        // The system dialog answers with the visible time in seconds, or "cancelled".
        if (result.resultCode > 0) visibleUntil = SystemClock.elapsedRealtime() + result.resultCode * 1000L
    }
    val now by produceState(SystemClock.elapsedRealtime(), visibleUntil) {
        while (true) {
            value = SystemClock.elapsedRealtime()
            delay(5_000)
        }
    }

    fun makeVisible() {
        askedVisible = true
        runCatching { discover.launch(PairingSession.discoverableIntent()) }
    }

    // Entering the pairing step asks the system to make this screen visible, once.
    LaunchedEffect(step, pairState is PairingSession.State.BluetoothOff) {
        if (step == SetupStep.PAIR && !cable && !askedVisible && found == null && pairState is PairingSession.State.Waiting) makeVisible()
    }
    // A stereo whose Bluetooth apps cannot use goes straight to the cable.
    LaunchedEffect(step, wirelessUnavailable) { if (step == SetupStep.PAIR && wirelessUnavailable) cable = true }
    // No phone for a minute: the pairing words say so and offer another way.
    LaunchedEffect(step, found == null, cable) {
        noPhoneYet = false
        if (step == SetupStep.PAIR && found == null && !cable) { delay(60_000); noPhoneYet = true }
    }

    // A phone bonded: give it its type and start its first connection once that is known. Its services
    // arrive a moment later and can correct the type; the driver's own answer (setKind) is never undone.
    LaunchedEffect(pairState) {
        val paired = pairState as? PairingSession.State.Paired ?: return@LaunchedEffect
        val current = found?.takeIf { it.address == paired.address }?.kind
        val evidence = "${paired.address} ${paired.kind}"
        val chosen = phoneKind?.let { PhoneKind.valueOf(it) }
        // The same evidence again (the screen came back): the type stays as it is now.
        val (kind, assumed) = SetupFlow.pairedKind(if (evidence == pairedEvidence && current != null) current else paired.kind, current, chosen)
        pairedEvidence = evidence
        val phone = PairedPhone(paired.address, paired.phoneName ?: found?.name.orEmpty(), kind, connected = false)
        found = phone
        if (assumed) vm.assumePhoneKind(phone, kind)
        if (SetupFlow.startsConnection(kind, connectedFor == paired.address, current != null && current != kind, vm.link.value)) {
            connectedFor = paired.address
            vm.connect(phone)
        }
    }

    val fixProblem = com.carlink.app.ui.home.rememberProblemFix(vm)
    val exit = {
        vm.finishSetup()
        if (finishOnly) vm.dismissFinishCard() else if (!pairOnly) vm.endSetupWizard()
        onExit()
    }
    // Which size the size step sets, decided when the first phone connects and again only when a different kind of
    // phone does; kept across a phone that drops and comes back and across a rebuilt screen (#182 review).
    val sizeScopeState = rememberSaveable(stateSaver = SetupSizeScopeSaver) {
        mutableStateOf(unified.setupSizeScope(null, home.link.engine))
    }
    val sizeScope = unified.setupSizeScope(sizeScopeState.value, home.link.engine)
    if (sizeScope != sizeScopeState.value) sizeScopeState.value = sizeScope
    val sizeEngineOnly = sizeScope.engineOnly
    val actions = object : SetupActions {
        override fun next() {
            // Pairing from Home returns to Home; first-time setup walks on.
            if (pairOnly) return exit()
            if (step == SetupStep.DEVICE) vm.setDeviceType(deviceType)
            val picked = pickedLanguage.takeIf { step == SetupStep.LANGUAGE }
            step = SetupFlow.next(step)
            // After the step moved: applying a language restarts the screen, which comes back on the next one.
            picked?.let { setLanguage(it) }
        }
        override fun pickLanguage(tag: String) { pickedLanguage = tag }
        override fun back() {
            // Back out of the first step only leaves: a stray (wheel) Back must not end first-time setup for
            // good, so it runs again at the next launch. Close and Done still mark it finished.
            if (step == SetupStep.CONNECT) return otherPhone()
            step = SetupFlow.back(step, opening) ?: return onExit()
        }
        override fun exit() = exit()
        override fun allowFind() {
            val names = permissions.filter { it.item.group == SetupGroup.FIND && !it.granted }.flatMap { it.permissions }
            if (names.isEmpty()) return
            askedFind = true
            runCatching { runtime.launch(names.toTypedArray()) }
        }
        override fun allow(item: SetupItem) {
            when (item.grant) {
                GrantKind.RUNTIME -> permissions.firstOrNull { it.item == item }?.permissions?.takeIf { it.isNotEmpty() }
                    ?.let { runtime.launch(it.toTypedArray()) }
                GrantKind.OVERLAY -> launchOr(system, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"))) { SystemScreens.openOverlaySettings(context) }
                GrantKind.BATTERY -> launchOr(system, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:${context.packageName}"))) { SystemScreens.openBatterySettings(context) }
                // The stereo's own approved adb can allow it with no dialog; Android's dialog otherwise.
                GrantKind.VPN -> scope.launch {
                    if (withContext(Dispatchers.IO) { AdbVpnConsent.ensure(context) }) reads++
                    else android.net.VpnService.prepare(context)?.let { launchOr(system, it) { } } ?: run { reads++ }
                }
            }
        }
        override fun decline(item: SetupItem) { declined = declined + item.name }
        override fun setLanguage(tag: String) {
            if (tag == AppLanguage.current(context)) return
            AppLanguage.choose(context, tag)
            // Android 13+ recreates the screen by itself, as in Settings; the setup stays on this step.
            if (android.os.Build.VERSION.SDK_INT < 33) context.findActivity()?.recreate()
        }
        override fun chooseDevice(type: DeviceType) { deviceType = type.name }
        override fun setCarBrand(brand: CarBrand) = vm.setCarBrand(brand)
        override fun choosePhone(kind: PhoneKind) {
            phoneKind = kind.name
            if (kind == PhoneKind.UNKNOWN) next()
        }
        override fun setInterfaceSize(size: InterfaceSize) = vm.setInterfaceSizeLive(size, sizeEngineOnly)
        override fun makeVisible() = makeVisible()
        override fun turnOnBluetooth() {
            launchOr(system, Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)) { vm.openBluetoothSettings() }
        }
        override fun setKind(kind: PhoneKind) {
            val phone = found ?: return
            vm.setPhoneKind(phone, kind)
            found = phone.copy(kind = kind)
            connectedFor = phone.address
            vm.connect(phone.copy(kind = kind))
        }
        override fun connectKnown(phone: PairedPhone) {
            cable = false
            found = phone
            connectedFor = phone.address
            vm.connect(phone)
        }
        override fun useCable(cable: Boolean) { cableChosen(cable) }
        override fun retry() = vm.retry()
        override fun otherPhone() {
            vm.disconnect()
            found = null
            connectedFor = null
            cable = false
        }
        override fun fix(problem: LinkProblem) = fixProblem(problem)
        override fun freeWifiDirect() = vm.freeWifiDirect()
        override fun saveWifi(hotspot: Boolean, ssid: String, password: String, replaces: String?) =
            if (hotspot) vm.saveCarHotspot(ssid, password) else vm.saveSameWifi(ssid, password, replaces)
        override fun openOtherApp() {
            when (val fix = otherApps?.fix) {
                // The stereo's zLink: its own pause, then the warning re-reads (Car Link or another app may remain).
                com.carlink.app.diagnostics.CheckFix.PauseZLink -> { vm.setPauseZLink(true); reads++ }
                is com.carlink.app.diagnostics.CheckFix.OpenAppDetails -> vm.openAppDetails(fix.packageName)
                else -> Unit
            }
        }
        override fun continueAnyway() { otherAppsAck = true }
        override fun openAppSettings() = vm.openAppSettings()
        override fun openProjection() = vm.returnToProjection()
        private fun cableChosen(value: Boolean) {
            cable = value
            // From "Find your phone" the cable goes straight to its own screen.
            if (value && step == SetupStep.ALLOW) step = SetupStep.PAIR
        }
    }
    BackHandler { actions.back() }

    val device = DeviceType.valueOf(deviceType)
    val network by vm.network.collectAsStateWithLifecycle()
    val ui = SetupUi(
        pairOnly = pairOnly,
        step = step,
        permissions = permissions,
        carBrand = vehicle.brand,
        detectedBrand = vehicle.detected,
        pairing = pairState,
        carName = (pairState as? PairingSession.State.Waiting)?.carName ?: lastCarName,
        visible = now < visibleUntil,
        link = home.link,
        phone = found,
        knownPhones = home.phones.filter { it.kind != PhoneKind.UNKNOWN }.take(3),
        cable = cable,
        wirelessUnavailable = wirelessUnavailable,
        interfaceSize = unified.sizeOf(home.link.engine ?: Engine.CARPLAY),
        sizeEngineOnly = sizeEngineOnly,
        otherApps = otherApps?.apps.orEmpty(),
        deviceType = device,
        phoneKind = phoneKind?.let { PhoneKind.valueOf(it) },
        finishOnly = finishOnly,
        otherAppsAcknowledged = otherAppsAck,
        refused = refused.mapNotNull { n -> SetupItem.entries.firstOrNull { it.name == n } }.toSet(),
        blocked = blocked && permissions.any { it.item.group == SetupGroup.FIND && !it.granted },
        declined = declined.mapNotNull { n -> SetupItem.entries.firstOrNull { it.name == n } }.toSet(),
        noPhoneYet = noPhoneYet,
        otherAppPausesZLink = otherApps?.fix == com.carlink.app.diagnostics.CheckFix.PauseZLink,
        network = network,
        languages = com.carlink.app.Languages.available,
        language = remember { AppLanguage.current(context) },
        pickedLanguage = pickedLanguage,
    )

    // The screens hand over by themselves: a phone found, the connection up, a phone dropped; and Allow done.
    val session = sessionOf(ui)
    LaunchedEffect(step, found != null, session?.stage, cable) {
        val to = SetupFlow.advance(step, phoneOrCable = found != null || session != null,
            connected = session?.stage == LinkStage.CONNECTED, pairOnly = pairOnly || finishOnly)
        if (to != step) step = to
    }
    LaunchedEffect(reads, step) {
        if (step == SetupStep.ALLOW && askedFind && ui.findMissing == 0) step = SetupStep.PAIR
    }
    SetupContent(ui, actions)
}

private val phoneSaver = listSaver<PairedPhone?, String>(
    save = { phone -> phone?.let { listOf(it.address, it.name, it.kind.name) } ?: emptyList() },
    restore = { values -> if (values.size == 3) PairedPhone(values[0], values[1], PhoneKind.valueOf(values[2]), false) else null },
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun launchOr(launcher: androidx.activity.result.ActivityResultLauncher<Intent>, intent: Intent, fallback: () -> Unit) {
    runCatching { launcher.launch(intent) }.onFailure { fallback() }
}

// ---- Stateless content ------------------------------------------------------------------------

/** The light of the current step: accent while setting up, green once a phone is found or connected, red on a failure. */
@Composable
private fun stepColor(ui: SetupUi): Color {
    val c = flowColors
    return when {
        ui.step == SetupStep.DONE -> c.ok
        ui.step != SetupStep.PAIR && ui.step != SetupStep.CONNECT -> c.accText
        sessionOf(ui)?.stage == LinkStage.FAILED -> c.err
        sessionOf(ui)?.stage == LinkStage.CONNECTED -> c.ok
        ui.pairing is PairingSession.State.BluetoothOff && !ui.cable -> c.warn
        ui.phone != null && ui.phone.kind != PhoneKind.UNKNOWN -> c.ok
        else -> c.accText
    }
}

/** The session started from this setup (its phone, or a cable), or null for anything else. */
private fun sessionOf(ui: SetupUi): LinkState? {
    val link = ui.link
    if (link.stage == LinkStage.IDLE) return null
    return when {
        ui.cable -> link.takeIf { it.transport == Transport.USB }
        ui.phone != null -> link.takeIf { it.transport == Transport.WIRELESS && PhonesRepository.isSessionPhone(ui.phone, it) }
        else -> null
    }
}

/**
 * Stateless setup, used by [SetupScreen], previews and the screenshot gallery. Landscape windows put
 * the step's words and controls on the start side and the hero art on the end side; portrait puts
 * the hero on top. The art sits straight on the screen (no frame, card or outline: it fades into
 * the canvas). Each side scrolls on its own when it does not fit, so nothing is ever cut.
 */
@Composable
internal fun SetupContent(ui: SetupUi, actions: SetupActions) = FlowMaterial {
    val dimens = CarLinkTokens.dimens
    val compact = CarLinkTokens.layout.width == WidthClass.COMPACT
    val margin = if (compact) dimens.compactMargin else dimens.screenMargin
    Box(Modifier.fillMaxSize().background(flowColors.bg)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            SetupTopBar(ui, actions, margin)
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val landscape = maxWidth > maxHeight && maxWidth >= 720.dp
                val viewport = maxHeight
                val still = LocalReduceMotion.current || LocalLiteRendering.current
                AnimatedContent(ui.step, transitionSpec = {
                    if (still) androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
                    else fadeIn(tween(CarMotion.SHORT)) togetherWith fadeOut(tween(CarMotion.SHORT / 2))
                }, label = "setup-step") { step ->
                    val shown = ui.copy(step = step)
                    if (landscape) {
                        Row(Modifier.fillMaxSize().padding(horizontal = margin)) {
                            SetupPane(Modifier.weight(0.55f), shown, actions) { StepCopy(shown, actions) }
                            Spacer(Modifier.width(dimens.gutter))
                            SetupHero(step, ui.deviceType, ui.kind, Modifier.weight(0.45f).fillMaxHeight())
                        }
                    } else {
                        SetupPane(Modifier.fillMaxWidth().padding(horizontal = margin), shown, actions, center = false) {
                            SetupHero(step, ui.deviceType, ui.kind, Modifier.fillMaxWidth().height((viewport * 0.34f).coerceIn(140.dp, 300.dp)))
                            StepCopy(shown, actions)
                        }
                    }
                }
            }
        }
    }
}

/**
 * A step's column: centred, scrolling when it is taller than the space, with a fade at the bottom while more follows.
 * The brand list and the permission list are taller than a small upright screen, so their buttons stay below the scroll (#97).
 */
@Composable
private fun SetupPane(modifier: Modifier, ui: SetupUi, actions: SetupActions, center: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    val gutter = CarLinkTokens.dimens.gutter
    val scroll = rememberScrollState()
    val bg = flowColors.bg
    Column(modifier.fillMaxHeight()) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).drawWithContent {
            drawContent()
            if (scroll.canScrollForward) {
                val fade = 32.dp.toPx().coerceAtMost(size.height)
                drawRect(Brush.verticalGradient(listOf(bg.copy(alpha = 0f), bg), startY = size.height - fade, endY = size.height),
                    topLeft = Offset(0f, size.height - fade), size = Size(size.width, fade))
            }
        }) {
            val viewport = maxHeight
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).heightIn(min = viewport).padding(vertical = gutter),
                verticalArrangement = if (center) Arrangement.Center else Arrangement.Top,
                content = content,
            )
        }
        if (pinsActions(ui)) PinnedActions(ui, actions, Modifier.padding(top = CarLinkTokens.dimens.targetGap, bottom = gutter))
    }
}

/** The steps whose main buttons stay in view below the scrolling part. */
private fun pinsActions(ui: SetupUi) = !ui.finishOnly && (ui.step == SetupStep.DEVICE || (ui.step == SetupStep.ALLOW && !ui.blocked))

@Composable
private fun SetupTopBar(ui: SetupUi, actions: SetupActions, margin: Dp) {
    val dimens = CarLinkTokens.dimens
    val c = flowColors
    val wide = CarLinkTokens.layout.width != WidthClass.COMPACT
    val chapter = ui.step.chapter
    val asksLanguage = ui.step == SetupStep.LANGUAGE
    Column(Modifier.fillMaxWidth().padding(horizontal = margin)) {
        Row(Modifier.fillMaxWidth().heightIn(min = dimens.topBar + if (isCar) 8.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
            CarLinkMark(Modifier.size(if (isCar) 34.dp else 24.dp))
            Spacer(Modifier.width(if (isCar) 16.dp else 12.dp))
            if (CarLinkTokens.layout.widthDp >= (if (isCar) 560.dp else 360.dp)) {
                Text(if (asksLanguage) preview(ui, R.string.carlink_setup_title)
                    else stringResource(if (ui.pairOnly) R.string.carlink_home_pair_action else R.string.carlink_setup_title),
                    Modifier.semantics { heading() }, style = flowText(flowSizes.label, androidx.compose.ui.text.font.FontWeight.Medium),
                    color = c.fg, maxLines = 1)
                if (chapter != null && !ui.pairOnly && wide) {
                    Spacer(Modifier.width(12.dp))
                    Text(stringResource(R.string.carlink_setup_step_of, chapter.ordinal + 1, Chapter.entries.size),
                        style = flowText(flowSizes.label), color = c.dim, maxLines = 1)
                }
            }
            Spacer(Modifier.weight(1f))
            // What was chosen so far, as a plain badge ("Hyundai · Car"): never a logo.
            if (wide && !ui.pairOnly && ui.step.ordinal > SetupStep.DEVICE.ordinal) {
                val brand = (ui.carBrand ?: ui.detectedBrand)?.takeIf { ui.deviceType.hasBrand }?.let { carBrandLabel(it) }
                Text(if (brand != null) stringResource(R.string.carlink_setup_badge, brand, stringResource(ui.deviceType.label))
                    else stringResource(ui.deviceType.label), style = flowText(flowSizes.label), color = c.dim, maxLines = 1)
                Spacer(Modifier.width(dimens.gutter))
            }
            // The language screen has one question and one button: nothing to skip yet.
            if (!asksLanguage) {
                if (wide) {
                    GlassButton(stringResource(R.string.carlink_setup_skip_home), actions::exit, icon = R.drawable.carlink_ic_close)
                } else {
                    com.carlink.app.ui.premium.RoundGlassIconButton(R.drawable.carlink_ic_close, stringResource(R.string.carlink_setup_close), actions::exit)
                }
            }
        }
        if (chapter != null && !ui.pairOnly && !ui.finishOnly) ChapterBar(chapter)
    }
}

/** The four chapters as segments with their names, lit up to the current one. */
@Composable
private fun ChapterBar(current: Chapter) {
    val c = flowColors
    val label = stringResource(R.string.carlink_setup_step_of, current.ordinal + 1, Chapter.entries.size)
    Row(Modifier.fillMaxWidth().padding(top = 4.dp).semantics(mergeDescendants = true) { contentDescription = label },
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chapter.entries.forEach { ch ->
            Column(Modifier.weight(1f)) {
                Box(Modifier.fillMaxWidth().height(if (isCar) 3.dp else 2.dp).background(when {
                    ch.ordinal < current.ordinal -> c.acc
                    ch == current -> c.fg
                    else -> c.line
                }))
                Spacer(Modifier.height(6.dp))
                Text(stringResource(ch.label), style = flowText(flowSizes.label * 0.9f), maxLines = 1,
                    color = if (ch == current) c.fg else if (ch.ordinal < current.ordinal) c.accText else c.dim)
            }
        }
    }
}

// ---- Words and controls (start side) ----------------------------------------------------------

private class Copy(val eyebrow: String, val color: Color, val title: AnnotatedString, val body: String?)

@Composable
private fun StepCopy(ui: SetupUi, actions: SetupActions) {
    val c = flowColors
    val dimens = CarLinkTokens.dimens
    val copy = copyOf(ui)
    TellTale(copy.eyebrow, copy.color)
    Spacer(Modifier.height(if (isCar) 28.dp else 18.dp))
    val style = if (copy.title.length <= 20) MaterialTheme.typography.displayMedium else MaterialTheme.typography.displaySmall
    Text(copy.title, style = style.copy(lineBreak = LineBreak.Heading), color = c.fg,
        modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
    if (copy.body != null) {
        Spacer(Modifier.height(if (isCar) 16.dp else 10.dp))
        Text(copy.body, Modifier.widthIn(max = if (isCar) 760.dp else 520.dp),
            style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Paragraph), color = c.dim)
    }
    Spacer(Modifier.height(dimens.gutter * 1.5f))
    StepControls(ui, actions)
}

@Composable
private fun copyOf(ui: SetupUi): Copy {
    val c = flowColors
    fun plain(text: String) = AnnotatedString(text)
    val connect = stringResource(R.string.carlink_setup_connect_eyebrow)
    if (ui.finishOnly) return Copy(stringResource(R.string.carlink_setup_finish_eyebrow), c.accText,
        plain(stringResource(R.string.carlink_setup_finish_title)), stringResource(R.string.carlink_setup_finish_body))
    return when (ui.step) {
        SetupStep.LANGUAGE -> Copy(stringResource(R.string.carlink_setup_welcome_eyebrow), c.accText,
            plain(preview(ui, R.string.carlink_settings_language)), preview(ui, R.string.carlink_settings_language_detail))
        SetupStep.HELLO -> Copy(stringResource(R.string.carlink_setup_welcome_eyebrow), c.accText,
            plain(stringResource(R.string.carlink_setup_welcome_title)), stringResource(R.string.carlink_setup_welcome_body))
        SetupStep.DEVICE -> Copy(stringResource(R.string.carlink_setup_device_eyebrow), c.accText,
            plain(stringResource(R.string.carlink_setup_device_title)), stringResource(R.string.carlink_setup_device_body))
        SetupStep.PHONE -> Copy(stringResource(R.string.carlink_setup_phone_eyebrow), c.accText,
            plain(stringResource(if (ui.deviceType == DeviceType.MOBILE) R.string.carlink_setup_phone_title_mobile
                else R.string.carlink_setup_phone_title)), stringResource(R.string.carlink_setup_phone_body))
        SetupStep.ALLOW -> if (ui.blocked) {
            val names = ui.findItems.filter { !it.granted }.map { stringResource(it.item.title) }
            Copy(connect, c.warn, plain(stringResource(R.string.carlink_setup_blocked_title, names.firstOrNull() ?: "")),
                stringResource(R.string.carlink_setup_blocked_body))
        } else Copy(connect, c.accText, plain(stringResource(R.string.carlink_setup_allow_title)), stringResource(R.string.carlink_setup_allow_body))
        SetupStep.PAIR, SetupStep.CONNECT -> if (ui.step == SetupStep.PAIR && showOtherAppWarning(ui)) {
            val name = ui.otherApps.first()
            Copy(stringResource(R.string.carlink_setup_other_eyebrow), c.warn, plain(stringResource(R.string.carlink_setup_other_app_title, name)),
                stringResource(if (ui.otherAppPausesZLink) R.string.carlink_setup_other_app_zlink_body
                    else R.string.carlink_setup_other_app_body, name))
        } else pairCopy(ui)
        SetupStep.DONE -> {
            val session = sessionOf(ui)
            val name = isolate(phoneTitle(ui.phone?.name?.ifBlank { null } ?: session?.phoneName ?: stringResource(R.string.carlink_notice_phone_other)))
            val engine = (session?.engine ?: ui.kind.engine)?.let { engineName(it) } ?: ""
            Copy(stringResource(R.string.carlink_setup_done_eyebrow), c.ok, plain(stringResource(R.string.carlink_setup_done_title, name)),
                stringResource(R.string.carlink_setup_done_body, engine))
        }
    }
}

/** A vendor projection app is on and the driver has not answered the warning yet. */
private fun showOtherAppWarning(ui: SetupUi) = ui.otherApps.isNotEmpty() && !ui.otherAppsAcknowledged && !ui.cable && !ui.pairOnly

@Composable
private fun pairCopy(ui: SetupUi): Copy {
    val c = flowColors
    fun plain(text: String) = AnnotatedString(text)
    val eyebrow = stringResource(R.string.carlink_setup_pair_eyebrow)
    val session = sessionOf(ui)
    val phone = ui.phone
    val phoneName = isolate(phoneTitle(phone?.name?.ifBlank { null } ?: session?.phoneName ?: stringResource(R.string.carlink_notice_phone_other)))
    val engine = session?.engine ?: phone?.kind?.engine
    return when {
        session?.stage == LinkStage.CONNECTED -> Copy(stringResource(R.string.carlink_home_eyebrow_connected), c.ok,
            plain(stringResource(R.string.carlink_setup_pair_connected_title, phoneName)),
            stringResource(R.string.carlink_setup_pair_connected_body, engine?.let { engineName(it) } ?: ""))
        // A known problem (blocked before starting, or a precise failure) in Home's words, never "try again".
        session?.stage == LinkStage.FAILED && knownProblem(session) != null -> {
            val (title, body) = failureCopy(session)
            val external = session.problem == LinkProblem.EXTERNAL_BLUETOOTH || session.problem == LinkProblem.EXTERNAL_MODULE
            Copy(stringResource(R.string.carlink_home_eyebrow_problem), if (external) c.warn else c.err, plain(title), body)
        }
        session?.stage == LinkStage.FAILED -> Copy(stringResource(R.string.carlink_home_eyebrow_problem), c.err,
            plain(stringResource(R.string.carlink_setup_pair_failed_title)), stringResource(R.string.carlink_setup_pair_failed_body))
        ui.cable && session == null -> Copy(eyebrow, c.accText, plain(stringResource(R.string.carlink_setup_pair_cable_title)),
            stringResource(R.string.carlink_setup_pair_cable_body))
        ui.pairing is PairingSession.State.BluetoothOff && phone == null && !ui.cable -> Copy(eyebrow, c.warn,
            plain(stringResource(R.string.carlink_setup_pair_bt_off_title)), stringResource(R.string.carlink_setup_pair_bt_off_body))
        phone != null && phone.kind == PhoneKind.UNKNOWN -> Copy(stringResource(R.string.carlink_setup_pair_found), c.ok,
            plain(stringResource(R.string.carlink_setup_pair_kind_title, phoneName)), stringResource(R.string.carlink_setup_pair_kind_body))
        engine == Engine.CARPLAY -> Copy(stringResource(R.string.carlink_setup_pair_found_iphone), c.ok,
            plain(stringResource(R.string.carlink_setup_pair_accept_iphone)),
            stringResource(R.string.carlink_setup_pair_accept_iphone_body, phoneName))
        engine == Engine.ANDROID_AUTO -> Copy(stringResource(R.string.carlink_setup_pair_found_android), c.ok,
            plain(stringResource(R.string.carlink_setup_pair_accept_android)),
            stringResource(R.string.carlink_setup_pair_accept_android_body, phoneName))
        ui.pairing is PairingSession.State.Pairing -> Copy(eyebrow, c.accText,
            plain((ui.pairing as PairingSession.State.Pairing).phoneName?.let { stringResource(R.string.carlink_setup_pair_pairing_title, isolate(phoneTitle(it))) }
                ?: stringResource(R.string.carlink_setup_pair_pairing_title_unnamed)),
            stringResource(R.string.carlink_setup_pair_pairing_body))
        else -> {
            // A non-breaking hyphen keeps the name whole on one line; the name itself is never changed.
            val name = ui.carName?.replace('-', '‑')
            val title = if (name == null) {
                plain(stringResource(if (ui.deviceType == DeviceType.MOBILE) R.string.carlink_setup_pair_waiting_title_mobile
                    else R.string.carlink_setup_pair_waiting_title_unnamed))
            } else {
                // The name the driver looks for on the phone is lit, so the eye finds it at once.
                val text = stringResource(if (ui.kind == PhoneKind.IPHONE) R.string.carlink_setup_pair_waiting_title_iphone
                    else R.string.carlink_setup_pair_waiting_title, name)
                val at = text.indexOf(name)
                buildAnnotatedString {
                    append(text)
                    if (at >= 0) addStyle(SpanStyle(color = c.accText), at, at + name.length)
                }
            }
            Copy(eyebrow, c.accText, title, stringResource(if (ui.noPhoneYet) R.string.carlink_setup_pair_none_body else R.string.carlink_setup_pair_waiting_body))
        }
    }
}

/** The session's problem when it says more than "the engine failed" (Home has words and a fix for it), else null. */
private fun knownProblem(session: LinkState): LinkProblem? = session.problem?.takeIf { it != LinkProblem.ENGINE }

/** Wheel and D-pad start each step on its next action; touch never shows a ring. */
@Composable
private fun rememberStepFocus(step: SetupStep): FocusRequester {
    val primary = remember { FocusRequester() }
    val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current.inputMode
    LaunchedEffect(step, inputMode) {
        if (inputMode == androidx.compose.ui.input.InputMode.Keyboard) runCatching { primary.requestFocus() }
    }
    return primary
}

/** What sits under a step's words: its controls and, where it has them, its list. */
@Composable
private fun StepControls(ui: SetupUi, actions: SetupActions) {
    val dimens = CarLinkTokens.dimens
    val first = if (pinsActions(ui)) Modifier else Modifier.focusRequester(rememberStepFocus(ui.step))
    Column(Modifier.focusGroup(), verticalArrangement = Arrangement.spacedBy(dimens.gutter)) {
        if (ui.finishOnly) {
            FinishRows(ui, actions, ui.permissions.filter { it.item in SetupPermissions.deferred(ui.permissions) })
            IonButton(stringResource(R.string.carlink_setup_done_action), actions::exit, first, icon = R.drawable.carlink_ic_home)
            return@Column
        }
        when (ui.step) {
            SetupStep.LANGUAGE -> LanguageControls(ui, actions, first)
            SetupStep.HELLO -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(dimens.gutter)) {
                IonButton(stringResource(R.string.carlink_setup_welcome_start), actions::next, first, icon = R.drawable.carlink_ic_arrow_forward)
                Text(stringResource(R.string.carlink_setup_welcome_time), style = flowText(flowSizes.label), color = flowColors.dim)
            }.also { LanguageChoice(ui, actions) }
            SetupStep.DEVICE -> DeviceControls(ui, actions)
            SetupStep.PHONE -> PhoneControls(ui, actions, first)
            SetupStep.ALLOW -> AllowControls(ui, actions, first)
            SetupStep.PAIR -> if (showOtherAppWarning(ui)) OtherAppControls(ui, actions, first) else PairControls(ui, actions, first)
            SetupStep.CONNECT -> ConnectControls(ui, actions, first)
            SetupStep.DONE -> DoneControls(ui, actions, first)
        }
        // Back scrolls with the controls, so it never covers them; Language, Hello, Done and Home's one-screen pairing have none.
        if (ui.step != SetupStep.LANGUAGE && ui.step != SetupStep.HELLO && ui.step != SetupStep.DONE && !ui.pairOnly) {
            GlassButton(stringResource(R.string.carlink_setup_back), actions::back, icon = R.drawable.carlink_ic_arrow_back)
        }
    }
}

// ---- Language -----------------------------------------------------------------------------------

/** [id] in the language lit on the language screen, before it is stored. */
@Composable
private fun preview(ui: SetupUi, @StringRes id: Int): String {
    val context = LocalContext.current
    return remember(context, ui.pickedLanguage) { AppLanguage.preview(context, ui.pickedLanguage) }.getString(id)
}

/** The first setup's question: CarLink's languages, each named in itself; English is lit until another is picked. */
@Composable
private fun LanguageControls(ui: SetupUi, actions: SetupActions, first: Modifier) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
        ui.languages.forEach { tag -> ChoiceChip(AppLanguage.nameOf(tag), tag == ui.pickedLanguage) { actions.pickLanguage(tag) } }
    }
    IonButton(preview(ui, R.string.carlink_setup_continue), actions::next, first, icon = R.drawable.carlink_ic_arrow_forward)
}

/** Hello's language button, named by the language CarLink speaks now, so it is found without reading the rest. */
@Composable
private fun LanguageChoice(ui: SetupUi, actions: SetupActions) {
    if (ui.languages.size < 2) return
    var open by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.carlink_settings_language)
    val now = AppLanguage.nameOf(AppLanguage.match(ui.languages, ui.language) ?: com.carlink.app.Languages.ofTexts(LocalContext.current).toLanguageTag())
    GlassButton(now, { open = true }, Modifier.semantics { contentDescription = "$title: $now" }, icon = R.drawable.carlink_ic_translate)
    if (open) ChoiceSheet(title, null, false,
        (listOf(null) + ui.languages).map { Preset(it ?: AppLanguage.SYSTEM, languageLabel(it)) },
        AppLanguage.match(ui.languages, ui.language) ?: AppLanguage.SYSTEM,
        onSelect = { tag -> open = false; actions.setLanguage(tag) }, onDismiss = { open = false })
}

// ---- Device and phone ---------------------------------------------------------------------------

@Composable
private fun DeviceControls(ui: SetupUi, actions: SetupActions) {
    val c = flowColors
    val dimens = CarLinkTokens.dimens
    FlowSegmented(DeviceType.entries.map { it to stringResource(it.label) }, ui.deviceType, actions::chooseDevice, Modifier.widthIn(max = 640.dp))
    if (ui.deviceType.hasBrand) {
        Column {
            Eyebrow(stringResource(R.string.carlink_setup_brand_label))
            Spacer(Modifier.height(dimens.targetGap))
            BrandChips(ui, actions)
            ui.detectedBrand?.takeIf { ui.deviceType == DeviceType.CAR }?.let {
                Spacer(Modifier.height(dimens.targetGap))
                Text(stringResource(R.string.carlink_setup_brand_detected, carBrandLabel(it)), style = flowText(flowSizes.label), color = c.ok)
            }
        }
    }
    Text(stringResource(if (ui.deviceType == DeviceType.TWO_WHEELER) R.string.carlink_setup_device_note_two_wheeler
        else R.string.carlink_setup_device_note), style = flowText(flowSizes.label), color = c.dim)
}

/** The buttons of a step that [pinsActions], below its scrolling part ([SetupPane]). */
@Composable
private fun PinnedActions(ui: SetupUi, actions: SetupActions, modifier: Modifier) {
    val dimens = CarLinkTokens.dimens
    FlowRow(modifier.focusGroup(), horizontalArrangement = Arrangement.spacedBy(dimens.targetGap), verticalArrangement = Arrangement.spacedBy(dimens.targetGap)) {
        val first = Modifier.focusRequester(rememberStepFocus(ui.step))
        if (ui.step == SetupStep.ALLOW) {
            if (ui.findMissing == 0) IonButton(stringResource(R.string.carlink_setup_continue), actions::next, first)
            else IonButton(stringResource(if (ui.refused.isEmpty()) R.string.carlink_setup_allow else R.string.carlink_setup_allow_again),
                actions::allowFind, first)
            GlassButton(stringResource(R.string.carlink_setup_cable_instead), { actions.useCable(true) })
            return@FlowRow
        }
        IonButton(stringResource(R.string.carlink_setup_continue), actions::next, first)
        if (ui.deviceType.hasBrand) GlassButton(stringResource(R.string.carlink_setup_brand_skip), actions::next)
    }
}

/** The brand as plain name chips (never a logo); the chosen one, or BYD when detected, is lit. */
@Composable
private fun BrandChips(ui: SetupUi, actions: SetupActions) {
    val current = ui.carBrand ?: ui.detectedBrand
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
        SetupFlow.brandsFor(ui.deviceType).forEach { brand ->
            val on = brand == current && (ui.carBrand != null || ui.detectedBrand != null)
            ChoiceChip(carBrandLabel(brand), on) { actions.setCarBrand(brand) }
        }
    }
}

/** One pill of a set to pick one from; the chosen one is lit. */
@Composable
private fun ChoiceChip(label: String, on: Boolean, onClick: () -> Unit) {
    val c = flowColors
    val shape = RoundedCornerShape(50)
    Box(Modifier.heightIn(min = CarLinkTokens.dimens.minTouch).flowFocus(shape).clip(shape)
        .background(if (on) c.acc.copy(alpha = 0.22f) else Color.Transparent)
        .border(1.dp, if (on) c.acc else c.line, shape)
        .selectable(on, role = Role.RadioButton, onClick = onClick)
        .padding(horizontal = if (isCar) 22.dp else 14.dp, vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(label, style = flowText(flowSizes.body), color = if (on) c.fg else c.dim, maxLines = 1)
    }
}

@Composable
private fun PhoneControls(ui: SetupUi, actions: SetupActions, first: Modifier) {
    val dimens = CarLinkTokens.dimens
    FlowRow(horizontalArrangement = Arrangement.spacedBy(dimens.targetGap), verticalArrangement = Arrangement.spacedBy(dimens.targetGap)) {
        PhoneCard(R.drawable.carlink_ic_phone_iphone, R.string.carlink_setup_phone_iphone, R.string.carlink_setup_phone_iphone_detail,
            ui.phoneKind == PhoneKind.IPHONE) { actions.choosePhone(PhoneKind.IPHONE) }
        PhoneCard(R.drawable.carlink_ic_phone_android, R.string.carlink_setup_phone_android, R.string.carlink_setup_phone_android_detail,
            ui.phoneKind == PhoneKind.ANDROID) { actions.choosePhone(PhoneKind.ANDROID) }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(dimens.targetGap), verticalArrangement = Arrangement.spacedBy(dimens.targetGap)) {
        val chosen = ui.phoneKind == PhoneKind.IPHONE || ui.phoneKind == PhoneKind.ANDROID
        if (chosen) IonButton(stringResource(R.string.carlink_setup_continue), actions::next, first)
        GlassButton(stringResource(R.string.carlink_setup_phone_not_sure), { actions.choosePhone(PhoneKind.UNKNOWN) },
            if (chosen) Modifier else first)
    }
}

/** One phone kind to pick: a glyph, its name and what it opens. The chosen one is lit; a hairline only where a control needs one. */
@Composable
private fun PhoneCard(icon: Int, title: Int, detail: Int, selected: Boolean, onClick: () -> Unit) {
    val c = flowColors
    val shape = RoundedCornerShape(flowSizes.radius)
    Column(Modifier.widthIn(min = if (isCar) 260.dp else 150.dp).flowFocus(shape).clip(shape)
        .background(if (selected) c.acc.copy(alpha = 0.18f) else c.hi)
        .border(1.dp, if (selected) c.acc else Color.Transparent, shape)
        .selectable(selected, role = Role.RadioButton, onClick = onClick).padding(if (isCar) 24.dp else 16.dp)) {
        Icon(painterResource(icon), null, Modifier.size(flowSizes.icon), tint = if (selected) c.accText else c.dim)
        Spacer(Modifier.height(10.dp))
        Text(stringResource(title), style = flowText(flowSizes.body, androidx.compose.ui.text.font.FontWeight.Medium), color = c.fg)
        Text(stringResource(detail), style = flowText(flowSizes.label), color = c.dim)
    }
}

// ---- Find your phone ----------------------------------------------------------------------------

@Composable
private fun AllowControls(ui: SetupUi, actions: SetupActions, first: Modifier) {
    val dimens = CarLinkTokens.dimens
    val c = flowColors
    if (ui.blocked) {
        val names = ui.findItems.filter { !it.granted }.map { stringResource(it.item.title) }
        NoticeLine(pluralStringResource(R.plurals.carlink_setup_blocked_card, names.size, names.joinToString(", ")), R.drawable.carlink_ic_warning)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(dimens.targetGap), verticalArrangement = Arrangement.spacedBy(dimens.targetGap),
            itemVerticalAlignment = Alignment.CenterVertically) {
            IonButton(stringResource(R.string.carlink_setup_blocked_open), actions::openAppSettings, first)
            GlassButton(stringResource(R.string.carlink_setup_cable_instead), { actions.useCable(true) })
            GlassButton(stringResource(R.string.carlink_setup_skip_home), actions::exit)
        }
        return
    }
    PermissionRows(ui, actions, ui.findItems, showRefused = true)
    Text(stringResource(R.string.carlink_setup_allow_note), style = flowText(flowSizes.label), color = c.dim)
}

/** A list of permission rows, each with its purpose (or, once refused, the one-line reason) and its state. */
@Composable
private fun PermissionRows(ui: SetupUi, actions: SetupActions, rows: List<SetupPermission>, showRefused: Boolean) {
    val c = flowColors
    val iphone = SetupFlow.localNetworkIsForIphone(ui.kind.takeIf { it != PhoneKind.UNKNOWN })
    GlassGroup {
        rows.forEachIndexed { index, p ->
            if (index > 0) GroupDivider()
            val purpose = when {
                showRefused && p.item in ui.refused && !p.granted -> stringResource(p.item.denied)
                p.item == SetupItem.BLUETOOTH && ui.kind != PhoneKind.IPHONE -> stringResource(R.string.carlink_setup_perm_bluetooth_detail_phone)
                p.item == SetupItem.LOCAL_NETWORK && !(iphone && ui.kind == PhoneKind.IPHONE) ->
                    stringResource(R.string.carlink_setup_perm_local_network_detail_phone)
                else -> stringResource(p.item.purpose)
            }
            SettingsRow(stringResource(p.item.title), description = purpose, icon = p.item.icon,
                onClick = if (p.granted || !isSingleAsk(p.item)) null else ({ actions.allow(p.item) }), role = Role.Button) {
                if (p.granted) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.carlink_ic_check_circle_filled), null,
                            Modifier.size(CarLinkTokens.dimens.iconTertiary + 6.dp), tint = c.ok)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.carlink_setup_permission_allowed), style = MaterialTheme.typography.labelLarge, color = c.ok, maxLines = 1)
                    }
                } else if (isSingleAsk(p.item)) {
                    Text(stringResource(R.string.carlink_setup_permission_allow), style = MaterialTheme.typography.labelLarge, color = c.accText, maxLines = 1)
                }
            }
        }
    }
}

/** Find-your-phone rows are asked together by one Allow; the finish-up rows each have their own. */
private fun isSingleAsk(item: SetupItem) = item.group != SetupGroup.FIND

// ---- Pair ---------------------------------------------------------------------------------------

@Composable
private fun OtherAppControls(ui: SetupUi, actions: SetupActions, first: Modifier) {
    val dimens = CarLinkTokens.dimens
    val name = ui.otherApps.first()
    NoticeLine(stringResource(R.string.carlink_setup_other_app_card, name), R.drawable.carlink_ic_warning)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(dimens.targetGap), verticalArrangement = Arrangement.spacedBy(dimens.targetGap)) {
        // The stereo's zLink is paused with its own command; its app info usually cannot disable it.
        IonButton(stringResource(if (ui.otherAppPausesZLink) R.string.carlink_setup_other_app_pause
            else R.string.carlink_setup_other_app_action, name), actions::openOtherApp, first)
        GlassButton(stringResource(R.string.carlink_setup_other_app_anyway), actions::continueAnyway)
    }
}

/** The pairing step: this screen's Bluetooth name, the status, and the ways out (cable, skip). */
@Composable
private fun PairControls(ui: SetupUi, actions: SetupActions, first: Modifier) {
    val dimens = CarLinkTokens.dimens
    val c = flowColors
    if (!ui.cable) NameCard(ui, actions) else if (sessionOf(ui) == null) CableCard()
    // The first cable connection's two one-time prompts, said before they appear.
    if (ui.cable) NoticeLine(stringResource(R.string.carlink_setup_pair_cable_prompts), R.drawable.carlink_ic_info)
    // On a stereo whose Bluetooth apps cannot use, say so before the driver pairs.
    if (ui.wirelessUnavailable) NoticeLine(stringResource(R.string.carlink_setup_pair_external_bt), R.drawable.carlink_ic_usb)
    val waiting = ui.phone == null && !ui.cable && ui.pairing is PairingSession.State.Waiting
    if (waiting) {
        LitStatus(stringResource(when {
            ui.noPhoneYet -> R.string.carlink_setup_pair_none_status
            ui.kind == PhoneKind.IPHONE -> R.string.carlink_setup_pair_waiting_status_iphone
            else -> R.string.carlink_setup_pair_waiting_status
        }), if (ui.noPhoneYet) c.warn else c.accText)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(dimens.targetGap), verticalArrangement = Arrangement.spacedBy(dimens.targetGap),
        itemVerticalAlignment = Alignment.CenterVertically) {
        if (ui.pairing is PairingSession.State.BluetoothOff && ui.phone == null && !ui.cable) {
            IonButton(stringResource(R.string.carlink_setup_pair_bt_on), actions::turnOnBluetooth, first, icon = R.drawable.carlink_ic_bluetooth)
        }
        if (ui.cable) {
            GlassButton(stringResource(R.string.carlink_setup_pair_wireless), { actions.useCable(false) }, icon = R.drawable.carlink_ic_bluetooth)
        } else {
            GlassButton(stringResource(R.string.carlink_setup_pair_cable), { actions.useCable(true) }, icon = R.drawable.carlink_ic_usb)
        }
        if (ui.noPhoneYet && ui.phone == null) GlassButton(stringResource(R.string.carlink_setup_pair_other), actions::otherPhone)
        if (ui.pairOnly) GlassButton(stringResource(R.string.carlink_home_cancel), actions::exit, icon = R.drawable.carlink_ic_close)
        else GlassButton(stringResource(R.string.carlink_setup_pair_skip), actions::exit)
    }
    if (!ui.cable && ui.phone == null && ui.knownPhones.isNotEmpty()) KnownPhones(ui.knownPhones, actions)
}

/** This screen's Bluetooth name, large, and whether phones can see it right now. */
@Composable
private fun NameCard(ui: SetupUi, actions: SetupActions) {
    val c = flowColors
    val dimens = CarLinkTokens.dimens
    val off = ui.pairing is PairingSession.State.BluetoothOff
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(if (off) R.drawable.carlink_ic_bluetooth_disabled else R.drawable.carlink_ic_bluetooth_searching),
                null, Modifier.size(dimens.iconTertiary + 4.dp), tint = c.faint)
            Spacer(Modifier.width(10.dp))
            Eyebrow(stringResource(R.string.carlink_setup_pair_name_label))
        }
        Spacer(Modifier.height(if (isCar) 14.dp else 8.dp))
        Text(ui.carName?.replace('-', '‑')?.let(::isolate) ?: stringResource(R.string.carlink_setup_pair_name_unknown),
            style = if (ui.carName == null) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineLarge.copy(lineBreak = LineBreak.Heading),
            color = if (ui.carName != null) c.fg else c.dim)
        if (!off) {
            Spacer(Modifier.height(if (isCar) 16.dp else 10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(dimens.gutter), verticalArrangement = Arrangement.spacedBy(dimens.targetGap),
                itemVerticalAlignment = Alignment.CenterVertically) {
                LitStatus(stringResource(if (ui.visible) R.string.carlink_setup_pair_visible else R.string.carlink_setup_pair_not_visible),
                    if (ui.visible) c.ok else c.warn)
                if (!ui.visible) GlassButton(stringResource(R.string.carlink_setup_pair_make_visible), actions::makeVisible,
                    icon = R.drawable.carlink_ic_bluetooth_searching)
            }
        }
    }
}

/** A lit dot and a sentence. */
@Composable
private fun LitStatus(text: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(if (isCar) 10.dp else 8.dp).drawBehind {
            drawCircle(color.copy(alpha = 0.28f), radius = size.minDimension)
            drawCircle(color)
        })
        Spacer(Modifier.width(if (isCar) 14.dp else 10.dp))
        Text(text, style = MaterialTheme.typography.titleSmall, color = flowColors.fg)
    }
}

@Composable
private fun CableCard() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.carlink_ic_usb), null, Modifier.size(if (isCar) 48.dp else 36.dp), tint = flowColors.accText)
        Spacer(Modifier.width(if (isCar) 20.dp else 14.dp))
        Text(stringResource(R.string.carlink_setup_pair_cable_waiting), style = MaterialTheme.typography.titleLarge, color = flowColors.fg)
    }
}

/** Phones paired before: one tap starts their connection instead of pairing again. */
@Composable
private fun KnownPhones(phones: List<PairedPhone>, actions: SetupActions) {
    val dimens = CarLinkTokens.dimens
    Column {
        Eyebrow(stringResource(R.string.carlink_setup_pair_known))
        Spacer(Modifier.height(dimens.targetGap))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(dimens.targetGap), verticalArrangement = Arrangement.spacedBy(dimens.targetGap)) {
            phones.forEach { phone ->
                GlassButton(stringResource(R.string.carlink_setup_pair_connect_known, isolate(phoneTitle(phone.name))), { actions.connectKnown(phone) },
                    icon = phoneIcon(phone.kind))
            }
        }
    }
}

// ---- Connect ------------------------------------------------------------------------------------

@Composable
private fun ConnectControls(ui: SetupUi, actions: SetupActions, first: Modifier) {
    val dimens = CarLinkTokens.dimens
    val session = sessionOf(ui)
    val phone = ui.phone
    val problem = session?.takeIf { it.stage == LinkStage.FAILED }?.let(::knownProblem)
    val fix = oneTapFix(problem)
    // The same choice as Home's failure offers for a phone that may be the other kind.
    val other = session?.let(::otherKind)
    val typeActions = if (phone == null || session == null || other == null || problem == null) emptyList()
        else failureActions(FailureFacts(problem, session.path, session.transport, wifiDirectHere = false, likelyKind = session.likelyKind,
            bluetoothFailures = session.bluetoothFailures))
    val wrongType = problem == LinkProblem.WRONG_PHONE_TYPE && FailureAction.USE_OTHER_TYPE in typeActions
    var chooseType by rememberSaveable { mutableStateOf(false) }
    if (chooseType && phone != null) PhoneTypeDialog(phone, onPick = { chooseType = false; actions.setKind(it) }, onDismiss = { chooseType = false })
    var wifiPassword by rememberSaveable { mutableStateOf(false) }
    val wifiDetails = needsWifiDetails(problem) || passwordMayBeMissing(problem, session?.path, ui.network?.passwordUnsure == true)
    if (wifiPassword && wifiDetails) MissingWifiDialog(problem, session?.path, ui.network,
        onSave = { hotspot, ssid, password, replaces -> wifiPassword = false; actions.saveWifi(hotspot, ssid, password, replaces) }, onDismiss = { wifiPassword = false })
    fun missing(item: SetupItem) = ui.permissions.any { it.item == item && !it.granted } && item !in ui.declined
    val iphoneOnCable = ui.cable && (session?.engine == Engine.CARPLAY || ui.kind == PhoneKind.IPHONE)
    val vpnAsk = iphoneOnCable && missing(SetupItem.VPN)
    val overlayAsk = !vpnAsk && missing(SetupItem.OVERLAY) && session?.stage != LinkStage.FAILED

    if (phone != null && phone.kind == PhoneKind.UNKNOWN) {
        // The fallback only: the kind was neither chosen nor known.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(dimens.targetGap), verticalArrangement = Arrangement.spacedBy(dimens.targetGap)) {
            IonButton(stringResource(R.string.carlink_home_kind_iphone), { actions.setKind(PhoneKind.IPHONE) }, first, icon = R.drawable.carlink_ic_phone_iphone)
            GlassButton(stringResource(R.string.carlink_home_kind_android), { actions.setKind(PhoneKind.ANDROID) }, icon = R.drawable.carlink_ic_phone_android)
        }
        return
    }
    if (vpnAsk) {
        AskCard(SetupItem.VPN, actions, first, onAllow = { actions.fix(LinkProblem.VPN_CONSENT) }, note = R.string.carlink_setup_vpn_note)
    } else {
        // A known problem stops the steps: without them its fix fits on a short screen.
        if (problem == null) ConnectRows(ui, session)
        session?.let { s -> noticeText(s)?.let { NoticeLine(it, noticeIcon(s)) } }
        if (overlayAsk) AskCard(SetupItem.OVERLAY, actions, Modifier)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(dimens.targetGap), verticalArrangement = Arrangement.spacedBy(dimens.targetGap),
        itemVerticalAlignment = Alignment.CenterVertically) {
        when {
            // Retrying cannot help on this stereo; the cable button below can.
            problem == LinkProblem.EXTERNAL_BLUETOOTH || problem == LinkProblem.EXTERNAL_MODULE -> Unit
            problem != null && fix != null && !vpnAsk -> IonButton(stringResource(fix.first), { actions.fix(problem) }, first, icon = fix.second)
            // As on Home: trying again cannot help before the name and password are there.
            wifiDetails ->
                IonButton(stringResource(R.string.carlink_home_same_wifi_enter), { wifiPassword = true }, first, icon = R.drawable.carlink_ic_wifi)
            problem == LinkProblem.WIFI_DIRECT_TAKEN ->
                IonButton(stringResource(R.string.carlink_home_fix_free_direct), actions::freeWifiDirect, first, icon = R.drawable.carlink_ic_p2p)
            wrongType -> IonButton(useEngineLabel(other!!), { actions.setKind(other) }, first, icon = R.drawable.carlink_ic_smartphone)
            session?.stage == LinkStage.FAILED ->
                IonButton(stringResource(R.string.carlink_home_try_again), actions::retry, first, icon = R.drawable.carlink_ic_refresh)
        }
        if (phone != null && session != null) when {
            wrongType -> GlassButton(stringResource(R.string.carlink_home_try_again), actions::retry, icon = R.drawable.carlink_ic_refresh)
            FailureAction.USE_OTHER_TYPE in typeActions -> GlassButton(useEngineLabel(other!!), { actions.setKind(other) }, icon = R.drawable.carlink_ic_smartphone)
            FailureAction.CHOOSE_TYPE in typeActions -> GlassButton(stringResource(R.string.carlink_home_wrong_type), { chooseType = true },
                icon = R.drawable.carlink_ic_smartphone)
        }
        GlassButton(stringResource(R.string.carlink_setup_pair_other), actions::otherPhone)
        if (session?.stage == LinkStage.FAILED && !ui.cable) GlassButton(stringResource(R.string.carlink_setup_pair_cable), { actions.useCable(true) },
            icon = R.drawable.carlink_ic_usb)
    }
}

/** The three stages of the first connection: Paired, Link up, First picture, each with where it stands. */
@Composable
private fun ConnectRows(ui: SetupUi, session: LinkState?) {
    val c = flowColors
    val connected = session?.stage == LinkStage.CONNECTED
    val failed = session?.stage == LinkStage.FAILED
    val step = session?.step ?: 1
    // 0 = paired and reaching, then linking, then the picture; the engine's four steps map onto these three rows.
    val state = IntArray(3) { 0 } // 0 next, 1 now, 2 done
    state[0] = 2
    state[1] = when { connected || step >= 4 -> 2; else -> 1 }
    state[2] = when { connected -> 2; step >= 4 -> 1; else -> 0 }
    val engine = (session?.engine ?: ui.kind.engine)
    val rows = listOf(
        Triple(stringResource(R.string.carlink_setup_row_paired), ui.phone?.name?.let { isolate(phoneTitle(it)) }, R.drawable.carlink_ic_check),
        Triple(stringResource(R.string.carlink_setup_row_link),
            stringResource(if (ui.cable) R.string.carlink_setup_row_link_cable else R.string.carlink_setup_row_link_wireless), R.drawable.carlink_ic_link),
        Triple(stringResource(R.string.carlink_setup_row_picture),
            stringResource(R.string.carlink_setup_row_picture_detail, engine?.let { engineName(it) } ?: ""), R.drawable.carlink_ic_phone_iphone),
    )
    GlassGroup {
        rows.forEachIndexed { i, (title, detail, icon) ->
            if (i > 0) GroupDivider()
            SettingsRow(title, description = detail, icon = icon) {
                when {
                    state[i] == 2 -> Icon(painterResource(R.drawable.carlink_ic_check_circle_filled), null,
                        Modifier.size(CarLinkTokens.dimens.iconTertiary + 6.dp), tint = c.ok)
                    state[i] == 1 -> Text(stringResource(if (failed) R.string.carlink_home_eyebrow_problem else R.string.carlink_setup_row_now),
                        style = MaterialTheme.typography.labelLarge, color = if (failed) c.err else c.accText, maxLines = 1)
                    else -> Text(stringResource(R.string.carlink_setup_row_next), style = MaterialTheme.typography.labelLarge, color = c.dim, maxLines = 1)
                }
            }
        }
    }
}

/** A just-in-time ask: only shown on the connecting screen, only when the item is missing, with a way to say not now. */
@Composable
private fun AskCard(item: SetupItem, actions: SetupActions, first: Modifier, onAllow: () -> Unit = { actions.allow(item) }, note: Int? = null) {
    val dimens = CarLinkTokens.dimens
    val c = flowColors
    Column(verticalArrangement = Arrangement.spacedBy(dimens.targetGap)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(item.icon), null, Modifier.size(flowSizes.icon), tint = c.accText)
            Spacer(Modifier.width(14.dp))
            Text(stringResource(item.purpose), style = MaterialTheme.typography.titleMedium, color = c.fg)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(dimens.targetGap), verticalArrangement = Arrangement.spacedBy(dimens.targetGap)) {
            IonButton(stringResource(R.string.carlink_setup_allow), onAllow, first)
            GlassButton(stringResource(R.string.carlink_setup_not_now), { actions.decline(item) })
        }
        if (note != null) Text(stringResource(note), style = flowText(flowSizes.label), color = c.dim)
    }
}

// ---- Done ---------------------------------------------------------------------------------------

@Composable
private fun DoneControls(ui: SetupUi, actions: SetupActions, first: Modifier) {
    val dimens = CarLinkTokens.dimens
    val c = flowColors
    val session = sessionOf(ui)
    val engine = session?.engine ?: ui.kind.engine
    Column {
        Eyebrow(stringResource(R.string.carlink_setup_done_label))
        Spacer(Modifier.height(dimens.targetGap))
        FinishRows(ui, actions, ui.laterItems)
    }
    if (session?.stage == LinkStage.CONNECTED) {
        Column {
            Eyebrow(stringResource(R.string.carlink_setup_size_title))
            Spacer(Modifier.height(dimens.targetGap))
            // The live session takes the new size where it can; otherwise it applies from the next connection.
            FlowSegmented(listOf(InterfaceSize.SMALL, InterfaceSize.MEDIUM, InterfaceSize.LARGE, InterfaceSize.EXTRA_LARGE)
                .map { it to interfaceSizeLabel(it) }, ui.interfaceSize, actions::setInterfaceSize, Modifier.widthIn(max = 640.dp))
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.carlink_setup_size_body), style = flowText(flowSizes.label), color = c.dim)
            // Always says which sizes the choice sets, so linking both is never invisible (#182 review).
            val only = ui.sizeEngineOnly
            Text(if (only != null) stringResource(R.string.carlink_setup_size_engine_only, engineName(only),
                    engineName(if (only == Engine.CARPLAY) Engine.ANDROID_AUTO else Engine.CARPLAY))
                else stringResource(R.string.carlink_setup_size_both, engineName(Engine.CARPLAY), engineName(Engine.ANDROID_AUTO)),
                style = flowText(flowSizes.label), color = c.dim)
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(dimens.targetGap), verticalArrangement = Arrangement.spacedBy(dimens.targetGap)) {
        engine?.let { IonButton(stringResource(R.string.carlink_setup_done_open, engineName(it)), actions::openProjection, first) }
        if (engine == null) IonButton(stringResource(R.string.carlink_setup_done_action), actions::exit, first, icon = R.drawable.carlink_ic_home)
        else GlassButton(stringResource(R.string.carlink_setup_done_action), actions::exit, icon = R.drawable.carlink_ic_home)
    }
}

/** The finish-up rows: each with its purpose and its own Allow; a hairline only between rows, as every Flow Pro list has. */
@Composable
private fun FinishRows(ui: SetupUi, actions: SetupActions, rows: List<SetupPermission>) {
    if (rows.isEmpty()) return
    PermissionRows(ui, actions, rows, showRefused = false)
}

/** Keeps Setup's size decision when the activity is recreated (font scale, locale). */
private val SetupSizeScopeSaver = listSaver<com.carlink.core.settings.SetupSizeScope, String>(
    save = { listOf(it.decidedFor?.name.orEmpty(), it.engineOnly?.name.orEmpty()) },
    restore = { saved ->
        fun engine(name: String) = name.takeIf { it.isNotEmpty() }?.let(com.carlink.core.core.Engine::valueOf)
        com.carlink.core.settings.SetupSizeScope(engine(saved[0]), engine(saved[1]))
    },
)
