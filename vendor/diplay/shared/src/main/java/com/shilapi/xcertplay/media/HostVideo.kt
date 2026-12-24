package com.shilapi.xcertplay.media

/**
 * CarLink: new file. Video hooks a host app sets; standalone DiPlay leaves them unset and decodes
 * exactly as upstream.
 */
object HostVideo {
    /**
     * The main screen's decoder failed at configure or on a frame (the `decoder failed …` and
     * `decoder configuration failed …` report lines). Any thread; null: nobody listens.
     */
    @Volatile
    @JvmStatic
    var mainDecoderFailed: ((detail: String) -> Unit)? = null

    /** #175: decode the main screen's H.264 (not the cluster's or a mirror's) with Android's software decoder; false (default): hardware first. */
    @Volatile
    @JvmStatic
    var softwareAvc: Boolean = false

    /**
     * #175: what a host keeps about the main screen's H.264 decoders, for one app and firmware build.
     * [hardwareWorked]: hardware has shown a picture. [softwareRuns]: the app runs in a row in which hardware failed
     * without one and software then showed it; [serviceDied] with the media service, else at the size [scalePercent].
     */
    data class AvcMemory(
        val hardwareWorked: Boolean = false,
        val softwareRuns: Int = 0,
        val serviceDied: Boolean = false,
        val scalePercent: Int = 0,
    ) {
        /** The next run starts with software. One such run is enough only where hardware never worked. */
        val software: Boolean get() = softwareRuns >= if (hardwareWorked) 2 else 1
    }

    /** Told when a picture or a failure changed [AvcMemory]. Video thread. */
    @JvmStatic
    fun setAvcMemoryListener(listener: ((AvcMemory) -> Unit)?) {
        AvcDecoderFallback.mainScreen.onMemory = listener
    }

    /** Before a session at [scalePercent]: [saved] from an earlier run. Returns what holds now. */
    @JvmStatic
    fun beginAvc(saved: AvcMemory, scalePercent: Int): AvcMemory =
        AvcDecoderFallback.mainScreen.run { begin(saved, scalePercent); memory() }

    /** The engine changed to software by itself. */
    @JvmStatic
    val softwareAvcByItself: Boolean get() = AvcDecoderFallback.mainScreen.active

    /** Hardware is tried again at the next decoder start. */
    @JvmStatic
    fun retryHardwareAvc() = AvcDecoderFallback.mainScreen.backToHardware()

    /**
     * A report line that means the picture cannot play: a whole configure round failed, or an
     * opened decoder failed on its work. Not one candidate refused at `stage=configure`: the
     * sink then tries the next candidate, which often opens.
     */
    @JvmStatic
    fun isDecoderFailure(line: String): Boolean =
        line.startsWith("decoder configuration failed") ||
            (line.startsWith("decoder failed") && !line.contains(" stage=configure "))
}
