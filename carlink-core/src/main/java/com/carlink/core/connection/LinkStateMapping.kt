package com.carlink.core.connection

import com.carlink.core.core.Engine
import com.carlink.core.core.LinkNotice
import com.carlink.core.core.LinkNoticeKind
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkRecovery
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.Transport
import com.carlink.core.settings.WirelessPath

/**
 * [SessionState] in the terms the current screens use. [directVideoOutput] is DiPlay's Direct video
 * output setting: while it is off, a late CarPlay picture reads as [LinkNoticeKind.NO_PICTURE].
 */
fun SessionState.toLinkState(directVideoOutput: Boolean = true): LinkState = when (this) {
    SessionState.Idle -> LinkState.Idle
    is SessionState.Blocked -> if (turningOnHotspot) LinkState(LinkStage.WAITING, request.engine, request.shownTransport,
        request.phoneName, 1, STEPS, notice = LinkNotice(LinkNoticeKind.TURNING_ON_HOTSPOT))
    else LinkState(LinkStage.FAILED, request.engine, request.shownTransport, request.phoneName,
        problem = problems.first().toLinkProblem(), tried = tried)
    // The step it failed on, so Home can name it (0 = unknown).
    is SessionState.Failed -> LinkState(LinkStage.FAILED, request.engine, request.shownTransport, request.phoneName,
        stage?.let(::stepOf) ?: 0, if (stage != null) STEPS else 0, detail = EngineWording.clean(detail), problem = reason.toLinkProblem(), path = path,
        likelyKind = likelyKind, bluetoothFailures = bluetoothFailures, ownHotspot = ownHotspot, tried = tried,
        wiredDrops = request.engine == Engine.CARPLAY && request.transport == Transport.USB && WiredDrops.suspected())
    is SessionState.Active -> activeLinkState().copy(notice = linkNotice(directVideoOutput), path = path,
        stepMillis = stageMillis.mapKeys { stepOf(it.key) },
        connectedAt = connectedAt.takeIf { phase == SessionState.Phase.Connected })
}.copy(phoneAddress = requestedAddress, directOnce = request?.directOnce == true)

private val SessionState.requestedAddress: String? get() = request?.phoneAddress

/** The request behind any state but Idle. */
val SessionState.request: SessionRequest?
    get() = when (this) {
        SessionState.Idle -> null
        is SessionState.Blocked -> request
        is SessionState.Failed -> request
        is SessionState.Active -> request
    }

private fun SessionState.Active.activeLinkState(): LinkState = when (val p = phase) {
    SessionState.Phase.Starting -> LinkState(LinkStage.WAITING, request.engine, request.shownTransport, request.phoneName, 1, STEPS,
        detail = EngineWording.clean(notice?.message))
    is SessionState.Phase.Progress -> {
        val silent = p.stage == ProgressStage.PHONE_NOT_ANSWERING
        LinkState(
            if (silent || p.stage == ProgressStage.WAITING_FOR_PHONE) LinkStage.WAITING else LinkStage.CONNECTING,
            request.engine, request.shownTransport, request.phoneName, stepOf(p.stage), STEPS,
            detail = if (silent) DETAIL_PHONE_NOT_ANSWERING else notice?.message)
    }
    // A retry stays on the step it happened in, with its reason (RELIABILITY_AUDIT K4): a dial
    // the iPhone never answered is not "phone answered". A phone that stays silent across
    // retries is still "not answering".
    is SessionState.Phase.Retrying -> {
        val silent = notice?.kind == Notice.Kind.PHONE_NOT_ANSWERING && stepOf(p.stage) == 1
        LinkState(if (silent) LinkStage.WAITING else LinkStage.CONNECTING, request.engine, request.shownTransport, request.phoneName,
            stepOf(p.stage), STEPS,
            detail = if (silent) DETAIL_PHONE_NOT_ANSWERING else notice?.message ?: p.detail?.let { "Retrying: $it" } ?: "retrying")
    }
    SessionState.Phase.Connected -> LinkState(LinkStage.CONNECTED, request.engine, request.shownTransport, request.phoneName, STEPS, STEPS)
}

/**
 * [SessionState.Active.notice] (or a retry under way) as [LinkNotice], which the screens word for
 * the driver. A retry that moved to the next wireless path reads as "trying <path> instead".
 */
private fun SessionState.Active.linkNotice(directVideoOutput: Boolean): LinkNotice? {
    if (phase == SessionState.Phase.Connected) return null
    notice?.let { n ->
        // iOS 27 (DiPlay #249, #975): the iPhone's AirPlay session is up and its sound plays, but it
        // never sends a frame; Direct video output fixed it for some drivers.
        // ponytail: DiPlay gives the host no audio or zero-frame signal, so "late in the picture step"
        // (the 10 s hint or the stall deadline) stands in; a slow but working start can see it too.
        // DiPlay 9d8963303 detects it itself (CarPlayHostActivity.noPictureCheck, 10 s, #1097: "restart
        // the iPhone"); publish that as a HostState if this heuristic misfires.
        if (!directVideoOutput && request.engine == Engine.CARPLAY && n.stage == ProgressStage.STARTING_PROJECTION) {
            return LinkNotice(LinkNoticeKind.NO_PICTURE)
        }
        return when (n.kind) {
            Notice.Kind.PHONE_NOT_ANSWERING -> LinkNotice(LinkNoticeKind.NOT_ANSWERING)
            Notice.Kind.SLOW -> LinkNotice(if (usbKeepsDropping) LinkNoticeKind.USB_DROPPING else LinkNoticeKind.SLOW)
            Notice.Kind.RECOVERING -> LinkNotice(LinkNoticeKind.RECOVERING, n.action?.let { recoveryOf(it, path) })
        }
    }
    if (usbKeepsDropping) return LinkNotice(LinkNoticeKind.USB_DROPPING)
    val p = phase as? SessionState.Phase.Retrying
        ?: return if (request.correctedFrom != null) LinkNotice(LinkNoticeKind.TYPE_CORRECTED) else null
    val movedPath = p.reason.pathRelated && attempt > 1 && p.attempt == attempt && path != null
    return if (movedPath) LinkNotice(LinkNoticeKind.RECOVERING, tryPath(path))
    else LinkNotice(LinkNoticeKind.RETRYING, reason = p.reason.toLinkProblem())
}

/** #97: the charging current is a wired CarPlay setting. */
private val SessionState.Active.usbKeepsDropping: Boolean
    get() = request.engine == Engine.CARPLAY && request.transport == Transport.USB && WiredDrops.repeated()

private fun recoveryOf(action: RecoveryAction, path: WirelessPath?): LinkRecovery? = when (action) {
    RecoveryAction.NUDGE -> LinkRecovery.WAKE_PHONE
    RecoveryAction.RESWITCH_USB -> LinkRecovery.RESTART_USB
    RecoveryAction.RETRY_STEP -> LinkRecovery.RETRY
    RecoveryAction.RESET_WIFI_DIRECT -> LinkRecovery.FRESH_WIFI_DIRECT
    // The state already holds the next path when the notice is shown.
    RecoveryAction.NEXT_PATH -> tryPath(path)
    RecoveryAction.ASK_REPLUG -> LinkRecovery.REPLUG
    RecoveryAction.GIVE_UP -> null
}

private fun tryPath(path: WirelessPath?): LinkRecovery = when (path) {
    WirelessPath.WIFI_DIRECT -> LinkRecovery.TRY_WIFI_DIRECT
    WirelessPath.CAR_HOTSPOT -> LinkRecovery.TRY_CAR_HOTSPOT
    WirelessPath.SAME_WIFI -> LinkRecovery.TRY_SAME_WIFI
    // Never a next path: the head unit server is chosen alone (WirelessPolicy).
    WirelessPath.HEADUNIT_SERVER, null -> LinkRecovery.TRY_OTHER_PATH
}

/** Android Auto on this screen is neither cable nor wireless: Home shows no transport for it. */
private val SessionRequest.shownTransport get() = if (selfMode) null else transport

/** [LinkState.detail] while a phone has not answered for a while; Home explains what to check. */
const val DETAIL_PHONE_NOT_ANSWERING = "phone_not_answering"

/** Home's timeline: waiting, handshake, joining Wi-Fi, starting the picture. */
private const val STEPS = 4

private fun stepOf(stage: ProgressStage) = when (stage) {
    ProgressStage.WAITING_FOR_PHONE, ProgressStage.PHONE_NOT_ANSWERING -> 1
    ProgressStage.HANDSHAKE -> 2
    ProgressStage.JOINING_WIFI -> 3
    ProgressStage.STARTING_PROJECTION -> 4
}

fun Problem.toLinkProblem(): LinkProblem = when (this) {
    Problem.BLUETOOTH_OFF -> LinkProblem.BLUETOOTH_OFF
    Problem.PHONE_NOT_PAIRED -> LinkProblem.PHONE_NOT_PAIRED
    Problem.WIFI_OFF -> LinkProblem.WIFI_OFF
    Problem.LOCATION_OFF -> LinkProblem.LOCATION_OFF
    Problem.PERMISSIONS -> LinkProblem.PERMISSIONS
    Problem.OVERLAY -> LinkProblem.OVERLAY
    Problem.VPN_CONSENT -> LinkProblem.VPN_CONSENT
    Problem.CARPLAY_AUTH_MISSING -> LinkProblem.CARPLAY_AUTH_MISSING
    Problem.NO_IPHONE_SELECTED -> LinkProblem.NO_IPHONE_SELECTED
    Problem.SAME_WIFI_DETAILS -> LinkProblem.SAME_WIFI_DETAILS_MISSING
    Problem.SAME_WIFI_NOT_JOINED -> LinkProblem.SAME_WIFI_NOT_JOINED
    Problem.SAME_WIFI_PHONE_HOTSPOT -> LinkProblem.SAME_WIFI_PHONE_HOTSPOT
    Problem.CAR_HOTSPOT_DETAILS -> LinkProblem.CAR_HOTSPOT_DETAILS_MISSING
    Problem.CAR_HOTSPOT_OFF -> LinkProblem.CAR_HOTSPOT_OFF
    Problem.EXTERNAL_BLUETOOTH -> LinkProblem.EXTERNAL_BLUETOOTH
    Problem.PAIRING_LOST -> LinkProblem.PAIRING_LOST
    Problem.MIC_PRIVACY -> LinkProblem.MIC_PRIVACY
    Problem.CAMERA_PRIVACY -> LinkProblem.CAMERA_PRIVACY
}

fun FailureReason.toLinkProblem(): LinkProblem = when (this) {
    FailureReason.PHONE_REFUSED_WIFI -> LinkProblem.PHONE_REFUSED_WIFI
    FailureReason.PHONE_NEVER_REACHED_CAR -> LinkProblem.PHONE_NEVER_REACHED_CAR
    FailureReason.LINK_TOO_WEAK -> LinkProblem.LINK_TOO_WEAK
    FailureReason.PICTURE_DECODER -> LinkProblem.PICTURE_DECODER
    FailureReason.WIFI_SETUP_FAILED -> LinkProblem.CAR_WIFI_SETUP_FAILED
    FailureReason.WIFI_DIRECT_TAKEN -> LinkProblem.WIFI_DIRECT_TAKEN
    FailureReason.BLUETOOTH -> LinkProblem.BLUETOOTH
    FailureReason.WRONG_PHONE_TYPE -> LinkProblem.WRONG_PHONE_TYPE
    FailureReason.EXTERNAL_BLUETOOTH -> LinkProblem.EXTERNAL_BLUETOOTH
    FailureReason.EXTERNAL_MODULE -> LinkProblem.EXTERNAL_MODULE
    FailureReason.PHONE_DID_NOT_ANSWER -> LinkProblem.PHONE_DID_NOT_ANSWER
    FailureReason.PHONE_WIFI_OFF, FailureReason.PHONE_DID_NOT_JOIN -> LinkProblem.PHONE_DID_NOT_JOIN
    FailureReason.USB -> LinkProblem.USB
    FailureReason.BLOCKED -> LinkProblem.PERMISSIONS
    FailureReason.AUTHENTICATION -> LinkProblem.CARPLAY_AUTH_FAILED
    FailureReason.MFI_CHIP -> LinkProblem.MFI_CHIP_SILENT
    FailureReason.NOT_PAIRED -> LinkProblem.PHONE_NOT_PAIRED
    FailureReason.VPN_CONSENT_DENIED -> LinkProblem.VPN_CONSENT
    FailureReason.LOCATION_OFF -> LinkProblem.LOCATION_OFF
    FailureReason.BLUETOOTH_OFF -> LinkProblem.BLUETOOTH_OFF
    FailureReason.WIFI_OFF -> LinkProblem.WIFI_OFF
    FailureReason.BLUETOOTH_UNUSABLE -> LinkProblem.BLUETOOTH_UNUSABLE
    FailureReason.HEAD_UNIT_SERVER_OFF -> LinkProblem.HEAD_UNIT_SERVER_OFF
    FailureReason.HEAD_UNIT_SERVER_STUCK -> LinkProblem.HEAD_UNIT_SERVER_STUCK
    FailureReason.ENGINE_STOPPED, FailureReason.ENGINE -> LinkProblem.ENGINE
}
