package com.carlink.core.perf

import android.content.Context
import android.content.SharedPreferences
import com.carlink.core.diagnostics.EventLog

/**
 * The main process's performance registry: the experiments (`PerfExperiments`) with their state
 * in SharedPreferences, and the device facts for the Diagnostics export. Experiments are decided
 * here and handed to the engines per session; `:aa` reads its decisions from the session settings,
 * never from this store (each process caches its own prefs).
 *
 * Add an experiment to [EXPERIMENTS] with a row in docs/perf/LEDGER.md.
 */
object Perf {
    // Experiment keys, one const per experiment (DiAuto reads them from `HostIntegration.experiments`).
    const val CP_AUDIO_LATENCY = "cp-audio-latency"
    const val CP_KEEPALIVE = "cp-keepalive"
    /** Wireless CarPlay keeps re-dialling the iPhone for 5 minutes after a drop it did not cause. */
    const val CP_RECONNECT_LONG = "cp-reconnect-long"
    const val CP_SCREEN_SOCKET = "cp-screen-socket"
    /** An iPhone that left the car's Wi-Fi is judged weak-signal or driver-left from the link evidence. */
    const val CP_SIGNAL_AWARE_DROP = "cp-signal-aware-drop"
    const val CP_VIDEO_FLUSH = "cp-video-flush"
    const val CP_VIDEO_OUTPUT_THREAD = "cp-video-output-thread"
    // Keep them in key order.

    /** Every experiment CarLink knows (docs/perf/LEDGER.md has a row for each). */
    val EXPERIMENTS: List<PerfExperiment> = listOf(
        PerfExperiment(CP_AUDIO_LATENCY,
            "CarPlay: tell the iPhone the output's real delay (derived from the device's audio buffer) instead of 0"),
        PerfExperiment(CP_KEEPALIVE,
            "CarPlay: advertise the low-power UDP keepalive (keepAliveLowPower, stats as body) so the iPhone sends beacons; TCP liveness stays the backstop"),
        PerfExperiment(CP_RECONNECT_LONG, "CarPlay: wireless CarPlay re-dials the iPhone for up to 5 min after a drop"),
        PerfExperiment(CP_SCREEN_SOCKET,
            "CarPlay: TCP_NODELAY, a receive buffer of at least 176 KB and IP_TOS 0x80 on the video socket; the log says what the kernel granted"),
        PerfExperiment(CP_SIGNAL_AWARE_DROP, "CarPlay: an iPhone leaving the car's Wi-Fi: weak signal or driver left, from link evidence"),
        PerfExperiment(CP_VIDEO_FLUSH,
            "CarPlay: clear a video backlog by flushing the decoder instead of releasing and rebuilding it; falls back to the rebuild if the flush fails"),
        PerfExperiment(CP_VIDEO_OUTPUT_THREAD,
            "CarPlay: decoded frames are released on a dedicated output thread, without the vendor decoder keys of the experimental low-latency decoder"),
        // Keep them in key order.
    )

    private const val PREFS = "carlink_perf"
    const val TAG = "PERF"

    @Volatile private var registry: PerfExperiments? = null
    @Volatile private var facts: PerfDeviceFacts? = null

    /** Field builds (`-Pcarlink.field=<label>`) alternate experiment variants per session. */
    @Volatile var fieldBuild: Boolean = false
        private set

    fun install(context: Context, fieldBuild: Boolean, buildCode: Int) {
        this.fieldBuild = fieldBuild
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        registry = PerfExperiments(EXPERIMENTS, PrefsStore(prefs), abTesting = fieldBuild, buildCode = buildCode) {
            EventLog.add(TAG, it)
        }
        // SessionManager decides each connection request's experiments on the main thread; the facts
        // scan the codec list, so read them now, off it.
        Thread({ runCatching { facts(context.applicationContext) } }, "carlink-perf-facts").start()
    }

    val experiments: PerfExperiments? get() = registry

    /**
     * The device facts, read once per process and safe to ask from any thread (one scan; others wait
     * for it). The scan walks the codec list, so a caller on the main thread waits for it too.
     */
    fun facts(context: Context): PerfDeviceFacts =
        facts ?: synchronized(this) { facts ?: PerfDeviceFacts.read(context).also { facts = it } }

    /** The Diagnostics export's block: device facts, build kind and each experiment's state. */
    fun exportBlock(context: Context): String = buildString {
        append(facts(context).format())
        append("\nPERF build field=").append(fieldBuild)
        val registry = registry
        if (registry == null || registry.experiments.isEmpty()) {
            append("\nPERF exp none")
        } else {
            registry.current?.let { append("\nPERF exp current session=").append(it.number).append(' ').append(it.token()) }
            for (e in registry.experiments) {
                append("\nPERF exp state ").append(e.key)
                    .append(" override=").append(registry.override(e.key).name.lowercase())
                    .append(" killed=").append(registry.killedBecause(e.key)?.replace(' ', '_') ?: "no")
            }
        }
    }

    private class PrefsStore(private val prefs: SharedPreferences) : PerfStore {
        override fun getString(key: String): String? = prefs.getString(key, null)
        override fun putString(key: String, value: String?) {
            prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply()
        }
    }
}
