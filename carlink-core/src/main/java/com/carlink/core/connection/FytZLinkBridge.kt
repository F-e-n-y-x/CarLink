package com.carlink.core.connection

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import com.carlink.core.detect.HeadUnitDetector
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.settings.CarLinkPreferences
import com.carlink.core.settings.UnifiedSettingsStore
import com.carlink.core.settings.WheelAction
import com.carlink.core.settings.WheelKeyBroadcasts
import com.shilapi.xcertplay.CarPlayHostIntegration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Beside [FytHeadUnit], while a CarPlay session is connected on an FYT unit (Settings › Connection ›
 * "Act as zLink for the stereo", on by default):
 * - CarLink cuts the stereo's own Bluetooth phone link and restores it afterwards ([FytPhoneLinkCut],
 *   toolkit module 2 cmd 13), so FYT's call screen no longer covers CarPlay during a call (#126);
 * - it tells MainServer (com.syu.ms) "CarPlay connected" the way the stereo's zLink does (status CONNECTED,
 *   phoneType ios_carplay, phoneMode carplay_wired/wireless, then MAIN_PAGE_SHOW; withdrawn with
 *   MAIN_PAGE_HIDDEN and DISCONNECT).
 *
 * The announcement only works where com.zjinnova.zlink is installed: MainServer registers its zLink
 * receiver only then (UIS7862 Android 10 ms g/l.java), and only then cuts its own link and sends the
 * wheel's voice, answer and hang-up keys as zLink's REQ_SPEC_FUNC_CMD 1500 / 5 / 6. Those key commands
 * are sent with setPackage("com.zjinnova.zlink"), so they reach CarLink only on firmware that broadcasts
 * them without a package (seen in the j0hann3sk/CarLink-ZLINK_fix fork's unit); [action] handles them
 * when they do come. On other units the learned wheel keys ([WheelKeyBroadcasts]) are the way.
 */
object FytZLinkBridge {
    private const val TAG = "CarLink-ZLinkBridge"
    const val ACTION = "com.zjinnova.zlink"
    const val SIRI = 1500
    const val ANSWER = 5
    const val HANG_UP = 6

    /** What CarLink last told MainServer; null when nothing is announced. */
    @Volatile private var announced: Transport? = null
    @Volatile private var installed = false
    private const val ZLINK_PACKAGE = "com.zjinnova.zlink"

    /** Main process, FYT units with MainServer only; idempotent. */
    fun install(context: Context) {
        val app = context.applicationContext
        if (installed || !HeadUnitDetector.isFyt || !mainServerPresent(app)) return
        installed = true
        ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val settings = UnifiedSettingsStore(context).load()
                onStereoCommand(intent, settings.wheelKeys, settings.ignoredWheelKeys)
            }
        }, IntentFilter(ACTION), ContextCompat.RECEIVER_EXPORTED) // MainServer is another app
        if (!zLinkPresent(app)) {
            EventLog.add("CarLink", "FYT: MainServer zLink plugin inactive ($ZLINK_PACKAGE not installed); " +
                "the CarPlay announcement and its wheel keys have no effect here")
        }
        val preferences = CarLinkPreferences(app)
        val fyt = FytHeadUnit(app)
        linkCut = FytHeadUnit.phoneLinkCutIf(
            fyt = HeadUnitDetector.isFyt,
            mainServer = mainServerPresent(app),
            flag = object : FytPhoneLinkCut.Flag {
                override var cut: Boolean
                    get() = preferences.fytPhoneLinkCut
                    set(value) { preferences.fytPhoneLinkCut = value }
            },
            send = { cut, done ->
                // FYT's module carries wireless CarPlay's iAP2 link itself; if cutting Android's phone link
                // makes it wait for a reconnect, a tester's log should show that both happened.
                val route = com.shilapi.xcertplay.transport.ModuleIap2Route
                if (cut && route.enabled && route.kind == com.shilapi.xcertplay.transport.ModuleIap2Route.Kind.FYT_RF_SERIAL) {
                    EventLog.add("CarLink", "FYT: cutting the stereo phone link while CarPlay uses the FYT module route " +
                        "(FYT_RF_SERIAL); a reconnect may wait on it")
                }
                fyt.sendPhoneLinkCut(cut, done)
            },
            log = { EventLog.add("CarLink", it) },
        )
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            Connection.get(app).state.map(::connectedCarPlay).distinctUntilChanged().collect { follow(app, it) }
        }
        // Also at start-up: a cut left by a killed process is restored while no CarPlay session runs.
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            Connection.get(app).state.collect { linkCut?.onState(it, preferences.actAsZLink) }
        }
    }

    /** Main thread only. */
    private var linkCut: FytPhoneLinkCut? = null

    /** FYT ACC on ([HeadUnitSignals]): an owed restore of the stereo's phone link is tried at once. */
    fun onAccOn() {
        linkCut?.retryNow()
    }

    /** The stereo's Bluetooth phone state during a session ([FytHeadUnit]'s watch), main thread. */
    internal fun onStereoPhoneState(state: Int) {
        linkCut?.onPhoneState(state)
    }

    private fun zLinkPresent(context: Context): Boolean =
        runCatching { context.packageManager.getApplicationInfo(ZLINK_PACKAGE, 0) }.isSuccess

    /** The driver's switch: withdraws and restores the phone link at once when off; announces and cuts for a connected CarPlay session when on. */
    fun setEnabled(context: Context, on: Boolean) {
        CarLinkPreferences(context).actAsZLink = on
        if (!installed) return
        val state = Connection.get(context).state.value
        follow(context.applicationContext, connectedCarPlay(state))
        linkCut?.onState(state, on)
    }

    fun mainServerPresent(context: Context): Boolean =
        runCatching { context.packageManager.getApplicationInfo(FytHeadUnit.MS_PACKAGE, 0) }.isSuccess

    /** The transport of a connected CarPlay session, else null. */
    fun connectedCarPlay(state: SessionState): Transport? = (state as? SessionState.Active)
        ?.takeIf { it.request.engine == Engine.CARPLAY && it.phase == SessionState.Phase.Connected }?.request?.transport

    internal fun follow(context: Context, transport: Transport?) {
        val wanted = transport?.takeIf { CarLinkPreferences(context).actAsZLink }
        if (wanted == announced) return
        announced?.let { send(context, withdrawIntents(it), "withdrew CarPlay from the stereo") }
        announced = wanted
        wanted?.let { send(context, announceIntents(it), "announced CarPlay (${mode(it)}) to the stereo as zLink") }
    }

    private fun mode(transport: Transport) = if (transport == Transport.WIRELESS) "carplay_wireless" else "carplay_wired"

    private fun status(status: String, transport: Transport? = null) = Intent(ACTION).setPackage(FytHeadUnit.MS_PACKAGE)
        .putExtra("status", status).apply { transport?.let { putExtra("phoneType", "ios_carplay").putExtra("phoneMode", mode(it)) } }

    fun announceIntents(transport: Transport) = listOf(status("CONNECTED", transport), status("MAIN_PAGE_SHOW"))
    fun withdrawIntents(transport: Transport) = listOf(status("MAIN_PAGE_HIDDEN"), status("DISCONNECT", transport))

    private fun send(context: Context, intents: List<Intent>, note: String) {
        runCatching { intents.forEach(context::sendBroadcast) }
            .onSuccess { EventLog.add("CarLink", "FYT: $note") }
            .onFailure { Log.w(TAG, "broadcast failed", it) }
    }

    /**
     * A MainServer wheel-key command as a key code (1500, or 5/6, which are KEYCODE_CALL/ENDCALL), or null.
     * Learn and the CarPlay screen get it as a press of that code ([WheelKeyBroadcasts]).
     */
    fun keyCode(intent: Intent): Int? = intent.takeIf { it.getStringExtra("command") == "REQ_SPEC_FUNC_CMD" }
        ?.getIntExtra("specFuncCode", 0)?.takeIf { it == SIRI || it == ANSWER || it == HANG_UP }

    /**
     * The CarPlay action for a MainServer key command, or null: only while announced.
     * - A code the driver learned ([learned]) is that button's: with the CarPlay screen in front
     *   ([carPlayInFront]) [WheelKeyBroadcasts] hands it to the screen's key dispatch (hostKey for CarLink
     *   controls, the learned remap, knob and media); behind it only a learned Siri or call action acts here.
     *   CarLink controls never reaches the phone.
     * - Otherwise 1500 opens Siri, 5 and 6 answer and end the call, unless a learned call button (#106) already
     *   sends that action: it may also arrive as a key, and a second hook-switch press would hang up.
     * - An [ignored] button does nothing (#245); hostKey, which swallows it elsewhere, is not asked here.
     */
    fun action(intent: Intent, learned: Map<WheelAction, Int>, carPlayInFront: Boolean, ignored: Set<Int> = emptySet()): WheelAction? {
        // While Learn waits, the press is the button being learnt: no Siri, no call answered.
        if (announced == null || WheelKeyBroadcasts.learning) return null
        val code = keyCode(intent)?.takeIf { it !in ignored } ?: return null
        val mine = learned.entries.firstOrNull { it.value == code }?.key
        return when {
            mine != null -> mine.takeIf { !carPlayInFront && it in DIRECT }
            code == SIRI -> WheelAction.VOICE
            code == ANSWER -> WheelAction.ANSWER.takeIf { it !in learned }
            else -> WheelAction.HANG_UP.takeIf { it !in learned }
        }
    }

    private val DIRECT = setOf(WheelAction.VOICE, WheelAction.ANSWER, WheelAction.HANG_UP)

    private fun onStereoCommand(intent: Intent, learned: Map<WheelAction, Int>, ignored: Set<Int>) {
        val action = action(intent, learned, WheelKeyBroadcasts.carPlayInFront, ignored) ?: return
        // The same press as a key event or media button on the CarPlay screen acts once.
        if (!WheelKeyBroadcasts.firstOnCarPlay(intent.getIntExtra("specFuncCode", 0))) return
        val sent = when (action) {
            WheelAction.VOICE -> CarPlayHostIntegration.requestSiri()
            WheelAction.ANSWER -> CarPlayHostIntegration.answerCall()
            else -> CarPlayHostIntegration.endCall()
        }
        EventLog.add("CarLink", "FYT: stereo key ${intent.getIntExtra("specFuncCode", 0)} -> CarPlay $action sent=$sent")
    }
}
