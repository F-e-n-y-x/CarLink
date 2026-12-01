package com.shilapi.xcertplay.media

/**
 * CarLink: new file. The performance experiments a host switches on for the session and where the
 * engine's `PERF` lines go (CarLink's docs/perf/LEDGER.md). Standalone DiPlay leaves both unset: no
 * experiment is on and the lines go to logcat only.
 *
 * Each engine class reads the set once per session (when it is built) and keeps upstream behaviour for
 * a key it is not given. [CarPlayHostIntegration] forwards to these fields.
 */
object HostPerf {
    // The keys, the same strings as carlink-core's `Perf`. Keep them in key order.
    const val AUDIO_LATENCY = "cp-audio-latency"
    const val KEEPALIVE = "cp-keepalive"
    const val SCREEN_SOCKET = "cp-screen-socket"
    const val VIDEO_FLUSH = "cp-video-flush"
    const val VIDEO_OUTPUT_THREAD = "cp-video-output-thread"

    /** The keys switched on for this session. */
    @Volatile
    @JvmStatic
    var experiments: Set<String> = emptySet()

    /**
     * Whether the main screen's `cp-video` trace runs. The host turns it on for its test builds only;
     * standalone DiPlay and CarLink's releases leave it off, so a release pays nothing per frame.
     */
    @Volatile
    @JvmStatic
    var videoTrace: Boolean = false

    /** Receives each `PERF ...` line (the whole line, prefix included). */
    @Volatile
    @JvmStatic
    var log: ((String) -> Unit)? = null

    /**
     * The audio latency to advertise to the iPhone, set by the host only while `cp-audio-latency` is on;
     * null advertises 0, as upstream does.
     */
    @Volatile
    @JvmStatic
    var audioLatency: AudioLatencyMicros? = null

    @JvmStatic
    fun isOn(key: String): Boolean = key in experiments

    /** One `PERF` line, to the host's sink, else to logcat. Never throws. */
    @JvmStatic
    fun emit(line: String) {
        val sink = log
        runCatching {
            if (sink != null) sink(line) else android.util.Log.i("PERF", line)
        }
    }
}

/** What the iPhone is told about the car's audio delay, in microseconds. */
data class AudioLatencyMicros(val inputMicros: Long, val outputMicros: Long)
