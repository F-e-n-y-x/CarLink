package com.carlink.app.ui.home

import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.carlink.app.R
import com.carlink.app.ui.flow.ButtonStyle
import com.carlink.app.ui.flow.FlowButton
import com.carlink.app.ui.flow.FlowSwitch
import com.carlink.app.ui.flow.Hairline
import com.carlink.app.ui.flow.flowColors
import com.carlink.app.ui.flow.flowFocus
import com.carlink.app.ui.flow.flowSizes
import com.carlink.app.ui.flow.flowText
import com.carlink.app.ui.flow.flowTitle
import com.carlink.app.ui.Route
import com.carlink.app.ui.components.QrCode
import com.carlink.app.ui.components.engineName
import com.carlink.app.ui.components.focusRing
import com.carlink.app.ui.components.isolate
import com.carlink.app.ui.components.phoneIcon
import com.carlink.app.ui.components.rememberElapsedMillis
import com.carlink.app.ui.offersAndroidAutoOnScreen
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.app.ui.theme.LocalLiteRendering
import com.carlink.app.ui.theme.UiProfile
import com.carlink.core.core.LinkNoticeKind
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkState
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.BluetoothAvailability
import com.carlink.core.detect.PairedPhone
import com.carlink.core.settings.ConnectionMethod
import com.carlink.core.settings.WirelessPath
import kotlinx.coroutines.delay

/** A hero sentence longer than this is set at the smallest size, with less air around it. */
private const val LONG_BODY = 150

/** What Home's zones open itself: its dialogs and sheets (state hoisted to [HomeContent]). */
internal class HomeLocal(
    val cableHelp: () -> Unit = {},
    val reportQr: () -> Unit = {},
    val wifiPassword: () -> Unit = {},
    val repair: () -> Unit = {},
    val chooseType: () -> Unit = {},
    val switchTo: (PairedPhone) -> Unit = {},
    val network: () -> Unit = {},
)

/**
 * Home in Concept E "Flow Pro" (design board concepts/E): a status strip, the hero (state, one
 * question, one filled and one quiet action) with the connection line under it, a right panel that
 * follows the state, and a dock of five statuses that open their sheets. Three focus areas for the
 * wheel: hero, panel, dock. Narrow or short windows stack the hero, line and panel and scroll them.
 */
@Composable
internal fun FlowHome(ui: HomeUi, actions: HomeActions, local: HomeLocal) {
    val c = flowColors
    val s = flowSizes
    val mode = homeMode(ui.home, ui.permissionsNeeded, ui.cableOnly, ui.bluetoothViaModule)
    val line = connectionLine(mode, ui.home.link, ui.home.bluetooth, ui.bluetoothViaModule, ui.network?.path,
        ui.home.defaultPhone != null)
    val primary = remember { FocusRequester() }
    val inputMode = LocalInputModeManager.current.inputMode
    // Wheel and D-pad start on the state's next step; touch never shows a ring.
    LaunchedEffect(mode, inputMode) { if (inputMode == InputMode.Keyboard) runCatching { primary.requestFocus() } }

    Column(Modifier.fillMaxSize().background(c.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Strip(ui)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val car = CarLinkTokens.profile == UiProfile.CAR
            val narrowLine = maxWidth < (if (car) 760.dp else 440.dp)
            // Side by side only in a landscape window with room for both; portrait and short windows stack and scroll.
            val wide = maxWidth >= (if (car) 1000.dp else 680.dp) && maxWidth > maxHeight && maxHeight >= (if (car) 520.dp else 300.dp)
            if (wide) {
                val panelWidth = (maxWidth * 0.347f).coerceAtMost(s.panelWidth)
                // The hero scrolls (and so clips): room inside it for the focus ring around its buttons.
                val ring = s.focusGap + 8.dp
                val columnHeight = maxHeight
                Row(Modifier.fillMaxSize().padding(start = s.margin - ring, end = s.endMargin)) {
                    // Hero on top, the notice and line at the bottom; a hero too tall for the room scrolls them all together.
                    Column(Modifier.weight(1f).fillMaxHeight().widthIn(max = if (car) 1240.dp else 900.dp)
                        .verticalScroll(rememberScrollState())) {
                        Column(Modifier.heightIn(min = columnHeight).padding(start = ring), verticalArrangement = Arrangement.SpaceBetween) {
                            Hero(mode, ui, actions, local, primary, Modifier.padding(bottom = s.gap), top = s.gap * 1.8f)
                            Column {
                                Notice(mode, ui, actions)
                                FlowLine(line, ui, Modifier.padding(bottom = s.gap))
                            }
                        }
                    }
                    Spacer(Modifier.width(s.columnGap))
                    Panel(mode, ui, actions, local, Modifier.width(panelWidth).fillMaxHeight().padding(vertical = s.gap), scroll = true)
                }
            } else {
                // A phone on its side: the hero gives up air, so the line stays above the dock.
                val short = !car && maxHeight < 300.dp
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = s.margin / 2)) {
                    Hero(mode, ui, actions, local, primary, Modifier.padding(bottom = if (short) s.gap * 0.7f else s.gap * 2),
                        top = if (short) s.gap * 0.3f else s.gap, tight = short,
                        // In a split screen the full-size title pushed the buttons below the fold.
                        titleScale = if (car && narrowLine) 0.72f else 1f)
                    Notice(mode, ui, actions)
                    // Too narrow for four stops side by side (split screen, phone portrait): one stop per row.
                    if (narrowLine) FlowLineRows(line, ui, Modifier.padding(bottom = s.gap))
                    else FlowLine(line, ui, Modifier.padding(bottom = s.gap))
                    Panel(mode, ui, actions, local, Modifier.fillMaxWidth().padding(bottom = s.gap), scroll = false)
                }
            }
        }
        Dock(mode, ui, line, actions, local)
    }
}

// --- Strip -----------------------------------------------------------------------------------

@Composable
private fun Strip(ui: HomeUi) {
    val c = flowColors
    val s = flowSizes
    Row(Modifier.fillMaxWidth().height(s.strip).padding(start = s.margin, end = s.endMargin),
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.app_name), style = flowText(s.label, FontWeight.Medium), color = c.fg,
            modifier = Modifier.semantics { heading() })
        Spacer(Modifier.weight(1f))
        // The phone in the session (matched by name; a cable session has no address), else the usual one.
        val sessionPhone = ui.home.link.phoneName?.let { n -> ui.home.phones.firstOrNull { it.name == n } }
        BatteryChips((sessionPhone ?: ui.home.usualPhone)?.address)
        Spacer(Modifier.width(s.gap * 1.1f))
        // Bluetooth is a real reading (on, or the stereo's module); Wi-Fi is not known here, so no glyph for it.
        val bluetoothOn = ui.bluetoothViaModule || ui.home.bluetooth == BluetoothAvailability.READY
        Icon(painterResource(if (bluetoothOn) R.drawable.carlink_ic_bluetooth else R.drawable.carlink_ic_bluetooth_disabled),
            stringResource(R.string.carlink_home_chip_bluetooth), Modifier.size(s.glyph), tint = if (bluetoothOn) c.dim else c.faint)
        Spacer(Modifier.width(s.gap * 1.1f))
        Clock()
    }
}

/** The time, for head units without a status bar. */
@Composable
private fun Clock() {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(60_000 - now % 60_000)
        }
    }
    val pattern = if (android.text.format.DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
    Text(android.text.format.DateFormat.format(pattern, now).toString(),
        style = flowText(flowSizes.label).copy(fontFeatureSettings = "tnum"), color = flowColors.fg)
}

// --- Hero ------------------------------------------------------------------------------------

/** One of the hero's buttons: what it says and does. */
private class HeroAction(val text: String, val onClick: () -> Unit)

@Composable
private fun Hero(mode: HomeMode, ui: HomeUi, actions: HomeActions, local: HomeLocal, primary: FocusRequester, modifier: Modifier,
                 top: Dp, titleScale: Float = 1f, tight: Boolean = false) {
    val c = flowColors
    val s = flowSizes
    val link = ui.home.link
    val (title, body) = heroCopy(mode, ui)
    // A long sentence gives back some of the air above and below it, so the line stays above the dock.
    val long = body.length > LONG_BODY
    Column(modifier.fillMaxWidth().padding(top = if (long) top * 0.4f else top)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(stateColor(mode), CircleShape))
            Spacer(Modifier.width(12.dp))
            Text(stringResource(stateWord(mode)), style = flowText(s.label), color = c.dim)
            if (mode == HomeMode.CONNECTING) {
                val step = link.step.coerceIn(1, 4)
                Spacer(Modifier.width(20.dp))
                Box(Modifier.width(1.dp).height(s.label.value.dp).background(c.line))
                Spacer(Modifier.width(20.dp))
                Text(stringResource(R.string.carlink_home_step_of, step, 4, stepNames()[step - 1]), style = flowText(s.label),
                    color = c.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.height(18.dp * (s.title.value / 60f)))
        Text(title, style = flowTitle(s.title * (titleScale * if (title.length > 26) 0.8f else 1f)).copy(lineBreak = LineBreak.Heading),
            color = c.fg, modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
        Spacer(Modifier.height(s.gap * 0.8f))
        // Long troubleshooting sentences step down to the smallest size, so the line stays in view.
        Text(body, Modifier.widthIn(max = s.panelWidth * 1.45f),
            style = flowText(if (long) s.label else s.body, line = 1.45f).copy(lineBreak = LineBreak.Paragraph),
            color = c.dim)
        Spacer(Modifier.height(if (tight) s.gap else if (long) s.gap * 1.2f else s.gap * 2))
        val (first, second, outline, third) = heroActions(mode, ui, actions, local)
        FlowRow(Modifier.focusGroup(), horizontalArrangement = Arrangement.spacedBy(s.gap),
            verticalArrangement = Arrangement.spacedBy(s.gap)) {
            first?.let { FlowButton(it.text, if (outline) ButtonStyle.OUTLINE else ButtonStyle.SOLID, it.onClick,
                Modifier.focusRequester(primary)) }
            second?.let { FlowButton(it.text, ButtonStyle.GHOST, it.onClick) }
            third?.let { FlowButton(it.text, ButtonStyle.GHOST, it.onClick) }
        }
    }
}

@Composable
private fun stateColor(mode: HomeMode): Color = with(flowColors) {
    when (mode) {
        HomeMode.CONNECTED, HomeMode.READY_PHONE, HomeMode.CABLE_ONLY -> ok
        HomeMode.CONNECTING -> accText
        HomeMode.FAILED -> err
        HomeMode.PERMISSION, HomeMode.BLUETOOTH_OFF, HomeMode.NOT_ANSWERING -> warn
        HomeMode.READY_EMPTY -> faint
    }
}

private fun stateWord(mode: HomeMode): Int = when (mode) {
    HomeMode.PERMISSION -> R.string.carlink_home_eyebrow_setup
    HomeMode.CONNECTING -> R.string.carlink_home_eyebrow_connecting
    HomeMode.NOT_ANSWERING -> R.string.carlink_home_eyebrow_not_answering
    HomeMode.CONNECTED -> R.string.carlink_home_eyebrow_connected
    HomeMode.FAILED, HomeMode.BLUETOOTH_OFF -> R.string.carlink_home_eyebrow_problem
    else -> R.string.carlink_home_eyebrow_ready
}

/** The hero's buttons: [first] filled (outlined while connecting), then up to two quiet ones. */
private data class Hero(val first: HeroAction?, val second: HeroAction?, val outline: Boolean, val third: HeroAction? = null)

/** Problems whose "Use Wi-Fi Direct" fix also connects again. */
private val WIFI_RETRY_PROBLEMS = setOf(LinkProblem.PHONE_REFUSED_WIFI, LinkProblem.PHONE_NEVER_REACHED_CAR,
    LinkProblem.PHONE_DID_NOT_JOIN, LinkProblem.CAR_WIFI_SETUP_FAILED)

/** The hero's filled (or, while connecting, outlined) action and its quiet alternative (HOME-UX §2.2). */
@Composable
private fun heroActions(mode: HomeMode, ui: HomeUi, actions: HomeActions, local: HomeLocal): Hero {
    val link = ui.home.link
    val engine = link.engine?.let { engineName(it) } ?: ""
    val cancel = HeroAction(stringResource(R.string.carlink_home_cancel), actions::disconnect)
    return when (mode) {
        HomeMode.PERMISSION -> Hero(HeroAction(stringResource(R.string.carlink_home_permission_action), actions::requestPermissions), null, false)
        // Android's one-tap "turn on Bluetooth" dialog, not its settings page.
        HomeMode.BLUETOOTH_OFF -> Hero(HeroAction(stringResource(R.string.carlink_home_bt_off_action)) { actions.fix(LinkProblem.BLUETOOTH_OFF) },
            null, false)
        // Module stereos pair in their own settings: the Phones sheet connects a new phone through the module.
        HomeMode.READY_EMPTY -> Hero(if (ui.bluetoothViaModule) HeroAction(stringResource(R.string.carlink_home_add_phone), actions::openPhones)
            else HeroAction(stringResource(R.string.carlink_home_pair_action), actions::pairPhone), null, false)
        HomeMode.CABLE_ONLY -> Hero(HeroAction(stringResource(R.string.carlink_home_how_to_connect), local.cableHelp), null, false)
        HomeMode.READY_PHONE -> Hero(ui.home.defaultPhone?.let { phone -> HeroAction(stringResource(R.string.carlink_home_connect)) { actions.connect(phone) } },
            HeroAction(stringResource(R.string.carlink_home_another_phone), actions::openPhones), false)
        HomeMode.CONNECTING -> when {
            // iOS 27: sound but no picture; Direct video output fixes it for some drivers.
            link.notice?.kind == LinkNoticeKind.NO_PICTURE ->
                Hero(HeroAction(stringResource(R.string.carlink_home_direct_video_action), actions::turnOnDirectVideo), cancel, false)
            // Apps cannot open a phone's Bluetooth link; the driver connects it once.
            androidWaiting(ui) && !sessionPhoneConnected(ui) ->
                Hero(HeroAction(stringResource(R.string.carlink_home_bluetooth_settings), actions::openBluetoothSettings), cancel, false)
            else -> Hero(cancel, null, true)
        }
        // The session still runs: Try again restarts it, Cancel ends it.
        HomeMode.NOT_ANSWERING -> Hero(HeroAction(stringResource(R.string.carlink_home_try_again), actions::retry), cancel, false)
        HomeMode.CONNECTED -> Hero(HeroAction(stringResource(R.string.carlink_home_return, engine), actions::returnToProjection),
            HeroAction(stringResource(R.string.carlink_home_disconnect), actions::disconnect), false)
        HomeMode.FAILED -> {
            val (hero, _) = splitFailureActions(failureActionsFor(ui))
            // Back is always the last of the hero's buttons (splitFailureActions).
            Hero(hero.getOrNull(0)?.let { failureAction(it, ui, actions, local) },
                hero.getOrNull(1)?.let { failureAction(it, ui, actions, local) }, false,
                hero.getOrNull(2)?.let { failureAction(it, ui, actions, local) })
        }
    }
}

@Composable
internal fun failureActionsFor(ui: HomeUi): List<FailureAction> =
    failureActions(ui.home.link.problem, ui.home.link.path ?: ui.network?.path, wifiDirectHere(),
        failedPhone(ui) != null && offersRepair(ui.home.link), otherWifiKnown = wifiMismatch(ui.network) != null,
        directBlocked = wifiDirectCrashesStereo(), likelyKind = ui.home.link.likelyKind, bluetoothFailures = ui.home.link.bluetoothFailures,
        overModule = ui.failedOverModule, passwordUnsure = ui.network?.passwordUnsure == true)

/** What a failure action says and does. */
@Composable
private fun failureAction(action: FailureAction, ui: HomeUi, actions: HomeActions, local: HomeLocal): HeroAction? {
    val problem = ui.home.link.problem
    val context = LocalContext.current
    return when (action) {
        FailureAction.ONE_TAP_FIX -> oneTapFix(problem)?.let { (label, _) -> HeroAction(stringResource(label)) { problem?.let(actions::fix) } }
        FailureAction.USE_DIRECT -> HeroAction(stringResource(R.string.carlink_home_fix_use_direct)) {
            // Refused / never reached: the fix also connects again.
            if (problem in WIFI_RETRY_PROBLEMS && problem != null) actions.fix(problem)
            else actions.setConnectionMethod(ConnectionMethod.WIFI_DIRECT)
        }
        FailureAction.TRY_DIRECT_AGAIN -> HeroAction(stringResource(R.string.carlink_diag_p2p_try_again)) {
            com.carlink.core.connection.WifiDirectCrashGuard.tryAgain(context)
            actions.retry()
        }
        // Never given: ask for it right here; saving connects again.
        FailureAction.ENTER_WIFI -> HeroAction(stringResource(R.string.carlink_home_same_wifi_enter), local.wifiPassword)
        FailureAction.PAIR -> HeroAction(stringResource(R.string.carlink_home_pair_action), actions::pairPhone)
        FailureAction.BLUETOOTH_SETTINGS -> HeroAction(stringResource(R.string.carlink_home_open_bluetooth_settings), actions::openBluetoothSettings)
        // Coming back from Android Auto's settings tries again by itself (rememberProblemFix).
        FailureAction.AA_SETTINGS -> HeroAction(stringResource(R.string.carlink_home_open_aa_settings)) { problem?.let(actions::fix) }
        FailureAction.CABLE_HELP -> HeroAction(stringResource(R.string.carlink_home_how_to_connect), local.cableHelp)
        // Home's Bluetooth chip sheet; the pick re-checks the blocked start (CarLinkViewModel.setUseAndroidBluetooth).
        FailureAction.SCREEN_BLUETOOTH -> HeroAction(stringResource(R.string.carlink_home_use_screen_bt), actions::chooseBluetooth)
        FailureAction.REPAIR -> HeroAction(stringResource(R.string.carlink_repair_action), local.repair)
        FailureAction.RETRY -> HeroAction(stringResource(R.string.carlink_home_try_again), actions::retry)
        FailureAction.DIAGNOSTICS -> HeroAction(stringResource(R.string.carlink_home_diagnostics)) { actions.navigate(Route.DIAGNOSTICS) }
        FailureAction.DISMISS -> HeroAction(stringResource(R.string.carlink_home_back), actions::dismissFailure)
        FailureAction.USE_OTHER_TYPE -> attemptPhone(ui.home.link, ui.home.phones)?.let { phone ->
            otherKind(ui.home.link)?.let { kind -> HeroAction(useEngineLabel(kind)) { actions.connectAs(phone, kind) } } }
        FailureAction.CHOOSE_TYPE -> HeroAction(stringResource(R.string.carlink_home_wrong_type), local.chooseType)
        // The dialog opens with this network's name filled in (HomeContent); the driver types its password.
        FailureAction.USE_CURRENT_WIFI -> wifiMismatch(ui.network)?.let { (joined, _) ->
            HeroAction(stringResource(R.string.carlink_home_use_wifi_instead, isolate(joined)), local.wifiPassword) }
    }
}

@DrawableRes
private fun failureIcon(action: FailureAction, problem: LinkProblem?): Int = when (action) {
    FailureAction.ONE_TAP_FIX -> oneTapFix(problem)?.second ?: R.drawable.carlink_ic_check
    FailureAction.USE_DIRECT, FailureAction.TRY_DIRECT_AGAIN -> R.drawable.carlink_ic_p2p
    FailureAction.ENTER_WIFI -> R.drawable.carlink_ic_lock
    FailureAction.PAIR, FailureAction.BLUETOOTH_SETTINGS -> R.drawable.carlink_ic_bluetooth
    FailureAction.AA_SETTINGS -> R.drawable.carlink_ic_settings
    FailureAction.CABLE_HELP -> R.drawable.carlink_ic_usb
    FailureAction.SCREEN_BLUETOOTH -> R.drawable.carlink_ic_tablet_android
    FailureAction.REPAIR -> R.drawable.carlink_ic_bluetooth_searching
    FailureAction.RETRY -> R.drawable.carlink_ic_refresh
    FailureAction.DIAGNOSTICS -> R.drawable.carlink_ic_monitor_heart
    FailureAction.DISMISS -> R.drawable.carlink_ic_check
    FailureAction.USE_CURRENT_WIFI -> R.drawable.carlink_ic_wifi
    FailureAction.USE_OTHER_TYPE, FailureAction.CHOOSE_TYPE -> R.drawable.carlink_ic_smartphone
}

// --- Notice and line -------------------------------------------------------------------------

/**
 * One notice at a time, above the line: why the attempt waits and what CarLink does about it, else
 * the message waiting to be read ([HomeUi.message]), with its close button.
 */
@Composable
private fun Notice(mode: HomeMode, ui: HomeUi, actions: HomeActions) {
    val text = if (mode == HomeMode.CONNECTING && ui.home.link.notice?.kind != LinkNoticeKind.USB_DROPPING) noticeText(ui.home.link) else null
    val s = flowSizes
    val modifier = Modifier.padding(bottom = s.gap).widthIn(max = s.panelWidth * 1.64f)
    if (text != null) return NoticeBox(text, noticeIcon(ui.home.link), modifier)
    // A failure has its own thing to say; the message waits.
    val message = ui.message?.takeIf { mode != HomeMode.FAILED } ?: return
    NoticeBox(stringResource(message.text), R.drawable.carlink_ic_info, modifier, onClose = actions::closeMessage)
}

/** The notice's box: its glyph and sentence on the raised grey (also in the floating switcher). */
@Composable
internal fun NoticeBox(text: String, @DrawableRes icon: Int, modifier: Modifier = Modifier, onClose: (() -> Unit)? = null) {
    val c = flowColors
    val s = flowSizes
    Row(
        modifier.background(c.hi, RoundedCornerShape(s.radius))
            .padding(start = s.gap * 1.3f, end = if (onClose == null) s.gap * 1.3f else 0.dp, top = if (onClose == null) s.gap * 0.9f else 0.dp,
                bottom = if (onClose == null) s.gap * 0.9f else 0.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(s.icon * 0.93f), tint = c.accText)
        Spacer(Modifier.width(16.dp))
        Text(text, style = flowText(s.label, line = 1.35f), color = c.fg, modifier = if (onClose == null) Modifier
            else Modifier.weight(1f).padding(vertical = s.gap * 0.6f))
        if (onClose != null) Box(Modifier.size(CarLinkTokens.dimens.minTouch).flowFocus(RoundedCornerShape(s.radius))
            .clickable(role = Role.Button, onClick = onClose), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.carlink_ic_close), stringResource(R.string.carlink_message_close), Modifier.size(s.icon), tint = c.fg)
        }
    }
}

/** Bluetooth → Network → Phone → Picture: where each part stands, a break in red at its place. */
@Composable
private fun FlowLine(line: ConnectionLine, ui: HomeUi, modifier: Modifier = Modifier) {
    val c = flowColors
    val s = flowSizes
    val labels = lineLabels(line)
    val values = line.stops.map { lineValueText(it, ui) }
    val segments = line.segments()
    val labelHeight = s.label.value.dp * 1.3f
    val dotTop = labelHeight + 7.dp * (s.dot / 16.dp)
    Row(
        modifier.fillMaxWidth().semantics(mergeDescendants = true) {
            contentDescription = labels.zip(values).joinToString(", ") { (l, v) -> "$l: $v" }
        }.drawBehind {
            val cell = size.width / 4
            val y = (dotTop + s.dot / 2).toPx()
            val stroke = 2.dp.toPx()
            segments.forEachIndexed { i, seg ->
                val x0 = cell * (i + 0.5f)
                val x1 = cell * (i + 1.5f)
                when (seg) {
                    Segment.ON -> drawLine(c.fg, Offset(x0, y), Offset(x1, y), stroke)
                    Segment.OFF -> drawLine(c.line, Offset(x0, y), Offset(x1, y), stroke)
                    Segment.HALF -> {
                        val mid = (x0 + x1) / 2
                        drawLine(c.accText, Offset(x0, y), Offset(mid, y), stroke)
                        drawLine(c.line, Offset(mid, y), Offset(x1, y), stroke)
                    }
                }
            }
        },
    ) {
        line.stops.forEachIndexed { i, stop ->
            val fail = stop.state == NodeState.FAIL
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(labels[i], style = flowText(s.label), color = if (fail) c.err else c.dim, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.height(labelHeight))
                Spacer(Modifier.height(dotTop - labelHeight))
                LineDot(stop.state)
                Spacer(Modifier.height(12.dp * (s.dot / 16.dp)))
                Text(values[i], style = flowText(s.value), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = when (stop.state) { NodeState.WAIT -> c.dim; NodeState.FAIL -> c.err; else -> c.fg },
                    modifier = Modifier.padding(horizontal = 4.dp))
            }
        }
    }
}

/** The same line, one stop per row with the line running down the dots. */
@Composable
private fun FlowLineRows(line: ConnectionLine, ui: HomeUi, modifier: Modifier = Modifier) {
    val c = flowColors
    val s = flowSizes
    val labels = lineLabels(line)
    val segments = line.segments()
    val rowHeight = s.kvRow
    Column(modifier.fillMaxWidth().drawBehind {
        val x = (s.dot / 2).toPx()
        val h = rowHeight.toPx()
        segments.forEachIndexed { i, seg ->
            val y0 = h * (i + 0.5f)
            val y1 = h * (i + 1.5f)
            val stroke = 2.dp.toPx()
            when (seg) {
                Segment.ON -> drawLine(c.fg, Offset(x, y0), Offset(x, y1), stroke)
                Segment.OFF -> drawLine(c.line, Offset(x, y0), Offset(x, y1), stroke)
                Segment.HALF -> {
                    drawLine(c.accText, Offset(x, y0), Offset(x, (y0 + y1) / 2), stroke)
                    drawLine(c.line, Offset(x, (y0 + y1) / 2), Offset(x, y1), stroke)
                }
            }
        }
    }) {
        line.stops.forEachIndexed { i, stop ->
            val fail = stop.state == NodeState.FAIL
            Row(Modifier.fillMaxWidth().height(rowHeight).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                LineDot(stop.state)
                Spacer(Modifier.width(s.gap))
                Text(labels[i], style = flowText(s.label), color = if (fail) c.err else c.dim, maxLines = 1)
                Spacer(Modifier.width(s.gap))
                Text(lineValueText(stop, ui), style = flowText(s.value), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End, modifier = Modifier.weight(1f),
                    color = when (stop.state) { NodeState.WAIT -> c.dim; NodeState.FAIL -> c.err; else -> c.fg })
            }
        }
    }
}

@Composable
private fun lineLabels(line: ConnectionLine) = listOf(
    stringResource(if (line.network.value == LineValue.USB_CABLE) R.string.carlink_home_line_cable
        else R.string.carlink_home_chip_bluetooth),
    stringResource(R.string.carlink_home_chip_network), stringResource(R.string.carlink_home_chip_phone),
    stringResource(R.string.carlink_home_step_picture))

/** A stop's dot: filled when done, a ring when ready, the accent (with a halo, unless lite) in progress, red when broken. */
@Composable
private fun LineDot(state: NodeState) {
    val c = flowColors
    val s = flowSizes
    Box(Modifier.size(s.dot), contentAlignment = Alignment.Center) {
        if (state == NodeState.ACTIVE && !LocalLiteRendering.current) {
            Box(Modifier.requiredSize(s.dot * 2).background(c.accText.copy(alpha = 0.22f), CircleShape))
        }
        Box(Modifier.size(s.dot).then(when (state) {
            NodeState.DONE -> Modifier.background(c.fg, CircleShape)
            NodeState.READY -> Modifier.background(c.bg, CircleShape).border(2.dp, c.fg, CircleShape)
            NodeState.ACTIVE -> Modifier.background(c.accText, CircleShape)
            NodeState.WAIT -> Modifier.background(c.bg, CircleShape).border(2.dp, c.line, CircleShape)
            NodeState.FAIL -> Modifier.background(c.err, CircleShape)
        }))
    }
}

@Composable
private fun lineValueText(stop: LineStop, ui: HomeUi): String {
    val link = ui.home.link
    val phoneName = link.phoneName ?: ui.home.usualPhone?.name
    return when (stop.value) {
        LineValue.ON -> stringResource(R.string.carlink_home_bt_chip_on)
        LineValue.OFF -> stringResource(R.string.carlink_home_bt_chip_off)
        LineValue.NO_PERMISSION -> stringResource(R.string.carlink_home_bt_no_permission)
        LineValue.UNSUPPORTED -> stringResource(R.string.carlink_home_bt_chip_unsupported)
        LineValue.MODULE -> stringResource(R.string.carlink_home_bt_chip_module)
        LineValue.CABLE -> stringResource(R.string.carlink_home_line_plugged)
        LineValue.USE_CABLE -> stringResource(R.string.carlink_home_line_use_cable)
        LineValue.PATH -> pathLabel(stop.path)
        LineValue.USB_CABLE -> stringResource(R.string.carlink_transport_usb_cable)
        LineValue.WIFI_OFF -> stringResource(R.string.carlink_home_line_wifi_off)
        LineValue.HOTSPOT_OFF -> stringResource(R.string.carlink_home_line_hotspot_off)
        LineValue.PASSWORD_NEEDED -> stringResource(R.string.carlink_home_line_password)
        LineValue.LOCATION_OFF -> stringResource(R.string.carlink_home_line_location_off)
        LineValue.NOT_JOINED -> stringResource(R.string.carlink_home_line_not_joined)
        LineValue.PHONE_HOTSPOT -> stringResource(R.string.carlink_home_line_phone_hotspot)
        LineValue.PHONE -> phoneName?.let(::isolate) ?: stringResource(R.string.carlink_home_chip_phone)
        LineValue.NO_PHONE -> stringResource(R.string.carlink_home_no_phones)
        LineValue.STEP -> stepNames()[stop.step - 1]
        LineValue.NO_ANSWER -> stringResource(R.string.carlink_home_eyebrow_not_answering)
        LineValue.ENGINE -> stop.engine?.let { engineName(it) } ?: ""
        LineValue.STARTING -> stringResource(R.string.carlink_home_line_starting)
        LineValue.NOT_STARTED -> stringResource(R.string.carlink_home_line_not_started)
        LineValue.NO_LINK -> stringResource(R.string.carlink_home_line_no_link)
        LineValue.PHONE_NOT_JOINED -> stringResource(R.string.carlink_home_line_phone_not_joined)
        LineValue.NO_START -> stringResource(R.string.carlink_home_line_no_start)
        LineValue.UNUSABLE -> stringResource(R.string.carlink_home_line_unusable)
        LineValue.BLOCKED -> stringResource(R.string.carlink_home_line_blocked)
    }
}

/** A wireless path's name as the dock and the line say it ("Wi-Fi Direct", "Car hotspot"). */
@Composable
internal fun pathLabel(path: WirelessPath?): String = stringResource(when (path) {
    WirelessPath.SAME_WIFI -> R.string.carlink_home_net_same_wifi
    WirelessPath.CAR_HOTSPOT -> R.string.carlink_home_net_hotspot
    WirelessPath.HEADUNIT_SERVER -> R.string.carlink_home_net_server
    WirelessPath.WIFI_DIRECT, null -> R.string.carlink_home_net_direct
})

// --- Right panel ------------------------------------------------------------------------------

/** [scroll]: its own scroll beside the hero; stacked under it, the whole page scrolls instead. */
@Composable
private fun Panel(mode: HomeMode, ui: HomeUi, actions: HomeActions, local: HomeLocal, modifier: Modifier, scroll: Boolean) {
    val c = flowColors
    val s = flowSizes
    val shape = RoundedCornerShape(s.panelRadius)
    // A background, not a clip: the focus ring of a row is drawn outside it.
    Column(
        modifier.background(c.panel, shape).then(if (c.dark) Modifier else Modifier.border(1.dp, c.line, shape))
            .focusGroup().then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(start = s.gap * 1.2f, end = s.gap * 1.2f, top = s.gap * 1.3f, bottom = s.gap),
    ) {
        if (ui.finishCount > 0 && OverlayAsk.showsIn(mode)) {
            PanelRow(R.drawable.carlink_ic_check_circle, stringResource(R.string.carlink_setup_finish_card, ui.finishCount),
                stringResource(R.string.carlink_setup_finish_card_detail), { actions.navigate(Route.SETUP_FINISH) }, first = true)
            Spacer(Modifier.height(flowSizes.gap))
        }
        if (ui.overlayAsk && OverlayAsk.showsIn(mode)) {
            OverlayAskCard(actions)
            Spacer(Modifier.height(flowSizes.gap))
        }
        when (panelFor(mode)) {
            PanelKind.PHONES -> PhonesPanel(mode, ui, actions)
            PanelKind.STEPS -> StepsPanel(mode, ui)
            PanelKind.REPORT -> ReportPanel(ui, actions, local)
            PanelKind.SESSION -> SessionPanel(ui, local)
        }
    }
}

/**
 * The floating button is on but Android has not allowed "Display over other apps": Allow opens
 * Android's screen for it (as the setup's ask does), Not now hides this for good.
 */
@Composable
private fun OverlayAskCard(actions: HomeActions) {
    PanelRow(R.drawable.carlink_ic_layers, stringResource(R.string.carlink_home_overlay_ask_title),
        stringResource(R.string.carlink_home_overlay_ask_body), onClick = null, first = true)
    Spacer(Modifier.height(flowSizes.gap * 0.5f))
    Row(Modifier.fillMaxWidth().focusGroup().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        FlowButton(stringResource(R.string.carlink_setup_allow), ButtonStyle.SOLID, { actions.fix(LinkProblem.OVERLAY) },
            Modifier.weight(1f), compact = true, sidePadding = 12.dp)
        FlowButton(stringResource(R.string.carlink_setup_not_now), ButtonStyle.GHOST, actions::dismissOverlayAsk,
            Modifier.weight(1f), compact = true, sidePadding = 12.dp)
    }
}

@Composable
internal fun PanelHeader(title: String, meta: String? = null) {
    val s = flowSizes
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = s.gap * 0.6f).heightIn(min = s.kvRow * 0.75f),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = flowText(s.heading), color = flowColors.fg, modifier = Modifier.weight(1f).semantics { heading() })
        if (meta != null) Text(meta, style = flowText(s.label).copy(fontFeatureSettings = "tnum"), color = flowColors.dim)
    }
}

/** A panel row: glyph, name and one quiet line, and what is on its right (a chevron unless given). */
@Composable
internal fun PanelRow(@DrawableRes icon: Int, name: String, sub: String?, onClick: (() -> Unit)?, first: Boolean = false,
                     right: (@Composable () -> Unit)? = null) {
    val c = flowColors
    val s = flowSizes
    val shape = RoundedCornerShape(s.radius)
    if (!first) Hairline()
    Row(
        Modifier.fillMaxWidth().heightIn(min = s.row)
            .then(if (onClick != null) Modifier.flowFocus(shape).clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(s.icon), tint = c.dim)
        Spacer(Modifier.width(18.dp * (s.icon / 28.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = flowText(s.body), color = c.fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, style = flowText(s.label), color = c.dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(12.dp))
        if (right != null) right()
        else if (onClick != null) Icon(painterResource(R.drawable.carlink_ic_chevron_right), null, Modifier.size(s.icon * 0.93f), tint = c.faint)
    }
}

/** Ready: the known phones, a new one, and the Connect automatically switch. */
@Composable
private fun ColumnScope.PhonesPanel(mode: HomeMode, ui: HomeUi, actions: HomeActions) {
    val c = flowColors
    val s = flowSizes
    PanelHeader(stringResource(R.string.carlink_home_phones_title))
    var first = true
    ui.home.phones.forEach { phone ->
        val kind = when (phone.kind) {
            PhoneKind.IPHONE -> stringResource(R.string.carlink_home_kind_iphone)
            PhoneKind.ANDROID -> stringResource(R.string.carlink_home_kind_android_short)
            PhoneKind.UNKNOWN -> stringResource(R.string.carlink_home_kind_title)
        }
        val sub = listOfNotNull(phone.detail ?: kind, ui.lastPaths[phone.address]?.let { pathLabel(it) },
            stringResource(R.string.carlink_home_last_used).takeIf { ui.lastUsed != null && phone.address.equals(ui.lastUsed, ignoreCase = true) })
            .joinToString(" · ")
        // A phone of unknown kind asks first (the Phones sheet's chooser).
        PanelRow(phoneIcon(phone.kind), isolate(phone.name), sub,
            { if (phone.kind == PhoneKind.UNKNOWN) actions.openPhones() else actions.connect(phone) }, first)
        first = false
    }
    // A module stereo cannot list the phones paired with its module: a new one connects through it.
    if (ui.bluetoothViaModule) {
        listOf(PhoneKind.IPHONE to R.string.carlink_home_new_iphone, PhoneKind.ANDROID to R.string.carlink_home_new_android).forEach { (kind, label) ->
            PanelRow(phoneIcon(kind), stringResource(label), null, { actions.connectNew(kind) }, first)
            first = false
        }
    }
    PanelRow(R.drawable.carlink_ic_add, stringResource(R.string.carlink_home_add_phone),
        stringResource(if (ui.bluetoothViaModule) R.string.carlink_home_add_phone_module_hint else R.string.carlink_home_add_phone_hint),
        if (ui.bluetoothViaModule) actions::openPhones else actions::pairPhone, first)
    if (ui.connection.offersAndroidAutoOnScreen(mode.isIdle())) {
        PanelRow(R.drawable.carlink_ic_android, stringResource(R.string.carlink_home_aa_on_screen), null, actions::startSelf)
    }
    if (ui.connection.autoConnectPaused && (mode == HomeMode.READY_PHONE || mode == HomeMode.READY_EMPTY)) {
        PanelRow(R.drawable.carlink_ic_play_arrow, stringResource(R.string.carlink_home_resume), stringResource(R.string.carlink_home_paused),
            actions::resumeAutoConnect)
    }
    Spacer(Modifier.height(s.gap * 0.7f))
    Hairline()
    val on = ui.connection.autoConnectBluetooth
    Row(
        Modifier.fillMaxWidth().padding(top = s.gap * 0.6f).flowFocus()
            .toggleable(on, role = Role.Switch) { actions.setAutoConnect(it) }
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.carlink_home_auto_title), style = flowText(s.value), color = c.fg)
            Text(stringResource(R.string.carlink_home_auto_body), style = flowText(s.label), color = c.dim)
        }
        Spacer(Modifier.width(16.dp))
        FlowSwitch(on)
    }
}

/** Connecting: Reaching phone → Phone answered → Linking → Picture, each with how long it took. */
@Composable
private fun ColumnScope.StepsPanel(mode: HomeMode, ui: HomeUi) {
    val c = flowColors
    val s = flowSizes
    val link = ui.home.link
    val elapsed by rememberElapsedMillis(ui.attemptStartedAt)
    PanelHeader(stringResource(R.string.carlink_home_steps_title),
        ui.attemptStartedAt?.let { stringResource(R.string.carlink_seconds_short, (elapsed / 1000).toString()) })
    StepRows(link, notAnswering = mode == HomeMode.NOT_ANSWERING)
    Spacer(Modifier.height(s.gap * 0.9f))
    Hairline()
    // The phone's usual time to picture on this path, where its record has one (no Wi-Fi band: CarLink cannot read it).
    val usual = ui.usual?.takeIf { it.path == link.path || (it.path == null && link.transport == Transport.USB) }
        ?.let { stringResource(R.string.carlink_home_steps_usually, secondsText(it.millis)) }
    Text(listOfNotNull(link.phoneName?.let(::isolate), sessionPathLabel(ui), usual).joinToString(" · "),
        Modifier.padding(start = 8.dp, end = 8.dp, top = s.gap * 0.9f), style = flowText(s.label, line = 1.4f), color = c.dim)
}

/** Reaching phone → Phone answered → Linking → Picture: each step's mark, name and time (also in the floating switcher). */
@Composable
internal fun StepRows(link: LinkState, notAnswering: Boolean) {
    val c = flowColors
    val s = flowSizes
    val names = stepNames()
    val rows = if (notAnswering) stepRows(link.copy(step = 1)) else stepRows(link)
    Column(Modifier.padding(horizontal = 8.dp)) {
        rows.forEachIndexed { i, row ->
            if (i > 0) Hairline()
            val active = row.state == NodeState.ACTIVE
            val color = when {
                active && notAnswering -> c.warn
                active -> c.accText
                row.state == NodeState.WAIT -> c.dim
                else -> c.fg
            }
            Row(Modifier.fillMaxWidth().heightIn(min = s.stepRow), verticalAlignment = Alignment.CenterVertically) {
                val mark = s.icon * 1.07f
                Box(Modifier.size(mark).then(when (row.state) {
                    NodeState.DONE -> Modifier.background(c.fg, CircleShape)
                    NodeState.ACTIVE -> Modifier.border(3.dp, color, CircleShape)
                    else -> Modifier.border(2.dp, c.line, CircleShape)
                }), contentAlignment = Alignment.Center) {
                    if (row.state == NodeState.DONE) Icon(painterResource(R.drawable.carlink_ic_check), null, Modifier.size(mark * 0.7f), tint = c.bg)
                }
                Spacer(Modifier.width(18.dp * (s.icon / 28.dp)))
                Text(names[i], style = flowText(s.body), color = color, modifier = Modifier.weight(1f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                val value = when {
                    row.millis != null && row.state == NodeState.DONE -> secondsText(row.millis)
                    active && notAnswering -> stringResource(R.string.carlink_home_eyebrow_not_answering)
                    active && i == 2 && link.transport == Transport.WIRELESS -> stringResource(R.string.carlink_home_steps_joining_wifi)
                    else -> null
                }
                if (value != null) Text(value, style = flowText(s.label).copy(fontFeatureSettings = "tnum"),
                    color = if (active) color else c.dim, maxLines = 1)
            }
        }
    }
}

/** The running session's path: "USB cable", "Wi-Fi Direct"…; null for Android Auto on this screen. */
@Composable
internal fun sessionPathLabel(ui: HomeUi): String? {
    val link = ui.home.link
    return when (link.transport) {
        Transport.USB -> stringResource(R.string.carlink_transport_usb_cable)
        Transport.WIRELESS -> pathLabel(link.path ?: ui.network?.path)
        null -> null
    }
}

/** A failure: the report as a QR code for the driver's phone, Diagnostics, and the failure's other ways out. */
@Composable
private fun ColumnScope.ReportPanel(ui: HomeUi, actions: HomeActions, local: HomeLocal) {
    val c = flowColors
    val s = flowSizes
    PanelHeader(stringResource(R.string.carlink_home_report_title))
    // The code once the report is built; a placeholder only while it is being built (none where it cannot be).
    val report = ui.report
    if (report != null || ui.reportPending) Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = s.gap * 0.7f),
        verticalAlignment = Alignment.CenterVertically) {
        if (report != null) {
            // A tap shows the code full size: easier for a phone camera from the passenger seat.
            QrCode(report.quickUrl, s.qr, stringResource(R.string.carlink_report_qr_a11y),
                Modifier.flowFocus(RoundedCornerShape(4.dp))
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.carlink_home_report_expand), onClick = local.reportQr))
        } else {
            Box(Modifier.size(s.qr).background(c.hi, RoundedCornerShape(s.radius)))
        }
        Spacer(Modifier.width(s.gap * 1.2f))
        Text(stringResource(if (report != null) R.string.carlink_home_report_scan else R.string.carlink_home_report_preparing),
            style = flowText(s.label, line = 1.45f), color = c.dim)
    }
    val (_, rest) = splitFailureActions(failureActionsFor(ui))
    val problem = ui.home.link.problem
    rest.forEach { action ->
        val shown = failureAction(action, ui, actions, local) ?: return@forEach
        PanelRow(failureIcon(action, problem), shown.text,
            if (action == FailureAction.DIAGNOSTICS) stringResource(R.string.carlink_home_diagnostics_sub) else null, shown.onClick)
    }
    // On the screen itself (a phone or tablet has a browser): the same report on GitHub.
    PanelRow(R.drawable.carlink_ic_bug_report, stringResource(R.string.carlink_report_action), null, actions::reportProblem)
}

/** Connected: what runs, how, for how long, and a switch to another phone. */
@Composable
private fun ColumnScope.SessionPanel(ui: HomeUi, local: HomeLocal) {
    val c = flowColors
    val s = flowSizes
    val link = ui.home.link
    val elapsed by rememberElapsedMillis(ui.home.connectedSince)
    val minutes = (elapsed / 60_000).toInt()
    PanelHeader(stringResource(R.string.carlink_home_connection_title),
        ui.home.connectedSince?.let { pluralStringResource(R.plurals.carlink_home_connection_minutes, minutes, minutes) })
    KvRow(R.string.carlink_home_kv_phone, link.phoneName?.let(::isolate) ?: "", first = true)
    KvRow(R.string.carlink_home_kv_running, link.engine?.let { engineName(it) } ?: "")
    sessionPathLabel(ui)?.let { KvRow(R.string.carlink_home_kv_path, it) }
    // By address, not by the listed name: same-named phones carry an address ending in the list.
    val others = ui.home.phones.filter { !com.carlink.core.detect.PhonesRepository.isSessionPhone(it, link) && it.kind != PhoneKind.UNKNOWN }
    if (others.isNotEmpty()) {
        Text(stringResource(R.string.carlink_home_switch_phone_heading), style = flowText(s.label), color = c.dim,
            modifier = Modifier.padding(start = 8.dp, top = s.gap, bottom = 4.dp))
        others.forEachIndexed { i, phone ->
            val kind = stringResource(if (phone.kind == PhoneKind.IPHONE) R.string.carlink_home_kind_iphone else R.string.carlink_home_kind_android_short)
            val sub = listOfNotNull(phone.detail ?: kind, ui.lastPaths[phone.address]?.let { pathLabel(it) }).joinToString(" · ")
            PanelRow(phoneIcon(phone.kind), isolate(phone.name), sub, { local.switchTo(phone) }, first = i == 0) { SwitchMini() }
        }
    }
}

/** A key and its value on one line, a hairline above all but the first ("Phone · Sara's iPhone"). */
@Composable
internal fun KvRow(key: Int, value: String, first: Boolean = false) {
    val c = flowColors
    val s = flowSizes
    if (!first) Box(Modifier.padding(horizontal = 8.dp)) { Hairline() }
    Row(Modifier.fillMaxWidth().heightIn(min = s.kvRow).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(key), style = flowText(s.value), color = c.dim)
        Spacer(Modifier.width(s.gap))
        Text(value, style = flowText(s.value), color = c.fg, modifier = Modifier.weight(1f), textAlign = TextAlign.End,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The small grey "Switch" on a phone row's right. */
@Composable
internal fun SwitchMini() {
    val s = flowSizes
    Text(stringResource(R.string.carlink_home_switch_mini), style = flowText(s.label), color = flowColors.fg,
        modifier = Modifier.background(flowColors.hi, RoundedCornerShape(12.dp))
            .padding(horizontal = 22.dp * (s.icon / 28.dp), vertical = 12.dp * (s.icon / 28.dp)))
}

// --- Dock --------------------------------------------------------------------------------------

/** A dock cell's glyph, name and value ([value] null: the name alone), a red dot before a broken value. Also the switcher's tiles. */
@Composable
internal fun DockCellBody(@DrawableRes icon: Int, name: String, value: String?, error: Boolean, modifier: Modifier = Modifier) {
    val c = flowColors
    val s = flowSizes
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), null, Modifier.size(s.icon * 1.07f), tint = c.dim)
        Spacer(Modifier.width(16.dp * (s.icon / 28.dp)))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(name, style = flowText(s.label), color = c.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (value != null) Row(verticalAlignment = Alignment.CenterVertically) {
                if (error) { Box(Modifier.size(9.dp).background(c.err, CircleShape)); Spacer(Modifier.width(8.dp)) }
                Text(value, style = flowText(s.label), color = if (error) c.err else c.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** One dock cell: a status and its value, which opens its sheet or screen. */
private class DockCell(@DrawableRes val icon: Int, val name: String, val value: String, val error: Boolean, val onClick: () -> Unit)

@Composable
private fun Dock(mode: HomeMode, ui: HomeUi, line: ConnectionLine, actions: HomeActions, local: HomeLocal) {
    val c = flowColors
    val s = flowSizes
    val items = statusItems(mode, ui, StatusTaps(actions::chooseBluetooth, local.network, actions::openPhones))
    val networkFailed = line.network.state == NodeState.FAIL && !line.network.value.aboutTheAttempt
    val bluetoothFailed = line.bluetooth.state == NodeState.FAIL && line.network.value != LineValue.USB_CABLE && !line.bluetooth.value.aboutTheAttempt
    val cells = listOf(
        DockCell(items[0].icon, items[0].label, if (bluetoothFailed) lineValueText(line.bluetooth, ui) else items[0].value, bluetoothFailed,
            actions::chooseBluetooth),
        DockCell(items[1].icon, items[1].label, if (networkFailed) lineValueText(line.network, ui) else items[1].value, networkFailed,
            local.network),
        DockCell(items[2].icon, stringResource(R.string.carlink_home_phones_title), items[2].value, false, actions::openPhones),
        DockCell(R.drawable.carlink_ic_monitor_heart, stringResource(R.string.carlink_home_diagnostics),
            stringResource(R.string.carlink_home_dock_diagnostics_value), false) { actions.navigate(Route.DIAGNOSTICS) },
        DockCell(R.drawable.carlink_ic_settings, stringResource(R.string.carlink_home_settings),
            stringResource(R.string.carlink_home_dock_settings_value), false) { actions.navigate(Route.SETTINGS) },
    )
    BoxWithConstraints(Modifier.fillMaxWidth().background(c.dock)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.line))
        val car = CarLinkTokens.profile == UiProfile.CAR
        val cellWidth = (maxWidth - 48.dp) / cells.size
        // Narrow windows (split screen, phone portrait): the glyph and its name, or the glyph alone on the car canvas.
        val full = cellWidth >= (if (car) 220.dp else 130.dp)
        Row(Modifier.fillMaxWidth().heightIn(min = s.dock).padding(horizontal = 24.dp * (s.icon / 28.dp)).focusGroup(),
            verticalAlignment = Alignment.CenterVertically) {
            cells.forEach { cell ->
                val shape = RoundedCornerShape(s.radius)
                val dot = @Composable { if (cell.error) Box(Modifier.size(9.dp).background(c.err, CircleShape)) }
                Box(Modifier.weight(1f).padding(horizontal = 4.dp, vertical = 10.dp).flowFocus(shape)
                    .clickable(role = Role.Button, onClickLabel = cell.name, onClick = cell.onClick)
                    .heightIn(min = s.dock - 20.dp)
                    .semantics(mergeDescendants = true) { contentDescription = "${cell.name}: ${cell.value}" },
                    contentAlignment = if (full) Alignment.CenterStart else Alignment.Center) {
                    if (full) {
                        DockCellBody(cell.icon, cell.name, cell.value, cell.error, Modifier.padding(horizontal = 20.dp * (s.icon / 28.dp)))
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box {
                                Icon(painterResource(cell.icon), null, Modifier.size(s.icon * 1.07f), tint = if (cell.error) c.err else c.dim)
                                if (cell.error) Box(Modifier.align(Alignment.TopEnd)) { dot() }
                            }
                            if (!car) Text(cell.name, style = flowText(s.label * 0.86f), color = c.fg, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}
