package com.carlink.core.connection

import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.carlink.core.core.Engine
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.KindEvidence
import com.carlink.core.diagnostics.LogMasking
import com.carlink.core.settings.WirelessPath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor

/** One session the driver or a trigger asked for. */
data class SessionRequest(
    val engine: Engine,
    val transport: Transport,
    val phoneAddress: String?,
    val phoneName: String?,
    val usbAttach: Intent? = null,
    /**
     * Experimental: Android Auto runs on this screen itself (DiAuto's Self Mode against Android
     * Auto's head unit server, 127.0.0.1:5277); no phone, no Bluetooth, no wireless path.
     * Carried as [Transport.WIRELESS] with no path, so USB unplug rules never end it.
     */
    val selfMode: Boolean = false,
    /** The engine tried first, when the phone turned out to be the other kind and CarLink switched by itself (once). */
    val correctedFrom: Engine? = null,
    /**
     * Wi-Fi Direct for this attempt only ([SessionManager.connectDirectOnce]), whatever connection type is saved.
     * CarLink's own retries copy the request and so keep it; every new request starts without it.
     */
    val directOnce: Boolean = false,
)

/** Something that must be fixed before a session can start; each has a one-tap fix in the UI. */
enum class Problem {
    BLUETOOTH_OFF,
    PHONE_NOT_PAIRED,
    WIFI_OFF,
    LOCATION_OFF,
    PERMISSIONS,
    OVERLAY,
    VPN_CONSENT,
    CARPLAY_AUTH_MISSING,
    NO_IPHONE_SELECTED,
    /** Same Wi-Fi: no saved network, or no password for a secured one. */
    SAME_WIFI_DETAILS,
    /** Same Wi-Fi: this device is not on the saved network (another one, none, or two at once). */
    SAME_WIFI_NOT_JOINED,
    /** Same Wi-Fi is chosen, and this device is on the connecting phone's own hotspot, which that phone cannot join (PhoneHotspot). */
    SAME_WIFI_PHONE_HOTSPOT,
    CAR_HOTSPOT_DETAILS,
    CAR_HOTSPOT_OFF,
    /**
     * Wireless only: this stereo's Bluetooth is an external module the app cannot reach
     * ([SessionManager.Environment.wirelessUnavailable] for the engine); USB works. No one-tap fix.
     */
    EXTERNAL_BLUETOOTH,
    /** Android 16+ lost this phone's Bluetooth key (`ACTION_KEY_MISSING`): pair again. See detect/PairingLoss. */
    PAIRING_LOST,
    /** USB phone that records audio, Microphone access (Quick settings) is off: Android blocks the USB device. */
    MIC_PRIVACY,
    /** USB phone that records video, Camera access is off. */
    CAMERA_PRIVACY,
}


/** What CarLink shows. Exactly one session exists at a time. */
sealed interface SessionState {
    data object Idle : SessionState

    /** The request cannot start until the driver fixes [problems]. */
    data class Blocked(
        val request: SessionRequest,
        val problems: List<Problem>,
        /** CarLink is switching the car hotspot on itself; the driver only needs its settings if that fails. */
        val turningOnHotspot: Boolean = false,
        /** The wireless paths this request tried before the one that is blocked. */
        val tried: List<WirelessPath> = emptyList(),
    ) : SessionState

    data class Active(
        val request: SessionRequest,
        val path: WirelessPath?,
        /** 1 for the first path, 2+ while trying the next path after a path-related failure. */
        val attempt: Int,
        val phase: Phase,
        /** Why the current phase takes long, or what the stall watchdog is doing about it; null while on time. */
        val notice: Notice? = null,
        /** How long each finished phase of this attempt took (ms), for Home's live steps. Read-only. */
        val stageMillis: Map<ProgressStage, Long> = emptyMap(),
        /** When the picture came (the manager's uptime clock), while connected; null before. Read-only. */
        val connectedAt: Long? = null,
    ) : SessionState

    data class Failed(
        val request: SessionRequest,
        val path: WirelessPath?,
        val reason: FailureReason,
        val detail: String?,
        /** The step the attempt was on when it failed (Home names it); null when it never started. */
        val stage: ProgressStage? = null,
        /** The kind the phone's own signals point to, when it is not this engine's (KindEvidence.wrongType). */
        val likelyKind: PhoneKind? = null,
        /** Wireless attempts in a row this phone did not answer, this one included. */
        val bluetoothFailures: Int = 0,
        /** The joined Wi-Fi's name when the phone did not get onto it and it may be the phone's own hotspot (PhoneHotspot). */
        val ownHotspot: String? = null,
        /** Every wireless path of this request that was tried, [path] included. */
        val tried: List<WirelessPath> = emptyList(),
    ) : SessionState

    sealed interface Phase {
        data object Starting : Phase
        data class Progress(val step: Int, val stepCount: Int, val stage: ProgressStage) : Phase
        /**
         * Retrying after [reason], on the [stage] it happened in (not back to the start), with
         * [detail] in the driver's words ("the iPhone did not answer over Bluetooth").
         */
        data class Retrying(
            val attempt: Int,
            val reason: FailureReason,
            val stage: ProgressStage = ProgressStage.WAITING_FOR_PHONE,
            val detail: String? = null,
        ) : Phase
        data object Connected : Phase
    }

    val engine: Engine?
        get() = when (this) {
            Idle -> null
            is Blocked -> request.engine
            is Active -> request.engine
            is Failed -> request.engine
        }

    /** A session is running or being set up (not idle, blocked or failed). */
    val isActive: Boolean get() = this is Active
}

/** A phase is late: what the driver is told, and the recovery under way ([action]). */
data class Notice(
    val kind: Kind,
    val stage: ProgressStage?,
    val message: String,
    val action: RecoveryAction? = null,
) {
    enum class Kind {
        /** Still waiting for the phone after [AdaptiveDeadlines.HINT_MILLIS] (or its deadline). */
        PHONE_NOT_ANSWERING,
        /** A later phase is past [AdaptiveDeadlines.HINT_MILLIS] but not yet past its deadline. */
        SLOW,
        /** A phase passed its deadline and the watchdog applied [Notice.action]. */
        RECOVERING,
    }
}

/**
 * The one place that runs sessions (design/REBUILD_V2.md §4). Main process, main thread.
 *
 * Rules, each from a failure seen on a real device or in the engine dissections:
 * - One engine at a time; a new session starts only after the previous one's stop completed
 *   (DP F14: starting early let the old teardown stop the new session's service).
 * - Wireless paths come from [WirelessPolicy], re-ordered by this phone's record
 *   ([ConnectionProfiles.rankPaths]); only a path-related failure moves to the next path, and the
 *   path that connected is remembered per phone.
 * - Automatic starts never interrupt a running session and respect the driver's pause.
 * - USB re-enumeration during a USB session is the engine's business, not a new session; a USB
 *   session ends when its phone stays unplugged past the engines' own re-enumeration.
 * - No silent waits (docs/RELIABILITY_AUDIT_2026-10-09.md K2, K4): each phase has a deadline
 *   learnt from this phone ([AdaptiveDeadlines]); the driver is told why it waits after at most
 *   [AdaptiveDeadlines.HINT_MILLIS], and a phase past its deadline gets the next recovery from
 *   [StallPlaybook] (nudge, USB re-switch, retry, fresh Wi-Fi Direct, next path, re-plug, fail).
 */
class SessionManager(
    private val adapters: Map<Engine, EngineAdapter>,
    private val environment: Environment,
    /** Writes the session's settings into the engine; may block (IPC to ":aa"). */
    private val applySettings: (SessionPlan) -> Unit,
    /** Runs [applySettings] off the main thread, in order. */
    private val worker: Executor,
    private val main: Handler = Handler(Looper.getMainLooper()),
    /** Per-phone history: path order, phase deadlines and [health]. */
    private val profiles: ConnectionProfiles = ConnectionProfiles(),
    /** Monotonic time for phase durations and deadlines. */
    private val clock: () -> Long = SystemClock::uptimeMillis,
    /** Real time passed, deep sleep included ([clock] stands still in it): only for the log's [TryRecord]. */
    private val elapsed: () -> Long = SystemClock::elapsedRealtime,
    /** Decides the performance experiments for a new connection request (docs/perf/LEDGER.md); once per request. */
    private val startPerfSession: () -> Unit = {},
) {
    /** Everything [SessionManager] reads from the device and the stored preferences. */
    interface Environment {
        val autoConnectUsb: Boolean
        val autoConnectBluetooth: Boolean
        var autoConnectPaused: Boolean

        /**
         * True when wireless [engine] cannot start on this device: its Bluetooth is an external
         * module the app cannot reach (detect/ExternalBluetoothProbe), and for Android Auto the
         * driver did not opt into the module route (CarPlay has none). Wireless requests are then
         * [Problem.EXTERNAL_BLUETOOTH] before any engine starts, and automatic wireless starts are
         * skipped. USB is never affected.
         */
        fun wirelessUnavailable(engine: Engine, phoneAddress: String? = null): Boolean = false

        /**
         * The stereo-Bluetooth probe may still change its answer (taken before the module started):
         * take it again until it is final or wireless becomes available for [engine], then call
         * [changed] on any thread. No-op when the probe is final.
         */
        fun recheckStereo(engine: Engine, changed: () -> Unit) {}

        /**
         * Calls [changed] (any thread) whenever a Wi-Fi or Ethernet network comes up or its
         * addresses change, until the returned call stops watching (#144).
         */
        fun watchNetworks(changed: () -> Unit): () -> Unit = {}

        /**
         * [request] on [path] runs over this screen's Wi-Fi client, so Wi-Fi going off ends it (#167).
         * Not the car hotspot (the client goes off while the hotspot is up, #32) nor CarPlay's Same Wi-Fi over Ethernet (#87).
         */
        fun needsWifiClient(request: SessionRequest, path: WirelessPath?): Boolean =
            DevicePreflight.needsWifiClient(request, path, sameWifiWired = false)

        /** Problems that prevent [request] on [path] (pre-flight; does not open anything). */
        fun preflight(request: SessionRequest, path: WirelessPath?): List<Problem>
        /** The name of the Wi-Fi this screen is on when it may be [request]'s phone's own hotspot ([PhoneHotspot]), else null. */
        fun possibleOwnHotspot(request: SessionRequest): String? = null
        /** Wireless paths to try for [request], in order (see [WirelessPolicy]). */
        fun wirelessPaths(request: SessionRequest): List<WirelessPath>
        /** A CarPlay attempt that never showed a picture is given up in the picture step ([CarPlayHevcMemory]). */
        fun carPlayPictureNeverCame() {}
        /** A CarPlay attempt showed its first picture ([CarPlayHevcMemory]). */
        fun carPlayPictureCame() {}
        /**
         * Remembers that [path] connected for [phoneAddress]. [once]: the driver took it for this attempt only, so it
         * is no reason to try it first next time.
         */
        fun rememberWorkingPath(engine: Engine, phoneAddress: String, path: WirelessPath, once: Boolean = false)
        /**
         * Remembers [phoneAddress] as the last phone, with its [name] and, when known for certain,
         * its [kind]. A null [kind] keeps whatever type is stored (a tap is not proof of the type).
         */
        fun rememberPhone(phoneAddress: String, kind: PhoneKind?, name: String? = null)

        /** The name to show for a phone: a generic "iPhone (2)" becomes its model once a session told us (PhoneIdentity). */
        fun phoneLabel(phoneAddress: String, name: String?): String? = name

        /**
         * A wireless [engine] start got no answer over Bluetooth: does [phoneAddress] look like the other
         * kind of phone? Null when not, or when it is proven to be [engine]'s kind.
         */
        fun wrongType(phoneAddress: String, engine: Engine): KindEvidence.WrongType? = null

        /**
         * Asks [phoneAddress] for its Bluetooth services again, unless its type is proven; calls [done] (any
         * thread) once they were read, within [SERVICES_WAIT_MILLIS]. False: nothing was asked.
         */
        fun refreshServices(phoneAddress: String, done: () -> Unit): Boolean = false

        /** [phoneAddress]'s Bluetooth link to this device is up now; false when unknown. */
        fun linked(phoneAddress: String): Boolean = false

        /** The USB serial of the phone in [attach] (readable while CarLink has USB permission for it); null when unknown. */
        fun usbSerial(attach: Intent?): String? = null

        /** How long the stereo's Bluetooth module may take to reach the phone for [request]; null when Android's radio is used. */
        fun modulePhoneWaitMillis(request: SessionRequest): Long? = null

        /** Known phones whose Bluetooth is connected to this stereo now (PhoneChoice); none where unknown. */
        fun connectedPhones(): List<PhoneOption> = emptyList()

        /** The phone the stereo's Bluetooth module reported for [engine]'s last link (address, name), if any. */
        fun modulePhone(engine: Engine): Pair<String, String?>? = null

        /**
         * A session that started over Bluetooth connected: the Bluetooth it used is the one that works on this
         * stereo ([BluetoothRouteMemory]). Not earlier: a service that only takes the Wi-Fi details proves nothing.
         * [phoneAddress] is the request's phone, null when it named none.
         */
        fun onReachedOverBluetooth(engine: Engine, phoneAddress: String?) {}

        /**
         * [engine]'s phone was not reached over the Bluetooth this request used. When the other one is worth
         * one try, that one is returned and used for this engine until [endBluetoothTry]; null: there is none.
         */
        fun tryOtherBluetooth(engine: Engine, phoneAddress: String?): BluetoothRoute? = null
        fun endBluetoothTry() {}
        fun usbPhonePresent(engine: Engine): Boolean
        /** The phone of a USB session was unplugged: bring CarLink's Home back in front. */
        fun returnHome()
        /** The screen is on (interactive); Home's automatic start waits for it, as nobody sees a start behind a dark screen. */
        fun screenOn(): Boolean = true
        /** Called when an engine becomes engaged or none is (DiAuto's key receivers follow this). */
        fun onEngaged(engine: Engine?)
        /**
         * [engine]'s session reached its picture ([AdapterEvent.Connected]), so its audio can play: the
         * stereo's audio source is claimed here, not at [onEngaged] (#126). Released by [onEngaged] (null).
         */
        fun onConnected(engine: Engine) {}
        /**
         * No projection from before this process's start remains: none was kept at start-up (none ran,
         * or each orphan was stopped or idle), or the kept one was stopped or has ended. What a session
         * of the previous process left claimed can be given back (#126).
         */
        fun onNoProjectionLeft() {}
        /**
         * [engine] stopped for a wireless recovery pause; the session goes on and reconnects. Like
         * [onEngaged] (null), except the stereo's audio source stays claimed, so its radio does not play
         * for the pause and then cut out again (#126).
         */
        fun onRecoveryPause(engine: Engine) = onEngaged(null)
        /** An attempt is about to start on [path] (null: USB): WifiDirectCrashGuard marks a Wi-Fi Direct one. */
        fun onStarting(path: WirelessPath?) {}
        fun log(message: String)

        /**
         * Work that gives [request] a head start while the previous engine stops and the engine
         * launches (wireless CarPlay: page the iPhone over Bluetooth, RELIABILITY_AUDIT K3). Calls
         * [done] (any thread) when finished; returns false when it started nothing. The engine is
         * not held for it: its own dial waits for the page ([BluetoothWarmup.awaitPage]).
         */
        fun warmUp(request: SessionRequest, done: () -> Unit): Boolean = false

        /**
         * The car hotspot is off and the driver asked CarLink to switch it on (Settings ›
         * Connection, #36): try once. Calls [done] (any thread) with whether it came on; returns
         * false when it cannot try.
         */
        fun turnOnCarHotspot(done: (Boolean) -> Unit): Boolean = false

        /** A new start, which may restart a stuck car hotspot once ([StuckHotspot]); retries and recoveries are not one. */
        fun onNewStart() {}
    }

    private val _state = MutableStateFlow<SessionState>(SessionState.Idle)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _pendingSwitch = MutableStateFlow<SessionRequest?>(null)

    /** Bluetooth phones already offered during the current session (one offer each). */
    private val offeredThisSession = mutableSetOf<String>()
    /**
     * A second phone was plugged in while another session runs: the driver is asked
     * "Switch to <phone>?" (user decision, 2026-10-09) instead of it taking over by itself.
     */
    val pendingSwitch: StateFlow<SessionRequest?> = _pendingSwitch.asStateFlow()

    /** Each known phone's connection health (success rate, time to picture, last problems). */
    val health: StateFlow<List<PhoneHealth>> get() = profiles.health

    /** An engine found projecting at start-up and left running; the next start or stop takes it down first. */
    private var keptOrphan: Engine? = null
    /** Engines found running at start-up whose fate ([keptOrphan] or stopped) is not known yet. */
    private var orphanChecks = 0

    /** Increases with every new session or stop; events from older sessions are ignored. */
    private var token = 0
    /** Wireless attempts in a row each phone did not answer, per engine and address. */
    private val bluetoothFailures = mutableMapOf<String, Int>()
    private fun failureKey(engine: Engine, address: String) = "$engine ${address.uppercase()}"

    /** The request that already tried to switch the car hotspot on: once per start, not per re-check. */
    private var hotspotTriedFor: SessionRequest? = null
    private var running: Engine? = null
    private var stopping = 0
    private val afterStop = ArrayDeque<() -> Unit>()

    /** carlink.log tags each session's lines `#s<n>`. */
    private var sessionId = 0
    /** The engine attempt that currently reports; its events alone count. */
    private var attempt: Attempt? = null
    private var nextAttemptId = 0
    /** Recoveries used in this request, per (path index, phase); a null phase is the whole attempt. */
    private val recoveries = mutableMapOf<Pair<Int, ProgressStage?>, Int>()
    /** The current request has shown a picture at least once. */
    private var everConnected = false
    /** The phone connected back (handshake or later) in the current request since its last picture (#109). */
    private var phoneAnswered = false
    /** The module phone that answered the current request (its key and name); shown through its restarts too. */
    private var answered: Pair<String, String?>? = null
    /** The one time this request changed its Bluetooth ([Environment.tryOtherBluetooth]); kept once over, so there is no second. */
    private var bluetoothTry: BluetoothTry? = null

    /** The request went on over [route] after it failed with [reason] over the other Bluetooth. */
    private class BluetoothTry(val route: BluetoothRoute, val reason: FailureReason, val detail: String?) {
        var running = true
        /** When an unanswered try is given up; set as its first attempt starts, and again after it was blocked. */
        var deadlineAt: Long? = null
        /** The phone has been linked with this screen since before the first attempt failed: that link did not help. */
        var oldLink = false
        /** The phone's new link with this screen was up at the last check ([checkLinkHere]). */
        var newLinkSeen = false
    }
    /** [AdapterEvent.Stalled] restarts used by the current request ([MAX_QUICK_RETRIES]). */
    private var quickRetries = 0
    /** Why the last quick retry was made; only means something while [quickRetries] is above 0. */
    private var quickRetryReason: FailureReason? = null
    /** Automatic restarts of a wireless Android Auto link that had worked ([MAX_WIRELESS_RECOVERIES]). */
    private var wirelessRecoveryCount = 0
    /** Recoveries of the current request after its engine's process died; a stable picture does not give these back ([MAX_ENGINE_DEATHS]). */
    private var engineDeaths = 0
    /** The wireless path the last session ran on, its phone and when it ended ([SwitchJoinPolicy]). In memory only: a switch is minutes apart. */
    private var lastPath: WirelessPath? = null
    private var lastPathPhone: String? = null
    private var lastPathEndedAt = 0L
    /** When a kept Wi-Fi Direct group was last released: Wi-Fi reads are unreliable for a moment after. */
    private var lastGroupReleaseAt = -REJOIN_RECHECK_WINDOW_MILLIS
    /** When the current projection's first picture came; a minute of it starts a fresh recovery budget. */
    private var connectedSince: Long? = null
    private var wirelessRecovery: Runnable? = null
    /** When the last session failed for good ([QUIET_AFTER_FAILURE_MILLIS]). */
    private var lastFailedAt = Long.MIN_VALUE / 2
    /** The same in [elapsed] time, which also runs while the stereo sleeps ([onCarStarted]). */
    private var lastFailedElapsed = Long.MIN_VALUE / 2
    /** The failed phones whose services are being read, by address ([readingServices]). */
    private val serviceReads = mutableMapOf<String, ServicesRead>()
    /**
     * [until]: when the read is over, in time that also runs while the stereo sleeps (a read cut off by
     * ignition off must not swallow the next drive's first link). [linkCameUp]: a link was held back.
     */
    private class ServicesRead(val failed: SessionState.Failed, var until: Long) {
        var linkCameUp = false
        lateinit var end: Runnable
    }
    /** Phones already started once for a link held back during a read; the driver's own try or a connection allows it again. */
    private val startedAfterRead = mutableSetOf<String>()
    /** Stops watching for a network while a start is blocked on one ([watchForNetwork]); null when not watching. */
    private var networkWatch: (() -> Unit)? = null
    private var networkRecheck: Runnable? = null
    /** When Wi-Fi was reported going off ([onWifiOff]); null while it is on. */
    private var wifiOffAt: Long? = null
    /** [elapsed] when Wi-Fi went off, and how long the stereo had slept when Wi-Fi Direct was chosen for one attempt. */
    private var wifiOffSince: Long? = null
    private var sleptAtDirectOnce = 0L
    /** Wi-Fi was off for longer than [SAME_DRIVE_MILLIS] since then. */
    private var wifiWasLongOff = false
    /** The wireless request held while Wi-Fi is off (#167); it starts again at attempt 1 when Wi-Fi is back. */
    private var wifiHold: SessionRequest? = null
    private val networkWaitOver = Runnable {
        if (networkWatch != null) note("no network came within ${NETWORK_WAIT_MILLIS / 1000} s; no longer watching")
        unwatchNetwork()
    }

    /** A minute of working projection starts a fresh recovery budget after a later drop. */
    private fun recordProjectionLoss() {
        if (connectedSince?.let { clock() - it >= 60_000L } == true) {
            wirelessRecoveryCount = 0
            recoveries.clear()
            quickRetries = 0
        }
        connectedSince = null
    }

    /** When the driver last stopped a session (uptime); see [onUsbPhone]. */
    private var driverStoppedAt = -REENUMERATION_WINDOW_MILLIS
    /** The engine of the USB session the driver last stopped; only its phone re-enumerates. */
    private var driverStoppedUsbEngine: Engine? = null
    /** When a USB device last left; a cable out for [HUMAN_REPLUG_GAP_MILLIS] before an attach is a person, not the engine's re-enumeration (~1 s). */
    private var lastUsbDetachAt = -HUMAN_REPLUG_GAP_MILLIS
    /** The cable left while the USB session projected (engines re-enumerate only while connecting): not the engine's doing. */
    private var usbLeftWhileProjecting = false
    /** The phone's attach after that, swallowed as a re-attach; started once if the session then ends ([restartReturnedUsbPhone]). */
    private var returnedUsbAttach: Intent? = null

    /** One engine start on one path, with its phase clock. */
    private class Attempt(
        val request: SessionRequest,
        val plan: SessionPlan,
        val paths: List<WirelessPath?>,
        val index: Int,
        val id: Int,
        now: Long,
        /** The path this phone used just before, when the driver switched type ([SwitchJoinPolicy]). */
        val switchedFrom: WirelessPath? = null,
        /** Its start by the real-time clock, for its line in the log. */
        beganAt: Long,
    ) {
        /** Adapter start (or the last loss of the picture): the whole-attempt deadline counts from here. */
        var startedAt = now
        var stage = ProgressStage.WAITING_FOR_PHONE
        var stageSince = now
        var step = 1
        var stepCount = 4
        /** Deadlines passed in the current phase. */
        var expiries = 0
        /** Android Auto's wake is under way until then: no new round in this phase before ([WAKE_MILLIS]). */
        var wakeUntil = 0L
        var hinted = false
        var totalFired = false
        var phoneSilent = false
        var connectedOnce = false
        /** The engine's screen waits for CarLink to come to front ([AdapterEvent.HostDeferred]): the phone was not asked yet. */
        var hostDeferred = false
        /** The phone was linked with this screen's own Bluetooth when it began. */
        var linkedAtStart = false
        /** The engine's last progress or retry report: its dial may have just started. */
        var engineMovedAt = now
        /** CarPlay video decoder failures before the first frame ([AdapterEvent.PictureDecoderFailed], #126). */
        var decoderFailures = 0
        /** For its line in the log when it ends ([TryRecord]): its session, start, furthest step, first picture and known ending. */
        var session = 0
        var beganAt = beganAt
        var furthest = ProgressStage.WAITING_FOR_PHONE
        var pictureMillis: Long? = null
        var endedAs: TryResult? = null
        /** The decoder failed again and again without a frame: the picture, not the link, is why none came. */
        val decoderBroken: Boolean get() = !connectedOnce && decoderFailures >= DECODER_FAILURES
    }

    /**
     * Remembers a driver stop; only a USB session's stop makes its phone re-enumerate, and only
     * when the phone was still plugged in. A phone that was already unplugged (tablet 2026-10-20:
     * unplugged, Disconnect, plugged in again) is plugged in for real next time. Nor is one listed
     * after its cable left while projecting ([cableLeft]): the session ended because of that, and the
     * listed phone is the replug (from buckydajunior's fork, 20b68f3).
     */
    private fun markDriverStop(stopped: SessionState, cableLeft: Boolean = false) {
        val active = stopped as? SessionState.Active
        driverStoppedUsbEngine = active?.request?.engine
            ?.takeIf { !cableLeft && active.request.transport == Transport.USB && environment.usbPhonePresent(it) }
        driverStoppedAt = SystemClock.uptimeMillis()
    }

    private val watchdog = Runnable { onWatchdog() }

    private val usbGoneCheck = Runnable {
        val current = _state.value as? SessionState.Active ?: return@Runnable
        if (current.request.transport != Transport.USB) return@Runnable
        if (environment.usbPhonePresent(current.request.engine)) return@Runnable
        note("USB phone for ${current.request.engine} unplugged; ending the session")
        attempt?.endedAs = TryResult.UNPLUGGED
        // Unplugging is the driver stopping: no automatic start right after (it started the
        // last wireless phone instead on the tablet, 2026-10-09).
        environment.autoConnectPaused = true
        stop()
        environment.returnHome()
    }

    init {
        // A session nobody shows (e.g. Android Auto left running in ":aa" after this process
        // restarted) is stopped: the driver must always see what runs (DA§10.6.1).
        // One still showing a picture is the driver's projection, outliving a main process the
        // system killed on a small stereo: it is kept, not cut off mid-drive (lifecycle audit #1).
        val orphans = adapters.values.filter { it.hasSession() }
        var undecided = orphans.size
        // #126: once no kept projection plays, what the previous process left claimed is given back;
        // not while a session already started (it took the kept engine over): its own end does that.
        fun noProjectionLeft() { if (keptOrphan == null && running == null && !_state.value.isActive) environment.onNoProjectionLeft() }
        fun decided() { if (--undecided == 0) noProjectionLeft() }
        if (orphans.isEmpty()) main.post { noProjectionLeft() }
        orphans.forEach { adapter ->
            stopping++
            orphanChecks++
            adapter.whenOrphanKnown { projecting ->
                main.post {
                    orphanChecks--
                    // A start the driver asked for meanwhile waits for this check: the projection it replaces goes first,
                    // or both engines would run.
                    if (projecting && !_state.value.isActive) {
                        note("kept a running ${adapter.engine} session after a restart of this process")
                        keptOrphan = adapter.engine
                        stopping--; drainAfterStop()
                    } else if (!adapter.hasSession()) {
                        // Only the engine's process was alive (e.g. prewarmed): nothing to stop.
                        stopping--; drainAfterStop()
                    } else {
                        note("stopping an orphaned ${adapter.engine} session")
                        adapter.stop { stopping--; drainAfterStop() }
                    }
                    decided()
                }
            }
        }
    }

    /**
     * An automatic start while the start-up orphan check runs waits for it ([retry] runs once it is known):
     * it would otherwise queue behind the check and then stop the projection the check kept.
     */
    private fun waitsForOrphanCheck(what: String, retry: () -> Unit): Boolean {
        if (orphanChecks == 0) return false
        note("$what: waiting for the check of the session that outlived this process")
        afterStop += retry
        return true
    }

    /**
     * A projection kept from before a restart of this process ([keptOrphan]) still runs: automatic starts leave
     * it alone, as they never interrupt a running session. Once it no longer shows a picture
     * ([EngineAdapter.keptSessionProjects]) a start goes ahead; [keptOrphan] stays until its session is gone, so
     * [stopSession] first stops what is left of it, also before a start of the other engine.
     * While it runs, a Bluetooth phone of the other engine is ignored too: no "Switch to…?" offer, as no session
     * of this process is active to offer it over.
     */
    private fun keptProjectionRuns(): Boolean {
        keptProjectionEnded()
        return keptOrphan?.let { adapters.getValue(it).keptSessionProjects() } == true
    }

    // --- Triggers ------------------------------------------------------------------------------

    /** A phone was plugged in. USB is a deliberate act, so it may replace a wireless session. */
    fun onUsbPhone(kind: PhoneKind, phoneName: String?, attach: Intent?) {
        val engine = kind.engine ?: return
        if (!environment.autoConnectUsb) return note("USB $engine phone: automatic USB start is off")
        // The first USB scan after a restart of this process finds the phone whose projection was kept.
        if (waitsForOrphanCheck("USB $engine phone") { onUsbPhone(kind, phoneName, attach) }) return
        if (keptProjectionRuns() && keptOrphan == engine) return note("USB $engine phone: its projection kept after a restart runs; not starting")
        val current = _state.value
        // Both engines re-enumerate the phone on purpose while connecting (CarPlay's
        // configuration switch, Android Auto's accessory switch); each is a new attach.
        if (current is SessionState.Active && current.request.engine == engine && current.request.transport == Transport.USB) {
            // A different phone (another serial) swapped onto the cable is not a re-enumeration:
            // the driver is offered it, and the old phone's session ends when it is found gone.
            val was = environment.usbSerial(current.request.usbAttach)
            val now = environment.usbSerial(attach)
            if (was != null && now != null && was != now) {
                note("USB $engine phone with another serial during the $engine session; asking the driver")
                _pendingSwitch.value = SessionRequest(engine, Transport.USB, null, phoneName, attach)
                return
            }
            main.removeCallbacks(usbGoneCheck)
            if (usbLeftWhileProjecting) returnedUsbAttach = attach
            return note("USB re-attach during the $engine session; left to the engine")
        }
        // Stopping a USB session re-enumerates the phone too; that is not the driver plugging in.
        // A real re-plug after stopping a wireless session (or the other phone) is honoured at once.
        val replugged = lastUsbDetachAt >= driverStoppedAt && SystemClock.uptimeMillis() - lastUsbDetachAt >= HUMAN_REPLUG_GAP_MILLIS
        if (driverStoppedUsbEngine == engine && !replugged && SystemClock.uptimeMillis() - driverStoppedAt < REENUMERATION_WINDOW_MILLIS) {
            return note("USB $engine attach right after the driver stopped; not restarting")
        }
        val request = SessionRequest(engine, Transport.USB, null, phoneName, attach)
        if (current is SessionState.Active) {
            // Plugging in the phone a wireless attempt of the same engine is still reaching is the
            // driver choosing the cable: no question (RELIABILITY_AUDIT K14: 2.5-3 s and a tap).
            // Only the same phone, by name where both sides know it: a passenger's phone plugged in to
            // charge is a different phone and is offered instead (connection audit #6).
            val sameName = phoneName == null || current.request.phoneName == null ||
                phoneName.trim().equals(current.request.phoneName.trim(), ignoreCase = true)
            if (current.request.engine == engine && current.request.transport == Transport.WIRELESS &&
                current.phase != SessionState.Phase.Connected && sameName) {
                note("USB $engine phone while the wireless $engine attempt is still connecting; switching to USB")
                _pendingSwitch.value = null
                return start(request)
            }
            note("USB $engine phone while a ${current.request.engine} session runs; asking the driver")
            _pendingSwitch.value = request
            return
        }
        start(request)
    }

    /**
     * A wake or Home found an iPhone that was routed before still on the cable while nothing runs: a
     * failed attempt, or a node Android reused across a sleep. Tried once more, as a replug would be
     * (from buckydajunior's fork, da52e22). Never during a session or a blocked start, after the
     * driver's Disconnect, right after a driver stop, or within the quiet times after a session ended or
     * failed: Home reappears right after both.
     */
    fun onUsbPhoneStillPlugged(kind: PhoneKind, phoneName: String?, attach: Intent?) {
        if (kind != PhoneKind.IPHONE || !environment.autoConnectUsb || environment.autoConnectPaused) return
        if (waitsForOrphanCheck("USB iPhone still plugged in") { onUsbPhoneStillPlugged(kind, phoneName, attach) }) return
        if (keptProjectionRuns()) return note("USB iPhone still plugged in: the projection kept after a restart runs; not starting")
        val current = _state.value
        val now = SystemClock.uptimeMillis()
        if (current.isActive || current is SessionState.Blocked || now - driverStoppedAt < REENUMERATION_WINDOW_MILLIS ||
            now - lastSessionEndedAt < HOME_AUTO_START_COOLDOWN_MILLIS || clock() - lastFailedAt < QUIET_AFTER_FAILURE_MILLIS) return
        note("USB iPhone still plugged in with nothing running; starting it again")
        start(SessionRequest(Engine.CARPLAY, Transport.USB, null, phoneName, attach))
    }

    /** The driver answered "Switch" to [pendingSwitch]. */
    fun acceptSwitch() {
        val request = _pendingSwitch.value ?: return
        _pendingSwitch.value = null
        environment.autoConnectPaused = false
        start(request)
    }

    /** The driver answered "Not now": the running session stays; the phone waits until picked. */
    fun declineSwitch() {
        _pendingSwitch.value?.let { note("driver kept the ${_state.value.engine} session") }
        _pendingSwitch.value = null
    }

    /** A USB device left. A USB session whose phone does not come back within the grace ends. */
    fun onUsbDetached() {
        lastUsbDetachAt = SystemClock.uptimeMillis()
        _pendingSwitch.value?.let { pending ->
            main.postDelayed({
                // Only a USB phone's offer leaves with the cable; a Bluetooth phone's has nothing to do with a detach.
                if (_pendingSwitch.value === pending && pending.transport == Transport.USB &&
                    !environment.usbPhonePresent(pending.engine)) _pendingSwitch.value = null
            }, USB_GONE_GRACE_MILLIS)
        }
        // A USB request that was blocked or failed belongs to the phone that left: once it stays
        // unplugged, Home shows its normal screen again instead of the old problem.
        val shown = _state.value
        val usbRequest = (shown as? SessionState.Blocked)?.request ?: (shown as? SessionState.Failed)?.request
        if (usbRequest?.transport == Transport.USB) {
            main.postDelayed({
                if (_state.value === shown && !environment.usbPhonePresent(usbRequest.engine)) {
                    note("USB phone for ${usbRequest.engine} unplugged; clearing its ${shown.javaClass.simpleName.lowercase()} state")
                    stop()
                }
            }, USB_GONE_GRACE_MILLIS)
            return
        }
        val current = shown as? SessionState.Active ?: return
        if (current.request.transport != Transport.USB) return
        // Its own phone, not another USB device (Android lists the device gone by the time of the broadcast).
        if (current.phase == SessionState.Phase.Connected && !environment.usbPhonePresent(current.request.engine)) usbLeftWhileProjecting = true
        main.removeCallbacks(usbGoneCheck)
        // While connecting, the engines re-enumerate the phone on purpose; once projecting they do
        // not, so an unplug then returns to Home almost at once (user request, 2026-10-09). A
        // session that showed a picture and is now retrying is past its re-enumeration too (K15).
        val grace = if (current.phase == SessionState.Phase.Connected || everConnected) USB_GONE_CONNECTED_GRACE_MILLIS
            else USB_GONE_GRACE_MILLIS
        main.postDelayed(usbGoneCheck, grace)
    }

    /**
     * CarLink itself is reading [address]'s services after a failure. The query pages the phone, so its
     * link comes up and Android reports it like a phone that came back: starting on that ran the failed
     * session again and again, and undid the driver's Back. The read's result is handled by
     * [onServicesRefreshed]; a start of this phone (the driver's Try again too) ends it.
     *
     * A phone the driver just turned on looks exactly the same (our page may even be what reached it), and
     * Android reports that link only once: with [linkCameUp] it is kept for [onServiceReadEnded].
     */
    fun readingServices(address: String, linkCameUp: Boolean): Boolean {
        val read = serviceReads[address.uppercase()]?.takeIf { SystemClock.elapsedRealtime() < it.until } ?: return false
        if (linkCameUp) read.linkCameUp = true
        return true
    }

    /** Reads [failed]'s phone's services while the failure shows, and decides again with them. */
    private fun readServices(phone: String, failed: SessionState.Failed) {
        forgetServiceRead(phone)
        val read = ServicesRead(failed, 0)
        read.end = Runnable { onServiceReadEnded(phone, read) }
        fun endIn(millis: Long) {
            read.until = SystemClock.elapsedRealtime() + millis
            main.removeCallbacks(read.end)
            main.postDelayed(read.end, millis)
        }
        serviceReads[phone.uppercase()] = read
        endIn(SERVICES_WAIT_MILLIS + SERVICES_GRACE_MILLIS)
        val asked = environment.refreshServices(phone) {
            main.post {
                if (serviceReads[phone.uppercase()] === read && SystemClock.elapsedRealtime() < read.until) endIn(SERVICES_GRACE_MILLIS)
                onServicesRefreshed(failed)
            }
        }
        if (!asked) forgetServiceRead(phone)
    }

    private fun forgetServiceRead(address: String) {
        serviceReads.remove(address.uppercase())?.let { main.removeCallbacks(it.end) }
    }

    /**
     * A link held back during the read, and the phone is still linked: it may have come back by itself, so
     * its failure on screen gets one more start. Only one: the link may be the query's own, and a phone
     * that is there but refuses would otherwise be read and started for ever.
     */
    private fun onServiceReadEnded(phone: String, read: ServicesRead) {
        if (serviceReads[phone.uppercase()] !== read) return
        forgetServiceRead(phone)
        if (!read.linkCameUp || !environment.linked(phone)) return
        val request = read.failed.request
        when (val s = _state.value) {
            is SessionState.Failed -> {
                // The same failure (its likely kind may have been filled in since), and nothing the driver has to decide.
                if (s.request !== request || s.reason == FailureReason.WRONG_PHONE_TYPE || !startedAfterRead.add(phone.uppercase())) return
                note("the phone is linked after its services were read; trying it once more")
            }
            // Another phone's session, never this one's own cable session: only offered there.
            is SessionState.Active -> if (s.request.phoneAddress == null) return
            else -> return // the driver went back
        }
        onBluetoothPhone(phone, if (request.engine == Engine.CARPLAY) PhoneKind.IPHONE else PhoneKind.ANDROID, request.phoneName)
    }

    /** A paired phone's Bluetooth link came up. Never interrupts a running session. */
    fun onBluetoothPhone(address: String, kind: PhoneKind, phoneName: String?) {
        val engine = kind.engine ?: return
        if (waitsForOrphanCheck("Bluetooth $engine phone") { onBluetoothPhone(address, kind, phoneName) }) return
        if (keptProjectionRuns()) return note("Bluetooth $engine phone: the projection kept after a restart runs; not starting")
        if (readingServices(address, linkCameUp = true)) return note("Bluetooth $engine phone: CarLink's own service read brought its link up; not starting")
        val failed = _state.value as? SessionState.Failed
        if (failed != null && (wirelessRecoveryCount >= MAX_WIRELESS_RECOVERIES || engineDeaths >= MAX_ENGINE_DEATHS) &&
            clock() - lastFailedAt < QUIET_AFTER_FAILURE_MILLIS &&
            failed.request.engine == engine && failed.request.transport == Transport.WIRELESS &&
            (failed.request.phoneAddress == null || failed.request.phoneAddress.equals(address, ignoreCase = true))) {
            return note("wireless recovery budget exhausted for this phone; waiting for Try again")
        }
        // Its Bluetooth coming back does not make it the other phone: the driver decides on the screen.
        if (failed?.reason == FailureReason.WRONG_PHONE_TYPE && failed.request.engine == engine &&
            failed.request.phoneAddress.equals(address, ignoreCase = true)) {
            return note("Bluetooth $engine phone: it looks like the other kind of phone; waiting for the driver")
        }
        when {
            !environment.autoConnectBluetooth -> note("Bluetooth $engine phone: automatic start is off")
            // Nothing wireless can start here; neither a start nor a switch offer would help.
            environment.wirelessUnavailable(engine, address) -> note("Bluetooth $engine phone: wireless is not available on this stereo")
            environment.autoConnectPaused -> note("Bluetooth $engine phone: paused by the driver")
            usbHolds(engine) -> note("Bluetooth $engine phone: a $engine phone is on USB; not starting wireless")
            _state.value.isActive -> {
                // Another phone reached the car while one is projecting: offer it, never take over
                // (user request, 2026-10-09: "show that a device is available to switch").
                val current = (_state.value as SessionState.Active).request
                val samePhone = current.phoneAddress?.equals(address, ignoreCase = true) == true
                if (!samePhone && _pendingSwitch.value?.phoneAddress?.equals(address, ignoreCase = true) != true &&
                    address !in offeredThisSession) {
                    offeredThisSession += address
                    note("Bluetooth $engine phone while a ${current.engine} session runs; offering a switch")
                    _pendingSwitch.value = SessionRequest(engine, Transport.WIRELESS, address, labelled(address, phoneName))
                }
            }
            else -> {
                // Another phone of the other kind connected too (both phones in the car): ask, as Home does.
                val others = environment.connectedPhones().filterNot { it.address.equals(address, ignoreCase = true) }
                val decision = PhoneChoice.decide(others + PhoneOption(address, phoneName, kind, present = true), address)
                if (decision is PhoneChoice.Decision.Ask) {
                    note("Bluetooth $engine phone while a phone of the other kind is connected too; asking the driver")
                    _pendingChoice.value = decision.phones
                } else start(SessionRequest(engine, Transport.WIRELESS, address, labelled(address, phoneName)))
            }
        }
    }

    /**
     * A phone of [engine] is plugged in and USB starts by itself: an automatic wireless start would
     * put it on Wi-Fi Direct or the car hotspot while it is on the cable (issue #4). The driver can
     * still choose wireless with Connect.
     */
    private fun usbHolds(engine: Engine) = environment.autoConnectUsb && environment.usbPhonePresent(engine)

    /**
     * This screen lost [address]'s Bluetooth pairing (detect/PairingLoss). Shown on Home as a
     * blocked request; an attempt still connecting that phone stops, since it cannot succeed.
     */
    fun onPairingLost(address: String, kind: PhoneKind, phoneName: String?) {
        val engine = kind.engine ?: return
        val current = _state.value
        if (current is SessionState.Active) {
            val samePhone = current.request.phoneAddress?.equals(address, ignoreCase = true) == true
            if (!samePhone || current.phase == SessionState.Phase.Connected) return note("Bluetooth pairing lost for another or a connected phone")
            stop()
        }
        note("$engine blocked: this screen's Bluetooth pairing with the phone was lost")
        _state.value = SessionState.Blocked(SessionRequest(engine, Transport.WIRELESS, address, labelled(address, phoneName)), listOf(Problem.PAIRING_LOST))
    }

    /**
     * Home came to the front (app opened, screen woke): start the last-used phone wirelessly, as a
     * car head unit does on power-up, so the driver does not wait for a tap. A tablet is not a
     * Bluetooth car kit, so the phone never connects to it by itself (DA§11.3). Same rules as a
     * Bluetooth wake, plus: only from idle, at most once per [HOME_AUTO_START_COOLDOWN_MILLIS].
     */
    fun onHomeShown(address: String?, kind: PhoneKind?, phoneName: String?) {
        keptProjectionEnded()
        val engine = kind?.engine ?: return
        if (address == null) return
        if (waitsForOrphanCheck("Home shown") { onHomeShown(address, kind, phoneName) }) return
        if (keptProjectionRuns()) return note("Home shown: the projection kept after a restart runs; not connecting")
        val now = SystemClock.uptimeMillis()
        when {
            !environment.autoConnectBluetooth || environment.autoConnectPaused -> return
            _state.value !is SessionState.Idle -> return
            // Waking the screen shows Home again, which asks again.
            !environment.screenOn() -> return note("Home shown: the screen is off; not connecting until it wakes")
            // No Bluetooth attempt and no Wi-Fi Direct churn on a stereo where wireless cannot start.
            environment.wirelessUnavailable(engine, address) -> return note("Home shown: wireless is not available on this stereo; not connecting")
            usbHolds(engine) -> return note("Home shown: a $engine phone is on USB; not connecting wirelessly")
            now - lastHomeAutoStart < HOME_AUTO_START_COOLDOWN_MILLIS -> return
            // Home coming back because a session just ended is not "the car started".
            now - lastSessionEndedAt < HOME_AUTO_START_COOLDOWN_MILLIS -> return
            else -> {
                lastHomeAutoStart = now
                note("Home shown: connecting the last phone ($engine)")
                start(SessionRequest(engine, Transport.WIRELESS, address, labelled(address, phoneName)))
            }
        }
    }

    /**
     * A projection kept at start-up reports no event when it ends (the driver ended it on the phone):
     * Home coming back is when that is noticed, and what it held is given back (#126).
     */
    private fun keptProjectionEnded() {
        val kept = keptOrphan ?: return
        // A session runs (or pauses to recover): its own end gives the source back, not this.
        if (running != null || _state.value.isActive) return
        if (adapters.getValue(kept).hasSession()) return
        keptOrphan = null
        note("the $kept session kept from before this process restarted has ended")
        environment.onNoProjectionLeft()
    }

    private val _pendingChoice = MutableStateFlow<List<PhoneOption>?>(null)

    /** Phones of both kinds could connect: Home asks the driver which one (PhoneChoice). */
    val pendingChoice: StateFlow<List<PhoneOption>?> = _pendingChoice.asStateFlow()

    /**
     * Home's automatic start with every phone it could connect: one phone (or the last phone) starts
     * as in [onHomeShown]; an iPhone and an Android phone both in reach make Home ask instead.
     */
    fun onHomeShown(options: List<PhoneOption>, lastPhone: String?) {
        keptProjectionEnded()
        val now = SystemClock.uptimeMillis()
        if (!environment.autoConnectBluetooth || environment.autoConnectPaused || _state.value !is SessionState.Idle) return
        if (waitsForOrphanCheck("Home shown") { onHomeShown(options, lastPhone) }) return
        if (keptProjectionRuns()) return note("Home shown: the projection kept after a restart runs; not connecting")
        if (!environment.screenOn()) return note("Home shown: the screen is off; not connecting until it wakes")
        // Phones that cannot start wirelessly here (or are on USB) are no candidates.
        val usable = options.filter { o -> o.kind.engine?.let { !environment.wirelessUnavailable(it, o.address) && !usbHolds(it) } == true }
        when (val decision = PhoneChoice.decide(usable, lastPhone)) {
            is PhoneChoice.Decision.Start -> onHomeShown(decision.phone.address, decision.phone.kind, decision.phone.name)
            is PhoneChoice.Decision.Ask -> {
                if (now - lastHomeAutoStart < HOME_AUTO_START_COOLDOWN_MILLIS) return
                if (now - lastSessionEndedAt < HOME_AUTO_START_COOLDOWN_MILLIS) return
                lastHomeAutoStart = now
                note("Home shown: ${decision.phones.size} phones of both kinds could connect; asking the driver")
                _pendingChoice.value = decision.phones
            }
            PhoneChoice.Decision.Nothing -> Unit
        }
    }

    /** The driver picked [phone] in Home's "Which phone?" question. */
    fun choosePhone(phone: PhoneOption) {
        _pendingChoice.value = null
        connect(phone.address, phone.kind, phone.name)
    }

    /** The driver closed the question: nothing starts until they pick a phone. */
    fun dismissChoice() {
        _pendingChoice.value = null
    }

    private var lastHomeAutoStart = -HOME_AUTO_START_COOLDOWN_MILLIS
    private var lastSessionEndedAt = -HOME_AUTO_START_COOLDOWN_MILLIS

    /**
     * The stereo reported ACC on (HeadUnitSignals): the car did start, so the next Home-shown start
     * is not held back by the cooldowns, which only guess that (uptime stops while the stereo sleeps,
     * so the session that ended at ACC off still looks recent). The driver's pause still holds.
     *
     * A wireless session the parked car lost ends as a failure, and Home starts only from idle: the next
     * drive then waited for a tap (#132). That failure is over; one the driver must act on stays, and so does
     * one from the last [QUIET_AFTER_FAILURE_MILLIS]: any app can send the ACC broadcast, over and over.
     */
    fun onCarStarted() {
        val failed = _state.value as? SessionState.Failed
        if (failed != null && (failed.reason in RECOVERABLE_WIRELESS_FAILURES || failed.reason in RADIO_OFF_FAILURES) &&
            elapsed() - lastFailedElapsed >= QUIET_AFTER_FAILURE_MILLIS && failed.request.transport == Transport.WIRELESS &&
            !failed.request.selfMode && environment.autoConnectBluetooth && !environment.autoConnectPaused) {
            note("the car started: the last drive's failure (${failed.reason}) no longer holds the automatic start back")
            stop()
        }
        lastHomeAutoStart = -HOME_AUTO_START_COOLDOWN_MILLIS
        lastSessionEndedAt = -HOME_AUTO_START_COOLDOWN_MILLIS
        note("the stereo reported ACC on")
    }

    /**
     * The driver asked for Android Auto on this screen ([SessionRequest.selfMode]); experimental.
     * Needs no phone, Bluetooth or Wi-Fi, so pre-flight is skipped.
     */
    fun startSelf() {
        _pendingChoice.value = null
        environment.autoConnectPaused = false
        start(SessionRequest(Engine.ANDROID_AUTO, Transport.WIRELESS, null, null, selfMode = true))
    }

    /** The driver asked for this phone. Clears the pause and replaces any running session. */
    fun connect(address: String?, kind: PhoneKind, phoneName: String?, transport: Transport = Transport.WIRELESS) {
        val engine = kind.engine ?: return
        _pendingChoice.value = null // the driver chose
        environment.autoConnectPaused = false
        address?.let { startedAfterRead -= it.uppercase() }
        // The kind came from Home's list, which may be an old guess; saving it made the guess stick
        // (an iPhone on a module stereo started as Android Auto on every tap, 2026-11-08). The
        // driver's own type pick is saved by PhonesRepository.setKind; a connection saves proof.
        address?.let { environment.rememberPhone(it, null, labelled(it, phoneName)) }
        // The same phone asked again (a second tap, Home's automatic start racing the tap): restarting
        // threw away an attempt 2 s from connected and paid a 6 s Bluetooth warm-up (tablet, 2026-10-20).
        val current = (_state.value as? SessionState.Active)?.request
        if (current != null && !current.selfMode && current.engine == engine && current.transport == transport &&
            current.phoneAddress.equals(address, ignoreCase = true)) {
            // Home says the phone isn't answering: the tap asks for a new try, as "Try again" does.
            if (attempt?.phoneSilent == true) return retry()
            return note("$engine already running for this phone; not restarting")
        }
        start(SessionRequest(engine, transport, address, labelled(address, phoneName)))
    }

    /**
     * Try the last request again (Home's "Try again", or after the driver fixed a problem). A
     * running attempt restarts, so a setting that applies at the next connection takes effect.
     */
    fun retry() {
        val request = when (val s = _state.value) {
            is SessionState.Blocked -> s.request
            is SessionState.Failed -> s.request
            is SessionState.Active -> {
                // "Not answering" appears while the engine's own retry dial is under way; a tap 1.5 s into it
                // restarted a dial whose Bluetooth link had just come up (tablet 2026-12-01 #s10/#s11).
                val a = attempt
                if (a != null && a.phoneSilent && clock() - a.engineMovedAt < RETRY_GRACE_MILLIS)
                    return note("Try again ignored: the engine started a new dial ${clock() - a.engineMovedAt} ms ago")
                s.request
            }
            else -> return
        }
        environment.autoConnectPaused = false
        request.phoneAddress?.let { startedAfterRead -= it.uppercase() }
        start(request)
    }

    /**
     * "Use Wi-Fi Direct once": the failed or blocked wireless request starts again over Wi-Fi Direct. The saved
     * connection type stays, and applies again from the next request on.
     */
    fun connectDirectOnce() {
        val request = _state.value.takeIf { it is SessionState.Blocked || it is SessionState.Failed }?.request ?: return
        if (request.transport != Transport.WIRELESS || request.selfMode) return
        note("Wi-Fi Direct for this attempt only")
        sleptAtDirectOnce = elapsed() - clock()
        wifiWasLongOff = false
        // Wi-Fi may be off already (its hotspot runs, on some stereos): only the time from this choice on counts.
        if (wifiOffSince != null) wifiOffSince = elapsed()
        environment.autoConnectPaused = false
        request.phoneAddress?.let { startedAfterRead -= it.uppercase() }
        start(request.copy(directOnce = true))
    }

    /** The driver saved a Wi-Fi name and password: a wireless request that failed starts again with them (true). A blocked one checks by itself ([onSettingsChanged]). */
    fun onWifiDetailsSaved(): Boolean {
        val failed = _state.value as? SessionState.Failed ?: return false
        if (failed.request.transport != Transport.WIRELESS || failed.request.selfMode) return false
        retryUsualWay()
        return true
    }

    /** After [connectDirectOnce] failed: the same request with the saved connection type again. */
    fun retryUsualWay() {
        val request = _state.value.takeIf { it is SessionState.Blocked || it is SessionState.Failed }?.request ?: return
        environment.autoConnectPaused = false
        request.phoneAddress?.let { startedAfterRead -= it.uppercase() }
        start(request.copy(directOnce = false))
    }

    /**
     * [request], without its [SessionRequest.directOnce] once that attempt's drive is over: a request can wait
     * through the stereo's sleep (held for Wi-Fi, #167, or in a recovery's pause) and start the next morning.
     */
    private fun ofThisDrive(request: SessionRequest): SessionRequest {
        if (!request.directOnce || !wifiWasLongOff && elapsed() - clock() - sleptAtDirectOnce <= SAME_DRIVE_MILLIS) return request
        note("Wi-Fi Direct was for one attempt on an earlier drive; using the saved connection type")
        return request.copy(directOnce = false)
    }

    /** The driver forgot this phone: its connection record and its misses go, so nothing stale meets it when it is paired again. */
    fun forgetPhone(phoneAddress: String) {
        profiles.forget(phoneAddress)
        forgetServiceRead(phoneAddress) // and nothing starts it again after the read
        Engine.entries.forEach { bluetoothFailures.remove(failureKey(it, phoneAddress)) }
        startedAfterRead -= phoneAddress.uppercase()
    }

    /**
     * The driver changed a setting (a Wi-Fi password, the [connectionType]): a blocked request
     * checks again at once, so the fix shows without a Try again.
     */
    fun onSettingsChanged(connectionType: Boolean = false) {
        val blocked = _state.value as? SessionState.Blocked ?: return
        // The car hotspot is being switched on: its answer starts the session; a check now would cancel it
        // and show "the car hotspot is off" for good. Another connection type no longer waits for it.
        if (blocked.turningOnHotspot && !connectionType) return
        note("settings changed; checking the blocked request again")
        if (connectionType) return retryUsualWay()
        retry()
    }

    /** The driver chose a Bluetooth on Home: a start that is blocked, or that did not reach the phone, goes ahead with it. */
    fun onBluetoothChosen() {
        val failed = _state.value as? SessionState.Failed ?: return onSettingsChanged()
        if (failed.request.transport != Transport.WIRELESS || failed.reason !in NOT_REACHED_FAILURES) return
        note("Bluetooth chosen on Home; trying the failed request again")
        retry()
    }

    /** Microphone/Camera access may have been switched: a USB request blocked on it starts once the switch no longer blocks it. */
    fun onPrivacyMayHaveChanged() {
        val s = _state.value as? SessionState.Blocked ?: return
        val privacy = listOf(Problem.MIC_PRIVACY, Problem.CAMERA_PRIVACY)
        if (s.problems.none { it in privacy } || environment.preflight(s.request, null).any { it in privacy }) return
        note("Microphone/Camera access changed; checking the blocked request again")
        retry()
    }

    /** The stereo-Bluetooth probe changed: a start blocked on the external module starts once wireless is available. */
    fun onStereoProbe() {
        val s = _state.value as? SessionState.Blocked ?: return
        if (Problem.EXTERNAL_BLUETOOTH !in s.problems || environment.wirelessUnavailable(s.request.engine, s.request.phoneAddress)) return
        note("stereo Bluetooth probe changed; starting the blocked request again")
        start(s.request)
    }

    /**
     * The driver closed a failure or a blocked start ("Back"): Home shows its normal screen again.
     * Unlike [retry] it starts nothing, and it stamps the end time so Home coming back to the front
     * does not start the last phone at once ([HOME_AUTO_START_COOLDOWN_MILLIS]). No driver pause.
     */
    fun dismissFailure() {
        val s = _state.value
        if (s !is SessionState.Failed && !(s is SessionState.Blocked && !s.turningOnHotspot)) return
        note("driver dismissed the ${s.javaClass.simpleName.lowercase()} screen")
        lastSessionEndedAt = SystemClock.uptimeMillis()
        stop()
    }

    /** The driver cancelled or disconnected: stop, and pause automatic starts until they connect. */
    fun disconnect() {
        note("driver disconnect")
        environment.autoConnectPaused = true
        val wasActive = _state.value.isActive
        markDriverStop(_state.value)
        stopSession(driver = true)
        // Leave the driver on CarLink's Home, not the system launcher the projection returns to.
        if (wasActive) environment.returnHome()
    }

    /** Stops whatever runs and goes idle. */
    fun stop() = stopSession(driver = false)

    /**
     * Removes the Wi-Fi Direct group Android Auto kept after a driver Disconnect (Bluetooth or Wi-Fi
     * off, the phone's Bluetooth gone: [phoneAddress]). The grace timer in ":aa" is the backstop.
     */
    fun releaseKeptGroup(reason: String, phoneAddress: String? = null): Boolean {
        if (running == Engine.ANDROID_AUTO || !adapters.getValue(Engine.ANDROID_AUTO).hasKeptGroup(phoneAddress)) return false
        note("releasing kept Wi-Fi Direct group (reason=$reason)")
        lastGroupReleaseAt = clock()
        stopEngine(Engine.ANDROID_AUTO)
        return true
    }

    /**
     * Wi-Fi went off (FYT stereos switch Wi-Fi and Wi-Fi Direct off at ACC off, #167). A wireless
     * session, or its recovery, cannot work until it is back: it is held as blocked on
     * [Problem.WIFI_OFF] with no failure counted, instead of the engine burning its retries on a
     * dead radio and carrying the last one through the stereo's sleep. A drop the engine reported
     * as a failure at most [RADIOS_OFF_WINDOW_MILLIS] before this is the same radios-off. Only a
     * path on the Wi-Fi client is held ([Environment.needsWifiClient]): both engines switch the
     * car hotspot on during a start, which turns the client off. USB and self mode are not touched.
     */
    fun onWifiOff() {
        if (wifiOffAt == null) { wifiOffAt = clock(); wifiOffSince = elapsed() }
        val (request, path) = when (val s = _state.value) {
            is SessionState.Active -> (attempt?.request ?: s.request) to (attempt?.plan?.path ?: s.path)
            is SessionState.Failed ->
                if (clock() - lastFailedAt <= RADIOS_OFF_WINDOW_MILLIS) s.request to s.path else return
            else -> return
        }
        if (request.transport != Transport.WIRELESS || request.selfMode || !environment.needsWifiClient(request, path)) return
        holdForWifi(request)
    }

    /**
     * Wi-Fi is on again: a session held by [onWifiOff] starts again at attempt 1 on a fresh path once
     * the radio settled ([NETWORK_SETTLE_MILLIS]); anything else blocked checks again at once.
     */
    fun onWifiOn() {
        wifiOffAt = null
        if (wifiOffSince?.let { elapsed() - it > SAME_DRIVE_MILLIS } == true) wifiWasLongOff = true
        wifiOffSince = null
        val held = wifiHold
        if (held == null || (_state.value as? SessionState.Blocked)?.request !== held) return onSettingsChanged()
        note("Wi-Fi is back; starting the held ${held.engine} session again")
        networkRecheck?.let(main::removeCallbacks)
        val holdToken = token
        val resume = Runnable {
            networkRecheck = null
            if (holdToken != token || wifiHold !== held || wifiOffAt != null || environment.autoConnectPaused) return@Runnable
            val request = ofThisDrive(held)
            begin(request, pathsFor(request), index = 0, token, warm = true)
        }
        networkRecheck = resume
        main.postDelayed(resume, NETWORK_SETTLE_MILLIS)
    }

    private fun holdForWifi(request: SessionRequest) {
        note("Wi-Fi went off during the ${request.engine} session; holding it until Wi-Fi is back (not a failure)")
        sessionId++ // the restart is a new session in the log
        hotspotTriedFor = null // and gets its own automatic switch-on of the car hotspot
        environment.onNewStart()
        unwatchNetwork()
        wirelessRecovery?.let(main::removeCallbacks)
        wirelessRecovery = null
        connectedSince = null
        token++
        val groupUp = attempt?.plan?.path == WirelessPath.WIFI_DIRECT
        endAttempt(TryResult.WIFI_OFF)
        val engine = running
        running = null
        environment.onEngaged(null)
        endBluetoothTry()
        bluetoothTry = null
        if (engine != null) stopEngine(engine, groupUp = groupUp)
        // Not a failure: no quiet time after it, and the restart is a fresh request (attempt 1, full budgets).
        lastFailedAt = Long.MIN_VALUE / 2
        recoveries.clear()
        everConnected = false
        phoneAnswered = false
        answered = null
        quickRetries = 0
        wirelessRecoveryCount = 0
        wifiHold = request
        _state.value = SessionState.Blocked(request, listOf(Problem.WIFI_OFF))
        watchForNetwork(request, pathsFor(request), 0, token)
    }

    private fun stopSession(driver: Boolean) {
        wifiHold = null
        unwatchNetwork()
        wirelessRecovery?.let(main::removeCallbacks)
        wirelessRecovery = null
        connectedSince = null
        if (_state.value.isActive) lastSessionEndedAt = SystemClock.uptimeMillis()
        // An offer from a Bluetooth phone must not outlive the session (a late tap started a phone that left);
        // a USB phone still plugged in is offered again on its next attach.
        if (_pendingSwitch.value?.transport != Transport.USB) _pendingSwitch.value = null
        offeredThisSession.clear()
        token++
        val keepsGroup = driver && attempt?.plan?.let { it.engine == Engine.ANDROID_AUTO && it.transport == Transport.WIRELESS && !it.selfMode } == true
        attempt?.let { lastPath = it.plan.path; lastPathPhone = it.request.phoneAddress; lastPathEndedAt = clock() }
        val groupUp = attempt?.plan?.path == WirelessPath.WIFI_DIRECT
        endAttempt(attempt?.endedAs ?: if (driver) TryResult.DRIVER else TryResult.STOPPED)
        main.removeCallbacks(usbGoneCheck)
        endBluetoothTry()
        bluetoothTry = null
        val engine = running
        _state.value = SessionState.Idle
        keptOrphan?.let { kept ->
            if (kept != engine) stopEngine(kept) // else the adapter refuses the next start
            keptOrphan = null
            // #126: what it held is given back; a running session's engine gives it back below.
            if (engine == null) environment.onNoProjectionLeft()
        }
        if (engine != null) {
            running = null
            environment.onEngaged(null)
            stopEngine(engine, driverGrace = keepsGroup, groupUp = groupUp)
        }
        drainAfterStop()
    }

    // --- Sessions ------------------------------------------------------------------------------

    /** The running session's phone told us its real name (CarPlay SETUP): show it from now on, in this same session. */
    fun onPhoneIdentified(address: String) = main.post {
        val s = _state.value as? SessionState.Active ?: return@post
        val r = s.request
        // A cable session has no Bluetooth address of its own: the CarPlay phone's deviceId is its Bluetooth MAC.
        val usbCarPlay = r.phoneAddress == null && r.engine == Engine.CARPLAY && r.transport == Transport.USB
        if (!usbCarPlay && r.phoneAddress?.equals(address, ignoreCase = true) != true) return@post
        if (usbCarPlay) environment.rememberPhone(address, PhoneKind.IPHONE, null) // listed and "last used" from now on
        val name = labelled(address, r.phoneName)
        if (name != r.phoneName) _state.value = s.copy(request = r.copy(phoneName = name))
    }

    private fun labelled(address: String?, name: String?): String? = address?.let { environment.phoneLabel(it, name) } ?: name

    private fun decidePerfExperiments() {
        runCatching { startPerfSession() }.onFailure { Log.w(TAG, "could not decide the perf experiments", it) }
    }

    private fun start(asked: SessionRequest) {
        val request = ofThisDrive(asked)
        request.phoneAddress?.let(::forgetServiceRead)
        _pendingChoice.value = null // a phone is starting: an open "Which phone?" is answered
        sessionId++
        WiredDrops.newSession()
        note("start ${request.engine} ${request.transport} known=${request.phoneAddress != null}")
        environment.onNewStart()
        usbLeftWhileProjecting = false
        returnedUsbAttach = null
        stop()
        recoveries.clear()
        everConnected = false
        phoneAnswered = false
        answered = null
        quickRetries = 0
        engineDeaths = 0
        wirelessRecoveryCount = 0
        // Before any engine, warm-up or path: a wireless start cannot work on this stereo.
        if (request.transport == Transport.WIRELESS && !request.selfMode && environment.wirelessUnavailable(request.engine, request.phoneAddress)) {
            note("${request.engine} blocked: wireless is not available on this stereo (external Bluetooth module)")
            _state.value = SessionState.Blocked(request, listOf(Problem.EXTERNAL_BLUETOOTH))
            // A probe taken while the car woke said "external module"; the next one, a second later,
            // did not, and the start stayed blocked for 20 min (a contributor's log, 2026-11-15).
            val blockedToken = token
            environment.recheckStereo(request.engine) { main.post { if (blockedToken == token) onStereoProbe() } }
            return
        }
        // CarLink perf: the experiments (and the A/B arm) are decided here, once per connection
        // request, and kept across retries, recoveries and path fall-backs of that request.
        decidePerfExperiments()
        val paths = pathsFor(request)
        // A kept Android Auto group (grace after Disconnect) is released before any start that does not
        // reuse it, and before the preflight: it hides the joined Wi-Fi (Same Wi-Fi blocked, tablet
        // 2026-12-01) and CarPlay's Wi-Fi Direct would find the radio taken.
        val reusesGroup = request.engine == Engine.ANDROID_AUTO && request.transport == Transport.WIRELESS && !request.selfMode &&
            paths[0] == WirelessPath.WIFI_DIRECT
        val releasing = !reusesGroup && releaseKeptGroup("${request.engine} ${request.transport} ${paths[0] ?: ""} start")
        val startToken = token
        // Only a release holds the start back; any other stop still overlaps the warm-up and preflight.
        if (releasing) whenEnginesStopped { if (startToken == token) begin(request, paths, index = 0, startToken, warm = true) }
        else begin(request, paths, index = 0, startToken, warm = true)
    }

    /** The paths to try for [request] in order: the policy's, re-ordered by this phone's record; USB and self mode have one, null. */
    private fun pathsFor(request: SessionRequest): List<WirelessPath?> =
        if (request.directOnce) listOf(WirelessPath.WIFI_DIRECT)
        else if (request.transport == Transport.WIRELESS && !request.selfMode) {
            val policy = environment.wirelessPaths(request)
            profiles.rankPaths(request, policy).also {
                if (it != policy) note("wireless paths $policy re-ordered by this phone's record: $it")
            }
        } else listOf(null)

    /**
     * Pages an iPhone over Bluetooth from the moment wireless CarPlay is chosen (RELIABILITY_AUDIT
     * plan item 7), in parallel with the previous engine's stop and the projection's launch.
     */
    private fun warmUp(request: SessionRequest) {
        if (request.engine != Engine.CARPLAY || request.transport != Transport.WIRELESS || request.phoneAddress == null) return
        val sessionToken = token
        val started = clock()
        val began = environment.warmUp(request) {
            main.post { if (sessionToken == token) note("Bluetooth warm-up finished in ${clock() - started} ms") }
        }
        if (began) note("paging the iPhone over Bluetooth while CarPlay starts")
    }

    /**
     * [request] as the screens show it while the session is [SessionState.Active]: as the phone that answered.
     * This attempt and its restarts still dial what was asked for, and a failure names that phone again. Only
     * [retry] during an active session starts with the phone shown.
     */
    private fun shown(request: SessionRequest) = answered?.let { (key, name) ->
        request.copy(phoneAddress = key, phoneName = name ?: request.phoneName)
    } ?: request

    private fun begin(
        request: SessionRequest,
        paths: List<WirelessPath?>,
        index: Int,
        sessionToken: Int,
        phase: SessionState.Phase = SessionState.Phase.Starting,
        notice: Notice? = null,
        warm: Boolean = false,
    ) {
        val path = paths[index]
        val problems = if (request.selfMode) emptyList() else environment.preflight(request, path)
        // WifiManager.connectionInfo reads "not joined" for a moment while Wi-Fi settles after a Wi-Fi
        // Direct group is removed (tablet 2026-12-01: the station never left "Home"): look again first.
        if (Problem.SAME_WIFI_NOT_JOINED in problems && clock() - lastGroupReleaseAt < REJOIN_RECHECK_WINDOW_MILLIS) {
            note("Wi-Fi reads as not joined right after the Wi-Fi Direct group went; checking again")
            _state.value = SessionState.Active(shown(request), path, index + 1, phase, notice)
            main.postDelayed({
                if (sessionToken == token) begin(request, paths, index, sessionToken, phase, notice, warm)
            }, REJOIN_RECHECK_MILLIS)
            return
        }
        if (problems.isNotEmpty()) {
            note("${request.engine} blocked on ${where(path, request.selfMode)}: $problems")
            bluetoothTry?.deadlineAt = null // the phone was not asked meanwhile
            // A path switch that ended here left the engine engaged; a recovery resume blocked after the
            // not-joined re-check still has running set, and must give the stereo's audio source back (#126).
            environment.onEngaged(null)
            val blocked = SessionState.Blocked(request, problems, tried = paths.take(index).filterNotNull())
            _state.value = blocked
            // The hotspot was the only thing missing: switch it on and start again (once per start).
            if (problems == listOf(Problem.CAR_HOTSPOT_OFF) && hotspotTriedFor !== request) {
                hotspotTriedFor = request
                // Home shows "Turning on the car hotspot…", not the error, while the switch runs.
                val switching = blocked.copy(turningOnHotspot = true)
                _state.value = switching
                val trying = environment.turnOnCarHotspot { on ->
                    main.post {
                        // Only over the very state it set: anything since (a lost pairing, a stop) wins.
                        if (sessionToken != token || _state.value !== switching) return@post
                        note(if (on) "car hotspot is on; starting again" else "could not switch the car hotspot on")
                        if (on) begin(request, paths, index, sessionToken, phase, notice, warm)
                        else _state.value = blocked
                    }
                }
                if (trying) note("switching the car hotspot on") else _state.value = blocked
            }
            if (problems.all { it in NETWORK_PROBLEMS }) watchForNetwork(request, paths, index, sessionToken) else unwatchNetwork()
            return
        }
        unwatchNetwork()
        wifiHold = null
        // Only past the preflight: paging a blocked iPhone brought its Bluetooth link up, which
        // started the same blocked session again, several times a second (issue #20).
        if (warm) warmUp(request)
        val plan = SessionPlan(request.engine, request.transport, path, request.phoneAddress, request.phoneName,
            request.usbAttach, attempt = index + 1, selfMode = request.selfMode)
        _state.value = SessionState.Active(shown(request), path, index + 1, phase, notice)
        running = request.engine
        environment.onEngaged(request.engine)
        main.removeCallbacks(usbGoneCheck)
        var releasedKept = false
        var askedAgain = false
        lateinit var restart: () -> Unit
        fun startWhenFree() = whenEnginesStopped {
            if (sessionToken != token) return@whenEnginesStopped
            // Nothing is stopping, yet the engine still holds a session: one kept after this process restarted
            // (init) that this manager never adopted. Starting over it threw in the adapter; stop it first, once.
            if (!releasedKept && adapters.getValue(plan.engine).hasSession()) {
                releasedKept = true
                if (keptOrphan == plan.engine) keptOrphan = null // this session owns it now (#126)
                note("stopping the ${plan.engine} session kept from before this process restarted")
                stopEngine(plan.engine)
                return@whenEnginesStopped Unit.also { restart.invoke() }
            }
            worker.execute {
                val refused = runCatching { applySettings(plan) }.onFailure { Log.w(TAG, "could not apply settings", it) }
                    .exceptionOrNull() as? com.carlink.core.engine.EngineSettingsException
                main.post {
                    if (sessionToken != token) return@post
                    // After boot a slow stereo can need longer than the deadline to start ":aa"; a recovery has its own tries.
                    if (refused != null && !everConnected && !askedAgain) {
                        askedAgain = true
                        note("${plan.engine} did not take its settings in time; trying once more")
                        restart()
                        return@post
                    }
                    val now = clock()
                    val previous = lastPath.takeIf { lastPathPhone == request.phoneAddress }
                    val switch = SwitchJoinPolicy.decide(previous, now - lastPathEndedAt, path, 0)
                    val a = Attempt(request, plan, paths, index, ++nextAttemptId, now, switch.switchedFrom, elapsed())
                    a.session = sessionId
                    a.linkedAtStart = bluetoothTry == null && usesBluetooth(a) && linkedHere(request)
                    attempt = a
                    unansweredTry()?.let { if (it.deadlineAt == null) it.deadlineAt = now + tryMillis(it.route) }
                    note("${plan.engine} starting on ${where(path, plan.selfMode)} (attempt ${plan.attempt}, previous path ${previous ?: "none"})")
                    if (switch.switchedFrom != null) {
                        note("switching from ${switch.switchedFrom}: allowing at least ${SwitchJoinPolicy.FLOOR_MILLIS / 1000} s for the phone to move networks")
                    }
                    if (refused != null) return@post onEvent(a, AdapterEvent.Failed(FailureReason.ENGINE_STOPPED, refused.message))
                    environment.onStarting(plan.path)
                    adapters.getValue(plan.engine).start(if (switch.switchedFrom != null) plan.copy(joinGraceMillis = switch.deadlineMillis) else plan) { event -> main.post { onEvent(a, event) } }
                    armWatchdog()
                }
            }
        }
        restart = { startWhenFree() }
        startWhenFree()
    }

    private fun onEvent(a: Attempt, event: AdapterEvent) {
        if (attempt !== a) return
        // Not progress: the engine keeps reconfiguring a decoder that cannot open the picture (#126).
        if (event is AdapterEvent.PictureDecoderFailed) {
            if (++a.decoderFailures == DECODER_FAILURES) note("${a.plan.engine}: the video decoder failed $DECODER_FAILURES times without a picture (${event.detail})")
            return
        }
        val current = _state.value as? SessionState.Active ?: return
        val request = a.request
        val plan = a.plan
        a.engineMovedAt = clock()
        when (event) {
            is AdapterEvent.Progress -> onProgress(a, current, event)
            is AdapterEvent.HostDeferred -> {
                a.hostDeferred = event.waiting
                if (event.waiting) main.removeCallbacks(watchdog)
                else {
                    // The attempt's clock starts when the screen opens, not when it was asked to.
                    val now = clock()
                    a.startedAt = now
                    if (!a.connectedOnce) a.beganAt = elapsed()
                    a.totalFired = false
                    unansweredTry()?.let { it.deadlineAt = now + tryMillis(it.route) }
                    enterStage(a, a.stage, now)
                    armWatchdog()
                }
            }
            is AdapterEvent.Retrying -> {
                val now = clock()
                if (current.phase == SessionState.Phase.Connected) {
                    recordProjectionLoss()
                    // The picture was lost and the engine reconnects: a new wait, with fresh deadlines.
                    a.startedAt = now
                    a.totalFired = false
                    enterStage(a, ProgressStage.WAITING_FOR_PHONE, now)
                }
                if (endedAsWrongType(a, event.reason)) return
                val detail = event.detail ?: event.reason.retryText(plan.engine)
                note("${plan.engine} retrying at ${a.stage} (attempt ${event.attempt}, ${event.reason}: $detail)")
                val lost = current.phase == SessionState.Phase.Connected
                _state.value = current.copy(phase = SessionState.Phase.Retrying(event.attempt, event.reason, a.stage, detail),
                    stageMillis = if (lost) emptyMap() else current.stageMillis, connectedAt = if (lost) null else current.connectedAt)
                armWatchdog()
            }
            AdapterEvent.Connected -> {
                val now = clock()
                main.removeCallbacks(watchdog)
                usbLeftWhileProjecting = false // the engine got the phone back itself
                returnedUsbAttach = null
                val took = now - a.startedAt
                if (!a.connectedOnce) {
                    a.connectedOnce = true
                    a.pictureMillis = elapsed() - a.beganAt
                    if (plan.engine == Engine.CARPLAY) environment.carPlayPictureCame()
                    profiles.recordStage(request, plan.path, a.stage, now - a.stageSince)
                    profiles.recordSuccess(request, plan.path, took)
                }
                if (!everConnected && usesBluetooth(a)) environment.onReachedOverBluetooth(plan.engine, request.phoneAddress)
                endBluetoothTry() // recorded: from here on a failure is the session's own
                everConnected = true
                phoneAnswered = false
                request.phoneAddress?.let {
                    bluetoothFailures.remove(failureKey(plan.engine, it))
                    startedAfterRead -= it.uppercase()
                }
                if (connectedSince == null) connectedSince = now
                note("${plan.engine} connected on ${where(plan.path, plan.selfMode)} in $took ms")
                environment.onConnected(plan.engine) // its audio can play from here (#126)
                if (plan.path != null && request.phoneAddress != null) {
                    environment.rememberWorkingPath(plan.engine, request.phoneAddress, plan.path, once = request.directOnce)
                }
                val kind = if (plan.engine == Engine.CARPLAY) PhoneKind.IPHONE else PhoneKind.ANDROID
                request.phoneAddress?.let { environment.rememberPhone(it, kind, request.phoneName) }
                // A phone reached through the stereo's module is remembered with the module's own report.
                val modulePhone = environment.modulePhone(plan.engine)
                modulePhone?.let { (address, name) ->
                    if (address != request.phoneAddress) {
                        // Its path too: without one the phone list took it for a phone on the cable (#97).
                        if (plan.engine == Engine.ANDROID_AUTO && plan.path != null) environment.rememberWorkingPath(plan.engine, address, plan.path, once = request.directOnce)
                        environment.rememberPhone(address, kind, name)
                    }
                }
                // Show the phone that answered, not the one asked for (or none): the module connects whichever is there.
                if (plan.engine == Engine.ANDROID_AUTO) modulePhone?.let { answered = it }
                _state.value = current.copy(request = shown(current.request), phase = SessionState.Phase.Connected, notice = null, connectedAt = connectedSince,
                    stageMillis = if (current.stageMillis.containsKey(a.stage)) current.stageMillis
                    else current.stageMillis + (a.stage to now - a.stageSince))
            }
            is AdapterEvent.Stalled -> {
                val now = clock()
                note("${plan.engine} stuck at ${a.stage} after ${now - a.stageSince} ms: ${event.detail}")
                noPicture(a)
                // A restart would drop the head unit server's only connection (it stays deaf after).
                if (plan.path == WirelessPath.HEADUNIT_SERVER) return
                if (event.reason == FailureReason.PHONE_DID_NOT_JOIN && quickRetries > 0 &&
                    (quickRetryReason == event.reason || quickRetries >= MAX_QUICK_RETRIES)) {
                    // Refused again, or no fresh start left: its Wi-Fi is off or it won't take this network, which only the driver can change.
                    return failSession(a, event.reason, event.detail)
                }
                if (quickRetries < MAX_QUICK_RETRIES) {
                    quickRetries++
                    quickRetryReason = event.reason
                    profiles.recordFailure(request, plan.path, event.reason.name, a.stage, event.detail)
                    replaceAttempt(a, a.index, SessionState.Phase.Retrying(a.index + 1, event.reason, a.stage, event.detail), notice = null)
                } else {
                    // Out of quick restarts: the phase's playbook decides now, not at its deadline.
                    a.expiries++
                    recover(a, a.stage, now - a.stageSince, stageDeadline(a))
                }
            }
            is AdapterEvent.Restart -> {
                note("${plan.engine} restarting on ${where(plan.path, plan.selfMode)}: ${event.detail}")
                // The session ran, so its Wi-Fi Direct group works: the restart reads it instead of making one.
                replaceAttempt(a, a.index, SessionState.Phase.Starting, notice = null, networkSuspect = false)
            }
            is AdapterEvent.Ended -> {
                note("${plan.engine} session ended${if (event.byUser) " by the driver" else ""}")
                a.endedAs = if (event.byUser) TryResult.DRIVER else TryResult.PHONE_LEFT
                // The phone left (unplugged, or gone from the car's Wi-Fi and Bluetooth): Home, not
                // the engine's waiting screen.
                if (!event.byUser && (request.transport == Transport.WIRELESS || !environment.usbPhonePresent(plan.engine))) {
                    environment.returnHome()
                }
                if (event.byUser) environment.autoConnectPaused = true
                // Stopping re-enumerates a phone still on USB; that attach is not a new plug-in, by
                // the driver's stop or the engine's own end alike (else: restart loop).
                markDriverStop(current, cableLeft = !event.byUser && usbLeftWhileProjecting)
                // The driver's exit from the car (Back, exit menu) is a Disconnect: same kept group, same speed on reconnect.
                // A wireless Android Auto phone that ended by itself but is still on Bluetooth gets the same grace (a relaunch
                // from the phone within 30 s adopts the group). Failures never keep it (they are not Ended).
                val phoneNearby = !event.byUser && plan.engine == Engine.ANDROID_AUTO && request.transport == Transport.WIRELESS &&
                    request.phoneAddress != null && environment.connectedPhones().any { it.address.equals(request.phoneAddress, ignoreCase = true) }
                if (event.byUser || phoneNearby) stopSession(driver = true) else stop()
                if (!event.byUser) restartReturnedUsbPhone(request)
            }
            is AdapterEvent.PictureDecoderFailed -> Unit // handled above
            is AdapterEvent.Failed -> {
                if (endedAsWrongType(a, event.reason)) return
                profiles.recordFailure(request, plan.path, event.reason.name, a.stage, event.detail)
                // A link that worked before is retried on the same path first (bounded).
                if (scheduleWirelessRecovery(a, event.reason, event.detail)) return
                val next = a.index + 1
                if (event.reason.pathRelated && next < a.paths.size) {
                    note("${plan.engine} on ${plan.path} failed (${event.reason}${event.detail?.let { ": $it" } ?: ""}); trying ${a.paths[next]}")
                    // Same session for the driver: keep showing progress, not a failure.
                    replaceAttempt(a, next, SessionState.Phase.Retrying(next + 1, event.reason, a.stage,
                        event.detail ?: event.reason.retryText(plan.engine)), notice = null)
                } else {
                    failSession(a, event.reason, event.detail)
                }
            }
        }
    }

    private fun onProgress(a: Attempt, current: SessionState.Active, event: AdapterEvent.Progress) {
        val now = clock()
        val stage = ConnectionProfiles.normalize(event.stage)
        a.step = event.step
        a.stepCount = event.stepCount
        var notice = current.notice
        var stageMillis = current.stageMillis
        if (order(stage) >= order(ProgressStage.HANDSHAKE)) phoneAnswered = true
        if (stage != a.stage) {
            if (order(stage) > order(a.stage)) {
                stageMillis = stageMillis + (a.stage to now - a.stageSince)
                // Real progress: the phase that ended is a sample for this phone's deadlines, and
                // whatever the driver was told about it no longer applies.
                if (!a.connectedOnce) profiles.recordStage(a.request, a.plan.path, a.stage, now - a.stageSince)
                notice = null
                a.phoneSilent = false
            }
            enterStage(a, stage, now)
            armWatchdog()
        }
        val shown = if (a.phoneSilent && stage == ProgressStage.WAITING_FOR_PHONE) ProgressStage.PHONE_NOT_ANSWERING else event.stage
        _state.value = current.copy(phase = SessionState.Phase.Progress(event.step, event.stepCount, shown), notice = notice,
            stageMillis = stageMillis)
    }

    private fun enterStage(a: Attempt, stage: ProgressStage, now: Long) {
        a.stage = stage
        if (order(stage) > order(a.furthest)) a.furthest = stage
        a.stageSince = now
        a.expiries = 0
        a.wakeUntil = 0L
        a.hinted = false
    }

    // --- Stall watchdog ------------------------------------------------------------------------

    private fun stageDeadline(a: Attempt): Long {
        var usual = profiles.deadline(a.request, a.plan.path, a.stage)
        // Right after a connection-type switch the phone needs time to leave its old network.
        if (a.stage == ProgressStage.JOINING_WIFI && a.switchedFrom != null) {
            usual = maxOf(usual, SwitchJoinPolicy.decide(a.switchedFrom, 0, a.plan.path, usual).deadlineMillis)
        }
        return moduleWait(a)?.let { maxOf(usual, it) } ?: usual
    }

    /**
     * A stereo's Bluetooth module pages the phone itself and takes up to its own wait (a cold page
     * took 25 s): saying "not answering" at 10 s made drivers tap again and restart it.
     */
    private fun moduleWait(a: Attempt): Long? {
        val wait = environment.modulePhoneWaitMillis(a.request) ?: return null
        return when (a.stage) {
            ProgressStage.WAITING_FOR_PHONE, ProgressStage.PHONE_NOT_ANSWERING -> wait
            // Over the module the engine repeats its opener while the phone is silent and ends a
            // dead attempt itself (15 s); a restart at the 6 s floor only redid Wi-Fi Direct (2026-11-04).
            ProgressStage.HANDSHAKE -> MODULE_HANDSHAKE_MILLIS
            else -> null
        }
    }

    private fun hintAfter(a: Attempt, deadline: Long) =
        moduleWait(a)?.takeIf { a.stage != ProgressStage.HANDSHAKE } ?: minOf(AdaptiveDeadlines.HINT_MILLIS, deadline)
    /** When the phase's next recovery is due; a wake still under way is left to finish. */
    private fun roundEnd(a: Attempt, deadline: Long) = maxOf(a.stageSince + deadline * (a.expiries + 1), a.wakeUntil)
    private fun totalDeadline(a: Attempt) = profiles.deadline(a.request, a.plan.path, null)

    private fun armWatchdog() {
        main.removeCallbacks(watchdog)
        val a = attempt ?: return
        if (a.hostDeferred) return
        if ((_state.value as? SessionState.Active)?.phase == SessionState.Phase.Connected) return
        val deadline = stageDeadline(a)
        var due = roundEnd(a, deadline)
        if (!a.hinted) due = minOf(due, a.stageSince + hintAfter(a, deadline))
        if (!a.totalFired) due = minOf(due, a.startedAt + totalDeadline(a))
        // An unanswered try has this one deadline instead of the phase's rounds.
        unansweredTry()?.deadlineAt?.let { due = if (a.hinted) it else minOf(it, a.stageSince + hintAfter(a, deadline)) }
        main.postDelayed(watchdog, (due - clock()).coerceAtLeast(0))
    }

    private fun onWatchdog() {
        val a = attempt ?: return
        val current = _state.value as? SessionState.Active ?: return
        if (current.phase == SessionState.Phase.Connected) return
        val now = clock()
        val deadline = stageDeadline(a)
        val inStage = now - a.stageSince
        if (!a.hinted && inStage >= hintAfter(a, deadline)) {
            a.hinted = true
            // A phone that is clearly the other kind never answers: the fix now, not after two more rounds
            // (tablet 2026-12-24 #s15: an iPhone set to Android Auto showed "Try again" for 30 s).
            // One that answered before gets the usual rounds: it does speak this engine's language.
            if (a.stage == ProgressStage.WAITING_FOR_PHONE && !phoneAnswered && endedAsWrongType(a, FailureReason.PHONE_DID_NOT_ANSWER)) return
            hint(a, inStage)
        }
        unansweredTry()?.deadlineAt?.let { end ->
            if (now < end) return armWatchdog()
            val waited = "the phone did not answer over ${bluetoothName(bluetoothTry!!.route)} in ${(now - a.startedAt) / 1000} s"
            profiles.recordFailure(a.request, a.plan.path, FailureReason.PHONE_DID_NOT_ANSWER.name, a.stage, waited)
            return failSession(a, FailureReason.PHONE_DID_NOT_ANSWER, waited)
        }
        if (now >= roundEnd(a, deadline)) {
            a.expiries++
            recover(a, a.stage, inStage, deadline)
        }
        if (attempt === a && !a.totalFired && now - a.startedAt >= totalDeadline(a)) {
            a.totalFired = true
            recover(a, null, now - a.startedAt, totalDeadline(a))
        }
        if (attempt === a) armWatchdog()
    }

    /** Tells the driver why it waits (the audit's "never a silent wait over ~10 s"). */
    private fun hint(a: Attempt, waited: Long) {
        val current = _state.value as? SessionState.Active ?: return
        if (a.stage == ProgressStage.WAITING_FOR_PHONE && !a.request.selfMode) {
            a.phoneSilent = true
            note("${a.plan.engine}: the phone has not answered for ${waited / 1000} s")
            val phase = (current.phase as? SessionState.Phase.Progress)
                ?.takeIf { it.stage == ProgressStage.WAITING_FOR_PHONE }?.copy(stage = ProgressStage.PHONE_NOT_ANSWERING)
                ?: current.phase
            _state.value = current.copy(phase = phase, notice = Notice(Notice.Kind.PHONE_NOT_ANSWERING, a.stage,
                "The phone has not answered for ${waited / 1000} s"))
        } else {
            val usual = profiles.usualMillis(a.request, a.plan.path, a.stage)
            val message = "${StallPlaybook.phaseName(a.stage)} is taking longer than usual" +
                (usual?.let { " (usually ${seconds(it)})" } ?: "")
            note("${a.plan.engine}: ${message.replaceFirstChar { it.lowercase() }}, ${waited / 1000} s so far")
            _state.value = current.copy(notice = Notice(Notice.Kind.SLOW, a.stage, message))
        }
    }

    /** Applies the playbook's next action for [stage] (null: the whole attempt). */
    private fun recover(a: Attempt, stage: ProgressStage?, waited: Long, deadline: Long) {
        val plan = a.plan
        val request = a.request
        // Self Mode: a phase deadline only says it is slow, it never tears down (open-headunit
        // SelfLaunchTimeoutPolicy: a link dropped before the version exchange leaves Android Auto's
        // head unit server deaf until restarted by hand). The whole-attempt backstop still gives up.
        // The Head unit server path (#70) dials the same server, with the same weakness.
        if ((request.selfMode || plan.path == WirelessPath.HEADUNIT_SERVER) && stage != null)
            return note("stall: ${where(plan.path, request.selfMode)}, ${StallPlaybook.phaseName(stage).lowercase()} has taken $waited ms; still waiting")
        val key = a.index to stage
        // Another path has the same decoder: a picture it cannot open is not worth a second Wi-Fi link (#126).
        val (action, used) = StallPlaybook.next(StallPlaybook.actions(plan.engine, plan.transport, stage),
            recoveries[key] ?: 0, a.index + 1 < a.paths.size && !a.decoderBroken)
        recoveries[key] = used
        val usual = profiles.usualMillis(request, plan.path, stage)
        val phaseName = StallPlaybook.phaseName(stage)
        note("stall: ${plan.engine} ${phaseName.lowercase()} on ${where(plan.path, plan.selfMode)} has taken $waited ms " +
            "(deadline $deadline ms${usual?.let { ", usual $it ms" } ?: ""}); $action")
        // Before the restart below writes the next attempt's settings.
        if (action != RecoveryAction.NUDGE && action != RecoveryAction.RESWITCH_USB) noPicture(a)
        val kind = AttemptOutcome.stallKind(stage)
        val what = "$phaseName took ${waited / 1000} s"
        val message = "$what: ${StallPlaybook.actionText(action)}"
        when (action) {
            RecoveryAction.NUDGE, RecoveryAction.RESWITCH_USB -> {
                val applied = adapters.getValue(plan.engine).recover(action)
                if (applied && action == RecoveryAction.NUDGE && plan.engine == Engine.ANDROID_AUTO &&
                    plan.transport == Transport.WIRELESS && moduleWait(a) == null) a.wakeUntil = clock() + WAKE_MILLIS
                profiles.recordProblem(request, plan.path, stage, kind, if (applied) message else "$what; still waiting")
                val current = _state.value as? SessionState.Active ?: return
                // Waiting for the phone: Home keeps saying what to check on it.
                if (current.notice?.kind != Notice.Kind.PHONE_NOT_ANSWERING) {
                    _state.value = current.copy(notice = Notice(Notice.Kind.RECOVERING, stage,
                        if (applied) message else "$what; still waiting", action))
                }
            }
            RecoveryAction.RETRY_STEP, RecoveryAction.RESET_WIFI_DIRECT, RecoveryAction.NEXT_PATH -> {
                profiles.recordFailure(request, plan.path, kind, stage, message)
                val (reason, _) = stallFailure(a, stage, waited)
                val index = if (action == RecoveryAction.NEXT_PATH) a.index + 1 else a.index
                replaceAttempt(a, index, SessionState.Phase.Retrying(index + 1, reason, a.stage, message),
                    Notice(Notice.Kind.RECOVERING, stage, message, action),
                    networkSuspect = action != RecoveryAction.RETRY_STEP || !StallPlaybook.beforeNetwork(stage))
            }
            RecoveryAction.ASK_REPLUG -> {
                profiles.recordFailure(request, plan.path, kind, stage, message)
                failSession(a, FailureReason.USB, "unplug the phone and plug it in again ($what)")
            }
            RecoveryAction.GIVE_UP -> {
                profiles.recordFailure(request, plan.path, kind, stage, message)
                val (reason, detail) = stallFailure(a, stage, waited)
                failSession(a, reason, detail)
            }
        }
    }

    /**
     * The playbook's failure for [stage]. A phone that already connected back in this request and
     * then went quiet after our handshake failed did answer (#109): it is the handshake's failure.
     */
    private fun stallFailure(a: Attempt, stage: ProgressStage?, waited: Long): Pair<FailureReason, String> {
        if (stage == ProgressStage.STARTING_PROJECTION && a.decoderBroken) return StallPlaybook.decoderFailure(a.decoderFailures, waited)
        val failure = StallPlaybook.failure(a.plan.engine, a.plan.transport, stage, waited)
        return if (phoneAnswered && failure.first == FailureReason.PHONE_DID_NOT_ANSWER)
            StallPlaybook.failure(a.plan.engine, a.plan.transport, ProgressStage.HANDSHAKE, waited)
        else failure
    }

    /** [a] is given up stalled in CarPlay's picture step, never having shown a frame. */
    private fun noPicture(a: Attempt) {
        if (a.plan.engine == Engine.CARPLAY && a.stage == ProgressStage.STARTING_PROJECTION && !a.connectedOnce) {
            environment.carPlayPictureNeverCame()
        }
    }

    /** Stops [a]'s engine and starts path [index] (the same one, or the next) once it has stopped. */
    private fun replaceAttempt(a: Attempt, index: Int, phase: SessionState.Phase, notice: Notice?, networkSuspect: Boolean = true) {
        recordProjectionLoss()
        val retry = phase as? SessionState.Phase.Retrying
        endAttempt(if (retry == null) TryResult.RESTARTED else TryResult.RETRIED, retry?.reason, retry?.detail)
        val current = _state.value as? SessionState.Active ?: return
        _state.value = current.copy(phase = phase, notice = notice)
        running = null
        // The same Wi-Fi Direct attempt again, with the network not in doubt: Android Auto keeps its
        // group (open-headunit NativeGroupKeepPolicy), so the phone rejoins the network it just used.
        stopEngine(a.plan.engine, keepWirelessNetwork = index == a.index && !networkSuspect &&
            a.plan.path == WirelessPath.WIFI_DIRECT, groupUp = a.plan.path == WirelessPath.WIFI_DIRECT)
        begin(a.request, a.paths, index, token, phase, notice)
    }

    /** What the phone's own signals say against [a]'s engine, when [reason] fits a phone of the other kind. */
    private fun wrongTypeFor(a: Attempt, reason: FailureReason): KindEvidence.WrongType? {
        val request = a.request
        if (reason !in NO_ANSWER_FAILURES || everConnected || request.transport != Transport.WIRELESS || request.selfMode ||
            a.plan.path == WirelessPath.HEADUNIT_SERVER) return null
        // Past the first step the phone did answer: only a proof counts against it then.
        return request.phoneAddress?.let { environment.wrongType(it, request.engine) }?.takeIf { it.strong || !phoneAnswered }
    }

    /**
     * The phone did not answer and its signals say it is the other kind: no more tries with this
     * engine. A type nobody chose for this phone is corrected and the right engine starts; against the
     * driver's own choice the attempt fails with the fix on screen. False when the evidence is not
     * strong enough: the attempt goes on as usual.
     */
    private fun endedAsWrongType(a: Attempt, reason: FailureReason): Boolean {
        val wrong = wrongTypeFor(a, reason)?.takeIf { it.strong } ?: return false
        if (!switchEngine(a.request, wrong)) {
            profiles.recordFailure(a.request, a.plan.path, FailureReason.WRONG_PHONE_TYPE.name, a.stage, wrong.evidence)
            failSession(a, FailureReason.WRONG_PHONE_TYPE, wrong.evidence, wrong.likely)
        }
        return true
    }

    /** Starts [request] again with the engine [wrong] points to; false when the driver has to decide, or it was switched before. */
    private fun switchEngine(request: SessionRequest, wrong: KindEvidence.WrongType): Boolean {
        val engine = wrong.likely.engine ?: return false
        if (!wrong.autoSwitch || request.correctedFrom != null) return false
        note("${request.engine}: the phone is ${wrong.likely} (${wrong.evidence}); switching to $engine")
        start(request.copy(engine = engine, correctedFrom = request.engine))
        return true
    }

    /** The failed phone's services were read again: the failure on screen gets the fix they point to. */
    private fun onServicesRefreshed(failed: SessionState.Failed) {
        if (_state.value !== failed) return
        val wrong = failed.request.phoneAddress?.let { environment.wrongType(it, failed.request.engine) }
        if (wrong?.strong == true) {
            if (!environment.autoConnectPaused && switchEngine(failed.request, wrong)) return
            note("${failed.request.engine}: the phone looks like ${wrong.likely} (${wrong.evidence})")
            _state.value = failed.copy(reason = FailureReason.WRONG_PHONE_TYPE, detail = wrong.evidence, likelyKind = wrong.likely)
        } else if (wrong?.likely != failed.likelyKind) _state.value = failed.copy(likelyKind = wrong?.likely)
    }

    /** The attempt starts over Bluetooth: wireless, not on this screen itself, nor the phone's head unit server. */
    private fun usesBluetooth(a: Attempt) = a.request.transport == Transport.WIRELESS && !a.request.selfMode &&
        a.plan.path != WirelessPath.HEADUNIT_SERVER

    /**
     * The phone was not reached over one Bluetooth of a stereo that has two: the same request goes on over the
     * other, once (#183: the phone was on the module, and every start failed until it was forgotten). It is
     * remembered only if the session then connects.
     */
    private fun triedOtherBluetooth(a: Attempt, reason: FailureReason, detail: String?): Boolean {
        if (bluetoothTry != null || everConnected || phoneAnswered || !usesBluetooth(a) || reason !in NOT_REACHED_FAILURES) return false
        val route = environment.tryOtherBluetooth(a.plan.engine, a.request.phoneAddress) ?: return false
        // A start that cannot even begin there would replace the failure the driver can act on.
        val problems = environment.preflight(a.request, a.paths[0])
        if (problems.isNotEmpty()) {
            environment.endBluetoothTry()
            note("${a.plan.engine}: not trying ${bluetoothName(route)}: $problems")
            return false
        }
        val tried = BluetoothTry(route, reason, detail)
        bluetoothTry = tried
        note("${a.plan.engine}: the phone was not reached ($reason); trying ${bluetoothName(route)} once")
        tried.oldLink = a.linkedAtStart
        changeBluetooth(a, reason, detail)
        if (route == BluetoothRoute.MODULE) checkLinkHere(tried, a.request)
        return true
    }

    /**
     * Looks every [LINK_HOLDS_MILLIS], while a try over the module is unanswered, whether its phone linked with
     * this screen meanwhile; Android's own report comes only once, and not at all with automatic starts off. Only
     * a link seen twice counts: CarLink's own first attempt can bring one up for a moment.
     */
    private fun checkLinkHere(tried: BluetoothTry, request: SessionRequest) {
        if (unansweredTry() !== tried) return
        val lasted = tried.newLinkSeen
        tried.newLinkSeen = newLinkHere(tried, request)
        // Between two attempts, or blocked: looked at again when the next one runs.
        val a = attempt
        if (lasted && tried.newLinkSeen && a != null) return backToThisScreensBluetooth(a, tried)
        main.postDelayed({ checkLinkHere(tried, request) }, LINK_HOLDS_MILLIS)
    }

    private fun newLinkHere(tried: BluetoothTry, request: SessionRequest): Boolean {
        val linked = linkedHere(request)
        if (!linked) tried.oldLink = false
        return linked && !tried.oldLink
    }

    private fun linkedHere(request: SessionRequest) = request.phoneAddress?.let(environment::linked) == true

    /** Ends an unanswered try over the module because its phone linked with this screen: the request goes on here. */
    private fun backToThisScreensBluetooth(a: Attempt, tried: BluetoothTry) {
        note("${a.plan.engine}: the phone came up on this screen's own Bluetooth; leaving the module")
        endBluetoothTry()
        changeBluetooth(a, tried.reason, tried.detail)
    }

    /** [a]'s request starts over with the Bluetooth that applies now, with fresh budgets. */
    private fun changeBluetooth(a: Attempt, reason: FailureReason, detail: String?) {
        recoveries.clear()
        quickRetries = 0
        replaceAttempt(a, 0, SessionState.Phase.Retrying(2, reason, a.stage, detail ?: reason.retryText(a.plan.engine)), notice = null)
    }

    private fun endBluetoothTry() {
        val tried = bluetoothTry?.takeIf { it.running } ?: return
        tried.running = false
        environment.endBluetoothTry()
    }

    /** The running try while its phone has not answered. */
    private fun unansweredTry(): BluetoothTry? = bluetoothTry?.takeIf { it.running && !phoneAnswered }

    private fun tryMillis(route: BluetoothRoute) = if (route == BluetoothRoute.MODULE) MODULE_TRY_MILLIS else OWN_TRY_MILLIS

    private fun bluetoothName(route: BluetoothRoute) =
        if (route == BluetoothRoute.MODULE) "the stereo's module" else "this screen's own Bluetooth"

    private fun failSession(a: Attempt, failure: FailureReason, failureDetail: String?, likely: PhoneKind? = null) {
        // It may have just arrived here, too late for the check to see it twice.
        unansweredTry()?.let { tried ->
            if (tried.route == BluetoothRoute.MODULE && failure in NOT_REACHED_FAILURES && newLinkHere(tried, a.request))
                return backToThisScreensBluetooth(a, tried)
        }
        // The other Bluetooth did not reach the phone either: what failed first is what the driver can act on.
        val (reason, detail) = unansweredTry()?.takeIf { failure in NOT_REACHED_FAILURES }?.let { it.reason to it.detail } ?: (failure to failureDetail)
        recordProjectionLoss()
        if (scheduleWirelessRecovery(a, reason, detail)) return
        val wrong = if (likely == null) wrongTypeFor(a, reason) else null
        // A stall gives up here without an engine event: the same rule applies.
        if (wrong?.strong == true && endedAsWrongType(a, reason)) return
        if (likely == null && triedOtherBluetooth(a, reason, detail)) return
        endBluetoothTry()
        val ownHotspot = if (a.plan.path == WirelessPath.SAME_WIFI && reason in NOT_ON_WIFI_FAILURES) environment.possibleOwnHotspot(a.request) else null
        if (ownHotspot != null) note("the Wi-Fi this screen is on may be the phone's own hotspot, which the phone cannot join")
        val phone = a.request.phoneAddress?.takeIf { a.request.transport == Transport.WIRELESS }
        val misses = if (phone != null && reason in NO_ANSWER_FAILURES) (bluetoothFailures[failureKey(a.plan.engine, phone)] ?: 0) + 1 else 0
        if (phone != null && misses > 0) bluetoothFailures[failureKey(a.plan.engine, phone)] = misses
        note("${a.plan.engine} failed: $reason${detail?.let { " ($it)" } ?: ""}${wrong?.let { "; the phone may be ${it.likely}: ${it.evidence}" } ?: ""}")
        // The engine's stop re-enumerates a USB phone; that attach must not restart the failed
        // session over and over while the failure ("unplug and plug in again") is on screen.
        markDriverStop(_state.value, cableLeft = usbLeftWhileProjecting)
        lastFailedAt = clock()
        lastFailedElapsed = elapsed()
        token++
        endAttempt(TryResult.FAILED, reason, detail)
        running = null
        environment.onEngaged(null)
        stopEngine(a.plan.engine, groupUp = a.plan.path == WirelessPath.WIFI_DIRECT)
        val failed = SessionState.Failed(a.request, a.plan.path, reason, detail, a.stage, likely ?: wrong?.likely, misses, ownHotspot,
            tried = a.paths.take(a.index + 1).filterNotNull())
        _state.value = failed
        // Its cached services may be old or missing: read them while the failure shows, and decide again.
        if (phone != null && misses > 0 && !everConnected) readServices(phone, failed)
        restartReturnedUsbPhone(a.request)
    }

    /**
     * The cable left while projecting and the phone came back before the session gave up: its attach
     * was taken as a re-attach and is not sent again, so the phone would wait for a replug. Start it
     * once on its new USB node, after the old session's stop (from buckydajunior's fork, 20b68f3).
     */
    private fun restartReturnedUsbPhone(request: SessionRequest) {
        val attach = returnedUsbAttach ?: return
        if (request.transport != Transport.USB || !environment.usbPhonePresent(request.engine)) return
        note("USB ${request.engine} phone came back while its session ended; starting it again")
        start(request.copy(usbAttach = attach))
    }

    /**
     * Once a wireless session (Android Auto or CarPlay) has worked, a transient failure must not require a tap while
     * driving. Stop the failed engine attempt and retry after a 10 second pause, at most four
     * times (the budget starts again after a minute of stable picture). Never retry blocked permissions, USB, self mode or
     * a deliberate exit. A failed recovery then leaves the driver's Try again action available.
     */
    private fun scheduleWirelessRecovery(a: Attempt, reason: FailureReason, detail: String?): Boolean {
        recordProjectionLoss()
        if (!recoveringWireless(a) ||
            environment.autoConnectPaused || reason !in RECOVERABLE_WIRELESS_FAILURES ||
            wirelessRecoveryCount >= MAX_WIRELESS_RECOVERIES ||
            reason == FailureReason.ENGINE_STOPPED && engineDeaths >= MAX_ENGINE_DEATHS) return false
        val current = _state.value as? SessionState.Active ?: return false
        val delay = WIRELESS_RECOVERY_DELAY_MILLIS
        wirelessRecoveryCount++
        if (reason == FailureReason.ENGINE_STOPPED) engineDeaths++
        val sessionToken = token
        endAttempt(TryResult.RETRIED, reason, detail)
        // Retain cleanup ownership during the pause: Disconnect must release a kept P2P group
        // even when the adapter has already finished stopping its service.
        running = a.plan.engine
        environment.onRecoveryPause(a.plan.engine) // keeps the stereo's audio source for the pause (#126)
        // Give the phone its known network back on the first recovery. A repeated failure
        // gets a fresh group, after the old engine has completely stopped.
        stopEngine(a.plan.engine, keepWirelessNetwork = wirelessRecoveryCount == 1 && a.plan.engine == Engine.ANDROID_AUTO &&
            a.plan.path == WirelessPath.WIFI_DIRECT && reason != FailureReason.WIFI_SETUP_FAILED &&
            reason != FailureReason.WIFI_DIRECT_TAKEN && reason != FailureReason.ENGINE_STOPPED)
        val phase = SessionState.Phase.Retrying(wirelessRecoveryCount, reason,
            ProgressStage.WAITING_FOR_PHONE, detail ?: reason.retryText(a.plan.engine))
        _state.value = current.copy(phase = phase, notice = null)
        note("wireless recovery in ${delay / 1000}s after $reason (${detail.orEmpty()})")
        val resume = Runnable {
            wirelessRecovery = null
            if (sessionToken != token || !_state.value.isActive) return@Runnable
            if (environment.autoConnectPaused) { stop(); return@Runnable }
            recoveries.clear()
            quickRetries = 0
            // begin rechecks permissions/radios, and waits for stop completion before starting.
            val request = ofThisDrive(a.request)
            if (request === a.request) begin(request, a.paths, a.index, sessionToken, phase)
            else begin(request, pathsFor(request), 0, sessionToken, phase)
            if (_state.value is SessionState.Blocked) {
                running = null
                environment.onEngaged(null) // the pause kept the stereo's audio source; the session ends here (#126)
                stopEngine(a.plan.engine)
            }
        }
        wirelessRecovery = resume
        main.postDelayed(resume, delay)
        return true
    }

    /**
     * The start is blocked only because this screen has no usable network yet: after a wake, a
     * stereo's Ethernet gets its address from DHCP seconds after CarLink is on screen, and the start
     * stayed blocked until the driver tapped (#144). A Wi-Fi or Ethernet network coming up checks it
     * again, for at most [NETWORK_WAIT_MILLIS]. Ends with the blocked state (any stop or start).
     */
    private fun watchForNetwork(request: SessionRequest, paths: List<WirelessPath?>, index: Int, sessionToken: Int) {
        if (networkWatch != null) return // a re-check that is still blocked keeps the same watch and limit
        note("waiting for a Wi-Fi or Ethernet network to check the blocked start again")
        val recheck = Runnable {
            networkRecheck = null
            val blocked = _state.value as? SessionState.Blocked
            if (sessionToken != token || blocked == null || blocked.request !== request || !blocked.problems.all { it in NETWORK_PROBLEMS } ||
                environment.autoConnectPaused) return@Runnable unwatchNetwork()
            // A session held for Wi-Fi (#167) waits for Wi-Fi itself: a car-hotspot preflight does not ask for it.
            if (wifiHold === request && wifiOffAt != null) return@Runnable
            note("a network changed; checking the blocked start again")
            val now = ofThisDrive(request)
            if (now === request) begin(request, paths, index, sessionToken, warm = true)
            else begin(now, pathsFor(now), 0, sessionToken, warm = true)
        }
        networkWatch = environment.watchNetworks {
            main.post {
                if (networkWatch == null) return@post
                // A network that comes up reports several changes within a second: one re-check for them.
                networkRecheck?.let(main::removeCallbacks)
                networkRecheck = recheck
                main.postDelayed(recheck, NETWORK_SETTLE_MILLIS)
            }
        }
        main.postDelayed(networkWaitOver, NETWORK_WAIT_MILLIS)
    }

    private fun unwatchNetwork() {
        main.removeCallbacks(networkWaitOver)
        networkRecheck?.let(main::removeCallbacks)
        networkRecheck = null
        val stop = networkWatch ?: return
        networkWatch = null
        runCatching(stop).onFailure { Log.w(TAG, "could not stop watching networks", it) }
    }

    private fun recoveringWireless(a: Attempt): Boolean = everConnected &&
        a.request.transport == Transport.WIRELESS && !a.request.selfMode

    /** The one place an attempt ends, so each try leaves one [TryRecord] line in the log. */
    private fun endAttempt(result: TryResult, reason: FailureReason? = null, detail: String? = null) {
        attempt?.let { a ->
            note(TryRecord(a.plan.engine, a.plan.transport, where(a.plan.path, a.plan.selfMode), a.furthest, elapsed() - a.beganAt,
                a.pictureMillis, result, reason, detail).format(), a.session)
        }
        attempt = null
        main.removeCallbacks(watchdog)
    }

    // --- Engine stops --------------------------------------------------------------------------

    private fun stopEngine(engine: Engine, keepWirelessNetwork: Boolean = false, driverGrace: Boolean = false, groupUp: Boolean = false) {
        // A Wi-Fi Direct group going down makes Wi-Fi reads unreliable for a moment (a Same Wi-Fi preflight right after).
        if (groupUp && !keepWirelessNetwork && !driverGrace) lastGroupReleaseAt = clock()
        stopping++
        val started = clock()
        val stopped = {
            main.post {
                stopping--
                note("$engine stopped in ${clock() - started} ms")
                drainAfterStop()
            }
            Unit
        }
        val adapter = adapters.getValue(engine)
        if (driverGrace) adapter.stopForDriver(stopped) else adapter.stop(keepWirelessNetwork, stopped)
    }

    /** Runs [action] once no engine is stopping and no warm-up runs. */
    private fun whenEnginesStopped(action: () -> Unit) {
        if (stopping == 0) action() else afterStop.addLast(action)
    }

    private fun drainAfterStop() {
        while (stopping == 0 && afterStop.isNotEmpty()) afterStop.removeFirst().invoke()
    }

    private fun note(message: String, session: Int = sessionId) {
        // Masked here too: a failure's text can hold a network's or phone's name, and logcat gets the line as it is.
        val line = LogMasking.mask(if (session > 0) "$message #s$session" else message)
        Log.i(TAG, line)
        environment.log(line)
    }

    companion object {
        private const val TAG = "CarLink-Session"

        /** Longer than CarPlay's configuration switch and Android Auto's accessory switch. */
        /** After a kept group is released, "not joined" is checked again every 250 ms for this long before it blocks. */
        const val REJOIN_RECHECK_WINDOW_MILLIS = 4_000L
        const val REJOIN_RECHECK_MILLIS = 250L
        const val USB_GONE_GRACE_MILLIS = 3_500L

        /** How long a phone may stay silent before Home says it is not answering (USB too). */
        const val NOT_ANSWERING_MILLIS = AdaptiveDeadlines.HINT_MILLIS

        /**
         * DiAuto's wake call holds the phone's hands-free link for 20 s, after up to 2 s to connect. Ending it at
         * 10 s, by another wake or by giving up, left the phone half its time (#68, #137).
         */
        const val WAKE_MILLIS = 22_000L

        /** A "Try again" this soon after the engine's own retry started is ignored: that dial is still under way. */
        const val RETRY_GRACE_MILLIS = 3_000L

        /** The handshake's least deadline over a stereo's Bluetooth module: DiAuto's 15 s wait for the phone's request, plus a margin. */
        const val MODULE_HANDSHAKE_MILLIS = 16_000L

        /** A failed or cancelled automatic start is not retried every time Home reappears. */
        const val HOME_AUTO_START_COOLDOWN_MILLIS = 60_000L

        /** After the picture is up: long enough for a cable wiggle, short enough to feel instant. */
        const val USB_GONE_CONNECTED_GRACE_MILLIS = 1_200L

        /** How long USB attaches after the driver's Disconnect count as re-enumeration. */
        const val REENUMERATION_WINDOW_MILLIS = 10_000L

        /** Engines re-enumerate a phone in 0.6-1 s (AA 04e8 -> 18d1, CarPlay 05ac, tablet 2026-12-01); a cable out this long is a person. */
        const val HUMAN_REPLUG_GAP_MILLIS = 2_000L

        /** A wireless link that died for good is tried again on a returning phone's Bluetooth only after this quiet time. */
        const val QUIET_AFTER_FAILURE_MILLIS = 60_000L

        /** The longest a phone's services are waited for after a failure ([Environment.refreshServices]). */
        const val SERVICES_WAIT_MILLIS = 20_000L
        /** Link and service events this soon after that read are still its own. */
        const val SERVICES_GRACE_MILLIS = 5_000L

        /**
         * Immediate restarts for [AdapterEvent.Stalled] per request. Tablet 2026-10-20: a start
         * stuck twice (no StartSession, then no TCP) and the third try connected in 4.0 s.
         */
        const val MAX_QUICK_RETRIES = 2

        /** Decoder failures before the first frame (failed configure rounds or failures of an opened decoder; one refused candidate is not counted) that make a picture stall the decoder's fault (#126: about one a second). */
        const val DECODER_FAILURES = 3

        /** Problems a network coming up can fix by itself (#144). */
        private val NETWORK_PROBLEMS = setOf(Problem.WIFI_OFF, Problem.SAME_WIFI_NOT_JOINED, Problem.SAME_WIFI_PHONE_HOTSPOT)
        /** The phone got the Wi-Fi details and did not get onto the network. */
        private val NOT_ON_WIFI_FAILURES = setOf(FailureReason.PHONE_REFUSED_WIFI, FailureReason.PHONE_NEVER_REACHED_CAR, FailureReason.PHONE_DID_NOT_JOIN)
        /** How long a start blocked on [NETWORK_PROBLEMS] watches for a network: a wake's DHCP took 20-30 s. */
        const val NETWORK_WAIT_MILLIS = 180_000L
        /** Network changes this close together are one re-check. */
        const val NETWORK_SETTLE_MILLIS = 1_000L
        /** A wireless failure this soon before Wi-Fi went off was the radios going off, not the link (#167). */
        const val RADIOS_OFF_WINDOW_MILLIS = 2_000L
        /** Sleep or Wi-Fi off for longer than this is a new drive: what was chosen for one attempt is over. */
        const val SAME_DRIVE_MILLIS = 60_000L

        private const val MAX_WIRELESS_RECOVERIES = 4
        /** Above the four in a row, so a few low-memory kills on a long trip still recover; an engine that dies every minute ends in about 10. */
        private const val MAX_ENGINE_DEATHS = 6
        private const val WIRELESS_RECOVERY_DELAY_MILLIS = 10_000L
        private val RECOVERABLE_WIRELESS_FAILURES = setOf(
            FailureReason.LINK_TOO_WEAK, FailureReason.PHONE_DID_NOT_ANSWER,
            FailureReason.PHONE_REFUSED_WIFI, FailureReason.PHONE_NEVER_REACHED_CAR, FailureReason.PHONE_DID_NOT_JOIN,
            FailureReason.BLUETOOTH, FailureReason.WIFI_SETUP_FAILED, FailureReason.WIFI_DIRECT_TAKEN, FailureReason.ENGINE_STOPPED,
        )

        /** The stereo switched its radios off with the car; they are back at ACC on. */
        private val RADIO_OFF_FAILURES = setOf(FailureReason.BLUETOOTH_OFF, FailureReason.WIFI_OFF)

        /** The phone did not answer over Bluetooth: what a phone of the other kind looks like, too. */
        private val NO_ANSWER_FAILURES = setOf(FailureReason.BLUETOOTH, FailureReason.PHONE_DID_NOT_ANSWER)

        /** What a phone that one Bluetooth cannot reach looks like, the engines' and the module's own refusals included. */
        private val NOT_REACHED_FAILURES = NO_ANSWER_FAILURES + FailureReason.BLUETOOTH_UNUSABLE +
            FailureReason.EXTERNAL_BLUETOOTH + FailureReason.EXTERNAL_MODULE

        /**
         * How long the one try over the module waits for the phone, restarts included. The ZLink and ZJ modules
         * answered within 9.3 s in every log; a cold page took 25 s against the emulated ZLink module.
         */
        const val MODULE_TRY_MILLIS = 30_000L

        /** The same over this screen's own Bluetooth, whose slowest page took 6.7 s ([AdaptiveDeadlines]). */
        const val OWN_TRY_MILLIS = 20_000L

        /** Android drops a Bluetooth link nothing uses after about 4 s. */
        const val LINK_HOLDS_MILLIS = 5_000L

        private fun order(stage: ProgressStage) = when (stage) {
            ProgressStage.WAITING_FOR_PHONE, ProgressStage.PHONE_NOT_ANSWERING -> 0
            ProgressStage.HANDSHAKE -> 1
            ProgressStage.JOINING_WIFI -> 2
            ProgressStage.STARTING_PROJECTION -> 3
        }

        private fun seconds(millis: Long) = if (millis < 10_000) "%.1f s".format(millis / 1000.0) else "${millis / 1000} s"
    }
}

/** What the engine is retrying after, in the driver's words (for [SessionState.Phase.Retrying.detail]). */
fun FailureReason.retryText(engine: Engine): String {
    val phone = if (engine == Engine.CARPLAY) "iPhone" else "phone"
    return when (this) {
        FailureReason.PHONE_REFUSED_WIFI -> "the $phone refused the car's Wi-Fi"
        FailureReason.PHONE_NEVER_REACHED_CAR -> "the $phone did not connect over the car's Wi-Fi"
        FailureReason.PHONE_WIFI_OFF, FailureReason.PHONE_DID_NOT_JOIN -> "the $phone did not join the car's Wi-Fi"
        FailureReason.NOT_PAIRED -> "the $phone is not paired with this screen"
        FailureReason.VPN_CONSENT_DENIED -> "the wired CarPlay link was not allowed"
        FailureReason.LOCATION_OFF -> "Location is off"
        FailureReason.BLUETOOTH_OFF -> "Bluetooth is off"
        FailureReason.WIFI_OFF -> "Wi-Fi is off"
        FailureReason.BLUETOOTH_UNUSABLE -> "this unit's Bluetooth cannot reach phones"
        FailureReason.LINK_TOO_WEAK -> "the connection dropped"
        FailureReason.PICTURE_DECODER -> "this screen's video decoder could not show the picture"
        FailureReason.WIFI_SETUP_FAILED -> "the car's Wi-Fi link could not be set up"
        FailureReason.WIFI_DIRECT_TAKEN -> "another Wi-Fi Direct connection is still open here"
        FailureReason.BLUETOOTH -> "the $phone did not answer over Bluetooth"
        FailureReason.WRONG_PHONE_TYPE -> "it looks like ${if (engine == Engine.CARPLAY) "an Android phone" else "an iPhone"}"
        FailureReason.EXTERNAL_BLUETOOTH -> "this stereo's Bluetooth cannot be used for wireless"
        FailureReason.EXTERNAL_MODULE -> "the stereo's Bluetooth module could not be reached"
        FailureReason.PHONE_DID_NOT_ANSWER -> "the $phone did not answer"
        FailureReason.USB -> "the USB link restarted"
        FailureReason.BLOCKED -> "a permission or switch is missing"
        FailureReason.AUTHENTICATION -> "authentication failed"
        FailureReason.MFI_CHIP -> "this device's MFi chip does not answer"
        FailureReason.HEAD_UNIT_SERVER_OFF -> "Android Auto's head unit server is not running"
        FailureReason.HEAD_UNIT_SERVER_STUCK -> "Android Auto's head unit server is stuck"
        FailureReason.ENGINE_STOPPED, FailureReason.ENGINE -> "the engine restarted"
    }
}

/** Where an attempt runs, for the log: the wireless path, "USB", or "SELF_MODE" (Android Auto on this screen; one word for report.py). */
internal fun where(path: WirelessPath?, selfMode: Boolean): String = if (selfMode) "SELF_MODE" else path?.name ?: "USB"
