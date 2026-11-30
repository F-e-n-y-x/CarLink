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
 * Beside [FytHeadUnit]: while a CarPlay session is connected on an FYT unit, CarLink tells MainServer
 * (com.syu.ms) "CarPlay connected" the way the stereo's zLink does (status CONNECTED, phoneType
 * ios_carplay, phoneMode carplay_wired/wireless, then MAIN_PAGE_SHOW; withdrawn with MAIN_PAGE_HIDDEN
 * and DISCONNECT). MainServer then drops its own Bluetooth hands-free link to the iPhone and sends
 * the wheel's voice, answer and hang-up keys as zLink's REQ_SPEC_FUNC_CMD 1500 / 5 / 6, which come
 * back here as Siri and CarPlay's call controls (re-headunit-apps joying-qcm6125.md, speedplay.md §7).
 * Off: Settings › Connection › "Act as zLink for the stereo". From the j0hann3sk/CarLink-ZLINK_fix fork.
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

    /** Main process, FYT units with MainServer only; idempotent. */
    fun install(context: Context) {
        val app = context.applicationContext
        if (installed || !HeadUnitDetector.isFyt || !mainServerPresent(app)) return
        installed = true
        ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                onStereoCommand(intent, UnifiedSettingsStore(context).load().wheelKeys)
            }
        }, IntentFilter(ACTION), ContextCompat.RECEIVER_EXPORTED) // MainServer is another app
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            Connection.get(app).state.map(::connectedCarPlay).distinctUntilChanged().collect { follow(app, it) }
        }
    }

    /** The driver's switch: withdraws at once when off, announces a running CarPlay session when on. */
    fun setEnabled(context: Context, on: Boolean) {
        CarLinkPreferences(context).actAsZLink = on
        if (installed) follow(context.applicationContext, connectedCarPlay(Connection.get(context).state.value))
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
     */
    fun action(intent: Intent, learned: Map<WheelAction, Int>, carPlayInFront: Boolean): WheelAction? {
        // While Learn waits, the press is the button being learnt: no Siri, no call answered.
        if (announced == null || WheelKeyBroadcasts.learning) return null
        val code = keyCode(intent) ?: return null
        val mine = learned.entries.firstOrNull { it.value == code }?.key
        return when {
            mine != null -> mine.takeIf { !carPlayInFront && it in DIRECT }
            code == SIRI -> WheelAction.VOICE
            code == ANSWER -> WheelAction.ANSWER.takeIf { it !in learned }
            else -> WheelAction.HANG_UP.takeIf { it !in learned }
        }
    }

    private val DIRECT = setOf(WheelAction.VOICE, WheelAction.ANSWER, WheelAction.HANG_UP)

    private fun onStereoCommand(intent: Intent, learned: Map<WheelAction, Int>) {
        val action = action(intent, learned, WheelKeyBroadcasts.carPlayInFront) ?: return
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
