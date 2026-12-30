package com.carlink.core.settings

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.HostIntegration
import com.andrerinas.openheadunit.connection.carkey.CarKeyBroadcastReceiver
import com.carlink.core.connection.FytZLinkBridge
import com.shilapi.xcertplay.CarPlayHostIntegration
import java.io.Closeable

/**
 * Wheel buttons that some stereos send only as broadcasts (Microntek `irkeyDown/Up`, NWD, Winca,
 * FlyAudio C3, Eryanet, BZ/Joying, Huayu, Geely/ECARX and others), read in the main process with
 * DiAuto's own [CarKeyBroadcastReceiver] mapping, so a key gets the same code Android Auto gets
 * (the stereo's key code, or DiAuto's virtual ids such as 1000 + NWD value, 2001-2005 Eryanet).
 * Used by Learn ([WheelMediaLearning]) and, while CarPlay is in front, by [installForCarPlay].
 */
object WheelKeyBroadcasts {
    private const val TAG = "CarLink-WheelBroadcast"

    /**
     * The receiver's actions without the system media button, which reaches media sessions (Learn's, CarPlay's)
     * on its own, plus this unit's own key actions (CoagentUnit) and FYT MainServer's zLink key commands
     * ([FytZLinkBridge.keyCode], sent while CarPlay is announced, where firmware broadcasts them without zLink's package).
     */
    val ACTIONS: List<String>
        get() = CarKeyBroadcastReceiver.ACTIONS.filter { it != Intent.ACTION_MEDIA_BUTTON } + HostIntegration.extraKeyActions +
            FytZLinkBridge.ACTION

    /** DiAuto's receiver with its keys handed to [onKey] (press true, release false) instead of the phone. */
    internal fun receiver(onKey: (keyCode: Int, down: Boolean) -> Unit) = object : CarKeyBroadcastReceiver() {
        // Nothing in the main process heard these broadcasts before: the stereo's own receivers keep getting them.
        override val abortsOrderedBroadcast = false
        override fun handleKey(context: Context, keyCode: Int, isDown: Boolean) = onKey(keyCode, isDown)
        override fun handleClick(context: Context, keyCode: Int) { onKey(keyCode, true); onKey(keyCode, false) }
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action != FytZLinkBridge.ACTION) return super.onReceive(context, intent)
            FytZLinkBridge.keyCode(intent)?.let { handleClick(context, it) }
        }
    }

    /** Main thread: [onKey] gets each translated key until the result is closed. */
    fun listen(context: Context, onKey: (keyCode: Int, down: Boolean) -> Unit): Closeable {
        val app = context.applicationContext
        val receiver = receiver(onKey)
        // Sent by the stereo's own services, so exported; the priority is DiAuto's (ordered broadcasts).
        val filter = IntentFilter().apply { priority = 1000; ACTIONS.forEach(::addAction) }
        ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        return Closeable { runCatching { app.unregisterReceiver(receiver) } }
    }

    private val gate = DuplicateKeyGate()
    /** True while a broadcast key is being handed to the CarPlay screen, so [duplicateOnCarPlay] lets it through. */
    private var injecting = false
    /** The CarPlay screen is resumed, so learned broadcast keys go to it ([installForCarPlay]). */
    @Volatile var carPlayInFront = false
        private set
    /** Learn is waiting for a button ([WheelMediaLearning.listen]): a stereo command is the button being learnt, not an action. */
    @Volatile var learning = false
        internal set

    /**
     * Main process: while the CarPlay screen ([isCarPlay]: DiPlay's CarPlayHostActivity) is resumed, its
     * wheel-key broadcasts go to that screen's own key dispatch (hostKey, learned remap, knob, media and Siri handling), as if the
     * stereo had sent a key press ([routesToCarPlay]: learned buttons only). On Android Auto DiAuto's
     * receivers do this in `:aa`.
     */
    fun installForCarPlay(app: Application, isCarPlay: (Activity) -> Boolean) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private var listening: Closeable? = null

            override fun onActivityResumed(activity: Activity) {
                if (!isCarPlay(activity)) return
                listening?.close()
                carPlayInFront = true
                listening = listen(activity) { code, down ->
                    if (routesToCarPlay(UnifiedSettingsStore(app).load().wheelKeys, code, activity.hasWindowFocus())) toCarPlay(activity, code, down)
                }
            }

            override fun onActivityPaused(activity: Activity) {
                if (!isCarPlay(activity)) return
                listening?.close()
                listening = null
                carPlayInFront = false
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    /**
     * Only learned buttons go to the CarPlay screen: any other key would reach Android's defaults there
     * (a second volume step, Back). With CarLink's panel over CarPlay ([focused] false) only the CarLink
     * controls button goes, to close it; the rest would move CarPlay under the panel.
     */
    internal fun routesToCarPlay(keys: Map<WheelAction, Int>, code: Int, focused: Boolean): Boolean =
        if (focused) code in keys.values else code == keys[WheelAction.CARLINK]

    private fun toCarPlay(activity: Activity, code: Int, down: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (!gate.accept(DuplicateKeyGate.Source.BROADCAST, carPlayCode(code), down, now)) return
        Log.d(TAG, "wheel broadcast key $code down=$down -> CarPlay screen")
        injecting = true
        try {
            activity.dispatchKeyEvent(KeyEvent(now, now, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, 0))
        } finally {
            injecting = false
        }
    }

    /**
     * Asked first by DiPlay's hostKey hook for every key the CarPlay screen or its media session gets:
     * true drops a press that already came as a broadcast (stereos that send both), so CarPlay acts once.
     */
    fun duplicateOnCarPlay(event: KeyEvent): Boolean = !injecting &&
        !gate.accept(DuplicateKeyGate.Source.ENGINE, carPlayCode(event.keyCode), event.action == KeyEvent.ACTION_DOWN, SystemClock.uptimeMillis())

    /**
     * A stereo key command CarLink acts on itself (FYT MainServer's Siri and call keys, [FytZLinkBridge]):
     * true unless the same press already reached the CarPlay screen or its media session as a key.
     */
    fun firstOnCarPlay(code: Int): Boolean {
        val now = SystemClock.uptimeMillis()
        val first = gate.accept(DuplicateKeyGate.Source.BROADCAST, carPlayCode(code), true, now)
        gate.accept(DuplicateKeyGate.Source.BROADCAST, carPlayCode(code), false, now)
        return first
    }

    /** Compared after the learned remap: a stereo may broadcast its own code and send the media key it stands for. */
    private fun carPlayCode(code: Int) = CarPlayHostIntegration.keyRemap[code] ?: code
}

/**
 * One wheel press that reaches CarPlay both as a broadcast and as a key event or media button.
 * A delivery is dropped when the other source delivered the same key within [windowMs]; a dropped
 * press stays dropped through its repeats and release. Pure, so it is unit tested.
 */
class DuplicateKeyGate(private val windowMs: Long = 300) {
    enum class Source { ENGINE, BROADCAST }

    private val last = HashMap<Pair<Source, Int>, Long>()
    private val dropping = HashSet<Pair<Source, Int>>()

    /** Whether this delivery of [keyCode] (a press when [down]) at [now] (uptime ms) acts. */
    @Synchronized
    fun accept(source: Source, keyCode: Int, down: Boolean, now: Long): Boolean {
        val key = source to keyCode
        if (key in dropping) {
            if (!down) dropping -= key
            return false
        }
        val other = last[(if (source == Source.ENGINE) Source.BROADCAST else Source.ENGINE) to keyCode]
        if (other != null && now - other < windowMs) {
            if (down) dropping += key
            return false
        }
        last[key] = now
        return true
    }
}
