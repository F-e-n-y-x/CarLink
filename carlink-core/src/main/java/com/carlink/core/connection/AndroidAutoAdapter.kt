package com.carlink.core.connection

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import com.carlink.core.connection.aa.AaCommandReceiver
import com.carlink.core.connection.aa.AaProtocol
import com.carlink.core.connection.aa.AaSessionTracker
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.detect.ModulePhone
import com.carlink.core.settings.VehicleProfile
import java.util.concurrent.atomic.AtomicLong

/**
 * Android Auto (DiAuto in the ":aa" process) behind [EngineAdapter]. Main process, main thread.
 *
 * Commands go to [AaCommandReceiver]; CommManager states, engine events and stop acknowledgements
 * come back as package broadcasts ([AaProtocol]). [AaSessionTracker] turns them into
 * [AdapterEvent]s. The session's settings are written beforehand by [SessionManager] through
 * [com.carlink.core.connection.aa.AaSessionSettings].
 *
 * [hasSession] is true from [start] until ":aa" acknowledges the stop: AapService gone and Android
 * Auto's Wi-Fi Direct group released. When ":aa" dies under a session the session fails and stays
 * open until [stop] runs the same cleanup in a fresh ":aa" (the group can outlive its process, and
 * CarPlay's Wi-Fi Direct would find the radio taken). A main process started while ":aa" still
 * runs an engine reports [hasSession] true until a state report says AapService is not running.
 */
class AndroidAutoAdapter internal constructor(
    context: Context,
    private val vehicleProfile: () -> VehicleProfile,
    sendCommand: ((Intent) -> Unit)?,
    processAlive: (() -> Boolean)?,
    private val clock: () -> Long,
    private val limits: AaSessionTracker.Limits,
    private val stopTimeoutMillis: Long,
    /** Removes a leftover Wi-Fi Direct group, then calls back on the main thread (tests: at once). */
    private val removeLeftoverGroup: ((done: () -> Unit) -> Unit)? = null,
    /** The car's battery for EV routing (issue #115); null: never announced. */
    private val ev: com.carlink.core.connection.aa.EvBatteryFeed? = null,
    /** Whether the screen is on; a start while it is off waits for the screen, not the phone ([AaSessionTracker.onScreen]). */
    private val screenOn: () -> Boolean = { true },
) : EngineAdapter {

    /** [vehicleProfile] gates BYD-only engine behaviour per session (DA§12). */
    constructor(context: Context, vehicleProfile: () -> VehicleProfile = { VehicleProfile.GENERIC }) :
        this(context, vehicleProfile, null, null, SystemClock::elapsedRealtime, AaSessionTracker.Limits(), STOP_TIMEOUT_MILLIS,
            ev = com.carlink.core.connection.aa.EvBatteryFeed(context, { com.carlink.core.settings.UnifiedSettingsStore(context).load() }, vehicleProfile),
            screenOn = { context.applicationContext.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false })

    override val engine = Engine.ANDROID_AUTO

    private val app = context.applicationContext
    private val sendCommand: (Intent) -> Unit = sendCommand ?: app::sendBroadcast
    private val processAlive: () -> Boolean = processAlive ?: ::isEngineProcessAlive
    private val handler = Handler(Looper.getMainLooper())

    private class Session(val plan: SessionPlan, val listener: (AdapterEvent) -> Unit, val tracker: AaSessionTracker, val startedAt: Long) {
        /** The ":aa" process that runs this session; 0 until its first report. */
        var enginePid = 0
    }

    private var session: Session? = null
    private var sessionOpen = false
    /** A main process that found ":aa" alive at start-up: open until a report says the service is not running. */
    private var orphanCheck = false
    private var orphanDecision: ((Boolean) -> Unit)? = null
    /** The engine found at start-up showed a picture at its last report; followed until that session ends. */
    private var orphanProjecting = false
    private var stopToken: Long? = null
    /** The last stop left Android Auto's group up for a restart that has not started yet. */
    private var groupKept = false
    /** The phone whose group is kept for the grace after a driver Disconnect. */
    private var keptFor: String? = null
    private var releaseAfterStop = false
    private val stopCallbacks = mutableListOf<() -> Unit>()
    private var deadPolls = 0

    private val stateReceiver = receiver { intent ->
        val connection = intent.getStringExtra(AaProtocol.EXTRA_CONNECTION) ?: return@receiver
        val running = intent.getBooleanExtra(AaProtocol.EXTRA_SERVICE_RUNNING, false)
        if (orphanCheck && session == null && stopToken == null) {
            orphanCheck = false
            if (!running) sessionOpen = false
            Log.i(TAG, "engine found at start-up: service running=$running connection=$connection")
            orphanProjecting = projecting(running, connection)
            orphanDecision?.invoke(orphanProjecting)
            orphanDecision = null
        } else if (session == null && stopToken == null && sessionOpen) {
            // A session kept from before a restart of this process: ":aa" reports every change, so follow it
            // until it ends by itself (the phone left, AapService stopped), else hasSession stayed true for good.
            orphanProjecting = projecting(running, connection)
            if (!running) {
                Log.i(TAG, "the session kept after a restart ended (connection=$connection)")
                sessionOpen = false
            }
        }
        val s = session ?: return@receiver
        // Something (a settings read, a battery reading, Android) started ":aa" again before [tick] missed it.
        val pid = intent.getIntExtra(AaProtocol.EXTRA_PID, 0)
        if (s.enginePid != 0 && pid != 0 && pid != s.enginePid) {
            Log.w(TAG, "the Android Auto process was replaced under the session")
            return@receiver deliver(s, s.tracker.onProcessDied())
        }
        if (pid != 0) s.enginePid = pid
        deliver(s, s.tracker.onState(connection, intent.getStringExtra(AaProtocol.EXTRA_MESSAGE), running,
            intent.getBooleanExtra(AaProtocol.EXTRA_FIRST_FRAME, false), clock()))
    }

    private val eventReceiver = receiver { intent ->
        val kind = intent.getStringExtra(AaProtocol.EXTRA_KIND) ?: return@receiver
        val detail = intent.getStringExtra(AaProtocol.EXTRA_DETAIL)
        Log.i(TAG, "engine event $kind${detail?.let { " ($it)" } ?: ""}")
        if (kind == AaProtocol.KIND_HINT) return@receiver detail?.let { CarLinkCore.config.host.onEngineHint(app, it) } ?: Unit
        val s = session ?: return@receiver
        if (kind == "PHONE_INFO") return@receiver learnPhone(s.plan, detail)
        if (kind == "WIFI_DIRECT_GROUP_FAILED") WifiDirectSupport.noteAndroidAutoGroupFailure(app, detail)
        deliver(s, s.tracker.onEvent(kind, detail, clock()))
    }

    /**
     * The phone's own name and brand from Android Auto's service discovery, stored as session facts.
     * Keyed by its Bluetooth address, or by its USB serial ("usb:<serial>") on a cable when readable.
     */
    private fun learnPhone(plan: SessionPlan, detail: String?) {
        val d = AaProtocol.parseDetail(detail).mapValues { runCatching { java.net.URLDecoder.decode(it.value, "UTF-8") }.getOrDefault(it.value) }
        learnModulePhone(plan, d["name"], d["brand"])
        val key = plan.phoneAddress?.takeUnless(ModulePhone::isKey) ?: plan.pokeAddress
            ?: plan.usbAttach?.let(::usbDevice)?.let { runCatching { it.serialNumber }.getOrNull() }?.takeIf { it.isNotBlank() }?.let { "usb:$it" }
        Log.i(TAG, "phone says name=${d["name"]} brand=${d["brand"]} (stored under ${if (key == null) "nothing: no address or serial" else "its id"})")
        key?.let { com.carlink.core.detect.KnownPhones(app).learn(it, com.carlink.core.detect.PhoneFacts.fromAndroidAuto(d["name"], d["brand"])) }
    }

    /** #97: a phone without a Bluetooth address here is known by its own make and model ([ModulePhone]). */
    private fun learnModulePhone(plan: SessionPlan, name: String?, brand: String?) {
        // A phone asked for by its address is saved under that; the head unit server never goes through the module.
        if (plan.selfMode || plan.path == com.carlink.core.settings.WirelessPath.HEADUNIT_SERVER ||
            plan.phoneAddress?.takeUnless(ModulePhone::isKey) != null) return
        val key = ModulePhone.key(brand) ?: return
        val known = com.carlink.core.detect.KnownPhones(app)
        // The cable gives the name on the box ("Xiaomi 13T Pro"); Wi-Fi only the model code.
        val product = ModulePhone.productName(plan.usbAttach?.let(::usbDevice)?.let { runCatching { it.productName }.getOrNull() })
        // A phone Android's own Bluetooth knows is in the list already, under its address.
        bondedPhones().firstOrNull { (address, bluetoothName) ->
            known.kindOf(address) != com.carlink.core.core.PhoneKind.IPHONE &&
                ModulePhone.isSame(bluetoothName, known.factsOf(address).model?.value, product, name, brand)
        }?.let { (address, _) ->
            Log.i(TAG, "the phone is one paired with this screen; not saved a second time")
            // Its model code too: over Wi-Fi that is all a phone says about itself.
            return known.learn(address, com.carlink.core.detect.PhoneFacts.fromAndroidAuto(name, brand))
        }
        ModulePhone.current = key to (product ?: known.nameOf(key) ?: brand!!.trim())
    }

    /** Address and name of the devices paired with Android's own Bluetooth; none without the permission. */
    private fun bondedPhones(): List<Pair<String, String?>> = runCatching {
        app.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
            .map { it.address to it.name }
    }.getOrDefault(emptyList())

    private val stoppedReceiver = receiver { intent ->
        val token = intent.getLongExtra(AaProtocol.EXTRA_TOKEN, -1)
        if (token != stopToken) return@receiver
        val group = if (intent.hasExtra(AaProtocol.EXTRA_GROUP_RELEASED)) intent.getBooleanExtra(AaProtocol.EXTRA_GROUP_RELEASED, false) else null
        val service = intent.getBooleanExtra(AaProtocol.EXTRA_SERVICE_STOPPED, false)
        if (!service || group == false) Log.w(TAG, "stop finished with serviceStopped=$service groupReleased=$group")
        if (group == false) return@receiver releaseLeftoverGroup("acknowledged (serviceStopped=$service groupReleased=false)")
        if (releaseAfterStop) return@receiver releaseLeftoverGroup("kept for a restart the driver stopped")
        finishStop("acknowledged (serviceStopped=$service groupReleased=$group)")
    }

    private val tick = object : Runnable {
        override fun run() {
            val s = session ?: return
            if (s.tracker.terminal) return
            val now = clock()
            deliver(s, s.tracker.onScreen(screenOn(), now))
            deliver(s, s.tracker.onTick(now))
            if (s.tracker.terminal) return
            if (s.tracker.shouldRepoke(now)) s.plan.pokeAddress?.let { send(AaProtocol.COMMAND_POKE) { putExtra(AaProtocol.EXTRA_ADDRESS, it) } }
            // The receiver starts ":aa" a moment after start(); after that, two misses in a row mean it died.
            if (now - s.startedAt >= PROCESS_GRACE_MILLIS && !processAlive()) {
                if (++deadPolls >= DEAD_POLLS) {
                    Log.w(TAG, "the Android Auto process died under the session")
                    deliver(s, s.tracker.onProcessDied())
                    return
                }
            } else {
                deadPolls = 0
            }
            handler.postDelayed(this, TICK_MILLIS)
        }
    }

    /**
     * Android Auto's engine stopped without releasing its Wi-Fi Direct group (or never answered):
     * the next session (CarPlay's included) found the radio held. The group is removed first,
     * and the log says so for a report (connection audit #8).
     */
    private fun releaseLeftoverGroup(how: String) {
        groupKept = false
        com.carlink.core.diagnostics.EventLog.add("CarLink", "Android Auto did not release Wi-Fi Direct ($how); removing the leftover group")
        (removeLeftoverGroup ?: { done ->
            Thread({
                runCatching { com.carlink.core.engine.WifiDirectReset.removeGroup(app) }
                handler.post(done)
            }, "carlink-aa-group-release").start()
        }).invoke { finishStop(how) }
    }

    /**
     * ":aa" removes a group kept for the grace after Disconnect by itself and tells no one: forget it here too,
     * else every later start ran an extra Android Auto stop first for a group long gone.
     */
    private val graceOver = Runnable {
        // With ":aa" gone its timer went too, and the group may still be up: the next start cleans up then.
        if (!sessionOpen && groupKept && processAlive()) {
            Log.i(TAG, "the Wi-Fi Direct group kept after Disconnect is released by now")
            groupKept = false
            keptFor = null
        }
    }
    /** The grace the stop in progress asked ":aa" for; its clock starts at the acknowledgement ([finishStop]). */
    private var pendingGraceMillis = 0L

    private val stopTimeout = Runnable {
        Log.w(TAG, "no stop acknowledgement from the Android Auto process in ${stopTimeoutMillis}ms; releasing anyway")
        releaseLeftoverGroup("timed out")
    }

    private val orphanTimeout = Runnable {
        if (orphanCheck && session == null && stopToken == null) {
            Log.i(TAG, "no report from the Android Auto process at start-up; nothing runs there")
            orphanCheck = false
            sessionOpen = false
            orphanDecision?.invoke(false)
            orphanDecision = null
        }
    }

    init {
        listOf(stateReceiver to AaProtocol.ACTION_STATE, eventReceiver to AaProtocol.ACTION_EVENT,
            stoppedReceiver to AaProtocol.ACTION_STOPPED).forEach { (r, action) ->
            ContextCompat.registerReceiver(app, r, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        if (this.processAlive()) {
            // An engine may have outlived the main process; ask before claiming nothing runs.
            sessionOpen = true
            orphanCheck = true
            send(AaProtocol.COMMAND_REPORT)
            handler.postDelayed(orphanTimeout, ORPHAN_REPORT_MILLIS)
        }
    }

    override fun hasSession(): Boolean = sessionOpen

    /** The session kept from before a restart still shows a picture: its last report said so and ":aa" lives. */
    override fun keptSessionProjects(): Boolean =
        sessionOpen && session == null && stopToken == null && orphanProjecting && processAlive()

    private fun projecting(running: Boolean, connection: String) = running &&
        (connection == AaProtocol.CONNECTION_HANDSHAKE_COMPLETE || connection == AaProtocol.CONNECTION_TRANSPORT_STARTED)

    override fun whenOrphanKnown(decide: (projecting: Boolean) -> Unit) {
        if (orphanCheck) orphanDecision = decide else decide(false)
    }

    override fun recover(action: RecoveryAction): Boolean {
        val s = session ?: return false
        if (s.tracker.terminal || stopToken != null) return false
        return when (action) {
            // DiAuto's manual poke is one 20 s hold; a silent phone gets another (DA§2.7).
            RecoveryAction.NUDGE -> {
                val address = s.plan.pokeAddress
                if (s.plan.transport != Transport.WIRELESS || address == null) return false
                Log.i(TAG, "watchdog: waking the phone again")
                s.tracker.onWoken(clock())
                send(AaProtocol.COMMAND_POKE) { putExtra(AaProtocol.EXTRA_ADDRESS, address) }
                true
            }
            RecoveryAction.RESWITCH_USB -> {
                if (s.plan.transport != Transport.USB) return false
                Log.i(TAG, "watchdog: sending the accessory switch again")
                send(AaProtocol.COMMAND_RESWITCH_USB)
                true
            }
            else -> false
        }
    }

    override fun start(plan: SessionPlan, listener: (AdapterEvent) -> Unit) {
        check(!sessionOpen) { "Android Auto start while the previous session has not stopped" }
        check(plan.engine == Engine.ANDROID_AUTO) { "not an Android Auto plan: ${plan.engine}" }
        val now = clock()
        val tracker = AaSessionTracker(plan.transport, limits, plan.selfMode)
        val s = Session(plan, listener, tracker, now)
        session = s
        sessionOpen = true
        ModulePhone.current = null
        groupKept = false
        handler.removeCallbacks(graceOver)
        orphanCheck = false
        orphanProjecting = false
        deadPolls = 0
        Log.i(TAG, "start transport=${plan.transport} path=${plan.path} phone=${plan.phoneAddress != null} attempt=${plan.attempt} self=${plan.selfMode}")
        deliver(s, tracker.begin(now))
        deliver(s, tracker.onScreen(screenOn(), now))
        val profile = vehicleProfile().name
        val evExtras = runCatching { ev?.startExtras() }.onFailure { Log.w(TAG, "EV: $it") }.getOrNull() ?: {}
        if (plan.selfMode) send(AaProtocol.COMMAND_START_SELF) { putExtra(AaProtocol.EXTRA_VEHICLE_PROFILE, profile); evExtras() }
        else when (plan.transport) {
            Transport.WIRELESS -> send(AaProtocol.COMMAND_START_WIRELESS) {
                putExtra(AaProtocol.EXTRA_ADDRESS, plan.pokeAddress)
                putExtra(AaProtocol.EXTRA_VEHICLE_PROFILE, profile)
                evExtras()
            }
            Transport.USB -> send(AaProtocol.COMMAND_START_USB) {
                putExtra(AaProtocol.EXTRA_ADDRESS, plan.pokeAddress)
                putExtra(AaProtocol.EXTRA_VEHICLE_PROFILE, profile)
                plan.usbAttach?.let(::usbDevice)?.let { putExtra(AaProtocol.EXTRA_USB_DEVICE, it) }
                evExtras()
            }
        }
        ev?.start { extras -> send(AaProtocol.COMMAND_BATTERY, extras) }
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, TICK_MILLIS)
    }

    override fun stop(onStopped: () -> Unit) = stop(false, onStopped)

    override fun stop(keepWirelessNetwork: Boolean, onStopped: () -> Unit) = stop(keepWirelessNetwork, false, onStopped)

    override fun stopForDriver(onStopped: () -> Unit) = stop(true, true, onStopped)

    override fun hasKeptGroup(phoneAddress: String?) =
        groupKept && (phoneAddress == null || keptFor.equals(phoneAddress, ignoreCase = true))

    private fun stop(keepWirelessNetwork: Boolean, grace: Boolean, onStopped: () -> Unit) {
        // A group kept for a restart that never started (the driver stopped in between) still needs this stop.
        if (!sessionOpen && !groupKept) {
            handler.post { onStopped() }
            return
        }
        val keep = keepWirelessNetwork && sessionOpen && session?.plan?.transport == Transport.WIRELESS &&
            session?.plan?.selfMode != true
        val graceMillis = if (keep && grace) GROUP_GRACE_MILLIS else 0L
        session?.tracker?.close()
        handler.removeCallbacks(tick)
        stopCallbacks += onStopped
        if (stopToken != null) {
            // A plain stop joining a keeping one: the group goes once the engine has stopped.
            if (!keep && groupKept) releaseAfterStop = true
            return
        }
        sessionOpen = true
        groupKept = keep
        keptFor = if (graceMillis > 0) session?.plan?.phoneAddress else null
        handler.removeCallbacks(graceOver)
        pendingGraceMillis = graceMillis
        val token = nextToken.incrementAndGet()
        stopToken = token
        orphanCheck = false
        orphanProjecting = false
        Log.i(TAG, "stop requested${if (graceMillis > 0) " (keeping Wi-Fi Direct group for ${graceMillis / 1000} s after Disconnect)"
            else if (keep) " (keeping Wi-Fi Direct for the restart)" else ""}")
        ev?.stop() // before the stop: a later battery broadcast would start ":aa" again
        send(AaProtocol.COMMAND_STOP) {
            putExtra(AaProtocol.EXTRA_TOKEN, token)
            putExtra(AaProtocol.EXTRA_KEEP_GROUP, keep)
            putExtra(AaProtocol.EXTRA_GRACE_MILLIS, graceMillis)
        }
        handler.postDelayed(stopTimeout, stopTimeoutMillis)
    }

    /** Unregisters the receivers (tests, or an adapter that is replaced). */
    fun release() {
        ev?.stop()
        handler.removeCallbacksAndMessages(null)
        listOf(stateReceiver, eventReceiver, stoppedReceiver).forEach { runCatching { app.unregisterReceiver(it) } }
    }

    private fun finishStop(how: String) {
        ev?.stop()
        handler.removeCallbacks(stopTimeout)
        handler.removeCallbacks(tick)
        stopToken = null
        releaseAfterStop = false
        session = null
        sessionOpen = false
        // ":aa" arms its grace right before it acknowledges (after AapService's stop, up to 6 s), so this
        // clock starts here: started at stop() it ran out before ":aa" had removed the group.
        if (groupKept && pendingGraceMillis > 0) handler.postDelayed(graceOver, pendingGraceMillis + GRACE_MARGIN_MILLIS)
        pendingGraceMillis = 0L
        Log.i(TAG, "stopped: $how")
        val callbacks = stopCallbacks.toList()
        stopCallbacks.clear()
        callbacks.forEach { it() }
    }

    private fun deliver(s: Session, events: List<AdapterEvent>) {
        if (session !== s || stopToken != null) return
        // A stale accessory (RELIABILITY_AUDIT K2): switch it again at once, before reporting.
        if (s.tracker.takeReswitchRequest()) {
            Log.i(TAG, "USB session ended before any frame; sending the accessory switch again")
            send(AaProtocol.COMMAND_RESWITCH_USB)
        }
        events.forEach { event ->
            Log.i(TAG, "-> $event")
            s.listener(event)
        }
    }

    private fun send(command: String, extras: Intent.() -> Unit = {}) {
        sendCommand(Intent(AaProtocol.ACTION_COMMAND)
            .setClass(app, AaCommandReceiver::class.java)
            .putExtra(AaProtocol.EXTRA_COMMAND, command)
            .apply(extras))
    }

    private fun usbDevice(attach: Intent): UsbDevice? = if (Build.VERSION.SDK_INT >= 33) {
        attach.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
    } else {
        @Suppress("DEPRECATION") attach.getParcelableExtra(UsbManager.EXTRA_DEVICE)
    }

    private fun isEngineProcessAlive(): Boolean {
        val name = app.packageName + AaProtocol.ENGINE_PROCESS_SUFFIX
        return app.getSystemService(ActivityManager::class.java)?.runningAppProcesses
            ?.any { it.processName == name } == true
    }

    private fun receiver(onReceive: (Intent) -> Unit) = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onReceive(intent)
    }

    internal companion object {
        private const val TAG = "CarLink-AAAdapter"
        const val TICK_MILLIS = 1_000L
        /** How long Android Auto's Wi-Fi Direct group stays up after a driver Disconnect. */
        const val GROUP_GRACE_MILLIS = 30_000L
        /** ":aa" ends its grace on its own clock: a little after it, so a relaunch inside the grace still finds the group. */
        private const val GRACE_MARGIN_MILLIS = 2_000L
        /** Covers AapService's stop (6 s), the group release wait (4 s) and the removal in ":aa". */
        const val STOP_TIMEOUT_MILLIS = 20_000L
        const val PROCESS_GRACE_MILLIS = 5_000L
        const val DEAD_POLLS = 3
        const val ORPHAN_REPORT_MILLIS = 5_000L
        private val nextToken = AtomicLong(System.nanoTime())
    }
}

/** The phone to wake over Bluetooth; none for the head unit server, which this screen dials over Wi-Fi (#70). */
private val SessionPlan.pokeAddress: String?
    get() = if (path == com.carlink.core.settings.WirelessPath.HEADUNIT_SERVER) null else phoneAddress?.takeUnless(ModulePhone::isKey)
