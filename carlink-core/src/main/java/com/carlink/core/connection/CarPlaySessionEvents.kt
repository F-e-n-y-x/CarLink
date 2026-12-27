package com.carlink.core.connection

import com.carlink.core.core.Transport
import com.shilapi.xcertplay.CarPlayHostIntegration.HostState
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.network.WirelessStartupPolicy
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.ConnectionFailureCause
import com.shilapi.xcertplay.orchestration.WirelessStartupTimeline
import com.shilapi.xcertplay.transport.BluetoothRadioCheck

/** What CarLink concluded about one DiPlay failure. */
data class CarPlayFailure(
    val reason: FailureReason,
    /**
     * True when retrying the same session cannot help (Bluetooth off, iPhone not paired, USB
     * permission denied, Same Wi-Fi details that do not match the network…). DiPlay retries most
     * of these without limit, so they are reported as soon as they happen.
     */
    val hard: Boolean,
    /** DiPlay's own (English, technical) message, for logs and diagnostics. */
    val message: String?,
    /** DiPlay's wireless startup category, when it gave one. */
    val startupFailure: WirelessStartupFailure? = null,
    /** A stale Wi-Fi Direct group must be removed before the next attempt (`WifiDirectReset`). */
    val wifiResetRequired: Boolean = false,
    /** The last stage DiPlay reported before the failure. */
    val stage: String? = null,
    /** DiPlay's named cause, when it gave one (WifiDirectSupport learns from it). */
    val knownCause: ConnectionFailureCause? = null,
)

/**
 * Pure translation of DiPlay's statuses and host states into [AdapterEvent]s, one session at a
 * time. Kept free of Android so every rule is unit tested. Evidence: docs/dissection/DIPLAY.md.
 */
object CarPlayEventMapping {
    private val WIRELESS_STAGES = listOf(
        ProgressStage.WAITING_FOR_PHONE, ProgressStage.HANDSHAKE, ProgressStage.JOINING_WIFI,
        ProgressStage.STARTING_PROJECTION,
    )
    private val USB_STAGES = listOf(ProgressStage.WAITING_FOR_PHONE, ProgressStage.HANDSHAKE, ProgressStage.STARTING_PROJECTION)

    fun stages(transport: Transport): List<ProgressStage> =
        if (transport == Transport.WIRELESS) WIRELESS_STAGES else USB_STAGES

    /**
     * The driver-facing stage of [status] (DIPLAY.md §2.2 and §3.1 for the order), or null for
     * the end states. MFi preparation and the car's own network bring-up happen before the phone
     * is contacted, so they count as waiting for the phone. RunningWireless spans the iAP2
     * bootstrap, `0x5703` (the Wi-Fi details) and the wait for the iPhone's first AirPlay TCP;
     * most of its time is the iPhone joining the network (§3.4 stage A/B), so it is JOINING_WIFI.
     */
    fun stageOf(status: CarPlayStatus, transport: Transport): ProgressStage? = when (status) {
        CarPlayStatus.DiscoveringMfi, CarPlayStatus.WaitingForMfi, CarPlayStatus.RequestingMfiPermission,
        CarPlayStatus.MfiReady, CarPlayStatus.StartingHotspot, is CarPlayStatus.HotspotReady,
        CarPlayStatus.WaitingForPairedIphone, CarPlayStatus.DiscoveringIphone, CarPlayStatus.WaitingForIphone,
        is CarPlayStatus.IphoneNotListed, CarPlayStatus.RequestingIphonePermission -> ProgressStage.WAITING_FOR_PHONE
        // Wireless: binding the AirPlay listener before the phone is called. Wired: the NCM link.
        CarPlayStatus.AttachingNetwork ->
            if (transport == Transport.WIRELESS) ProgressStage.WAITING_FOR_PHONE else ProgressStage.HANDSHAKE
        // Only the phone's own answer moves the bar (user, 2026-10-09: "is the progress fake?"):
        // dialling the iPhone over Bluetooth is still waiting for it; RunningWireless means its
        // iAP2 channel answered. Wired: the iPhone is on the cable and switching configuration.
        CarPlayStatus.ConnectingBluetooth -> ProgressStage.WAITING_FOR_PHONE
        CarPlayStatus.SelectingConfiguration, CarPlayStatus.WaitingForReenumeration,
        CarPlayStatus.OpeningDataPaths, CarPlayStatus.Pairing, CarPlayStatus.ConnectingControl -> ProgressStage.HANDSHAKE
        CarPlayStatus.RunningWireless -> ProgressStage.HANDSHAKE
        // Not Connected yet: DiPlay notes "session establishment alone also occurs on black-screen
        // failures; only a rendered frame proves projection is usable" (CarPlayController.kt
        // ~1655). Wired RunningControl starts the iAP2 control loop, which first waits for the
        // iPhone's link answer, identification and MFi: still the handshake until CarPlay
        // StartSession goes out (onWiredStartSession). Tablet 2026-12-02: a silent iPhone sat
        // here for 20 s and was reported as "Starting the picture".
        CarPlayStatus.WirelessActive, CarPlayStatus.WirelessActiveFallback ->
            ProgressStage.STARTING_PROJECTION
        CarPlayStatus.RunningControl ->
            if (transport == Transport.WIRELESS) ProgressStage.STARTING_PROJECTION else ProgressStage.HANDSHAKE
        CarPlayStatus.ControlEnded, is CarPlayStatus.Failed -> null
    }

    /**
     * Wireless milestones DiPlay's `WIRELESS_TIMING` line marks inside RunningWireless, which is
     * otherwise one status from the Bluetooth answer to the first frame (13.3 s on one step in the
     * audit's C9, K4): the Wi-Fi details sent (`0x5703`) start Linking; the iPhone's first AirPlay
     * TCP starts the picture.
     */
    fun stageOf(milestone: WirelessStartupTimeline.Phase): ProgressStage? = when (milestone) {
        WirelessStartupTimeline.Phase.WIFI_CONFIG, WirelessStartupTimeline.Phase.START_SESSION,
        WirelessStartupTimeline.Phase.PEER_ASSOCIATED, WirelessStartupTimeline.Phase.PEER_MDNS -> ProgressStage.JOINING_WIFI
        WirelessStartupTimeline.Phase.TCP_ACCEPTED, WirelessStartupTimeline.Phase.SESSION_ACTIVE -> ProgressStage.STARTING_PROJECTION
        else -> null
    }

    /** A Bluetooth dial the iPhone did not answer (DiPlay's own test, CarPlayHostActivity.isBluetoothDialFailure). */
    fun isDialFailure(message: String?): Boolean = message != null && (
        message.contains("socket might closed", ignoreCase = true) || message.contains("RFCOMM", ignoreCase = true) ||
            message.contains("Bluetooth connect", ignoreCase = true))

    /**
     * The board's own MFi chip answered the search and failed later, reading the certificate or signing (#39). CarLink
     * uses I2C for nothing else (`I2cTransportException`). A chip lost while it signs is only noticed when the wait ends,
     * and then has no error code (`MfiAuthenticationFailedException`); one that gives a code did answer. A bus that
     * returns only ones or zeros shows as an impossible length (`MfiInvalidDataException`).
     */
    private val BOARD_CHIP = listOf("I2C", "MFi authentication failed (error code unavailable)", "Certificate length ", "Invalid signature length")
    private fun isBoardChipFailure(message: String): Boolean = BOARD_CHIP.any { message.contains(it, ignoreCase = true) }

    /** DiPlay messages (CarPlayController.kt, ExistingWifiManager.kt) that no retry can fix. */
    private val HARD_BLUETOOTH = listOf(
        "Bluetooth is not enabled", "Bluetooth adapter is unavailable", "no longer paired",
        BluetoothRadioCheck.RADIO_OFF_MARK, // DiPlay 0.2.19's "Bluetooth is not enabled"
        "No unambiguous bonded iPhone", "Multiple connected iPhones", "Multiple bonded iPhones",
    )
    /** The FYT module route cannot open its port (FytRfSerialIap2Link, ModuleIap2Route.refusal): no retry changes that. */
    private val HARD_MODULE = listOf(
        "Bluetooth module port", "Car Link app (com.syu.carlink)",
    )
    private val HARD_SAME_WIFI = listOf(
        "Multiple Wi-Fi networks are active", "Configured Wi-Fi does not match", "Connected Wi-Fi is open",
        "Connected Wi-Fi is secured", "requires an open or WPA2",
    )

    /**
     * Classifies a failure from DiPlay's startup category, its message and the stage it happened
     * in. [failure] is null for losses of an established session (AirPlay ended, transport error).
     * [boardChip] is true when this session signs with the device's own MFi chip ([BoardMfi]): only then can a failure
     * be that chip's, whatever the message says.
     * [externalBluetooth] is true when detect/ExternalBluetoothProbe found signs of an external
     * Bluetooth module on this stereo: DiPlay's "Android's Bluetooth is unusable" is then that.
     */
    fun classify(
        failure: CarPlayStatus.Failed?,
        lastStage: CarPlayStatus?,
        transport: Transport,
        externalBluetooth: Boolean = false,
        boardChip: Boolean = false,
    ): CarPlayFailure {
        val stageName = lastStage?.javaClass?.simpleName
        if (failure == null) {
            val reason = if (transport == Transport.USB) FailureReason.USB else FailureReason.LINK_TOO_WEAK
            return CarPlayFailure(reason, hard = false, message = null, stage = stageName)
        }
        val message = failure.message
        fun result(reason: FailureReason, hard: Boolean) = CarPlayFailure(
            reason, hard, message, failure.startupFailure, failure.wifiResetRequired, stageName, failure.knownCause,
        )
        // A stale P2P group: DiPlay shows "Reset CarPlay Wi-Fi" and does not retry (§2.3).
        if (failure.wifiResetRequired) return result(FailureReason.WIFI_DIRECT_TAKEN, hard = true)
        // DiPlay's named causes (#1058, #1062): pairing and hotspot settings no retry can change.
        when (failure.knownCause) {
            ConnectionFailureCause.CHOSEN_IPHONE_NOT_PAIRED, ConnectionFailureCause.NO_PAIRED_IPHONE,
            ConnectionFailureCause.IPHONE_NOT_CHOSEN -> return result(FailureReason.NOT_PAIRED, hard = true)
            ConnectionFailureCause.CAR_HOTSPOT_OFF, ConnectionFailureCause.CAR_HOTSPOT_DETAILS_DIFFER,
            ConnectionFailureCause.HOTSPOT_INTERFACE_NOT_FOUND,
            ConnectionFailureCause.HOTSPOT_INTERFACE_REQUIRED, // no Wi-Fi service in Android, and no hotspot interface found
            // DiPlay 76562fe2f: an open shared Wi-Fi (iPhones never use one) and a screen without Wi-Fi Direct.
            ConnectionFailureCause.EXISTING_WIFI_NEEDS_PASSWORD, ConnectionFailureCause.WIFI_DIRECT_UNSUPPORTED,
            -> return result(FailureReason.WIFI_SETUP_FAILED, hard = true)
            ConnectionFailureCause.WIFI_DIRECT_CHANNEL_UNAVAILABLE, ConnectionFailureCause.CAR_HOTSPOT_START_TIMED_OUT,
            ConnectionFailureCause.CAR_HOTSPOT_START_FAILED, null -> Unit
        }
        when (failure.startupFailure) {
            // F1: the iPhone authenticated but never opened AirPlay TCP; reachability, a path problem.
            WirelessStartupFailure.FIRST_TCP_TIMEOUT -> return result(FailureReason.PHONE_NEVER_REACHED_CAR, hard = false)
            WirelessStartupFailure.HOTSPOT_NOT_READY -> return result(FailureReason.WIFI_SETUP_FAILED, hard = false)
            // Hotspot off or details missing: DiPlay stops at once (§3.3).
            WirelessStartupFailure.HOTSPOT_CONFIGURATION -> return result(FailureReason.WIFI_SETUP_FAILED, hard = true)
            // DiPlay 0.2.21: Android 13+ asked to turn the car hotspot off for Wi-Fi Direct and the
            // driver said no. DiPlay does not ask again; another Wi-Fi path can still work.
            WirelessStartupFailure.WIFI_DIRECT_BESIDE_HOTSPOT -> return result(FailureReason.WIFI_SETUP_FAILED, hard = true)
            // DiPlay 0.2.19: this unit's Android Bluetooth has no adapter, no socket manager, or
            // "connects" without reaching a phone. No retry or other Wi-Fi path can change it.
            // On a stereo whose Bluetooth is an external module, that is the reason (and the fix is USB).
            WirelessStartupFailure.BLUETOOTH_UNUSABLE -> return result(
                if (externalBluetooth) FailureReason.EXTERNAL_BLUETOOTH else FailureReason.BLUETOOTH_UNUSABLE, hard = true)
            null -> Unit
        }
        if (HARD_MODULE.any { message.contains(it, ignoreCase = true) }) return result(FailureReason.EXTERNAL_MODULE, hard = true)
        if (HARD_BLUETOOTH.any { message.contains(it, ignoreCase = true) }) return result(FailureReason.BLUETOOTH, hard = true)
        // Soft: the next try asks the chip again, and one that stays silent ends at WaitingForMfi or on the offline files.
        if (boardChip && isBoardChipFailure(message)) return result(FailureReason.MFI_CHIP, hard = false)
        if (message.contains("MFi", ignoreCase = true) || message.contains("CH341", ignoreCase = true)) {
            return result(FailureReason.AUTHENTICATION, hard = message.contains("permission", ignoreCase = true))
        }
        if (message.contains("USB permission", ignoreCase = true) || message.contains("USB service is unavailable", ignoreCase = true)) {
            return result(FailureReason.USB, hard = true)
        }
        if (HARD_SAME_WIFI.any { message.contains(it, ignoreCase = true) }) return result(FailureReason.WIFI_SETUP_FAILED, hard = true)
        val reason = when (lastStage) {
            CarPlayStatus.DiscoveringMfi, CarPlayStatus.WaitingForMfi, CarPlayStatus.RequestingMfiPermission ->
                FailureReason.AUTHENTICATION
            // A failure after MfiReady and before StartingHotspot is the Wi-Fi bring-up.
            CarPlayStatus.MfiReady, CarPlayStatus.StartingHotspot, is CarPlayStatus.HotspotReady ->
                if (transport == Transport.WIRELESS) FailureReason.WIFI_SETUP_FAILED else FailureReason.USB
            CarPlayStatus.WaitingForPairedIphone, CarPlayStatus.ConnectingBluetooth -> FailureReason.BLUETOOTH
            // The iAP2 bootstrap runs over RFCOMM: a failure here is the Bluetooth stage (F1: never
            // a reason to leave the Wi-Fi path), unless authentication itself was refused.
            CarPlayStatus.RunningWireless ->
                if (message.contains("auth", ignoreCase = true) || message.contains("certificate", ignoreCase = true)) {
                    FailureReason.AUTHENTICATION
                } else FailureReason.BLUETOOTH
            CarPlayStatus.AttachingNetwork ->
                if (transport == Transport.WIRELESS) FailureReason.ENGINE else FailureReason.USB
            CarPlayStatus.WirelessActive, CarPlayStatus.WirelessActiveFallback -> FailureReason.LINK_TOO_WEAK
            CarPlayStatus.DiscoveringIphone, CarPlayStatus.WaitingForIphone, is CarPlayStatus.IphoneNotListed,
            CarPlayStatus.RequestingIphonePermission,
            CarPlayStatus.SelectingConfiguration, CarPlayStatus.WaitingForReenumeration, CarPlayStatus.OpeningDataPaths,
            CarPlayStatus.Pairing, CarPlayStatus.ConnectingControl, CarPlayStatus.RunningControl -> FailureReason.USB
            null, CarPlayStatus.ControlEnded, is CarPlayStatus.Failed -> FailureReason.ENGINE
        }
        return result(reason, hard = false)
    }
}

/**
 * One CarPlay session's event state machine: feed it DiPlay's statuses and host states in the
 * order DiPlay delivers them (main thread), and it returns the [AdapterEvent]s to report.
 *
 * Order fact used here: the host's status reporter runs `reconnectAfterLoss` (which publishes
 * [HostState.Retrying] or [HostState.RetriesStopped]) before CarPlayStatusBus republishes the
 * same `Failed` (CarPlayController.onStatus), so a failure is decided from the host state.
 */
class CarPlaySessionTracker(
    private val transport: Transport,
    /**
     * DiPlay retries failures without a startup category (Bluetooth, USB, lost sessions) with a
     * 2–30 s backoff and no limit (CarPlayHostActivity.reconnectAfterLoss). CarLink stops
     * waiting after as many as DiPlay allows a startup failure (WirelessStartupPolicy).
     */
    private val maxUnboundedRetries: Int = WirelessStartupPolicy.MAX_STARTUP_RETRIES,
    /**
     * Unanswered Bluetooth dials in a row before giving up: each is one page timeout (5.15 s on the
     * tablet) plus a 2.5 s restart, and DiPlay dials on forever (RELIABILITY_AUDIT K3: four in a
     * row cost 28.6 s). Two take about 13 s.
     */
    private val maxDialFailures: Int = MAX_DIAL_FAILURES,
    /** Signs of an external Bluetooth module on this stereo ([CarPlayEventMapping.classify]). */
    private val externalBluetooth: Boolean = false,
    /** This session was started on the device's own MFi chip ([BoardMfi]). */
    private val boardChip: Boolean = false,
    /** Milliseconds, any origin. */
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private val createdAt = clock()
    private val stages = CarPlayEventMapping.stages(transport)
    private var lastStage: CarPlayStatus? = null
    private var lastProgress: ProgressStage? = null
    private var projecting = false
    private var everConnected = false
    private var unboundedRetries = 0
    private var dialFailures = 0

    /** True once [AdapterEvent.Ended] or [AdapterEvent.Failed] was returned; nothing follows. */
    var finished = false
        private set

    /** The failure behind the last [AdapterEvent.Retrying] or [AdapterEvent.Failed]. */
    var lastFailure: CarPlayFailure? = null
        private set

    /** The first event of a session, before DiPlay reports anything. */
    fun started(): AdapterEvent = progress(ProgressStage.WAITING_FOR_PHONE)!!

    /** A `WIRELESS_TIMING` milestone of the running wireless bring-up ([CarPlayEventMapping.stageOf]). */
    fun onMilestone(milestone: WirelessStartupTimeline.Phase): List<AdapterEvent> {
        if (finished || projecting || transport != Transport.WIRELESS) return emptyList()
        return listOfNotNull(CarPlayEventMapping.stageOf(milestone)?.let(::progress))
    }

    /** Wired: CarPlay StartSession was sent, so the iPhone answered the link, identification and MFi. */
    fun onWiredStartSession(): List<AdapterEvent> {
        if (finished || projecting || transport != Transport.USB) return emptyList()
        return listOfNotNull(progress(ProgressStage.STARTING_PROJECTION))
    }

    fun onStatus(status: CarPlayStatus?): List<AdapterEvent> {
        if (finished) return emptyList()
        // The board's own chip is silent: not the iPhone's fault, and DiPlay would look for it for ever.
        if (boardChip && status == CarPlayStatus.WaitingForMfi) {
            return finish(failed(CarPlayFailure(FailureReason.MFI_CHIP, hard = true,
                message = "the MFi chip does not answer", stage = status.javaClass.simpleName)))
        }
        return when (status) {
            // F13: null is published at the start of every internal restart and before a
            // controller exists. It never means "no session"; HostState.Closed does.
            null -> emptyList()
            is CarPlayStatus.Failed -> if (status.wifiResetRequired) {
                // No host state follows: DiPlay waits for "Reset CarPlay Wi-Fi" (§2.3).
                finish(failed(CarPlayEventMapping.classify(status, lastStage, transport, externalBluetooth, boardChip)))
            } else emptyList() // decided by the HostState that preceded it
            // DiPlay does not retry ControlEnded (F10). Wireless, it only comes when the Bluetooth
            // bootstrap timed out without CarPlay going active (CarPlayController ~1433).
            CarPlayStatus.ControlEnded -> finish(
                if (everConnected) AdapterEvent.Ended(byUser = false)
                else failed(CarPlayFailure(FailureReason.PHONE_DID_NOT_ANSWER, hard = true,
                    message = "CarPlay control ended before projection", stage = lastStage?.javaClass?.simpleName)),
            )
            else -> {
                lastStage = status
                // The iPhone answered the dial: earlier misses were not "unreachable".
                if (status == CarPlayStatus.RunningWireless) dialFailures = 0
                if (projecting) emptyList() else listOfNotNull(CarPlayEventMapping.stageOf(status, transport)?.let(::progress))
            }
        }
    }

    fun onHostState(state: HostState): List<AdapterEvent> {
        if (finished) return emptyList()
        return when (state) {
            is HostState.Retrying -> onRetrying(state)
            is HostState.RetriesStopped -> {
                // F1: only now is FIRST_TCP_TIMEOUT a failure (DiPlay's own budget is spent).
                val failure = CarPlayEventMapping.classify(state.failure, lastStage, transport, externalBluetooth, boardChip)
                    .let { if (state.failure == null) it.copy(startupFailure = state.startupFailure) else it }
                finish(failed(failure))
            }
            HostState.VpnConsentDenied ->
                finish(failed(CarPlayFailure(FailureReason.VPN_CONSENT_DENIED, hard = true, message = "VPN consent denied")))
            is HostState.PermissionsDenied ->
                finish(failed(CarPlayFailure(FailureReason.BLOCKED, hard = true,
                    message = "Permissions denied: ${state.permissions.joinToString()}")))
            is HostState.ForegroundServiceFailed ->
                finish(failed(CarPlayFailure(FailureReason.ENGINE, hard = true, message = state.message)))
            HostState.AuthenticationUnavailable ->
                finish(failed(CarPlayFailure(FailureReason.AUTHENTICATION, hard = true, message = "CarPlay authentication unavailable")))
            HostState.FirstFrame -> {
                projecting = true
                everConnected = true
                unboundedRetries = 0
                dialFailures = 0
                lastProgress = null
                listOf(AdapterEvent.Connected)
            }
            // The host closed without CarLink asking: the notification's Disconnect or a removed
            // task, both the driver's doing (DiPlaySessionService).
            HostState.Closed -> finish(AdapterEvent.Ended(byUser = true))
        }
    }

    /**
     * DiPlay's main-screen decoder failed ([com.shilapi.xcertplay.media.HostVideo]). Before the first
     * frame it may be why no picture comes (#126); once projecting, DiPlay's own recovery handles it.
     */
    fun onDecoderFailed(detail: String): List<AdapterEvent> =
        if (finished || projecting) emptyList() else listOf(AdapterEvent.PictureDecoderFailed(detail))

    /** CarLink itself found the session cannot work ([CarPlayLinkWatch]): no retry can fix [reason]. */
    fun fail(reason: FailureReason, detail: String): List<AdapterEvent> =
        if (finished) emptyList() else finish(failed(CarPlayFailure(reason, hard = true, message = detail)))

    /** The iPhone left a running session (off the car's Wi-Fi and off Bluetooth): it ended, nothing failed. */
    fun phoneLeft(): List<AdapterEvent> = if (finished) emptyList() else finish(AdapterEvent.Ended(byUser = false))

    private fun onRetrying(state: HostState.Retrying): List<AdapterEvent> {
        projecting = false
        lastProgress = null
        val failure = CarPlayEventMapping.classify(state.failure, lastStage, transport, externalBluetooth, boardChip)
        lastFailure = failure
        val dialMissed = transport == Transport.WIRELESS && failure.reason == FailureReason.BLUETOOTH &&
            (lastStage == CarPlayStatus.ConnectingBluetooth || CarPlayEventMapping.isDialFailure(state.reason) ||
                CarPlayEventMapping.isDialFailure(failure.message))
        // Retrying statuses start over from the beginning; the stage of the failure is kept above.
        lastStage = null
        if (failure.hard) return finish(failed(failure))
        if (dialMissed && !everConnected) {
            dialFailures += 1
            if (dialFailures >= maxDialFailures && clock() - createdAt >= MIN_DIAL_MILLIS) {
                return finish(failed(failure.copy(hard = true, message = NOT_REACHABLE_OVER_BLUETOOTH)))
            }
        }
        val detail = if (dialMissed) "the iPhone did not answer over Bluetooth" else null
        // DiPlay's startup budget bounds these and ends in RetriesStopped (F1).
        if (state.maxAttempts != null) return listOf(AdapterEvent.Retrying(state.attempt, failure.reason, detail))
        unboundedRetries += 1
        if (unboundedRetries <= maxUnboundedRetries) return listOf(AdapterEvent.Retrying(unboundedRetries, failure.reason, detail))
        // A phone that was projecting and is now unreachable has left (§4: DiPlay has no
        // auto-reconnect beyond its own loop); anything else is a failure.
        val phoneGone = everConnected && failure.reason in setOf(FailureReason.BLUETOOTH, FailureReason.USB, FailureReason.LINK_TOO_WEAK)
        // Refused at once, too often to reach MIN_DIAL_MILLIS: the same advice as a silent iPhone.
        return finish(if (phoneGone) AdapterEvent.Ended(byUser = false)
            else failed(if (dialMissed && !everConnected) failure.copy(message = NOT_REACHABLE_OVER_BLUETOOTH) else failure))
    }

    private fun progress(stage: ProgressStage): AdapterEvent? {
        // Forward only within a bring-up: a later status of an earlier kind (RunningWireless after
        // the Wi-Fi details) never moves the bar back. A retry resets it (onRetrying).
        val last = lastProgress
        if (last != null && stages.indexOf(stage) <= stages.indexOf(last)) return null
        lastProgress = stage
        return AdapterEvent.Progress(stages.indexOf(stage) + 1, stages.size, stage)
    }

    private fun failed(failure: CarPlayFailure): AdapterEvent {
        lastFailure = failure
        return AdapterEvent.Failed(failure.reason, failure.message)
    }

    private fun finish(event: AdapterEvent): List<AdapterEvent> {
        finished = true
        return listOf(event)
    }

    companion object {
        const val MAX_DIAL_FAILURES = 2
        /** Dials that fail at once are no page timeouts: two were over in 4.8 s (#165) and 8.2 s (#156), and a cold stereo answered after three (#132). */
        const val MIN_DIAL_MILLIS = 12_000L
        const val NOT_REACHABLE_OVER_BLUETOOTH =
            "iPhone not reachable over Bluetooth: unlock it, check that its Bluetooth is on, or plug in a cable; " +
                "on the iPhone, this car must not be forgotten in Settings › General › CarPlay and Screen Time must allow CarPlay"
    }
}
