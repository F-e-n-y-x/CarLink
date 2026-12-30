package com.carlink.core.connection

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import androidx.core.content.ContextCompat
import com.carlink.core.settings.WirelessPath
import android.util.Log
import com.carlink.core.core.Engine
import com.carlink.core.diagnostics.InterfaceIpv6
import com.shilapi.xcertplay.network.WirelessHotspotBackend
import com.carlink.core.core.Transport
import com.carlink.core.settings.VehicleProfile
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.CarPlayHostIntegration
import com.shilapi.xcertplay.CarPlayHostIntegration.HostState
import com.shilapi.xcertplay.UsbChargingCurrent
import com.shilapi.xcertplay.hud.BydNavigationOutputs
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import com.shilapi.xcertplay.orchestration.CarPlayStatusBus
import com.shilapi.xcertplay.orchestration.WiredStartupTimeline
import com.shilapi.xcertplay.orchestration.WirelessStartupTimeline
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Drives DiPlay for [SessionManager] (design/REBUILD_V2.md §4). A CarPlay session lives inside
 * `CarPlayHostActivity` (DIPLAY.md §0.1, §1.3): this opens it with the session's transport and
 * iPhone, follows DiPlay's statuses and host states through [CarPlaySessionTracker], and ends it
 * through `CarPlayHostIntegration.stopSession`, which completes only after DiPlay's teardown.
 *
 * It never reads `CarPlayStatusBus.current == null` as "no session" (F13): [hasSession] and the
 * end of a session come from the host hooks.
 *
 * After [AdapterEvent.Failed] or [AdapterEvent.Ended] the host may still be open (DiPlay keeps
 * retrying a hard failure, or shows its exhausted state): [SessionManager] calls [stop] next.
 */
class CarPlayAdapter internal constructor(
    private val hooks: CarPlayEngineHooks,
    /** Signs of an external Bluetooth module on this stereo (detect/ExternalBluetoothProbe). */
    private val externalBluetooth: () -> Boolean = { false },
    /** Sees why each session failed (WifiDirectSupport.noteFailure). */
    private val onFailure: (CarPlayFailure?) -> Unit = {},
    /** The iPhone is already offered the lowest charging current, so less charging is no advice. */
    private val chargingLow: () -> Boolean = { false },
    /** The session to start signs with this device's own MFi chip ([BoardMfi.select] ran before it). */
    private val boardChip: () -> Boolean = { false },
) : EngineAdapter {

    constructor(context: Context) : this(DiPlayEngineHooks(context.applicationContext), {
        com.carlink.core.detect.ExternalBluetoothProbe.current(context.applicationContext).classification.hasSignals
    }, { WifiDirectSupport.noteFailure(context.applicationContext, it) }, {
        AirPlayPersistence.loadUsbChargingCurrent(context.applicationContext) == UsbChargingCurrent.LOW
    }, {
        AirPlayPersistence.loadMfiTarget(context.applicationContext) == com.shilapi.xcertplay.orchestration.MfiTarget.I2C
    })

    override val engine: Engine = Engine.CARPLAY

    private val main = Handler(Looper.getMainLooper())
    private var listener: ((AdapterEvent) -> Unit)? = null
    private var tracker: CarPlaySessionTracker? = null
    private var plan: SessionPlan? = null

    /** Why the last session failed or retried, for path decisions and diagnostics. */
    val lastFailure: CarPlayFailure? get() = tracker?.lastFailure

    private val statusListener: (CarPlayStatus?) -> Unit = { status -> main.post { onStatus(status) } }
    private val hostStateListener: (HostState) -> Unit = { state -> main.post { onHostState(state) } }
    private val milestoneListener: (WirelessStartupTimeline.Phase) -> Unit = { phase -> main.post { onMilestone(phase) } }
    private val wiredStartListener: () -> Unit = { main.post { onWiredStartSession() } }
    /** Wired: CarPlay had started, so losing the iPhone now is a drop ([WiredDrops]). */
    private var wiredUp = false
    /** When it was lost; counted once the iPhone is back on the cable by itself. A pulled cable ends the session first (SessionManager). */
    private var lostAt: Long? = null
    private val decoderListener: (String) -> Unit = { detail -> main.post { onDecoderFailed(detail) } }

    /** Wireless CarPlay on Wi-Fi Direct only: stuck starts and a departed iPhone ([CarPlayLinkWatch]). */
    private val linkWatch = CarPlayLinkWatch()
    private var watching = false
    private val clientsListener: (Int, Int) -> Unit = { clients, leased ->
        main.post { if (watching) linkWatch.onClients(clients, leased, SystemClock.uptimeMillis()) }
    }
    /** Read and cleared by DiPlay's iAP2 thread (WirelessStartupTimeline.startSessionAgain). */
    private val startAgainWanted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val linkPoll = object : Runnable {
        override fun run() {
            if (!watching) return
            if (linkWatch.startAgain(SystemClock.uptimeMillis())) {
                com.carlink.core.diagnostics.EventLog.add("CarLink", "the iPhone joined the car's Wi-Fi but opened no CarPlay connection; asking it to start once more")
                startAgainWanted.set(true)
            }
            linkWatch.verdict(SystemClock.uptimeMillis())?.let(::onLinkVerdict)
            if (watching) main.postDelayed(this, CarPlayLinkWatch.POLL_MILLIS)
        }
    }

    override fun start(plan: SessionPlan, listener: (AdapterEvent) -> Unit) {
        require(plan.engine == Engine.CARPLAY) { "CarPlayAdapter cannot start ${plan.engine}" }
        if (hooks.hasSession()) {
            // Contract: start only after the previous stop completed. Never open over a closing
            // session: its late stopService would end the new one's foreground service (F14).
            Log.w(TAG, "start while a CarPlay session still runs; stopping it first")
            // A stop after this one cancels it: else it opened CarPlay after the driver's Disconnect, a session
            // nobody would stop (a stop that timed out, then a start queued behind DiPlay's teardown).
            val generation = stops
            hooks.stopSession { if (stops == generation) start(plan, listener) else Log.i(TAG, "a queued start was cancelled by a stop") }
            return
        }
        detach()
        val tracker = CarPlaySessionTracker(plan.transport,
            externalBluetooth = plan.transport == Transport.WIRELESS && runCatching(externalBluetooth).getOrDefault(false),
            boardChip = boardChip())
        this.tracker = tracker
        this.plan = plan
        wiredUp = false
        lostAt = null
        if (plan.transport == Transport.USB && chargingLow()) WiredDrops.clear()
        this.listener = listener
        hooks.addHostStateListener(hostStateListener)
        hooks.addStatusListener(statusListener)
        hooks.setMilestoneListener(milestoneListener)
        hooks.setWiredStartSessionListener(wiredStartListener)
        hooks.setDecoderFailureListener(decoderListener)
        Log.i(TAG, "start transport=${plan.transport} path=${plan.path} attempt=${plan.attempt} " +
            "phone=${plan.phoneAddress != null} usb=${plan.usbAttach != null}")
        // DiPlay reads the transport and the iPhone from its preferences when the host opens (§6).
        if (plan.transport == Transport.WIRELESS && plan.phoneAddress != null) {
            hooks.selectPhone(plan.phoneAddress, plan.phoneName ?: plan.phoneAddress)
        }
        hooks.setWirelessEnabled(plan.transport == Transport.WIRELESS)
        if (plan.transport == Transport.WIRELESS) hooks.holdWifi(true)
        if (plan.transport == Transport.WIRELESS && plan.path == WirelessPath.WIFI_DIRECT) {
            linkWatch.reset()
            // The watch's own 9 s ended joins the manager's switch window had promised 25 s (2026-12-02 #s22).
            linkWatch.notJoinedMillis = maxOf(CarPlayLinkWatch.NOT_JOINED_MILLIS, plan.joinGraceMillis)
            watching = true
            hooks.watchClients(clientsListener)
            startAgainWanted.set(false)
            hooks.setStartSessionAgain { startAgainWanted.getAndSet(false) }
            main.postDelayed(linkPoll, CarPlayLinkWatch.POLL_MILLIS)
        }
        deliver(listOf(tracker.started()))
        hooks.setHostWaitListener { waiting -> deliver(listOf(AdapterEvent.HostDeferred(waiting))) }
        hooks.openHost(plan.usbAttach)?.let { error ->
            Log.w(TAG, "could not open CarPlay: ${error.javaClass.simpleName}")
            deliver(listOf(AdapterEvent.Failed(FailureReason.ENGINE, error.message)))
            this.listener = null
            detach()
        }
    }

    /** Counts stops, so a start queued behind DiPlay's teardown knows a later stop cancelled it. */
    private var stops = 0

    override fun stop(onStopped: () -> Unit) {
        // The caller asked: no more events for this session, only the completion.
        listener = null
        stops++
        Log.i(TAG, "stop requested hasSession=${hooks.hasSession()}")
        // A DiPlay teardown that never calls back held the next start behind it with Home on
        // "Starting…" for good; like Android Auto's, the stop ends after STOP_TIMEOUT_MILLIS.
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        fun finish(why: String) {
            if (!finished.compareAndSet(false, true)) return
            Log.i(TAG, why)
            if (listener == null) detach()
            onStopped()
        }
        val timeout = Runnable {
            com.carlink.core.diagnostics.EventLog.add("CarLink", "CarPlay stop did not finish in ${STOP_TIMEOUT_MILLIS / 1000} s; going on")
            finish("stop timed out")
        }
        main.postDelayed(timeout, STOP_TIMEOUT_MILLIS)
        hooks.stopSession {
            main.post {
                main.removeCallbacks(timeout)
                finish("stopped")
            }
        }
    }

    override fun hasSession(): Boolean = hooks.hasSession()

    private fun onStatus(status: CarPlayStatus?) {
        val tracker = tracker ?: return
        if (listener == null) return
        if (status is CarPlayStatus.HotspotReady) logApIpv6(status)
        val lost = lostAt
        if (lost != null && status != null && CarPlayEventMapping.stageOf(status, Transport.USB) == ProgressStage.HANDSHAKE) {
            // Before the listener: the screens read it with the state this event makes.
            WiredDrops.note(lost)
            lostAt = null
        }
        deliver(tracker.onStatus(status))
    }

    /** #93: on the car hotspot (or local-only AP) the log says whether its interface carries IPv6 at all. */
    private fun logApIpv6(status: CarPlayStatus.HotspotReady) {
        if (status.backend != WirelessHotspotBackend.MANUAL_HOTSPOT.label &&
            status.backend != WirelessHotspotBackend.LOCAL_ONLY_HOTSPOT.label) return
        Thread({
            val iface = runCatching {
                java.net.NetworkInterface.getByInetAddress(java.net.InetAddress.getByName(status.address))?.name
            }.getOrNull() ?: return@Thread
            com.carlink.core.diagnostics.EventLog.add("CarLink", "car hotspot ${InterfaceIpv6.describe(iface)}")
        }, "carlink-ap-ipv6").apply { isDaemon = true }.start()
    }

    private fun onMilestone(phase: WirelessStartupTimeline.Phase) {
        val tracker = tracker ?: return
        if (listener == null) return
        if (watching) linkWatch.onMilestone(phase, SystemClock.uptimeMillis())
        deliver(tracker.onMilestone(phase))
    }

    private fun onWiredStartSession() {
        val tracker = tracker ?: return
        if (listener == null) return
        wiredUp = plan?.transport == Transport.USB
        deliver(tracker.onWiredStartSession())
    }

    private fun onDecoderFailed(detail: String) {
        val tracker = tracker ?: return
        if (listener == null) return
        deliver(tracker.onDecoderFailed(detail))
    }

    private fun onHostState(state: HostState) {
        val tracker = tracker ?: return
        if (listener == null) return
        Log.i(TAG, "host state $state")
        when (state) {
            is HostState.Retrying -> linkWatch.reset() // DiPlay brings the link up again
            HostState.FirstFrame -> { linkWatch.onConnected(); wiredUp = plan?.transport == Transport.USB; hooks.setStartSessionAgain(null) }
            else -> Unit
        }
        if (state is HostState.Retrying && plan?.transport == Transport.WIRELESS)
            com.carlink.core.diagnostics.EventLog.add("CarLink", ENGINE_RETRY_PREFIX +
                // The engine's own log masks this text; here it can reach a public report.
                (com.carlink.core.diagnostics.LogcatRedaction.redact(state.reason) ?: "(reason hidden: it may name a network or a phone)"))
        val events = tracker.onHostState(state)
        if (state is HostState.Retrying) {
            if (wiredUp && tracker.lastFailure?.reason == FailureReason.USB && !chargingLow()) lostAt = SystemClock.elapsedRealtime()
            wiredUp = false
        }
        deliver(events)
    }

    private fun onLinkVerdict(verdict: CarPlayLinkWatch.Verdict) {
        val tracker = tracker ?: return
        if (listener == null) return
        Log.i(TAG, "link watch $verdict")
        deliver(when (verdict) {
            CarPlayLinkWatch.Verdict.NO_START_REQUEST -> listOf(AdapterEvent.Stalled(FailureReason.PHONE_NEVER_REACHED_CAR,
                "the iPhone took the Wi-Fi details but did not start CarPlay"))
            CarPlayLinkWatch.Verdict.NO_TCP -> listOf(AdapterEvent.Stalled(FailureReason.PHONE_NEVER_REACHED_CAR,
                "the iPhone joined the car's Wi-Fi but did not open CarPlay"))
            // One fresh start first (SessionManager): a join that failed once worked 6 s later by hand (#97).
            CarPlayLinkWatch.Verdict.NOT_JOINED -> listOf(AdapterEvent.Stalled(FailureReason.PHONE_DID_NOT_JOIN,
                "the iPhone did not join the car's Wi-Fi (its Wi-Fi may be off, or the join was refused)"))
            // Still on Bluetooth: one fresh attempt (a long roam or a Control Center Wi-Fi toggle,
            // which iOS still lets CarPlay rejoin through); gone from both: it left.
            CarPlayLinkWatch.Verdict.PHONE_LEFT -> if (plan?.phoneAddress?.let(hooks::phoneLinked) == true) {
                listOf(AdapterEvent.Stalled(FailureReason.LINK_TOO_WEAK, "the iPhone left the car's Wi-Fi"))
            } else tracker.phoneLeft()
        })
    }

    private fun deliver(events: List<AdapterEvent>) {
        for (event in events) {
            Log.i(TAG, "event $event")
            if (event is AdapterEvent.Failed) onFailure(lastFailure)
            listener?.invoke(event)
        }
        if (tracker?.finished == true) {
            // Terminal: keep the tracker for lastFailure, stop listening.
            listener = null
            detach()
        }
    }

    private fun detach() {
        if (watching) {
            watching = false
            main.removeCallbacks(linkPoll)
            hooks.watchClients(null)
            hooks.setStartSessionAgain(null)
        }
        hooks.holdWifi(false)
        hooks.removeStatusListener(statusListener)
        hooks.removeHostStateListener(hostStateListener)
        hooks.setMilestoneListener(null)
        hooks.setWiredStartSessionListener(null)
        hooks.setDecoderFailureListener(null)
        hooks.setHostWaitListener(null)
    }

    companion object {
        private const val TAG = "CarLink-CarPlay"
        /** The engine's own words for a failed try, in the log and in a report's timeline: the message shown replaces them. */
        const val ENGINE_RETRY_PREFIX = "CarPlay engine tries again: "
        private const val STOP_TIMEOUT_MILLIS = 20_000L
        /** The empty streams in #126's log were open for 0.07 and 0.1 s. */
        private const val FYT_MEDIA_FOCUS_DELAY_MILLIS = 600L

        /**
         * Installs CarLink's DiPlay hooks; call once from [CarLinkCore.install] in the main
         * process, before any CarPlay session: the car's name for the iPhone (iAP2 and Bonjour,
         * DIPLAY.md §3.5, §12), the vehicle profile's BYD gate (§12), the debug-log setting kept
         * across bootstraps (F6), CarLink's waiting view (F2) and the host-state fan-out.
         */
        fun install(context: Context, profile: VehicleProfile) {
            val app = context.applicationContext
            CarPlayHostIntegration.accessoryName = CarLinkCore.config.accessoryName
            CarPlayHostIntegration.resetDebugLogsOnBootstrap = false
            // One Wi-Fi Direct identity per install: the iPhone rejoins a network it saved.
            CarPlayHostIntegration.wifiP2pStableIdentity = true
            // The IPv6-first experiment remembered IPv6 on the test tablet; forget it once so the
            // proven IPv4 path is used again (WirelessAddressFamilyPlan.ipv6Guess is off).
            val marks = app.getSharedPreferences("carlink_migrations", Context.MODE_PRIVATE)
            if (!marks.getBoolean("forget_ipv6_guess", false)) {
                app.getSharedPreferences("diplay_wireless", Context.MODE_PRIVATE).edit().remove("hotspot_address_family").apply()
                marks.edit().putBoolean("forget_ipv6_guess", true).apply()
            }
            CarPlayHostIntegration.vehicleIntegrations = profile == VehicleProfile.BYD_DILINK
            // FYT's bars make the full window up to ~15 % taller on return from its home screen: scale, keep the session.
            CarPlayHostIntegration.keepSessionOnStereoBars = com.carlink.core.detect.HeadUnitDetector.isFyt
            // The iPhone's empty music stream after a call must not take the stereo's player's audio focus (#126).
            com.shilapi.xcertplay.media.HostAudio.mediaFocusDelayMillis =
                if (com.carlink.core.detect.HeadUnitDetector.isFyt) FYT_MEDIA_FOCUS_DELAY_MILLIS else 0L
            CarPlayHostIntegration.onHostState = HostStates::dispatch
            // The default-grant wait counts from the iPhone's attach (UsbAttachTimes).
            com.shilapi.xcertplay.orchestration.CarPlayController.usbAttachAgeMillis =
                { com.carlink.core.detect.UsbAttachTimes.ageMillis(it.deviceName) }
            // A wired start with no session 8 s after the data paths gets one USB reset (DiPlay WiredStuckReset).
            com.shilapi.xcertplay.orchestration.CarPlayController.resetWiredUsb = { UsbReset.reset(app, it) }
            // A car hotspot that Android calls on while nothing carries it, only with "Switch the car hotspot on".
            com.shilapi.xcertplay.orchestration.CarPlayController.restartStuckHotspot = StuckHotspot.get(app)::restart
            // Android 7 stereos that lose the answer to the iPhone's wired connection (#175): the route, only with Root mode on.
            com.shilapi.xcertplay.network.CarPlayVpnService.rootReplyRoute = { tunnel, add ->
                (!add || com.carlink.core.settings.CarLinkPreferences(app).rootMode) &&
                    com.carlink.core.settings.RootMode.wiredReplyRoute(tunnel, add)
            }
            // Resume music after reconnecting (opt-in): the iPhone's play state, and play pressed after the first picture.
            val resume = ResumeMusic(app.getSharedPreferences("carlink_resume_music", Context.MODE_PRIVATE), "carplay_playing")
            com.shilapi.xcertplay.orchestration.CarPlayController.onPhonePlaying = { playing ->
                if (playing == null) resume.onSessionEnded() else resume.onPhonePlaying(playing)
            }
            // The iPhone's real name and model from the AirPlay session; its deviceId is the Bluetooth address.
            val known = com.carlink.core.detect.KnownPhones(app)
            com.shilapi.xcertplay.orchestration.CarPlayController.onPeerInfo = { name, deviceId, model, osVersion ->
                if (deviceId.isNotBlank()) {
                    known.rememberPeer(deviceId, com.carlink.core.detect.PhonePeer(name, model, osVersion))
                    Connection.get(app).onPhoneIdentified(deviceId)
                }
            }
            HostStates.add { state ->
                if (state == HostState.FirstFrame) {
                    resume.scheduleAfterFirstPicture(CarPlaySettingsPolicy.resumeMusic, CarPlayHostIntegration::pressPlay, TAG)
                }
            }
            // DiPlay's dial waits for CarLink's own page of the iPhone instead of racing its SDP.
            WirelessStartupTimeline.beforeBluetoothDial = BluetoothWarmup::awaitPage
            CarPlayWaitingView.install()
            // The live interface-size areas are declared per session (CarPlaySettingsPolicy.apply).
            // A screen that turns (phone, tablet) gets DiPlay's square canvas with a landscape and a
            // portrait area: turning switches area instead of rebuilding the session (10-50 s, 2026-11-10).
            // A head unit stays on the plain canvas, which is sharper and never turns.
            com.shilapi.xcertplay.CarPlayRotation.setEnabled(app, com.carlink.core.detect.HeadUnitDetector.handheld(app))
            // A BYD restores a journaled cluster/HUD output at app start, as DiPlay's own home does
            // (DiPlayActivity.kt:318; §12 "CarLink never calls onAppOpened").
            if (profile == VehicleProfile.BYD_DILINK) runCatching { BydNavigationOutputs.onAppOpened(app) }
        }
    }
}

/** DiPlay as [CarPlayAdapter] uses it; [DiPlayEngineHooks] in production, fakes in tests. */
interface CarPlayEngineHooks {
    fun hasSession(): Boolean
    fun stopSession(completion: () -> Unit)
    fun addStatusListener(listener: (CarPlayStatus?) -> Unit)
    fun removeStatusListener(listener: (CarPlayStatus?) -> Unit)
    fun addHostStateListener(listener: (HostState) -> Unit)
    fun removeHostStateListener(listener: (HostState) -> Unit)
    fun selectPhone(address: String, name: String)
    fun setWirelessEnabled(enabled: Boolean)

    /** Opens the projection host; returns why it could not, or null. */
    fun openHost(usbAttach: Intent?): Throwable?

    /** [openHost] waits for CarLink to come to the front (true) and has opened the screen (false); main thread. */
    fun setHostWaitListener(listener: ((Boolean) -> Unit)?) {}

    /** DiPlay's wireless `WIRELESS_TIMING` milestones (any thread); null stops them. */
    fun setMilestoneListener(listener: ((WirelessStartupTimeline.Phase) -> Unit)?) {}
    fun setWiredStartSessionListener(listener: (() -> Unit)?) {}

    /** DiPlay's main-screen decoder failures (any thread); null stops them. */
    fun setDecoderFailureListener(listener: ((String) -> Unit)?) {}

    /** DiPlay's iAP2 thread asks it whether to send StartSession once more; null: never. */
    fun setStartSessionAgain(hook: (() -> Boolean)?) {}

    /** The Wi-Fi Direct group's (clients, clients with a DHCP lease) on every change (any thread); null stops. */
    fun watchClients(listener: ((Int, Int) -> Unit)?) {}

    /** The phone's Bluetooth (ACL) link to this device is up. */
    fun phoneLinked(address: String): Boolean = false

    /** Keeps Wi-Fi out of power save while a wireless session runs (DiAuto holds the same lock). */
    fun holdWifi(on: Boolean) {}
}

/** Fans DiPlay's single host-state hook out to every listener (adapter, waiting view). */
object HostStates {
    private val listeners = CopyOnWriteArrayList<(HostState) -> Unit>()

    fun add(listener: (HostState) -> Unit) { listeners.addIfAbsent(listener) }
    fun remove(listener: (HostState) -> Unit) { listeners.remove(listener) }

    internal fun dispatch(state: HostState) = listeners.forEach { it(state) }
}

internal class DiPlayEngineHooks(private val app: Context) : CarPlayEngineHooks {
    override fun hasSession(): Boolean = CarPlayHostIntegration.hasSession()

    /** A CarPlay screen waiting for CarLink to come to the front; dropped by a newer start or a stop. */
    @Volatile private var pendingOpen: Application.ActivityLifecycleCallbacks? = null
    private var hostWait: ((Boolean) -> Unit)? = null

    override fun setHostWaitListener(listener: ((Boolean) -> Unit)?) { hostWait = listener }

    private fun cancelPendingOpen() {
        pendingOpen?.let { (app as Application).unregisterActivityLifecycleCallbacks(it) }
        pendingOpen = null
    }

    override fun stopSession(completion: () -> Unit) {
        // A stopped (or switched) session must not open its CarPlay screen later over Home or Android Auto.
        cancelPendingOpen()
        val main = Handler(Looper.getMainLooper())
        // CarPlayHostIntegration.stopSession works on the main thread.
        if (Looper.myLooper() == Looper.getMainLooper()) CarPlayHostIntegration.stopSession(completion)
        else main.post { CarPlayHostIntegration.stopSession(completion) }
    }

    override fun addStatusListener(listener: (CarPlayStatus?) -> Unit) = CarPlayStatusBus.addListener(listener)
    override fun removeStatusListener(listener: (CarPlayStatus?) -> Unit) = CarPlayStatusBus.removeListener(listener)
    override fun addHostStateListener(listener: (HostState) -> Unit) = HostStates.add(listener)
    override fun removeHostStateListener(listener: (HostState) -> Unit) = HostStates.remove(listener)

    override fun selectPhone(address: String, name: String) = CarPlayHostIntegration.selectPhone(app, address, name)

    override fun setWirelessEnabled(enabled: Boolean) = AirPlayPersistence.saveWirelessEnabled(app, enabled)

    override fun setMilestoneListener(listener: ((WirelessStartupTimeline.Phase) -> Unit)?) {
        WirelessStartupTimeline.milestoneListener = listener
    }

    override fun setWiredStartSessionListener(listener: (() -> Unit)?) {
        WiredStartupTimeline.startSessionListener = listener
    }

    override fun setDecoderFailureListener(listener: ((String) -> Unit)?) {
        com.shilapi.xcertplay.media.HostVideo.mainDecoderFailed = listener
    }

    override fun setStartSessionAgain(hook: (() -> Boolean)?) {
        WirelessStartupTimeline.startSessionAgain = hook
    }

    private var clientsReceiver: BroadcastReceiver? = null

    override fun watchClients(listener: ((Int, Int) -> Unit)?) {
        clientsReceiver?.let { runCatching { app.unregisterReceiver(it) } }
        clientsReceiver = null
        if (listener == null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                @Suppress("DEPRECATION")
                val group = runCatching { intent.getParcelableExtra<WifiP2pGroup>(WifiP2pManager.EXTRA_WIFI_P2P_GROUP) }
                    .getOrNull()?.takeIf { it.isGroupOwner } ?: return
                val clients = group.clientList
                // The lease shows in the client list from Android 15 (TETHER_INTERFACE_CLIENTS_CHANGED).
                val leased = if (Build.VERSION.SDK_INT >= 35) clients.count { it.ipAddress != null } else 0
                listener(clients.size, leased)
            }
        }
        clientsReceiver = receiver
        ContextCompat.registerReceiver(app, receiver, IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun phoneLinked(address: String): Boolean = BluetoothWarmup.linked(app, address)

    private val wifiLock by lazy {
        @Suppress("DEPRECATION") // HIGH_PERF before Q; LOW_LATENCY (foreground, screen on) from Q.
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        app.getSystemService(WifiManager::class.java)?.createWifiLock(mode, "CarLink:CarPlay")?.apply { setReferenceCounted(false) }
    }

    override fun holdWifi(on: Boolean) {
        runCatching { if (on) wifiLock?.acquire() else if (wifiLock?.isHeld == true) wifiLock?.release() }
            .onFailure { Log.w("CarLink-CarPlay", "Wi-Fi lock: ${it.javaClass.simpleName}") }
    }

    override fun openHost(usbAttach: Intent?): Throwable? {
        // Auto-rotate may have changed since install: the turning canvas follows it at each start (#33).
        com.shilapi.xcertplay.CarPlayRotation.setEnabled(app, com.carlink.core.detect.HeadUnitDetector.handheld(app))
        val application = app as Application
        val host = CarPlayScreenStart.intent(application)
        // The host recognises a wired iPhone from the attach action and device extra and forces
        // wired (CarPlayHostActivity.isIphoneUsbAttachment; DIPLAY.md §2.4).
        fun open(from: Activity?) = CarPlayScreenStart.openFor(host, usbAttach) {
            CarPlayScreenStart.open(application, it, noTransition(), from)
        }
        // Android silently drops an activity start from an app with no visible window (background
        // launch rules, Android 10+), e.g. an iPhone already plugged in while CarLink's process is
        // still starting. Open the host once one of CarLink's activities resumes.
        cancelPendingOpen() // only the newest start may open the screen
        if (!inFront()) {
            Log.i("CarLink-CarPlay", "CarLink not in front yet; opening CarPlay when it resumes")
            pendingOpen = object : Application.ActivityLifecycleCallbacks {
                override fun onActivityResumed(activity: Activity) {
                    application.unregisterActivityLifecycleCallbacks(this)
                    if (pendingOpen === this) pendingOpen = null
                    hostWait?.invoke(false)
                    runCatching { open(from = activity) }
                        .onFailure { Log.w("CarLink-CarPlay", "deferred CarPlay open failed: ${it.javaClass.simpleName}") }
                }
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            }.also { application.registerActivityLifecycleCallbacks(it) }
            hostWait?.invoke(true)
            return null
        }
        return runCatching { open(from = null) }.exceptionOrNull()
    }

    /**
     * The host's waiting view is CarLink's Home content (CarPlayWaitingContent), so the start must
     * not slide or fade between two near-identical screens: the driver would see "a different UI".
     */
    private fun noTransition(): Bundle? = android.app.ActivityOptions.makeCustomAnimation(app, 0, 0).toBundle()

    // Only the caller's own processes are listed; IMPORTANCE_FOREGROUND is a resumed activity.
    private fun inFront(): Boolean = Build.VERSION.SDK_INT < 29 ||
        app.getSystemService(ActivityManager::class.java)?.runningAppProcesses.orEmpty()
            .any { it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND }
}
