package com.shilapi.xcertplay.media

// CarLink: new file, #175 (see docs/VENDOR_CHANGES.md).

/**
 * When the main screen's H.264 goes to Android's software decoder, and how it gets there.
 *
 * Seen on a Rockchip PX3 (Android 7.1.2): the hardware decoder opens, and its first frame makes the system's
 * `mediacodec` service exit. init restarts that service at once or up to 5 s later, and it needs another second to
 * load. The software decoder lives in the same service, so opening it meanwhile blocks for 5 s and fails; opening the
 * hardware decoder instead kills the service again. So after such a death only the software decoder is opened, again
 * and again until the service is back.
 *
 * On a unit where hardware has shown a picture, only [FAILURES_AFTER_PICTURE] failures in a row do that, and only until
 * the app restarts, unless the run before needed it too: the chip then stopped working for good.
 */
internal class AvcDecoderFallback {
    /** Why an attempt did not open. */
    enum class OpenFailure { CREATE, SURFACE, OTHER }

    class Opened<T>(val decoder: T, val attempt: DecoderAttempt)

    private var hardwareWorked = false
    private var hardwareFailures = 0
    private var serviceDeath = false
    private var softwareFailures = 0
    private var fellBack = false
    private var softwareRuns = 0 // see HostVideo.AvcMemory
    private var runCounted = false
    private var begun = false
    private var scalePercent = 0 // this session's
    private var failedScalePercent = 0

    /** Told what the host should keep, when a picture or a failure changed it. */
    @Volatile var onMemory: ((HostVideo.AvcMemory) -> Unit)? = null

    @get:Synchronized val active: Boolean get() = fellBack

    @Synchronized fun memory() =
        HostVideo.AvcMemory(hardwareWorked, softwareRuns, serviceDeath, failedScalePercent)

    /**
     * Before a session at [scale] percent: takes over what an earlier run [saved]. A decoder that failed on its own,
     * not with its service, may manage another size, so a changed one gives hardware its turn back.
     */
    @Synchronized fun begin(saved: HostVideo.AvcMemory, scale: Int) {
        if (!begun) {
            begun = true
            hardwareWorked = hardwareWorked || saved.hardwareWorked
            softwareRuns = saved.softwareRuns
            if (saved.softwareRuns > 0) {
                serviceDeath = saved.serviceDied
                failedScalePercent = saved.scalePercent
            }
            fellBack = saved.software
            runCounted = saved.software // this run starts in software: nothing new to count
        }
        if (fellBack && !serviceDeath && failedScalePercent != scale) backToHardware()
        scalePercent = scale
    }

    /** The driver wants the hardware decoder back. */
    @Synchronized fun backToHardware() {
        fellBack = false
        hardwareFailures = 0
        softwareFailures = 0
        serviceDeath = false
        softwareRuns = 0
        runCounted = false
    }

    /**
     * An open decoder failed before it showed a frame. [serviceDied]: it took the media service with it, which it
     * would do again; other failures get one more try. True when this makes the software decoder take over.
     */
    fun failedBeforeFirstFrame(software: Boolean, serviceDied: Boolean): Boolean {
        if (software) {
            softwareFailed()
            return false
        }
        synchronized(this) {
            if (fellBack) return false
            hardwareFailures++
            serviceDeath = serviceDeath || serviceDied
            val needed = if (hardwareWorked) FAILURES_AFTER_PICTURE else if (serviceDied) 1 else FAILURES
            if (hardwareFailures < needed) return false
            softwareFailures = 0
            failedScalePercent = scalePercent
            fellBack = true
            return true
        }
    }

    fun firstFrame(software: Boolean) {
        synchronized(this) {
            if (software) {
                if (!fellBack) return // the driver's choice
                softwareFailures = 0
                if (!runCounted) softwareRuns++
                runCounted = true
            } else {
                hardwareWorked = true
                backToHardware()
            }
        }
        onMemory?.invoke(memory())
    }

    /** Software did not work either, [FAILURES] times: the hardware decoder gets its turn back. */
    private fun softwareFailed() {
        synchronized(this) {
            if (!fellBack || ++softwareFailures < FAILURES) return
            backToHardware()
        }
        onMemory?.invoke(memory())
    }

    /**
     * Opens a decoder: [attempts] in order, or software first when it took over or the driver [forced] it (for the main screen only). A software
     * decoder that cannot be created is tried again for [CREATE_RETRY_MILLIS], as the service may be restarting. After
     * a fallback the hardware decoder is not opened at all. [counts]: false for the cluster and the mirrors, which
     * follow the main screen (their hardware decoder would end the service for it too) but do not judge its software.
     */
    fun <T : Any> open(
        attempts: List<DecoderAttempt>,
        software: String?,
        forced: Boolean,
        counts: Boolean = true,
        tryOpen: (DecoderAttempt) -> T?,
        lastFailure: () -> OpenFailure,
        running: () -> Boolean,
        nanoTime: () -> Long = System::nanoTime,
        sleep: (Long) -> Unit = Thread::sleep,
    ): Opened<T>? {
        val fallback = active
        if (software == null || !(fallback || forced)) return firstOpened(attempts, tryOpen)
        val attempt = DecoderAttempt(software, tuned = false)
        val deadline = nanoTime() + CREATE_RETRY_MILLIS * 1_000_000
        while (running()) {
            tryOpen(attempt)?.let { return Opened(it, attempt) }
            val failure = lastFailure()
            if (failure == OpenFailure.CREATE && nanoTime() < deadline) {
                sleep(CREATE_RETRY_PAUSE_MILLIS)
                continue
            }
            // A surface that is gone says nothing about the decoder.
            if (counts && failure != OpenFailure.SURFACE) softwareFailed()
            break
        }
        if (fallback || !running()) return null
        return firstOpened(attempts.filterNot { it.codecName == software }, tryOpen)
    }

    private fun <T : Any> firstOpened(attempts: List<DecoderAttempt>, tryOpen: (DecoderAttempt) -> T?): Opened<T>? {
        for (attempt in attempts) tryOpen(attempt)?.let { return Opened(it, attempt) }
        return null
    }

    companion object {
        const val FAILURES = 2
        const val FAILURES_AFTER_PICTURE = 3

        /** No new creation starts later than this. One blocks 5 s at most, so the round ends inside CarLink's 20 s picture deadline. */
        const val CREATE_RETRY_MILLIS = 8_000L
        const val CREATE_RETRY_PAUSE_MILLIS = 250L

        /** The main screen's, kept across decoders and sessions of this process. */
        val mainScreen = AvcDecoderFallback()

        /** Android's own software decoders, by name (there is no flag for it before Android 10). */
        fun isSoftware(codecName: String): Boolean =
            codecName.startsWith("OMX.google.", ignoreCase = true) || codecName.startsWith("c2.android.", ignoreCase = true)

        /**
         * The surface itself is asked: MediaCodec throws the same IllegalArgumentException for a released surface and
         * for a format the decoder refuses, and only the second is the decoder's failure.
         */
        fun openFailure(created: Boolean, surfaceValid: Boolean): OpenFailure = when {
            !surfaceValid -> OpenFailure.SURFACE
            !created -> OpenFailure.CREATE
            else -> OpenFailure.OTHER
        }

        /**
         * A decoder whose service died is reset, so MediaCodec's next call throws a plain IllegalStateException; an
         * error of the decoder itself is a CodecException. [codecError]: that exception's code, null when plain.
         */
        fun serviceDied(codecError: Int?): Boolean = codecError == null || codecError == DEAD_OBJECT
        private const val DEAD_OBJECT = -32
    }
}
