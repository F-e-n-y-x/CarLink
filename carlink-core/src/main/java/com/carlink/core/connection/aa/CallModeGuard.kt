package com.carlink.core.connection.aa

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import com.andrerinas.openheadunit.aap.protocol.Channel
import com.andrerinas.openheadunit.utils.AppLog

/**
 * ":aa" process, while an Android Auto session runs: keeps spoken directions audible on a stereo whose
 * phone module leaves Android in call mode.
 *
 * Seen on an Alps MT8163 stereo (2026-12-02, issue #128) with "Separate audio streams" on, where
 * directions play on the call stream:
 * - After a Bluetooth hands-free call ended and its audio link closed, the audio mode stayed IN_CALL.
 *   The call stream then went to the closed call path, so directions were silent (the phone's audio
 *   was there, peak 14554) until a reboot; the knob turned the call volume, and the radio played loud.
 *
 * So: once a call has ended and its audio closed for [SETTLE_MS], a mode still IN_CALL is set back to
 * NORMAL; if the mode does not move, each prompt plays on the music stream instead of the dead call path
 * until it does. A call in progress is never touched: nothing happens until a call is seen to end. Nor is
 * IN_COMMUNICATION (VoIP apps, DiAuto's own microphone through a Bluetooth headset), and nothing at all
 * happens unless directions play on the call stream.
 *
 * What the car tests showed (2026-12-03): after a call that was answered the mode goes back to NORMAL
 * by itself within about 3 s; it stays IN_CALL after a call that ended while still ringing. Setting
 * NORMAL from here does not move it then ("set NORMAL -> now IN_CALL"): Android keeps one mode per
 * process that asked for one and uses the newest, and NORMAL only withdraws the caller's own. Playing
 * on the music stream was no answer either: the knob turns the call volume in that state, and the
 * music level was 1 of 40.
 *
 * So when NORMAL does not take, CarLink asks for a mode of its own, RINGTONE: it becomes the newest,
 * and it is the one mode besides NORMAL in which Android is not in a call, so sound is routed as usual
 * and directions play on the call stream again. It is held until a call starts (given back at once:
 * the stereo's own IN_CALL is right for a call) or the session ends. Only if the stereo refuses that
 * as well do prompts fall back to the music stream.
 *
 * The call broadcasts are watched for the whole CarLink session, not only while Android Auto is connected:
 * they are not sticky, so a call that starts while Android Auto reconnects after a short wireless drop would
 * otherwise be missed and taken for the stuck mode. Such a reconnect releases the hold (the next prompt asks
 * again) but keeps what is known about calls; CarLink's own stop ([sessionStopped]) forgets them, so a new
 * session starts clean.
 *
 * It does not touch stream volumes: the stereo ignores a call-stream level set by an app and applies
 * its own.
 */
object CallModeGuard {
    private const val P = "CallModeGuard:"
    private const val SETTLE_MS = 2_000L
    /**
     * An answered call's mode cleared by itself within 2.3 s of its audio closing: wait just past that before
     * taking the mode over (taking it over needlessly does no harm; the radio is loud while the call mode lasts).
     */
    private const val TAKE_OVER_MS = 3_500L
    /** The mode CarLink holds over a stuck call mode: not a call for Android's routing, and needs no permission. */
    private const val HELD_MODE = AudioManager.MODE_RINGTONE

    @Volatile private var app: Context? = null
    @Volatile private var running = false
    private var receiver: BroadcastReceiver? = null

    /** Calls by id that are in a live state (not TERMINATED). */
    private val liveCalls = mutableSetOf<String>()
    /** When the hands-free audio link last closed (elapsedRealtime), or 0 while it is open / unseen. */
    @Volatile internal var audioClosedAt = 0L
    @Volatile internal var callEnded = false
    /** The "set NORMAL" and music-stream lines of this episode (since the last call ended) are logged. */
    @Volatile private var loggedReset = false
    @Volatile private var loggedFallback = false
    /** CarLink's own mode request is in place over a stuck call mode. */
    @Volatile private var holding = false
    /** The stereo refused the take-over in this session: do not ask again at every prompt. */
    @Volatile private var takeOverRefused = false

    /** Directions play on the call stream: "Separate audio streams" without car volume groups. */
    private fun directionsOnCallStream(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences(com.andrerinas.openheadunit.utils.Settings.PREFS_NAME, Context.MODE_PRIVATE)
        return p.getBoolean("separate-audio-streams", false) && !p.getBoolean("car-volume-groups", false)
    }

    // start/stop/sessionStopped/takeOver/release/check run on Main, trackStream on the transport thread: one lock
    // (this object).
    /** Android Auto's transport started. The first start of a CarLink session also starts watching calls. */
    @Synchronized
    fun start(context: Context) {
        val ctx = context.applicationContext
        app = ctx
        if (running) return
        running = true
        loggedReset = false
        loggedFallback = false
        ctx.getSystemService(AudioManager::class.java)?.let { release(it, "a session is starting") }
        takeOverRefused = false
        if (receiver == null) register(ctx)
    }

    /**
     * Android Auto's transport ended. A reconnect may follow inside the same CarLink session, so the call
     * receiver and what it knows ([liveCalls], [callEnded], [audioClosedAt]) stay; only the hold is given back.
     */
    @Synchronized
    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacksAndMessages(null)
        app?.getSystemService(AudioManager::class.java)?.let { release(it, "the session ended") }
    }

    /** CarLink's session ended (its stop command): stop watching calls and forget them, under the same lock. */
    @Synchronized
    fun sessionStopped() {
        stop()
        val ctx = app
        receiver?.let { r -> ctx?.let { runCatching { it.unregisterReceiver(r) } } }
        receiver = null
        synchronized(liveCalls) { liveCalls.clear() }
        callEnded = false
        audioClosedAt = 0L
    }

    /**
     * [com.andrerinas.openheadunit.HostIntegration.trackStream]: a speech track on the call stream while the
     * mode is stuck in a call after one ended. Sets the mode back, or takes it over; if both fail, music.
     */
    fun trackStream(channel: Int, stream: Int): Int? {
        if (!running || channel != Channel.ID_AU1 || stream != AudioManager.STREAM_VOICE_CALL) return null
        val ctx = app ?: return null
        if (!directionsOnCallStream(ctx)) return null
        val am = ctx.getSystemService(AudioManager::class.java) ?: return null
        synchronized(this) {
            if (!running || !stuck(am)) return null
            resetMode(am, "a prompt is starting")
            if (am.mode != AudioManager.MODE_IN_CALL) return null
            if (takeOver(am, "a prompt is starting")) return null
            if (!loggedFallback) {
                loggedFallback = true
                AppLog.w("$P the mode stays ${modeName(am.mode)}: directions play on the music stream until it is NORMAL again")
            }
            return AudioManager.STREAM_MUSIC
        }
    }

    /** Puts CarLink's own mode over the stuck one; false when the stereo keeps a call mode all the same. */
    @Synchronized
    internal fun takeOver(am: AudioManager, why: String): Boolean {
        if (!running) return false
        if (holding && am.mode == HELD_MODE) return true
        if (takeOverRefused) return false
        val before = am.mode
        runCatching { am.mode = HELD_MODE }
            .onFailure { AppLog.w("$P setMode(${modeName(HELD_MODE)}) failed: ${it.javaClass.simpleName}: ${it.message}") }
        val now = am.mode
        holding = now == HELD_MODE
        if (holding) {
            AppLog.i("$P the mode stayed ${modeName(before)} ($why): CarLink now holds ${modeName(HELD_MODE)} over it, " +
                "so directions play on the call stream; given back when a call starts or the session ends")
        } else {
            takeOverRefused = true
            runCatching { am.mode = AudioManager.MODE_NORMAL } // withdraw the request the stereo did not honour
            AppLog.w("$P the mode stayed ${modeName(before)} ($why): asked for ${modeName(HELD_MODE)}, the stereo keeps ${modeName(now)}")
        }
        return holding
    }

    /** Withdraws CarLink's mode request, so the stereo's own mode rules again. */
    @Synchronized
    internal fun release(am: AudioManager, why: String) {
        if (!holding) return
        holding = false
        runCatching { am.mode = AudioManager.MODE_NORMAL }
            .onFailure { AppLog.w("$P setMode(NORMAL) failed: ${it.javaClass.simpleName}: ${it.message}") }
        AppLog.i("$P $why: CarLink gave the mode back -> now ${modeName(am.mode)}")
    }

    /** IN_CALL, though a call ended, none is live and the hands-free audio has been closed a while. */
    private fun stuck(am: AudioManager): Boolean {
        val mode = am.mode
        if (mode == AudioManager.MODE_NORMAL) outOfCall()
        if (mode != AudioManager.MODE_IN_CALL) return false
        val live = synchronized(liveCalls) { liveCalls.isNotEmpty() }
        return stuckAfterCall(callEnded, live, audioClosedAt, SystemClock.elapsedRealtime())
    }

    /** Pure rule, for tests: a call was seen to end, none is live, its audio closed [SETTLE_MS] ago or more. */
    internal fun stuckAfterCall(callEnded: Boolean, liveCall: Boolean, audioClosedAt: Long, now: Long): Boolean =
        callEnded && !liveCall && audioClosedAt > 0L && now - audioClosedAt >= SETTLE_MS

    /**
     * The mode is NORMAL and not through CarLink's hold: the call that ended is over for this guard, so a later
     * IN_CALL is not taken for it (a stale "a call ended" would trip it later in the session).
     */
    private fun outOfCall() {
        if (holding) return
        callEnded = false
        audioClosedAt = 0L
    }

    private fun resetMode(am: AudioManager, why: String) {
        val before = am.mode
        runCatching { am.mode = AudioManager.MODE_NORMAL }
            .onFailure { AppLog.w("$P setMode(NORMAL) failed: ${it.javaClass.simpleName}: ${it.message}") }
        val now = am.mode
        if (!loggedReset) {
            loggedReset = true
            AppLog.i("$P call over, mode was ${modeName(before)} ($why): set NORMAL -> now ${modeName(now)}")
        }
        if (now == AudioManager.MODE_NORMAL) outOfCall()
    }

    @Synchronized
    private fun check() {
        val ctx = app ?: return
        if (!running || !directionsOnCallStream(ctx)) return
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        if (!stuck(am)) return
        resetMode(am, "after the call ended")
        if (am.mode == AudioManager.MODE_IN_CALL && SystemClock.elapsedRealtime() - audioClosedAt >= TAKE_OVER_MS) {
            takeOver(am, "${TAKE_OVER_MS / 1000} s after the call's audio closed")
        }
    }

    /** A call is starting (a live call state or its audio opening): the stereo's own call mode must rule. */
    @Synchronized
    private fun callStarting() {
        if (!holding) return
        val am = app?.getSystemService(AudioManager::class.java) ?: return
        release(am, "a call is starting")
    }

    internal fun modeName(mode: Int): String = when (mode) {
        AudioManager.MODE_NORMAL -> "NORMAL"
        AudioManager.MODE_RINGTONE -> "RINGTONE"
        AudioManager.MODE_IN_CALL -> "IN_CALL"
        AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
        else -> "MODE_$mode"
    }

    /** The call state from a hands-free AG_CALL_CHANGED extra's text (the class is hidden): id and state. */
    internal fun parseCall(text: String): Pair<String, String>? {
        val id = Regex("mId: (\\d+)").find(text)?.groupValues?.get(1) ?: return null
        val state = Regex("mState: (\\w+)").find(text)?.groupValues?.get(1) ?: return null
        return id to state
    }

    private fun register(ctx: Context) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    AG_CALL_CHANGED -> {
                        @Suppress("DEPRECATION")
                        val call = intent.extras?.get(EXTRA_CALL)?.toString() ?: return
                        val (id, state) = parseCall(call) ?: return
                        synchronized(liveCalls) {
                            if (state == "TERMINATED") { liveCalls.remove(id); callEnded = true } else liveCalls.add(id)
                        }
                        if (state == "TERMINATED") { loggedReset = false; loggedFallback = false } // a new episode
                        if (state != "TERMINATED") callStarting()
                    }
                    HF_AUDIO_STATE_CHANGED -> {
                        // 0 disconnected, 1 connecting, 2 connected.
                        val state = intent.getIntExtra(EXTRA_STATE, -1)
                        audioClosedAt = if (state == 0) SystemClock.elapsedRealtime() else 0L
                        if (state == 0) {
                            handler.postDelayed(::check, SETTLE_MS + 200)
                            handler.postDelayed(::check, TAKE_OVER_MS + 200)
                        } else if (state == 1 || state == 2) callStarting()
                    }
                }
            }
        }
        val filter = IntentFilter().apply { addAction(AG_CALL_CHANGED); addAction(HF_AUDIO_STATE_CHANGED) }
        runCatching {
            // Exported: the Bluetooth app sends these, and a not-exported receiver misses privileged apps' broadcasts.
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, filter, Context.RECEIVER_EXPORTED) else ctx.registerReceiver(r, filter)
            receiver = r
        }.onFailure { AppLog.w("$P call broadcasts not watched: ${it.message}") }
    }

    private val handler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    private const val AG_CALL_CHANGED = "android.bluetooth.headsetclient.profile.action.AG_CALL_CHANGED"
    private const val EXTRA_CALL = "android.bluetooth.headsetclient.extra.CALL"
    private const val HF_AUDIO_STATE_CHANGED = "android.bluetooth.headsetclient.profile.action.AUDIO_STATE_CHANGED"
    private const val EXTRA_STATE = "android.bluetooth.profile.extra.STATE"
}
