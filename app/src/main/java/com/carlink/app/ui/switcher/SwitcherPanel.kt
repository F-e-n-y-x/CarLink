package com.carlink.app.ui.switcher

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
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.carlink.app.R
import com.carlink.app.switcher.SafeInsets
import com.carlink.app.switcher.Spot
import com.carlink.app.switcher.panelSpot
import com.carlink.app.ui.components.engineName
import com.carlink.app.ui.components.isolate
import com.carlink.app.ui.components.phoneIcon
import com.carlink.app.ui.components.rememberElapsedMillis
import com.carlink.app.ui.flow.ButtonStyle
import com.carlink.app.ui.flow.FlowButton
import com.carlink.app.ui.flow.FlowMaterial
import com.carlink.app.ui.flow.FlowSegmented
import com.carlink.app.ui.flow.Hairline
import com.carlink.app.ui.flow.flowColors
import com.carlink.app.ui.flow.flowFocus
import com.carlink.app.ui.flow.flowSizes
import com.carlink.app.ui.flow.flowText
import com.carlink.app.ui.flow.flowTitle
import com.carlink.app.ui.home.DockCellBody
import com.carlink.app.ui.home.KvRow
import com.carlink.app.ui.home.NoticeBox
import com.carlink.app.ui.home.PanelHeader
import com.carlink.app.ui.home.PanelRow
import com.carlink.app.ui.home.StepRows
import com.carlink.app.ui.home.SwitchMini
import com.carlink.app.ui.home.failureCopy
import com.carlink.app.ui.home.noticeIcon
import com.carlink.app.ui.home.noticeText
import com.carlink.app.ui.home.pathLabel
import com.carlink.app.ui.settings.interfaceSizeLabel
import com.carlink.app.ui.theme.LocalLiteRendering
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.PairedPhone
import com.carlink.core.settings.InterfaceSize
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/*
 * The floating switcher's panel, built from Home's own Flow Pro parts (ui/home/HomeFlowUi.kt): the
 * "This connection" panel, the Switch phone row, Home's dock cells in small and its live steps.
 * One level and no scrolling, except the Picture size page and the phone list (board:
 * /DATA/carlink-ui-floating-button-concept.png). SwitcherController puts it in an overlay window.
 */

/** The panel's pages: the main one, the phone list (several other phones), Picture size, and the in-place confirmations. */
enum class SwitcherPage { MAIN, PHONES, SIZE, CONFIRM_SWITCH, CONFIRM_DISCONNECT }

/** Everything the panel shows; built by SwitcherController, faked by the gallery. */
@Immutable
data class SwitcherUi(
    /** The session as Home sees it ([com.carlink.core.connection.toLinkState]): stage, engine, phone, steps, notice, problem. */
    val link: LinkState,
    /** elapsedRealtime when the picture came; null before. */
    val connectedSince: Long? = null,
    /** The session had its picture before and is getting it back (a reconnect, not a first start). */
    val reconnecting: Boolean = false,
    /** Paired phones of a known kind other than the one projecting. */
    val otherPhones: List<PairedPhone> = emptyList(),
    /** UI only: the kinds of phone plugged in by USB, for "USB cable" under a phone. */
    val usbKinds: Set<PhoneKind> = emptySet(),
    val interfaceSize: InterfaceSize = InterfaceSize.MEDIUM,
    /** Sizes that would show larger right now; null = all (Android Auto upright on a tablet stops at Medium). */
    val sizesThatGrow: List<InterfaceSize>? = null,
    /** The picture's size as a percent (100 % = Small): Smaller and Larger step from it. */
    val sizePercent: Int = 100,
    val sizeRange: IntRange = 50..200,
    /** A size was saved that the running session could not take live: the size page offers to reconnect. */
    val sizePending: Boolean = false,
    /** The screen dimmer's step (0 = off), an index into switcher/ScreenDimmer.ALPHAS. */
    val dimmer: Int = 0,
    /** The playing stream's volume in percent (switcher/SoundAndLight); null hides the Volume bar. */
    val volume: Int? = null,
    /** The playing stream is muted (the bar shows Muted; its speaker icon unmutes). */
    val volumeMuted: Boolean = false,
    /** A call holds the audio: the Volume bar sets the call's volume. */
    val callVolume: Boolean = false,
    /** The system brightness in percent; null until "Modify system settings" is granted (the bar then asks for it). */
    val brightness: Int? = null,
    /** Settings › Sound's "Sound plays": true = through the car's Bluetooth, false = through CarLink. */
    val soundThroughCarBluetooth: Boolean = false,
    /** "Sound plays" differs from what the running session started with: it applies at the next connection. */
    val soundPending: Boolean = false,
    val page: SwitcherPage = SwitcherPage.MAIN,
    /** The phone [SwitcherPage.CONFIRM_SWITCH] asks about. */
    val confirmPhone: PairedPhone? = null,
    /** Opened from the steering wheel: the first row takes the focus. */
    val wheel: Boolean = false,
)

/** What the panel can do; SwitcherController implements it. */
interface SwitcherActions {
    fun showPage(page: SwitcherPage) {}
    fun askSwitch(phone: PairedPhone) {}
    fun switchTo(phone: PairedPhone) {}
    fun setDimmer(level: Int) {}
    /** Sets the playing stream's volume to [percent]. */
    fun setVolume(percent: Int) {}
    /** Mutes or unmutes the playing stream. */
    fun toggleMute() {}
    /** Sets the system brightness to [percent]. */
    fun setBrightness(percent: Int) {}
    /** Opens Android's "Modify system settings" for CarLink, which brightness needs once. */
    fun allowBrightness() {}
    /** Saves Settings › Sound's "Sound plays" (true = the car's Bluetooth); the engines read it when a session starts. */
    fun setSoundThroughCarBluetooth(on: Boolean) {}
    /** Reconnects so a "Sound plays" choice the running session started without is used. */
    fun reconnectForSound() {}
    fun setInterfaceSize(size: InterfaceSize) {}
    /** Smaller / Larger: [percent] (100 % = Small) as Settings' Custom size, applied live where the session can. */
    fun setSizePercent(percent: Int) {}
    /** Reconnects so a saved size the session could not take live is used. */
    fun reconnectForSize() {}
    fun openStereoLauncher() {}
    fun openHome() {}
    fun retry() {}
    fun disconnect() {}
}

/** The button's one dot: connected, a question waiting (switch prompt), reconnecting, or stopped. */
enum class SwitcherStatus { OK, LIVE, WARN, ERR }

/** What the main page shows for the session. */
enum class SwitcherBody { SESSION, STEPS, PROBLEM }

/** The Switch phone row: none (no other phone), the one other phone with Switch, or a row that opens the list. */
enum class SwitchRow { NONE, ONE, LIST }

data class SwitcherContent(val status: SwitcherStatus, val body: SwitcherBody, val switchRow: SwitchRow)

/** The panel's and the button's content for [link]. Pure, so every state is unit-tested. */
fun switcherContent(link: LinkState, otherPhones: Int, prompting: Boolean = false): SwitcherContent {
    val body = when (link.stage) {
        LinkStage.CONNECTED -> SwitcherBody.SESSION
        LinkStage.FAILED -> SwitcherBody.PROBLEM
        else -> SwitcherBody.STEPS
    }
    val status = when {
        prompting -> SwitcherStatus.LIVE
        body == SwitcherBody.SESSION -> SwitcherStatus.OK
        body == SwitcherBody.PROBLEM -> SwitcherStatus.ERR
        else -> SwitcherStatus.WARN
    }
    // Only beside a running picture: while it reconnects or stopped, the steps and the problem need the room.
    val row = when {
        body != SwitcherBody.SESSION || otherPhones == 0 -> SwitchRow.NONE
        otherPhones == 1 -> SwitchRow.ONE
        else -> SwitchRow.LIST
    }
    return SwitcherContent(status, body, row)
}

/** The panel's width: Home's panel, a little wider for the size page's four sizes in one row. */
@Composable
internal fun switcherPanelWidth(page: SwitcherPage): Dp = flowSizes.panelWidth * (if (page == SwitcherPage.SIZE) 1.16f else 1.04f)

/** The card itself: Home's panel surface (hairline, a soft shadow unless lite) holding [ui]'s page. */
@Composable
fun SwitcherPanel(ui: SwitcherUi, actions: SwitcherActions, modifier: Modifier = Modifier) {
    FlowMaterial {
        val content = switcherContent(ui.link, ui.otherPhones.size)
        SwitcherCard(modifier.width(switcherPanelWidth(ui.page))) {
            InitialFocus(ui.wheel, ui.page)
            when (ui.page) {
                SwitcherPage.MAIN -> when (content.body) {
                    SwitcherBody.SESSION -> SessionPage(ui, content, actions)
                    SwitcherBody.STEPS -> StepsPage(ui, actions)
                    SwitcherBody.PROBLEM -> ProblemPage(ui, actions)
                }
                SwitcherPage.PHONES -> PhonesPage(ui, actions)
                SwitcherPage.SIZE -> SizePage(ui, actions)
                SwitcherPage.CONFIRM_SWITCH -> ui.confirmPhone?.let { phone ->
                    val current = ui.link.engine?.let { engineName(it) }.orEmpty()
                    val next = phone.kind.engine?.let { engineName(it) }.orEmpty()
                    Ask(null, stringResource(R.string.carlink_home_switch_title, isolate(phone.name)),
                        stringResource(R.string.carlink_switcher_switch_body, current, next, isolate(phone.name)))
                    Buttons(stringResource(R.string.carlink_home_switch_action) to { actions.switchTo(phone) },
                        stringResource(R.string.carlink_home_cancel) to { actions.showPage(SwitcherPage.MAIN) })
                }
                SwitcherPage.CONFIRM_DISCONNECT -> {
                    Ask(null, stringResource(R.string.carlink_switcher_disconnect_title,
                        ui.link.phoneName?.let(::isolate) ?: ui.link.engine?.let { engineName(it) }.orEmpty()),
                        stringResource(R.string.carlink_switcher_disconnect_body))
                    // Cancel takes the wheel's focus: ending the drive's navigation is never one press away.
                    Buttons(stringResource(R.string.carlink_home_disconnect) to actions::disconnect,
                        stringResource(R.string.carlink_home_cancel) to { actions.showPage(SwitcherPage.MAIN) }, focusSecond = true)
                }
            }
        }
    }
}

/**
 * The open panel in its full-screen, fully transparent window: the card beside the button at
 * [anchor] (placed by [panelSpot], the same rule the gallery uses), and everywhere else a catcher
 * whose tap only closes the panel, so it never also presses the phone's picture. No dimming.
 */
@Composable
fun SwitcherOverlay(ui: SwitcherUi, actions: SwitcherActions, anchor: Spot, buttonPx: Int, insets: SafeInsets, onOutside: () -> Unit) {
    val noRipple = remember { MutableInteractionSource() }
    Layout(
        content = {
            // Taps on the card's own surface stay on the card.
            SwitcherPanel(ui, actions, Modifier.pointerInput(Unit) { detectTapGestures {} })
        },
        modifier = Modifier.fillMaxSize().clickable(noRipple, indication = null, onClick = onOutside),
    ) { measurables, constraints ->
        val gap = 16.dp.roundToPx()
        val card = measurables.first().measure(Constraints(maxWidth = (constraints.maxWidth - 2 * gap).coerceAtLeast(0),
            maxHeight = (constraints.maxHeight - insets.top - insets.bottom - 2 * gap).coerceAtLeast(0)))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val spot = panelSpot(anchor, buttonPx, card.width, card.height, constraints.maxWidth, constraints.maxHeight, insets, gap)
            card.place(spot.x, spot.y)
        }
    }
}

/** The card's surface. [content] that does not fit (a short phone in landscape) scrolls rather than being cut. */
@Composable
internal fun SwitcherCard(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = flowColors
    val s = flowSizes
    val shape = RoundedCornerShape(s.panelRadius)
    Column(
        modifier
            .then(if (LocalLiteRendering.current) Modifier else Modifier.shadow(18.dp, shape, clip = false, ambientColor = Color.Black,
                spotColor = Color.Black))
            .background(c.panel, shape).border(1.dp, c.line, shape)
            .focusGroup()
            .verticalScroll(rememberScrollState())
            .padding(start = s.gap * 1.1f, end = s.gap * 1.1f, top = s.gap * 1.1f, bottom = s.gap * 0.9f),
        content = content,
    )
}

/**
 * Opened from the wheel (or after a page change made with it): the page's first stop takes the
 * focus, so the knob starts at the top. A touch-opened panel shows no ring.
 */
@Composable
private fun InitialFocus(wheel: Boolean, page: SwitcherPage) {
    val focus = LocalFocusManager.current
    LaunchedEffect(wheel, page) {
        if (!wheel) return@LaunchedEffect
        // One frame for the page to be placed.
        delay(16)
        focus.clearFocus()
        focus.moveFocus(FocusDirection.Next)
    }
}

// --- Main page: the session ------------------------------------------------------------------

@Composable
private fun ColumnScope.SessionPage(ui: SwitcherUi, content: SwitcherContent, actions: SwitcherActions) {
    val s = flowSizes
    val link = ui.link
    val elapsed by rememberElapsedMillis(ui.connectedSince)
    val minutes = (elapsed / 60_000).toInt()
    PanelHeader(stringResource(R.string.carlink_home_connection_title),
        ui.connectedSince?.let { pluralStringResource(R.plurals.carlink_home_connection_minutes, minutes, minutes) })
    KvRow(R.string.carlink_home_kv_phone, link.phoneName?.let(::isolate) ?: "", first = true)
    KvRow(R.string.carlink_home_kv_running, link.engine?.let { engineName(it) } ?: "")
    sessionPath(link)?.let { KvRow(R.string.carlink_home_kv_path, it) }
    when (content.switchRow) {
        SwitchRow.NONE -> Unit
        SwitchRow.ONE -> {
            val phone = ui.otherPhones.first()
            Text(stringResource(R.string.carlink_home_switch_phone_heading), style = flowText(s.label), color = flowColors.dim,
                modifier = Modifier.padding(start = 8.dp, top = s.gap * 0.6f, bottom = 2.dp))
            PanelRow(phoneIcon(phone.kind), isolate(phone.name), phoneSub(phone, ui), { actions.askSwitch(phone) }, first = true) {
                SwitchMini()
            }
        }
        SwitchRow.LIST -> PanelRow(R.drawable.carlink_ic_sync, stringResource(R.string.carlink_home_switch_phone_heading),
            pluralStringResource(R.plurals.carlink_switcher_phones, ui.otherPhones.size, ui.otherPhones.size),
            { actions.showPage(SwitcherPage.PHONES) })
    }
    Spacer(Modifier.height(s.gap * 0.5f))
    Hairline()
    Spacer(Modifier.height(s.gap * 0.6f))
    MiniDock(ui, actions)
    Spacer(Modifier.height(s.gap * 0.6f))
    FlowButton(stringResource(R.string.carlink_home_disconnect), ButtonStyle.GHOST, { actions.showPage(SwitcherPage.CONFIRM_DISCONNECT) },
        Modifier.fillMaxWidth(), compact = true)
}

/** "USB cable", "Wi-Fi Direct"…: the running session's own path. */
@Composable
private fun sessionPath(link: LinkState): String? = when (link.transport) {
    Transport.USB -> stringResource(R.string.carlink_transport_usb_cable)
    Transport.WIRELESS -> pathLabel(link.path)
    null -> null
}

/** "Android · USB cable" when that kind is plugged in, else "Android · Wireless". */
@Composable
private fun phoneSub(phone: PairedPhone, ui: SwitcherUi): String {
    val kind = stringResource(if (phone.kind == PhoneKind.IPHONE) R.string.carlink_home_kind_iphone else R.string.carlink_home_kind_android_short)
    // A wired session's own phone is the plugged-in one of its kind.
    val own = if (ui.link.transport == Transport.USB) (if (ui.link.engine == Engine.CARPLAY) PhoneKind.IPHONE else PhoneKind.ANDROID) else null
    val plugged = phone.kind in ui.usbKinds && phone.kind != own
    return "$kind · ${stringResource(if (plugged) R.string.carlink_transport_usb_cable else R.string.carlink_transport_wireless)}"
}

/**
 * The levels and Home's dock cells: Volume and Brightness as two level bars (#161), Settings › Sound's
 * "Sound plays", then two by two Dimmer (its levels inline), Picture size, the stereo's apps, and CarLink.
 */
@Composable
private fun MiniDock(ui: SwitcherUi, actions: SwitcherActions) {
    val s = flowSizes
    val gap = 8.dp
    Column(verticalArrangement = Arrangement.spacedBy(gap)) {
        ui.volume?.let { volume ->
            val shown = if (ui.volumeMuted) 0 else volume
            LevelBar(R.drawable.carlink_ic_volume_up,
                stringResource(if (ui.callVolume) R.string.carlink_switcher_call_volume else R.string.carlink_switcher_volume),
                shown, if (shown == 0) stringResource(R.string.carlink_switcher_volume_muted) else null, actions::setVolume,
                onIcon = actions::toggleMute,
                iconLabel = stringResource(if (ui.volumeMuted) R.string.carlink_switcher_unmute else R.string.carlink_switcher_mute))
        }
        val brightness = ui.brightness
        if (brightness != null) {
            LevelBar(R.drawable.carlink_ic_brightness_medium, stringResource(R.string.carlink_switcher_brightness), brightness, null,
                actions::setBrightness)
        } else if (ui.volume != null) {
            // Brightness needs "Modify system settings" once: the same bar, empty, asks for it instead of failing silently.
            LevelBar(R.drawable.carlink_ic_brightness_medium, stringResource(R.string.carlink_switcher_brightness), null,
                stringResource(R.string.carlink_switcher_brightness_allow), onSet = null, onTap = actions::allowBrightness)
        }
        if (ui.volume != null) SoundPlays(ui, actions)
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Tile(Modifier.weight(1f)) {
                Column(Modifier.padding(horizontal = 6.dp, vertical = 8.dp)) {
                    DockCellBody(R.drawable.carlink_ic_light_mode, stringResource(R.string.carlink_switcher_dimmer), null, false,
                        Modifier.padding(horizontal = 8.dp))
                    Spacer(Modifier.height(6.dp))
                    // Tall enough for one line of the label at the stereo's font scale plus the option's 6 dp padding (#130).
                    val option = maxOf(s.button * 0.5f, with(LocalDensity.current) { flowText(s.label).lineHeight.toDp() } + 12.dp)
                    FlowSegmented((0..3).map { it to if (it == 0) stringResource(R.string.carlink_switcher_dimmer_off) else "$it" },
                        // A fixed height: the row asks its cells for their intrinsic height, which a BoxWithConstraints cannot give.
                        ui.dimmer, actions::setDimmer, Modifier.height(option + 8.dp), wrapBelow = 0.dp, optionHeight = option)
                }
            }
            Tile(Modifier.weight(1f), { actions.showPage(SwitcherPage.SIZE) }) {
                DockCellBody(R.drawable.carlink_ic_aspect_ratio, stringResource(R.string.carlink_switcher_picture_size),
                    sizeValue(ui), false, Modifier.padding(horizontal = 14.dp))
            }
        }
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Tile(Modifier.weight(1f), actions::openStereoLauncher) {
                DockCellBody(R.drawable.carlink_ic_apps, stringResource(R.string.carlink_switcher_stereo_apps),
                    stringResource(R.string.carlink_switcher_stereo_apps_value), false, Modifier.padding(horizontal = 14.dp))
            }
            Tile(Modifier.weight(1f), actions::openHome) {
                DockCellBody(R.drawable.carlink_ic_home, stringResource(R.string.app_name),
                    stringResource(R.string.carlink_switcher_open), false, Modifier.padding(horizontal = 14.dp))
            }
        }
    }
}

/**
 * Settings › Sound's "Sound plays" (#161), the same choice and words: Through CarLink or the car's Bluetooth.
 * The engines read it when a session starts, so a change says so and offers the reconnect, as Picture size does.
 */
@Composable
private fun SoundPlays(ui: SwitcherUi, actions: SwitcherActions) {
    val c = flowColors
    val s = flowSizes
    Tile(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 6.dp, vertical = 8.dp)) {
            DockCellBody(R.drawable.carlink_ic_graphic_eq, stringResource(R.string.carlink_settings_sound), null, false,
                Modifier.padding(horizontal = 8.dp))
            Spacer(Modifier.height(6.dp))
            FlowSegmented(listOf(false to stringResource(R.string.carlink_settings_sound_carlink),
                true to stringResource(R.string.carlink_settings_sound_bluetooth_short)),
                ui.soundThroughCarBluetooth, { on -> if (on != ui.soundThroughCarBluetooth) actions.setSoundThroughCarBluetooth(on) },
                wrapBelow = 0.dp)
            if (ui.soundPending) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.carlink_settings_applies_next), style = flowText(s.label), color = c.warn,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
                    FlowButton(stringResource(R.string.carlink_switcher_sound_reconnect), ButtonStyle.GHOST, actions::reconnectForSound,
                        compact = true, sidePadding = 12.dp)
                }
            }
        }
    }
}

/** A dock cell on the panel's raised grey, at least a car touch target tall. */
@Composable
private fun Tile(modifier: Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val s = flowSizes
    val shape = RoundedCornerShape(s.radius)
    Box(
        modifier.fillMaxHeight().heightIn(min = s.kvRow * 1.25f)
            .then(if (onClick != null) Modifier.flowFocus(shape) else Modifier)
            .background(flowColors.hi, shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) { content() }
}

/**
 * A level bar (#161), the one look of Volume and Brightness: the icon, a row of level steps that light
 * up in the accent from the start edge, and the value. A tap or a drag along the steps sets the level.
 * With [onIcon] the icon is its own button (mute). With [onSet] null the steps stay dark and the whole
 * bar is one button ([onTap]) showing [valueText].
 */
@Composable
private fun LevelBar(@DrawableRes icon: Int, name: String, percent: Int?, valueText: String?, onSet: ((Int) -> Unit)?,
                     onIcon: (() -> Unit)? = null, iconLabel: String? = null, onTap: (() -> Unit)? = null) {
    val c = flowColors
    val s = flowSizes
    val height = s.kvRow * 1.1f
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // What the bar shows while a finger is on it, ahead of the system's answer.
    var level by remember(percent) { mutableIntStateOf(percent ?: 0) }
    val latestSet by rememberUpdatedState(onSet)
    fun set(value: Int) {
        val next = value.coerceIn(0, 100)
        if (next == level) return
        level = next
        latestSet?.invoke(next)
    }
    fun at(x: Float, width: Int): Int = if (width <= 0) level else (((if (rtl) width - x else x) / width) * 100).roundToInt()
    val text = valueText ?: stringResource(R.string.carlink_switcher_level_percent, level)
    Row(
        Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(s.radius)).background(c.hi)
            .then(if (onSet == null) Modifier.clickable(role = Role.Button, onClick = { onTap?.invoke() }) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(height).then(
                if (onIcon != null) Modifier.clickable(role = Role.Button, onClickLabel = iconLabel, onClick = onIcon) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), iconLabel ?: name, Modifier.size(s.icon), tint = if (onSet != null && level > 0) c.acc else c.dim)
        }
        val steps = if (onSet == null) Modifier else Modifier
            .pointerInput(rtl) { detectTapGestures { set(at(it.x, size.width)) } }
            .pointerInput(rtl) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    set(at(change.position.x, size.width))
                }
            }
            .semantics(mergeDescendants = true) {
                contentDescription = name
                stateDescription = text
                progressBarRangeInfo = ProgressBarRangeInfo(level.toFloat(), 0f..100f)
                setProgress { target -> set(target.roundToInt()); true }
            }
        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight().then(steps), contentAlignment = Alignment.CenterStart) {
            val count = (maxWidth / 12.dp).toInt().coerceIn(4, 20)
            val lit = if (onSet == null) 0 else (level / 100f * count).roundToInt()
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(count) { i ->
                    Box(
                        Modifier.weight(1f).height(height * 0.46f * (0.55f + 0.45f * (i + 1) / count))
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (i < lit) lerp(c.acc.copy(alpha = 0.75f), c.acc, i / count.toFloat()) else c.fg.copy(alpha = 0.12f)),
                    )
                }
            }
        }
        Text(text, style = flowText(s.value, FontWeight.Medium), color = if (onSet == null) c.accText else c.dim, maxLines = 1,
            textAlign = TextAlign.End, modifier = Modifier.widthIn(min = 72.dp).padding(start = 8.dp, end = 16.dp))
    }
}

@Composable
private fun sizeValue(ui: SwitcherUi): String =
    if (ui.interfaceSize == InterfaceSize.CUSTOM) stringResource(R.string.carlink_switcher_size_percent, ui.sizePercent)
    else interfaceSizeLabel(ui.interfaceSize)

// --- Main page: reconnecting and stopped -----------------------------------------------------

/** Home's live steps and its notice, with Cancel and Open CarLink. */
@Composable
private fun ColumnScope.StepsPage(ui: SwitcherUi, actions: SwitcherActions) {
    val s = flowSizes
    val link = ui.link
    val step = link.step.coerceIn(1, 4)
    PanelHeader(stringResource(if (ui.reconnecting) R.string.carlink_switcher_reconnecting else R.string.carlink_home_eyebrow_connecting),
        stringResource(R.string.carlink_switcher_step_of, step, 4))
    StepRows(link, notAnswering = link.stage == LinkStage.WAITING && link.detail == com.carlink.core.connection.DETAIL_PHONE_NOT_ANSWERING)
    noticeText(link)?.let { NoticeBox(it, noticeIcon(link), Modifier.padding(top = s.gap * 0.6f)) }
    Spacer(Modifier.height(s.gap * 0.6f))
    Buttons(stringResource(R.string.carlink_home_cancel) to actions::disconnect,
        stringResource(R.string.carlink_switcher_open_carlink) to actions::openHome, firstStyle = ButtonStyle.GHOST)
}

/** The picture stopped: Home's words for the problem, then Try again, Open CarLink and Disconnect. */
@Composable
private fun ColumnScope.ProblemPage(ui: SwitcherUi, actions: SwitcherActions) {
    val (title, body) = failureCopy(ui.link)
    Ask(stringResource(R.string.carlink_switcher_picture_stopped), title, body, error = true)
    Buttons(stringResource(R.string.carlink_home_try_again) to actions::retry,
        stringResource(R.string.carlink_switcher_open_carlink) to actions::openHome)
    Spacer(Modifier.height(10.dp))
    FlowButton(stringResource(R.string.carlink_home_disconnect), ButtonStyle.GHOST, actions::disconnect, Modifier.fillMaxWidth(), compact = true)
}

// --- Second level ------------------------------------------------------------------------------

@Composable
private fun BackHeader(title: String, onBack: () -> Unit) {
    val c = flowColors
    val s = flowSizes
    Row(Modifier.fillMaxWidth().padding(bottom = s.gap * 0.5f), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(s.button * 0.62f).flowFocus(CircleShape).clickable(role = Role.Button,
            onClickLabel = stringResource(R.string.carlink_switcher_back), onClick = onBack), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.carlink_ic_arrow_back), stringResource(R.string.carlink_switcher_back), Modifier.size(s.icon),
                tint = c.dim)
        }
        Spacer(Modifier.width(8.dp))
        Text(title, style = flowText(s.heading), color = c.fg, modifier = Modifier.weight(1f).semantics { heading() })
    }
}

/** Several other phones: one row each, Switch on the right. */
@Composable
private fun ColumnScope.PhonesPage(ui: SwitcherUi, actions: SwitcherActions) {
    BackHeader(stringResource(R.string.carlink_home_switch_phone_heading)) { actions.showPage(SwitcherPage.MAIN) }
    ui.otherPhones.forEachIndexed { i, phone ->
        PanelRow(phoneIcon(phone.kind), isolate(phone.name), phoneSub(phone, ui), { actions.askSwitch(phone) }, first = i == 0) {
            SwitchMini()
        }
    }
}

/** Picture size (#83): the presets, and Smaller / Larger in 5 % steps, applied to the live picture where the session can. */
@Composable
private fun ColumnScope.SizePage(ui: SwitcherUi, actions: SwitcherActions) {
    val c = flowColors
    val s = flowSizes
    BackHeader(stringResource(R.string.carlink_switcher_picture_size)) { actions.showPage(SwitcherPage.MAIN) }
    val presets = listOf(InterfaceSize.SMALL, InterfaceSize.MEDIUM, InterfaceSize.LARGE, InterfaceSize.EXTRA_LARGE)
    FlowSegmented(presets.map { it to interfaceSizeLabel(it) }, ui.interfaceSize.takeIf { it in presets },
        { size -> if (size != ui.interfaceSize) actions.setInterfaceSize(size) }, wrapBelow = 0.dp)
    // Held upright, Android Auto stops growing at about Medium (sizesThatGrow).
    val largest = ui.sizesThatGrow?.lastOrNull()?.takeIf { ui.sizesThatGrow.size < presets.size }
    Spacer(Modifier.height(s.gap))
    Row(verticalAlignment = Alignment.CenterVertically) {
        FlowButton(stringResource(R.string.carlink_switcher_smaller), ButtonStyle.GHOST,
            { actions.setSizePercent((ui.sizePercent - SIZE_STEP).coerceIn(ui.sizeRange)) }, Modifier.weight(1f), compact = true, sidePadding = 12.dp)
        Text(stringResource(R.string.carlink_switcher_size_percent, ui.sizePercent), style = flowTitle(s.heading * 1.33f),
            color = c.fg, textAlign = TextAlign.Center, maxLines = 1,
            modifier = Modifier.widthIn(min = s.button * 1.25f).padding(horizontal = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
        FlowButton(stringResource(R.string.carlink_switcher_larger), ButtonStyle.GHOST,
            { actions.setSizePercent((ui.sizePercent + SIZE_STEP).coerceIn(ui.sizeRange)) }, Modifier.weight(1f), compact = true, sidePadding = 12.dp)
    }
    Spacer(Modifier.height(s.gap * 0.8f))
    if (ui.sizePending) {
        Text(stringResource(R.string.carlink_switcher_size_pending), style = flowText(s.label, line = 1.4f), color = c.warn,
            modifier = Modifier.padding(horizontal = 6.dp).semantics { liveRegion = LiveRegionMode.Polite })
        Spacer(Modifier.height(s.gap * 0.6f))
        FlowButton(stringResource(R.string.carlink_switcher_size_reconnect), ButtonStyle.SOLID, actions::reconnectForSize,
            Modifier.fillMaxWidth(), compact = true)
    } else {
        Text(if (largest != null) stringResource(R.string.carlink_switcher_size_upright, interfaceSizeLabel(largest))
            else stringResource(R.string.carlink_switcher_size_hint, ui.link.engine?.let { engineName(it) }.orEmpty()),
            style = flowText(s.label, line = 1.4f), color = c.dim, modifier = Modifier.padding(horizontal = 6.dp))
    }
}

/** Smaller / Larger move the picture by this many percent. */
private const val SIZE_STEP = 5

// --- Shared pieces -----------------------------------------------------------------------------

/** A question or a short statement at the top of the card: an optional coloured kicker, the light title, the dim line. */
@Composable
private fun Ask(kick: String?, title: String, body: String, error: Boolean = false) {
    val c = flowColors
    val s = flowSizes
    Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = s.gap * 0.8f)
        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        if (kick != null) Text(kick, style = flowText(s.label, FontWeight.Medium), color = if (error) c.err else c.accText)
        Text(title, style = flowTitle(s.heading * 1.45f), color = c.fg, modifier = Modifier.padding(top = 6.dp).semantics { heading() })
        Text(body, style = flowText(s.value, line = 1.4f), color = c.dim, modifier = Modifier.padding(top = 10.dp))
    }
}

/** Two buttons side by side: the first solid unless both are quiet; the wheel's focus on the first (or the second). */
@Composable
private fun Buttons(first: Pair<String, () -> Unit>, second: Pair<String, () -> Unit>, focusSecond: Boolean = false,
                    firstStyle: ButtonStyle = ButtonStyle.SOLID) {
    val focus = remember { FocusRequester() }
    Row(Modifier.fillMaxWidth().focusGroup(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        FlowButton(first.first, firstStyle, first.second, Modifier.weight(1f).then(if (!focusSecond) Modifier.focusRequester(focus) else Modifier),
            compact = true, sidePadding = 12.dp)
        FlowButton(second.first, ButtonStyle.GHOST, second.second,
            Modifier.weight(1f).then(if (focusSecond) Modifier.focusRequester(focus) else Modifier), compact = true, sidePadding = 12.dp)
    }
}

// --- The switch prompt -------------------------------------------------------------------------

/**
 * A second phone was plugged in: "Switch to <phone>?" with Switch (focused) and Not now, and a
 * line that drains until [deadline] (uptime), when the controller answers Not now. Outside taps
 * do not answer it.
 */
@Composable
fun SwitchPromptCard(phoneName: String, newEngine: Engine, currentEngine: Engine, newTransport: Transport, deadline: Long,
                     totalMillis: Long, onSwitch: () -> Unit, onDecline: () -> Unit, modifier: Modifier = Modifier) {
    FlowMaterial {
        val c = flowColors
        val s = flowSizes
        SwitcherCard(modifier.width(switcherPanelWidth(SwitcherPage.MAIN))) {
            Ask(stringResource(R.string.carlink_switcher_plugged_in), stringResource(R.string.carlink_home_switch_title, isolate(phoneName)),
                stringResource(R.string.carlink_switcher_prompt_body, engineName(newEngine),
                    stringResource(if (newTransport == Transport.USB) R.string.carlink_transport_usb_cable else R.string.carlink_transport_wireless),
                    engineName(currentEngine)))
            val focus = remember { FocusRequester() }
            Row(Modifier.fillMaxWidth().focusGroup(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                FlowButton(stringResource(R.string.carlink_home_switch_action), ButtonStyle.SOLID, onSwitch,
                    Modifier.weight(1f).focusRequester(focus), compact = true, sidePadding = 12.dp)
                FlowButton(stringResource(R.string.carlink_switcher_not_now), ButtonStyle.GHOST, onDecline, Modifier.weight(1f), compact = true,
                    sidePadding = 12.dp)
            }
            LaunchedEffect(Unit) { delay(16); runCatching { focus.requestFocus() } }
            // A clock, not an animation: it also runs with "Remove animations", and redraws twice a second at most.
            var now by remember { mutableLongStateOf(android.os.SystemClock.uptimeMillis()) }
            LaunchedEffect(deadline) {
                while (now < deadline) { delay(500); now = android.os.SystemClock.uptimeMillis() }
            }
            val left = ((deadline - now).toFloat() / totalMillis).coerceIn(0f, 1f)
            BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = s.gap * 0.8f).height(2.dp)
                .background(c.line, RoundedCornerShape(1.dp))) {
                Box(Modifier.fillMaxHeight().width(maxWidth * left).background(c.accText, RoundedCornerShape(1.dp)))
            }
        }
    }
}

// --- The button --------------------------------------------------------------------------------

/** The button's glyph and its size in the disc (a share of the diameter, by eye: each glyph fills its box differently). */
data class SwitcherIcon(@DrawableRes val res: Int?, val fraction: Float)

/**
 * The one place that picks the button's glyph: the running phone's, or CarLink's mark (res null:
 * it is two layers) before the session knows its engine. Apple's and Google's logos are not
 * allowed in other apps: CarPlay gets an iPhone outline drawn for CarLink, Android Auto the
 * Android robot (Material Symbols, free to use).
 */
fun switcherIcon(engine: Engine?): SwitcherIcon = when (engine) {
    Engine.CARPLAY -> SwitcherIcon(R.drawable.carlink_ic_iphone, 0.56f)
    Engine.ANDROID_AUTO -> SwitcherIcon(R.drawable.carlink_ic_android, 0.52f)
    null -> SwitcherIcon(null, 0.52f)
}

/**
 * The floating button: a 72 dp disc (in its 76 dp touch window) with the running phone's glyph
 * and one status dot. [active] while its panel is open (an accent ring). Fading is done by its window.
 */
@Composable
fun SwitcherButton(engine: Engine?, status: SwitcherStatus, active: Boolean, modifier: Modifier = Modifier) {
    FlowMaterial {
        val c = flowColors
        val disc = if (c.dark) Color(0xDB0D0D0E) else Color(0xEBFFFFFF)
        val lite = LocalLiteRendering.current
        // Sized by its window (76 dp in CarLink's own scale), the disc a share of it, so the two always agree.
        BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val size = maxWidth * (com.carlink.app.switcher.ButtonGeometry.DISC_DP.toFloat() / com.carlink.app.switcher.ButtonGeometry.TOUCH_DP)
            Box(
                Modifier.size(size)
                    .then(if (lite) Modifier else Modifier.shadow(3.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black))
                    .background(disc, CircleShape)
                    .border(if (active) 2.dp else 1.dp, if (active) c.accText else c.fg.copy(alpha = 0.18f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                val icon = switcherIcon(engine)
                if (icon.res != null) Icon(painterResource(icon.res), null, Modifier.size(size * icon.fraction), tint = c.fg)
                else com.carlink.app.ui.components.CarLinkMark(Modifier.size(size * icon.fraction), primaryTint = c.fg, accentTint = c.acc)
            }
            // The dot sits on the disc's upper right with a ring of the disc's colour, so it reads on any picture.
            val unit = size / com.carlink.app.switcher.ButtonGeometry.DISC_DP
            Box(Modifier.align(Alignment.TopEnd).padding(top = unit * 6, end = unit * 6).size(unit * 20).background(disc, CircleShape),
                contentAlignment = Alignment.Center) {
                Box(Modifier.size(unit * 14).background(statusColor(status), CircleShape))
            }
        }
    }
}

@Composable
private fun statusColor(status: SwitcherStatus): Color = with(flowColors) {
    when (status) {
        SwitcherStatus.OK -> ok
        SwitcherStatus.LIVE -> accText
        SwitcherStatus.WARN -> warn
        SwitcherStatus.ERR -> err
    }
}

/** The phones the panel offers: paired, of a known kind, and not the one projecting. */
fun switchCandidates(phones: List<PairedPhone>, currentAddress: String?, currentName: String?): List<PairedPhone> =
    phones.filter { phone ->
        phone.kind != PhoneKind.UNKNOWN &&
            !(currentAddress != null && phone.address.equals(currentAddress, ignoreCase = true)) &&
            // USB sessions have no address; the name is all CarLink knows.
            !(currentAddress == null && currentName != null && phone.name == currentName)
    }
