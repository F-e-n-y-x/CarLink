package com.carlink.app.ui.home

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.carlink.app.R
import com.carlink.app.ui.Route
import com.carlink.app.ui.components.engineName
import com.carlink.app.ui.components.isolate
import com.carlink.app.ui.flow.ButtonStyle
import com.carlink.app.ui.flow.FlowButton
import com.carlink.app.ui.flow.Hairline
import com.carlink.app.ui.flow.flowColors
import com.carlink.app.ui.flow.flowFocus
import com.carlink.app.ui.flow.flowSizes
import com.carlink.app.ui.flow.flowText
import com.carlink.app.ui.flow.flowTitle
import com.carlink.app.ui.premium.GlassButton
import com.carlink.app.ui.premium.IonButton
import com.carlink.app.ui.settings.ChoiceSheet
import com.carlink.app.ui.settings.Preset
import com.carlink.app.ui.settings.connectionMethodLabel
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.BluetoothAvailability
import com.carlink.core.detect.PairedPhone
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.UsbChargingCurrent

/*
 * Home after a failed connection: one line says what happened, one short sentence what to do, the most likely fix is
 * the blue button with Back beside it, and the panel lists the other things to try, with the report as its last, quiet row.
 */

@Composable
internal fun failureActionsFor(ui: HomeUi): List<FailureAction> {
    val link = ui.home.link
    return failureActions(FailureFacts(
        problem = link.problem,
        path = link.path ?: ui.network?.path,
        transport = link.transport,
        wifiDirectHere = wifiDirectHere(),
        directBlocked = wifiDirectCrashesStereo(),
        directOnce = ui.directOnce,
        tried = link.tried,
        canRepair = failedPhone(ui) != null && offersRepair(link),
        otherWifiKnown = wifiMismatch(ui.network) != null,
        passwordUnsure = ui.network?.passwordUnsure == true,
        likelyKind = link.likelyKind,
        bluetoothFailures = link.bluetoothFailures,
        overModule = ui.failedOverModule,
        lessCharging = suggestsLessCharging(link),
        lightPicture = ui.lightPicture,
        carLinkApp = ui.carLinkApp,
        canGoWireless = wirelessPhones(ui).isNotEmpty(),
    ))
}

/** After a failure on the cable: the paired phones its engine could reach wirelessly here; the failed one alone when it is known. */
internal fun wirelessPhones(ui: HomeUi): List<PairedPhone> {
    val link = ui.home.link
    val engine = link.engine ?: return emptyList()
    if (link.transport != Transport.USB || ui.wirelessUnavailable(engine)) return emptyList()
    if (ui.home.bluetooth != BluetoothAvailability.READY && !ui.bluetoothViaModule) return emptyList()
    val phones = ui.home.phones.filter { it.kind.engine == engine }
    return phones.filter { it.name == link.phoneName }.takeIf { it.size == 1 } ?: phones
}

/** A fix in words: the button or row, the row's quiet second line, and what a tap does. */
internal class FailureFix(val text: String, val sub: String?, @param:DrawableRes val icon: Int, val onClick: () -> Unit)

@Composable
internal fun failureFix(action: FailureAction, ui: HomeUi, actions: HomeActions, local: HomeLocal): FailureFix? {
    val link = ui.home.link
    val problem = link.problem
    val context = LocalContext.current
    val savedType = ui.network?.method?.let { connectionMethodLabel(it) }
    @Composable fun fix(@StringRes text: Int, @DrawableRes icon: Int, @StringRes sub: Int? = null, onClick: () -> Unit) =
        FailureFix(stringResource(text), sub?.let { stringResource(it) }, icon, onClick)
    return when (action) {
        FailureAction.ONE_TAP_FIX -> oneTapFix(problem)?.let { (label, icon) -> fix(label, icon) { problem?.let(actions::fix) } }
        FailureAction.RETRY -> fix(if (ui.directOnce) R.string.carlink_diag_p2p_try_again else R.string.carlink_home_try_again,
            if (ui.directOnce) R.drawable.carlink_ic_p2p else R.drawable.carlink_ic_refresh,
            R.string.carlink_home_fix_replug_sub.takeIf { suggestsLessCharging(link) },
            if (ui.directOnce) actions::connectDirectOnce else actions::retry)
        FailureAction.DIRECT_ONCE -> FailureFix(stringResource(R.string.carlink_home_fix_direct_once),
            savedType?.let { stringResource(R.string.carlink_home_fix_direct_once_sub, it) }, R.drawable.carlink_ic_p2p, actions::connectDirectOnce)
        FailureAction.TRY_DIRECT_AGAIN -> fix(R.string.carlink_diag_p2p_try_again, R.drawable.carlink_ic_p2p, R.string.carlink_home_fix_direct_blocked_sub) {
            com.carlink.core.connection.WifiDirectCrashGuard.tryAgain(context)
            actions.connectDirectOnce()
        }
        FailureAction.USUAL_WAY -> savedType?.let {
            FailureFix(stringResource(R.string.carlink_home_fix_usual_way, it), null, R.drawable.carlink_ic_refresh, actions::retryUsualWay) }
        FailureAction.ENTER_WIFI -> fix(if (needsWifiDetails(problem) || passwordMayBeMissing(problem, link.path, ui.network?.passwordUnsure == true))
            R.string.carlink_home_same_wifi_enter else R.string.carlink_home_fix_check_password, R.drawable.carlink_ic_lock, onClick = local.wifiPassword)
        // The dialog opens with this network's name filled in (HomeContent); the driver types its password.
        FailureAction.USE_CURRENT_WIFI -> wifiMismatch(ui.network)?.let { (joined, _) ->
            FailureFix(stringResource(R.string.carlink_home_use_wifi_instead, isolate(joined)), null, R.drawable.carlink_ic_wifi, local.wifiPassword) }
        // Coming back from any of these screens tries again by itself (rememberProblemFix).
        FailureAction.WIFI_SETTINGS -> fix(R.string.carlink_home_fix_open_wifi, R.drawable.carlink_ic_wifi) { actions.fix(LinkProblem.CAR_WIFI_SETUP_FAILED) }
        FailureAction.FREE_WIFI_DIRECT -> fix(R.string.carlink_home_fix_free_direct, R.drawable.carlink_ic_p2p, onClick = actions::freeWifiDirect)
        FailureAction.CAR_LINK_APP -> fix(if (ui.freezingCarLink) R.string.carlink_home_fix_freezing_car_link else R.string.carlink_home_fix_freeze_car_link,
            R.drawable.carlink_ic_apps, onClick = actions::freezeCarLink)
        FailureAction.AA_SETTINGS -> fix(R.string.carlink_home_open_aa_settings, R.drawable.carlink_ic_settings) { problem?.let(actions::fix) }
        FailureAction.APP_PAGE -> fix(R.string.carlink_home_fix_app_page, R.drawable.carlink_ic_settings, R.string.carlink_home_fix_app_page_sub,
            actions::openAppPage)
        FailureAction.SERVER_STEPS -> fix(R.string.carlink_home_fix_steps, R.drawable.carlink_ic_help, onClick = local.serverSteps)
        FailureAction.PAIR -> fix(R.string.carlink_home_pair_action, R.drawable.carlink_ic_bluetooth, onClick = actions::pairPhone)
        FailureAction.BLUETOOTH_SETTINGS -> fix(R.string.carlink_home_open_bluetooth_settings, R.drawable.carlink_ic_bluetooth,
            onClick = actions::openBluetoothSettings)
        // Home's Bluetooth chip sheet; the pick re-checks the failed or blocked start (CarLinkViewModel.setUseAndroidBluetooth).
        FailureAction.SCREEN_BLUETOOTH -> fix(R.string.carlink_home_use_screen_bt, R.drawable.carlink_ic_tablet_android,
            R.string.carlink_home_fix_screen_bt_sub, actions::chooseBluetooth)
        FailureAction.REPAIR -> fix(R.string.carlink_repair_action, R.drawable.carlink_ic_bluetooth_searching, R.string.carlink_home_fix_repair_sub, local.repair)
        FailureAction.USE_OTHER_TYPE -> attemptPhone(link, ui.home.phones)?.let { phone ->
            otherKind(link)?.let { kind -> FailureFix(useEngineLabel(kind), null, R.drawable.carlink_ic_smartphone) { actions.connectAs(phone, kind) } } }
        FailureAction.CHOOSE_TYPE -> FailureFix(stringResource(R.string.carlink_home_wrong_type), link.engine?.let {
            stringResource(R.string.carlink_home_fix_type_sub, kindName(if (it == Engine.CARPLAY) PhoneKind.IPHONE else PhoneKind.ANDROID)) },
            R.drawable.carlink_ic_smartphone, local.chooseType)
        FailureAction.CABLE_HELP -> if (link.transport == Transport.USB)
            fix(R.string.carlink_home_fix_cable_tips, R.drawable.carlink_ic_usb, R.string.carlink_home_fix_cable_tips_sub, local.cableHelp)
        else FailureFix(stringResource(R.string.carlink_home_fix_cable), (link.likelyKind?.engine ?: link.engine)?.let { stringResource(R.string.carlink_home_fix_cable_sub, engineName(it)) },
            R.drawable.carlink_ic_usb, local.cableHelp)
        FailureAction.GO_WIRELESS -> {
            val phones = wirelessPhones(ui)
            fix(R.string.carlink_home_fix_wireless, R.drawable.carlink_ic_bluetooth, R.string.carlink_home_fix_wireless_sub) {
                phones.singleOrNull()?.let(actions::connect) ?: actions.openPhones()
            }
        }
        FailureAction.LESS_CHARGING -> fix(R.string.carlink_home_fix_charging, R.drawable.carlink_ic_battery_charging_full,
            onClick = local.charging)
        FailureAction.LIGHT_PICTURE -> fix(R.string.carlink_home_fix_light_picture, R.drawable.carlink_ic_display_settings, onClick = actions::useLightPicture)
        FailureAction.PICTURE_SETTINGS -> fix(R.string.carlink_home_fix_picture_settings, R.drawable.carlink_ic_tune, onClick = actions::openPictureSettings)
        FailureAction.OTHER_PHONE -> fix(R.string.carlink_home_another_phone, R.drawable.carlink_ic_devices, onClick = actions::openPhones)
        FailureAction.DIAGNOSTICS -> fix(R.string.carlink_home_diagnostics, R.drawable.carlink_ic_monitor_heart) { actions.navigate(Route.DIAGNOSTICS) }
    }
}

/** The failure in words, its most likely fix and Back, on one row so the connection line below stays in view. */
@Composable
internal fun FailureHero(ui: HomeUi, actions: HomeActions, local: HomeLocal, primary: FocusRequester, modifier: Modifier, top: Dp, tight: Boolean) {
    val c = flowColors
    val s = flowSizes
    val (title, body) = heroCopy(HomeMode.FAILED, ui)
    Column(modifier.fillMaxWidth().padding(top = top)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(c.err, CircleShape))
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.carlink_home_eyebrow_problem), style = flowText(s.label), color = c.dim)
        }
        Spacer(Modifier.height(s.gap * 0.7f))
        Text(title, style = flowTitle(s.title * (if (tight) 0.65f else 0.8f)).copy(lineBreak = LineBreak.Heading), color = c.fg,
            modifier = Modifier.semantics { heading(); liveRegion = LiveRegionMode.Polite })
        Spacer(Modifier.height(s.gap * 0.7f))
        Text(body, Modifier.widthIn(max = s.panelWidth * 1.45f), style = flowText(s.body, line = 1.4f).copy(lineBreak = LineBreak.Paragraph), color = c.dim)
        Spacer(Modifier.height(if (tight) s.gap else s.gap * 1.4f))
        Row(Modifier.focusGroup(), horizontalArrangement = Arrangement.spacedBy(s.gap)) {
            failureActionsFor(ui).firstNotNullOfOrNull { failureFix(it, ui, actions, local) }?.let {
                FlowButton(it.text, ButtonStyle.SOLID, it.onClick, Modifier.weight(1f, fill = false).focusRequester(primary)) }
            FlowButton(stringResource(R.string.carlink_home_back), ButtonStyle.GHOST, actions::dismissFailure, Modifier.heightIn(min = s.button), compact = true)
        }
    }
}

/** The panel beside a failure: the other things to try, and the report, which stays at the panel's foot when they scroll. */
@Composable
internal fun ColumnScope.FailurePanel(ui: HomeUi, actions: HomeActions, local: HomeLocal, scroll: Boolean) {
    val s = flowSizes
    val ways = failureActionsFor(ui).mapNotNull { failureFix(it, ui, actions, local) }.drop(1)
    Column(if (scroll) Modifier.weight(1f).verticalScroll(rememberScrollState()) else Modifier) {
        PanelHeader(stringResource(R.string.carlink_home_failure_ways))
        ways.forEachIndexed { i, way -> PanelRow(way.icon, way.text, way.sub, way.onClick, first = i == 0) }
        if (!scroll) Spacer(Modifier.height(s.gap * 0.5f))
    }
    Hairline()
    ReportRow(local.report)
}

/** Quieter than the ways above it: smaller words, no second line. It opens the report's QR code at full size. */
@Composable
private fun ReportRow(onClick: () -> Unit) {
    val c = flowColors
    val s = flowSizes
    Row(Modifier.fillMaxWidth().heightIn(min = CarLinkTokens.dimens.minTouch).flowFocus(RoundedCornerShape(s.radius))
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.carlink_ic_bug_report), null, Modifier.size(s.icon), tint = c.dim)
        Spacer(Modifier.width(18.dp * (s.icon / 28.dp)))
        Text(stringResource(R.string.carlink_home_report_title), Modifier.weight(1f), style = flowText(s.label), color = c.dim)
        Icon(painterResource(R.drawable.carlink_ic_chevron_right), null, Modifier.size(s.icon * 0.93f), tint = c.faint)
    }
}

/** iPhone charging over USB, right on the failure; a pick is saved and connects again. */
@Composable
internal fun ChargingSheet(onPick: (UsbChargingCurrent) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    ChoiceSheet(
        stringResource(com.carlink.core.R.string.carlink_engine_cp_usb_charging), stringResource(R.string.carlink_home_charging_body), nextConnection = false,
        options = listOf(
            Preset(UsbChargingCurrent.NORMAL, stringResource(com.carlink.core.R.string.carlink_engine_option_normal)),
            Preset(UsbChargingCurrent.REDUCED, stringResource(com.carlink.core.R.string.carlink_engine_option_reduced_1_5_a)),
            Preset(UsbChargingCurrent.LOW, stringResource(com.carlink.core.R.string.carlink_engine_option_low_0_5_a)),
        ),
        selected = AirPlayPersistence.loadUsbChargingCurrent(context), onSelect = onPick, onDismiss = onDismiss,
    )
}

/** How to start (or restart) Android Auto's head unit server. Stuck, [onAppInfo] opens Android Auto's page with Force stop (#221). */
@Composable
internal fun ServerStepsDialog(stuck: Boolean, onAppInfo: () -> Unit, onDismiss: () -> Unit) = com.carlink.app.ui.flow.FlowMaterial {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (stuck) R.string.carlink_home_error_hu_server_stuck_title else R.string.carlink_home_error_hu_server_title)) },
        text = {
            Text(stringResource(if (stuck) R.string.carlink_home_server_steps_stuck else R.string.carlink_home_server_steps),
                Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodyLarge)
        },
        confirmButton = { IonButton(stringResource(R.string.carlink_home_cable_ok), onDismiss) },
        dismissButton = if (stuck) ({ GlassButton(stringResource(R.string.carlink_home_server_app_info), onAppInfo) }) else null,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
    )
}

/** An FYT stereo's own Car Link app, which reads the Bluetooth module's port while it is enabled and not force-stopped. */
internal const val CAR_LINK_APP = "com.syu.carlink"

internal fun carLinkAppEnabled(context: android.content.Context): Boolean =
    com.andrerinas.openheadunit.connection.blink.StockCarLink.state(context.packageManager) ==
        com.andrerinas.openheadunit.connection.blink.StockCarLink.State.ENABLED
