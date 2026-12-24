package com.carlink.app.ui.home

import com.carlink.core.core.Engine
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.Transport
import com.carlink.core.detect.BluetoothAvailability
import com.carlink.core.settings.WirelessPath

/*
 * Home in Concept E "Flow Pro": what each zone shows, derived from the state Home already has.
 * Pure functions (no strings, no composables), so every state is unit-tested; HomeScreen words them.
 */

/** A stop on the connection line, or a step in the live steps: done, ready to go, in progress, not yet, or broken. */
internal enum class NodeState { DONE, READY, ACTIVE, WAIT, FAIL }

/** What a line stop says under its dot; [LineStop.path], [LineStop.engine] and [LineStop.step] fill the gaps. */
internal enum class LineValue {
    ON, OFF, NO_PERMISSION, UNSUPPORTED, MODULE, CABLE, USE_CABLE,
    PATH, USB_CABLE, WIFI_OFF, HOTSPOT_OFF, PASSWORD_NEEDED, LOCATION_OFF, NOT_JOINED, PHONE_HOTSPOT,
    PHONE, NO_PHONE, STEP, NO_ANSWER,
    ENGINE, STARTING, NOT_STARTED,
    /** What an attempt broke on where the part's own setting is fine: the radio is on, the network chosen, and still no link. */
    NO_LINK, PHONE_NOT_JOINED, NO_START,
    /** Android's Bluetooth is on but does not work here; Android's privacy switches block the phone on USB. */
    UNUSABLE, BLOCKED;

    /** The dock shows each part's setting, so it repeats a broken value only when that setting is what is wrong. */
    val aboutTheAttempt: Boolean get() = this == NO_LINK || this == PHONE_NOT_JOINED || this == NO_START
}

internal data class LineStop(
    val state: NodeState,
    val value: LineValue,
    val path: WirelessPath? = null,
    val engine: Engine? = null,
    /** For [LineValue.STEP]: the attempt's step, 1-4. */
    val step: Int = 0,
)

/** The line's four stops, as status checks (not the session's order of steps). */
internal data class ConnectionLine(val bluetooth: LineStop, val network: LineStop, val phone: LineStop, val picture: LineStop) {
    val stops: List<LineStop> get() = listOf(bluetooth, network, phone, picture)
}

/** How a line segment between two stops is drawn: full, half (leading into a stop in progress), or empty. */
internal enum class Segment { ON, HALF, OFF }

internal fun ConnectionLine.segments(): List<Segment> = stops.zipWithNext { a, b ->
    when {
        b.state == NodeState.ACTIVE -> Segment.HALF
        a.state == NodeState.DONE && b.state in setOf(NodeState.DONE, NodeState.READY, NodeState.FAIL) -> Segment.ON
        else -> Segment.OFF
    }
}

/**
 * "Not on your Wi-Fi", made specific: the network this screen is on and the one Same Wi-Fi was set up
 * for, as (joined, saved). Null unless Android gave both names (it hides them without Location) and
 * they differ, so the copy stays generic rather than guessing.
 */
internal fun wifiMismatch(network: com.carlink.app.ui.NetworkPreview?): Pair<String, String>? {
    val joined = network?.joinedSsid?.trim()?.takeIf { it.isNotEmpty() && it != "<unknown ssid>" } ?: return null
    val saved = network.savedSameWifi.trim().takeIf { it.isNotEmpty() } ?: return null
    return if (joined != saved) joined to saved else null
}

/** What another CarLink window (CarPlay's waiting view) asks Home to open, as the "page" extra. Harmless from anyone. */
enum class HomeSheet(val page: String) {
    PHONES("phones"), NETWORK("network"), BLUETOOTH("bluetooth");

    companion object {
        fun of(page: String?): HomeSheet? = entries.firstOrNull { it.page == page }
    }
}

/** The line stop a failure breaks at. */
internal enum class LineNode { BLUETOOTH, NETWORK, PHONE, PICTURE }

internal fun failedNode(link: LinkState): LineNode = when (link.problem) {
    LinkProblem.BLUETOOTH_OFF, LinkProblem.PERMISSIONS, LinkProblem.BLUETOOTH, LinkProblem.BLUETOOTH_UNUSABLE, LinkProblem.USB,
    LinkProblem.EXTERNAL_BLUETOOTH, LinkProblem.EXTERNAL_MODULE, LinkProblem.MIC_PRIVACY, LinkProblem.CAMERA_PRIVACY -> LineNode.BLUETOOTH
    LinkProblem.WIFI_OFF, LinkProblem.LOCATION_OFF, LinkProblem.CAR_HOTSPOT_OFF, LinkProblem.CAR_HOTSPOT_DETAILS_MISSING,
    LinkProblem.SAME_WIFI_DETAILS_MISSING, LinkProblem.SAME_WIFI_NOT_JOINED, LinkProblem.SAME_WIFI_PHONE_HOTSPOT, LinkProblem.PHONE_REFUSED_WIFI,
    LinkProblem.PHONE_NEVER_REACHED_CAR, LinkProblem.PHONE_DID_NOT_JOIN, LinkProblem.CAR_WIFI_SETUP_FAILED, LinkProblem.HEAD_UNIT_SERVER_OFF,
    LinkProblem.HEAD_UNIT_SERVER_STUCK -> LineNode.NETWORK
    LinkProblem.PHONE_DID_NOT_ANSWER, LinkProblem.NO_IPHONE_SELECTED, LinkProblem.PHONE_NOT_PAIRED,
    LinkProblem.PAIRING_LOST, LinkProblem.WRONG_PHONE_TYPE -> LineNode.PHONE
    LinkProblem.LINK_TOO_WEAK, LinkProblem.PICTURE_DECODER -> LineNode.PICTURE
    // No step of its own: the one the attempt stopped on (1-3 is still about the phone).
    LinkProblem.CARPLAY_AUTH_MISSING, LinkProblem.CARPLAY_AUTH_FAILED, LinkProblem.OVERLAY, LinkProblem.VPN_CONSENT, LinkProblem.ENGINE, null ->
        if (link.step in 1..3) LineNode.PHONE else LineNode.PICTURE
}

/**
 * The connection line for [mode]: Bluetooth (or the cable) → Network → Phone → Picture. A session
 * shows its own transport and path ([LinkState.path]); idle shows the path the next start takes
 * ([idlePath]). A failure turns its stop red ([failedNode]).
 */
internal fun connectionLine(
    mode: HomeMode,
    link: LinkState,
    bluetooth: BluetoothAvailability,
    viaModule: Boolean,
    idlePath: WirelessPath?,
    hasPhone: Boolean,
): ConnectionLine {
    val inSession = mode == HomeMode.CONNECTING || mode == HomeMode.NOT_ANSWERING || mode == HomeMode.CONNECTED
    val usb = (inSession || mode == HomeMode.FAILED) && link.transport == Transport.USB
    val failed = if (mode == HomeMode.FAILED) failedNode(link) else null
    fun broken(node: LineNode, stop: LineStop) = if (failed == node) stop.copy(state = NodeState.FAIL) else stop

    val bt = broken(LineNode.BLUETOOTH, when {
        failed != null && (link.problem == LinkProblem.MIC_PRIVACY || link.problem == LinkProblem.CAMERA_PRIVACY) -> LineStop(NodeState.FAIL, LineValue.BLOCKED)
        usb -> LineStop(NodeState.DONE, if (failed != null && link.problem == LinkProblem.USB) LineValue.NO_LINK else LineValue.CABLE)
        mode == HomeMode.CABLE_ONLY -> LineStop(NodeState.READY, LineValue.USE_CABLE)
        // Broken for a reason the radio's own state does not say: name the reason.
        failed == LineNode.BLUETOOTH && (link.problem == LinkProblem.EXTERNAL_BLUETOOTH || link.problem == LinkProblem.EXTERNAL_MODULE) ->
            LineStop(NodeState.FAIL, LineValue.MODULE)
        failed == LineNode.BLUETOOTH && link.problem == LinkProblem.PERMISSIONS -> LineStop(NodeState.FAIL, LineValue.NO_PERMISSION)
        failed == LineNode.BLUETOOTH && link.problem == LinkProblem.BLUETOOTH_OFF -> LineStop(NodeState.FAIL, LineValue.OFF)
        failed == LineNode.BLUETOOTH && (link.problem == LinkProblem.BLUETOOTH || link.problem == LinkProblem.USB) -> LineStop(NodeState.FAIL, LineValue.NO_LINK)
        failed == LineNode.BLUETOOTH && link.problem == LinkProblem.BLUETOOTH_UNUSABLE -> LineStop(NodeState.FAIL, LineValue.UNUSABLE)
        viaModule -> LineStop(NodeState.DONE, LineValue.MODULE)
        bluetooth == BluetoothAvailability.READY -> LineStop(NodeState.DONE, LineValue.ON)
        bluetooth == BluetoothAvailability.OFF -> LineStop(NodeState.FAIL, LineValue.OFF)
        bluetooth == BluetoothAvailability.NO_PERMISSION -> LineStop(NodeState.FAIL, LineValue.NO_PERMISSION)
        else -> LineStop(NodeState.FAIL, LineValue.UNSUPPORTED)
    })

    val path = if (inSession || mode == HomeMode.FAILED) link.path ?: idlePath else idlePath
    val network = broken(LineNode.NETWORK, when {
        usb || mode == HomeMode.CABLE_ONLY -> LineStop(NodeState.DONE, LineValue.USB_CABLE)
        failed == LineNode.NETWORK -> LineStop(NodeState.FAIL, when (link.problem) {
            LinkProblem.WIFI_OFF -> LineValue.WIFI_OFF
            LinkProblem.CAR_HOTSPOT_OFF -> LineValue.HOTSPOT_OFF
            LinkProblem.CAR_HOTSPOT_DETAILS_MISSING, LinkProblem.SAME_WIFI_DETAILS_MISSING -> LineValue.PASSWORD_NEEDED
            LinkProblem.LOCATION_OFF -> LineValue.LOCATION_OFF
            LinkProblem.SAME_WIFI_NOT_JOINED -> LineValue.NOT_JOINED
            LinkProblem.SAME_WIFI_PHONE_HOTSPOT -> LineValue.PHONE_HOTSPOT
            LinkProblem.PHONE_REFUSED_WIFI, LinkProblem.PHONE_NEVER_REACHED_CAR, LinkProblem.PHONE_DID_NOT_JOIN -> LineValue.PHONE_NOT_JOINED
            LinkProblem.CAR_WIFI_SETUP_FAILED -> LineValue.NO_START
            LinkProblem.HEAD_UNIT_SERVER_OFF, LinkProblem.HEAD_UNIT_SERVER_STUCK -> LineValue.NO_LINK
            else -> LineValue.PATH
        }, path = path)
        else -> LineStop(NodeState.DONE, LineValue.PATH, path = path)
    })

    val phone = broken(LineNode.PHONE, when (mode) {
        HomeMode.CONNECTED -> LineStop(NodeState.DONE, LineValue.PHONE)
        HomeMode.NOT_ANSWERING -> LineStop(NodeState.ACTIVE, LineValue.NO_ANSWER)
        // The phone has answered once the picture is being started.
        HomeMode.CONNECTING -> if (link.step >= 4) LineStop(NodeState.DONE, LineValue.PHONE)
            else LineStop(NodeState.ACTIVE, LineValue.STEP, step = link.step.coerceIn(1, 3))
        HomeMode.FAILED -> LineStop(if (failed == LineNode.PICTURE) NodeState.DONE else NodeState.WAIT, LineValue.PHONE)
        else -> if (hasPhone) LineStop(NodeState.READY, LineValue.PHONE) else LineStop(NodeState.WAIT, LineValue.NO_PHONE)
    })

    val picture = broken(LineNode.PICTURE, when {
        mode == HomeMode.CONNECTED -> LineStop(NodeState.DONE, LineValue.ENGINE, engine = link.engine)
        mode == HomeMode.CONNECTING && link.step >= 4 -> LineStop(NodeState.ACTIVE, LineValue.STARTING)
        else -> LineStop(NodeState.WAIT, LineValue.NOT_STARTED)
    })
    return ConnectionLine(bt, network, phone, picture)
}

/** What the right-hand panel shows in each mode. */
internal enum class PanelKind {
    /** Known phones, "Add a new phone" and the Connect automatically switch. */
    PHONES,
    /** The attempt's live steps with their timings. */
    STEPS,
    /** The report QR code, Diagnostics and the failure's other ways out. */
    REPORT,
    /** The running session: phone, engine, path, time, and Switch phone. */
    SESSION,
}

internal fun panelFor(mode: HomeMode): PanelKind = when (mode) {
    HomeMode.PERMISSION, HomeMode.BLUETOOTH_OFF, HomeMode.READY_EMPTY, HomeMode.READY_PHONE, HomeMode.CABLE_ONLY -> PanelKind.PHONES
    HomeMode.CONNECTING, HomeMode.NOT_ANSWERING -> PanelKind.STEPS
    HomeMode.FAILED -> PanelKind.REPORT
    HomeMode.CONNECTED -> PanelKind.SESSION
}

/** One row of the live steps: its state and, once done, how long it took. */
internal data class StepRow(val state: NodeState, val millis: Long?)

/** Reaching phone → Phone answered → Linking → Picture, with core's timings ([LinkState.stepMillis]). */
internal fun stepRows(link: LinkState): List<StepRow> {
    val connected = link.stage == LinkStage.CONNECTED
    val current = link.step.coerceIn(1, 4)
    return (1..4).map { step ->
        StepRow(when {
            connected || step < current -> NodeState.DONE
            step == current -> NodeState.ACTIVE
            else -> NodeState.WAIT
        }, link.stepMillis[step])
    }
}

/**
 * A failure's actions split between the hero (the filled fix and one quiet alternative, Try again
 * when there is one) and the panel (everything else; Diagnostics always ends up there).
 */
internal fun splitFailureActions(actions: List<FailureAction>): Pair<List<FailureAction>, List<FailureAction>> {
    // Back always ends the hero, so no failure is a dead end; it is never in the panel.
    val back = listOfNotNull(FailureAction.DISMISS.takeIf { it in actions })
    val fixes = actions - FailureAction.DISMISS
    val primary = fixes.firstOrNull() ?: return back to listOf(FailureAction.DIAGNOSTICS)
    val secondary = (if (primary != FailureAction.RETRY && FailureAction.RETRY in fixes) FailureAction.RETRY
        else fixes.drop(1).firstOrNull { it != FailureAction.DIAGNOSTICS })
    val hero = listOfNotNull(primary, secondary)
    val panel = (fixes - hero.toSet()).let { if (FailureAction.DIAGNOSTICS in it) it else it + FailureAction.DIAGNOSTICS }
    return hero + back to panel
}
