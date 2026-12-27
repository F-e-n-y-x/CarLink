package com.shilapi.xcertplay.media

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat as AndroidAudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.AudioFormat
import com.shilapi.xcertplay.airplay.AudioStreamId
import com.shilapi.xcertplay.airplay.MediaSink
import com.shilapi.xcertplay.telecom.PhoneAudioRoute
import com.shilapi.xcertplay.airplay.MicrophoneConfig
import com.shilapi.xcertplay.airplay.VideoCodec
import com.shilapi.xcertplay.airplay.toHexString
import com.shilapi.xcertplay.compat.AudioFocusRequestCompat
import com.shilapi.xcertplay.hud.BydBluetoothSuspend
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit

/** AudioTrack's attributes getter is only available from Android 10. */
internal fun audioTrackAttributesForFocus(track: AudioTrack, configured: AudioAttributes): AudioAttributes =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) track.audioAttributes else configured

/** Owns one focus request for all eligible tracks in a CarPlay sink. */
internal class AudioFocusCoordinator(
    context: Context?,
    private val enabled: Boolean,
    private val muteMediaOnTransientLoss: Boolean = true,
    private val report: (String) -> Unit = {},
    /** A change Android sent to this coordinator's own music request, outside its monitor; not external changes. */
    private val onMediaFocusChange: (Int) -> Unit = {},
) {
    private data class Entry(val channel: AudioChannel, val attributes: AudioAttributes, var appliedVolume: Float = FULL_VOLUME)

    private val manager = context?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val active = LinkedHashMap<AudioTrack, Entry>()
    private var request: AudioFocusRequestCompat? = null
    private var requestedChannel: AudioChannel? = null
    private var mediaVolume = FULL_VOLUME
    private var promptDucked = false // CarLink: the iPhone's duckAudio, a second reason next to focus loss
    private var closed = false
    private var focusGeneration = 0L
    private var listenerGeneration = focusGeneration
    private var currentListener = listenerFor(focusGeneration)
    internal val listener: AudioManager.OnAudioFocusChangeListener get() = currentListener

    private fun listenerFor(generation: Long) = AudioManager.OnAudioFocusChangeListener { change ->
        if (applyFocusChange(generation, change) == AudioChannel.MEDIA) runCatching { onMediaFocusChange(change) }
    }

    /** The channel of the request [change] was applied to, or null when it was dropped. */
    private fun applyFocusChange(generation: Long, change: Int): AudioChannel? =
        synchronized(this) {
            // Android may have queued callbacks before a request was abandoned or replaced.
            if (generation != focusGeneration || request == null || active.isEmpty()) {
                // Dropping this silently hides the one window that matters: between a telephony
                // track closing and media reopening, a head unit that keeps focus looks like
                // nothing at all. Say the callback arrived and why it was not acted on.
                runCatching {
                    report("Audio: focus change=$change dropped" +
                        " stale=${generation != focusGeneration} noRequest=${request == null}" +
                        " activeTracks=${active.size}")
                }
                return@synchronized null
            }
            runCatching { report("Audio: focus change=$change activeTracks=${active.size}") }
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> setMediaVolume(DUCKED_VOLUME)
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    if (muteMediaOnTransientLoss) {
                        // This reports a temporary Android focus owner, not a confirmed call.
                        Log.i(TAG, "Audio: muting media during transient focus loss")
                        setMediaVolume(0f)
                    }
                }
                AudioManager.AUDIOFOCUS_GAIN -> setMediaVolume(FULL_VOLUME)
                // Keep CarPlay audio running on permanent loss. Some head units
                // do not send a later gain callback after taking focus back.
            }
            requestedChannel
        }

    @Synchronized
    fun acquire(track: AudioTrack, channel: AudioChannel, attributes: AudioAttributes) {
        if (closed || manager == null || channel == AudioChannel.NAVIGATION) return
        // CarLink: without focus, media tracks are still kept so a prompt duck can lower them.
        if (!enabled && channel != AudioChannel.MEDIA) return
        active[track] = Entry(channel, attributes)
        if (enabled) refreshRequest() // CarLink
        applyMediaVolume(track, active.getValue(track))
    }

    @Synchronized
    fun release(track: AudioTrack) {
        if (active.remove(track) != null && enabled) refreshRequest() // CarLink: enabled
    }

    /** CarLink: lowers media while the iPhone ducks for a prompt; focus changes keep their own level. */
    @Synchronized
    fun setPromptDuck(ducked: Boolean) {
        if (closed || promptDucked == ducked) return
        promptDucked = ducked
        setMediaVolume(mediaVolume)
        runCatching {
            report("Audio: prompt duck=$ducked music=${combinedMediaVolume(mediaVolume, promptDucked)} " +
                "tracks=${active.values.joinToString { "${it.channel}@${it.appliedVolume}" }.ifEmpty { "none" }}")
        }
    }

    /**
     * Puts a rebuilt track in its predecessor's place. The focus request stays as it is: asking again can make
     * the car's Bluetooth music, which holds focus too, pause the iPhone (#1229).
     */
    @Synchronized
    fun replace(old: AudioTrack, rebuilt: AudioTrack) {
        val entry = active.remove(old)?.copy(appliedVolume = FULL_VOLUME) ?: return
        active[rebuilt] = entry
        applyMediaVolume(rebuilt, entry)
    }

    /** A change to the media-key session's request; the sink passes it to its renderers itself. */
    fun onExternalFocusChange(change: Int) {
        applyFocusChange(synchronized(this) { listenerGeneration }, change)
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        active.clear()
        refreshRequest()
    }

    private fun refreshRequest() {
        val primary = active.values.maxByOrNull { it.channel.focusPriority() }
        if (primary == null) {
            focusGeneration += 1
            val abandoned = request
            request = null
            requestedChannel = null
            mediaVolume = FULL_VOLUME
            manager?.let { abandoned?.abandon(it) }
            return
        }
        if (request != null && requestedChannel == primary.channel) return
        focusGeneration += 1
        manager?.let { request?.abandon(it) }
        val gain = when (primary.channel) {
            AudioChannel.MEDIA -> AudioManager.AUDIOFOCUS_GAIN
            AudioChannel.PHONE -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            AudioChannel.ASSISTANT -> AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            AudioChannel.NAVIGATION -> return
        }
        listenerGeneration = focusGeneration
        currentListener = listenerFor(focusGeneration)
        val next = AudioFocusRequestCompat(gain, primary.attributes, currentListener, Handler(Looper.getMainLooper()))
        request = next
        requestedChannel = primary.channel
        val result = manager?.let(next::request)
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) setMediaVolume(FULL_VOLUME)
        val line = "Audio: focus requested channel=${primary.channel} gain=$gain granted=$result activeTracks=${active.size}"
        Log.i(TAG, line)
        runCatching { report(line) }
    }

    private fun setMediaVolume(volume: Float) {
        mediaVolume = volume
        active.forEach { (track, entry) -> applyMediaVolume(track, entry) }
    }

    private fun applyMediaVolume(track: AudioTrack, entry: Entry) {
        // Telephony and assistant speech remain audible, and navigation never enters this map.
        // This changes only the renderer's relative gain, never Android's user stream volume.
        val volume = combinedMediaVolume(mediaVolume, promptDucked) // CarLink
        if (entry.channel != AudioChannel.MEDIA || entry.appliedVolume == volume) return
        val applied = runCatching { track.setStereoVolume(volume, volume) == AudioTrack.SUCCESS }.getOrDefault(false)
        if (applied) entry.appliedVolume = volume
    }

    private fun AudioChannel.focusPriority(): Int = when (this) {
        AudioChannel.MEDIA -> 3
        AudioChannel.PHONE -> 2
        AudioChannel.ASSISTANT -> 1
        AudioChannel.NAVIGATION -> 0
    }

    internal companion object {
        const val TAG = "DiPlay-AudioFocus"
        const val FULL_VOLUME = 1f
        const val DUCKED_VOLUME = 0.2f

        /** CarLink: the quieter of the focus level and a prompt duck, so neither reason undoes the other. */
        fun combinedMediaVolume(focusVolume: Float, promptDucked: Boolean): Float =
            if (promptDucked) minOf(focusVolume, DUCKED_VOLUME) else focusVolume
    }
}

/**
 * Android rendering backend for the CarPlay media engine. Video frames are
 * decoded with MediaCodec onto a Surface; audio streams are decoded to PCM and
 * played through AudioTrack. Each audio stream keeps its own track and usage so
 * media and navigation guidance stay independently routable. Call [close]
 * when the session tears down.
 */
class AndroidMediaSink(
    surface: Surface? = null,
    private val videoWidth: Int = 1280,
    private val videoHeight: Int = 720,
    private val preferSoftwareHevcDecoder: Boolean = false,
    private val advancedAudioChannelMapping: Boolean = false,
    private val audioFocusEnabled: Boolean = false,
    private val audioFocusAutoYield: Boolean = true,
    private val mediaChannel: Int = 0,
    private val navigationChannel: Int = 0,
    navigationAttenuationDb: Int = 0,
    callAttenuationDb: Int = 0,
    context: Context? = null,
    private val navigationStreamType: Int = AudioChannelMapper.DEFAULT_NAVIGATION_STREAM_TYPE,
    onScreenStreamActiveChanged: ((Int, Boolean) -> Unit)? = null,
    private val mediaBufferMillis: Int = MediaAudioBuffer.DEFAULT_MILLIS,
    /** Start level for calls; 0 keeps the low-latency level (see [MediaAudioBuffer.plan]). */
    private val callBufferMillis: Int = 0,
    private val onAudioDiagnostic: (String) -> Unit = {},
    /** True while any music ("media") audio stream is running; called from media threads. */
    private val onMediaAudioChanged: (Boolean) -> Unit = {},
    /** Opt-in call echo cancellation, replacing a controllable platform canceller while available. */
    private val callEchoCancellation: Boolean = false,
    /** Cut the bass that head units add when they play a call as music. */
    private val callVoiceFilter: Boolean = false,
    /** Read at each call: a phone or tablet used as the head unit plays calls on its loudspeaker (#701). */
    private val callSpeakerphone: () -> Boolean = { false },
    /** Read at each call: play calls like music on a head unit whose call path is silent ([callPlaysAsMedia]). */
    private val callMediaOutput: () -> Boolean = { false },
    /**
     * Smooth video: show main-screen frames at the iPhone's frame time plus a delay that starts here and
     * then follows how late the decoder releases frames ([PacingDelay]); 0 shows each as soon as it is
     * decoded. Only a SurfaceView honours the timestamps, so the host sets it with one.
     */
    private val videoPacingDelayMillis: Int = 0,
    /** The main screen's frame rate (the frame-rate setting), requested from its decoder as the operating rate; 0 for none. */
    private val mainVideoFrameRate: Int = 0,
    /**
     * Low-latency decoding (a setting): ask Qualcomm decoders to output each frame as soon as it is decoded,
     * and hand decoded frames to the screen from a thread of their own.
     */
    private val vendorLowLatencyDecoder: Boolean = false,
    /** Opt-in MTK ACodec low-latency/no-reorder modes, with per-session automatic fallback. */
    private val mtkDecoderTuningEnabled: Boolean = false,
    /** Opt-in (#946): navigation prompts request duckable focus while the iPhone ducks audio. Needs [audioFocusEnabled]. */
    navigationPromptAudioFocus: Boolean = false,
) : MediaSink {
    // Each downlink publishes its own reference; a mic must match that stream and sample rate.
    private val callEchoReferences = ConcurrentHashMap<AudioStreamId, EchoReference>()
    private val appContext = context?.applicationContext
    private val ambientSinkToken = AmbientMusicController.openSink(appContext, onAudioDiagnostic)
    private val audioManager = appContext?.getSystemService(AudioManager::class.java)
    private val audioFocusCoordinator = AudioFocusCoordinator(
        appContext,
        audioFocusEnabled,
        audioFocusAutoYield,
        onAudioDiagnostic,
        onMediaFocusChange = ::onMediaFocusChange,
    )

    private val navigationPromptFocus = NavigationPromptFocus(
        appContext,
        // CarLink: "Lower music during directions" (#83) also ducks other apps on the screen, such as
        // the head unit's own music player, for each prompt, with or without the Audio focus setting.
        promptFocusEnabled = navigationPromptAudioFocus || HostAudio.duckMediaForPrompts,
        audioFocusEnabled = audioFocusEnabled || HostAudio.duckMediaForPrompts,
        attributes = { navigationRouteAttributes(navigationChannel) },
        report = onAudioDiagnostic,
    )

    override fun onAudioDuck(ducked: Boolean) {
        if (ducked) navigationPromptFocus.onDuck() else navigationPromptFocus.onUnduck()
        if (!HostAudio.duckMediaForPrompts) runCatching { onAudioDiagnostic("Audio: prompt duck=$ducked ignored (Lower music during directions is off)") }
        audioFocusCoordinator.setPromptDuck(ducked && HostAudio.duckMediaForPrompts) // CarLink: #83
    }

    /** The media-key session may own Android's current focus request for this same sink. */
    fun onMediaAudioFocusChanged(change: Int) {
        audioFocusCoordinator.onExternalFocusChange(change)
        onMediaFocusChange(change)
    }

    /** DiPlay's music focus changed, through the media-key session or the sink's own request; any thread. */
    private fun onMediaFocusChange(change: Int) {
        audioRenderers.values.forEach { it.onMediaFocusChanged(change) }
    }

    private val screenStateLock = Any()
    private val activeScreenTypes = mutableSetOf<Int>()
    private var defaultSurface = surface
    @Volatile private var screenStreamActiveChanged = onScreenStreamActiveChanged
    private val surfaces = ConcurrentHashMap<Int, Surface>()
    private val videoDecoders = ConcurrentHashMap<Int, VideoDecoder>()
    // Surface capture, worker publication, retirement and detach snapshots share one ownership boundary.
    // Native codec work and waits never run under this lock.
    private val videoOwnershipLock = Any()
    private var videoClosed = false
    // Per stream type, how many times a surface or mirror was attached; see videoOutputAttachments.
    private val videoOutputAttachments = HashMap<Int, Long>()
    private val videoReleasedListeners = ArrayList<() -> Unit>()
    // Closed decoders whose workers may still hold a codec on a surface until they exit; a surface
    // detach also waits for them.
    private val closingVideoDecoders = ConcurrentHashMap.newKeySet<VideoDecoder>()
    // How long a surface detach waits for decoders to confirm, and then for an unconfirmed one to exit
    // after it is closed. Variables so tests can shorten them.
    internal var detachTimeoutNanos = 2_000_000_000L
    internal var detachGraceNanos = 500_000_000L
    private val mediaAudioTypes = mutableSetOf<AudioStreamId>()
    private val audioRenderers = ConcurrentHashMap<AudioStreamId, AudioRenderer>()
    @Volatile private var navigationAttenuationDb = NavigationAudioGain.clamp(navigationAttenuationDb)

    /** Apply a saved Audio setting to existing navigation tracks without reconnecting CarPlay. */
    fun setNavigationAttenuationDb(db: Int) {
        navigationAttenuationDb = NavigationAudioGain.clamp(db)
        audioRenderers.values.forEach { it.setNavigationAttenuationDb(navigationAttenuationDb) }
    }

    @Volatile private var callAttenuationDb = NavigationAudioGain.clamp(callAttenuationDb)

    /** Apply a saved Audio setting to calls already playing, without reconnecting CarPlay. */
    fun setCallAttenuationDb(db: Int) {
        callAttenuationDb = NavigationAudioGain.clamp(db)
        audioRenderers.values.forEach { it.setCallAttenuationDb(callAttenuationDb) }
    }
    private val microphoneUplinks = ConcurrentHashMap<AudioStreamId, MicrophoneUplink>()
    private val audioModeLock = Any()
    private var communicationModeStream: AudioStreamId? = null
    private var callSpeaker: CallSpeaker? = null // guarded by audioModeLock
    private var earpieceFallbackTried = false // guarded by audioModeLock
    private val pendingVideoCodec = ConcurrentHashMap<Int, VideoCodec>()
    private val videoRecoveryHandlers = ConcurrentHashMap<Int, () -> Unit>()
    private val videoDiagnosticHandlers = ConcurrentHashMap<Int, (String) -> Unit>()
    private val recoveryPending = AtomicBoolean(false)
    // Extra decoders draw the same stream on other surfaces, such as the centre card.
    private val mirrorLock = Any()
    private val mirrorSurfaces = HashMap<Pair<Int, String>, Surface>()
    private val mirrorDecoders = HashMap<Pair<Int, String>, VideoDecoder>()
    private val lastVideoConfig = ConcurrentHashMap<Int, Pair<VideoCodec, ByteArray>>()
    private val recoveryExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "carplay-video-recovery").apply { isDaemon = true }
    }

    override fun setVideoRecoveryHandler(type: Int, handler: () -> Unit) {
        videoRecoveryHandlers[type] = handler
    }

    override fun setVideoDiagnosticHandler(type: Int, handler: (String) -> Unit) {
        videoDiagnosticHandlers[type] = handler
    }

    private fun requestVideoRecovery(type: Int) {
        if (!recoveryPending.compareAndSet(false, true)) return
        try {
            recoveryExecutor.execute {
                try { videoRecoveryHandlers[type]?.invoke() }
                catch (error: Exception) { Log.w("xcertplay-usb", "Video keyframe request failed", error) }
                finally { recoveryPending.set(false) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) { recoveryPending.set(false) }
    }

    override fun hasVideoOutput(type: Int): Boolean = synchronized(videoOwnershipLock) {
        // The surface a new decoder of this stream would take (see videoDecoder), or a mirror of it.
        !videoClosed && ((surfaces[type] ?: defaultSurface) != null ||
            synchronized(mirrorLock) { mirrorSurfaces.keys.any { it.first == type } })
    }

    override fun videoOutputAttachments(type: Int): Long = synchronized(videoOwnershipLock) {
        videoOutputAttachments[type] ?: 0L
    }

    /** Call with [videoOwnershipLock] held. */
    private fun countVideoOutputAttached(type: Int) {
        videoOutputAttachments[type] = (videoOutputAttachments[type] ?: 0L) + 1
    }

    fun setSurface(type: Int, surface: Surface) {
        synchronized(videoOwnershipLock) {
            if (videoClosed) return
            countVideoOutputAttached(type)
            surfaces[type] = surface
            videoDecoders[type]?.setSurface(surface)
        }
    }

    fun clearSurface(type: Int, surface: Surface) {
        synchronized(videoOwnershipLock) {
            if (surfaces.remove(type, surface)) videoDecoders[type]?.setSurface(null)
        }
    }

    /**
     * Starts moving every decoder of this sink off [surface], which a SurfaceHolder destroy callback must
     * not return before. Each worker decides from the surface its codec actually renders to, after any
     * surface change queued before this: one already elsewhere has nothing to do. With [parkMain] the
     * main-screen decoder moves to an offscreen consumer it owns and keeps its state (smooth video, so the
     * picture can return at once); other decoders are released. Decoders closed earlier whose workers have
     * not exited yet are waited for too. [SurfaceDetach.await] returns the result.
     */
    fun beginSurfaceDetach(surface: Surface, parkMain: Boolean): SurfaceDetach {
        val deadline = System.nanoTime() + detachTimeoutNanos
        val requests = ArrayList<SurfaceDetachRequest>()
        val steps = ArrayList<() -> Boolean>()
        synchronized(videoOwnershipLock) {
            surfaces.entries.removeIf { it.value === surface } // future workers must not start on it
            if (defaultSurface === surface) defaultSurface = null
            for ((type, decoder) in videoDecoders.entries.toList()) {
                val request = decoder.requestDetach(surface, park = parkMain && type == MAIN_SCREEN_TYPE)
                requests += request
                steps += { settleDetach(type, decoder, request, deadline) }
            }
            closingVideoDecoders.removeIf { it.exited }
            closingVideoDecoders.toList().forEach { closing -> steps += { closing.awaitExitUntil(deadline + detachGraceNanos) } }
        }
        return SurfaceDetach(requests, steps)
    }

    /** A surface detach in flight across one sink's decoders; see [beginSurfaceDetach]. */
    class SurfaceDetach internal constructor(
        internal val requests: List<SurfaceDetachRequest>,
        private val steps: List<() -> Boolean>,
    ) {
        /**
         * Waits until every decoder has let go of the surface (moved, parked, released, or its worker
         * exited). False when one did not confirm in time and its worker, closed then, did not exit within
         * the grace period either; nothing more can be done from here, as with any native call that hangs.
         */
        fun await(): Boolean = steps.map { it() }.all { it }
    }

    private fun settleDetach(type: Int, decoder: VideoDecoder, request: SurfaceDetachRequest, deadline: Long): Boolean {
        if (decoder.awaitDetach(request, deadline)) return true
        Log.w("xcertplay-usb", "Video detach not confirmed in time type=$type; closing that decoder")
        videoDiagnosticHandlers[type]?.invoke("surface detach not confirmed; decoder closed")
        // The stream's next frame starts a fresh decoder on no surface, so it cannot compete for this one.
        retire(type, decoder)
        return decoder.awaitExitUntil(deadline + detachGraceNanos)
    }

    /** Closes a stream's decoder and keeps it visible to surface detaches until its worker exits. */
    private fun retire(type: Int, decoder: VideoDecoder) {
        synchronized(videoOwnershipLock) {
            // A timed-out detach can reach here after the worker has already completed cleanup. Its
            // onExit removed both registrations; do not republish it after its sole release notification.
            if (videoDecoders[type] !== decoder && decoder !in closingVideoDecoders) return
            closingVideoDecoders += decoder
            videoDecoders.remove(type, decoder)
            decoder.close()
        }
    }

    /** After [close], waits up to [timeoutMillis] for this sink's decoders to release their codecs. */
    fun awaitVideoReleased(timeoutMillis: Long): Boolean {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        val closing = synchronized(videoOwnershipLock) { closingVideoDecoders.toList() }
        return closing.map { it.awaitExitUntil(deadline) }.all { it }
    }

    /** After [close], observes actual release of the tracked stream codecs, outside ownership locks. */
    fun whenVideoReleased(onReleased: () -> Unit) {
        val alreadyReleased = synchronized(videoOwnershipLock) {
            check(videoClosed) { "close before observing video release" }
            if (videoDecoders.isEmpty() && closingVideoDecoders.isEmpty()) true
            else {
                videoReleasedListeners += onReleased
                false
            }
        }
        if (alreadyReleased) runCatching(onReleased)
    }

    private fun onVideoDecoderExit(decoder: VideoDecoder) {
        val listeners = synchronized(videoOwnershipLock) {
            closingVideoDecoders -= decoder
            videoDecoders.entries.removeIf { it.value === decoder }
            if (videoClosed && videoDecoders.isEmpty() && closingVideoDecoders.isEmpty()) {
                videoReleasedListeners.toList().also { videoReleasedListeners.clear() }
            } else emptyList()
        }
        listeners.forEach { runCatching(it) }
    }

    /** True when this sink paces main-screen frames (smooth video); fixed for its lifetime. */
    val videoPacingEnabled: Boolean get() = videoPacingDelayMillis > 0

    /**
     * False until the main screen's first video frame. The screen stream's keepalives never reach the sink,
     * so a stream that carries only those, as from the stuck iPhones in #975 and #249, leaves it false.
     */
    @Volatile var mainVideoReceived = false
        private set

    /** Requests a keyframe for stream [type], e.g. after its surface came back. */
    /** Running totals of the main screen's decoder for a live FPS counter; null while it has none. */
    fun liveVideoCounters(): LiveVideoCounters? = videoDecoders[MAIN_SCREEN_TYPE]?.liveCounters()

    fun refreshPicture(type: Int) {
        videoDecoders[type]?.refreshPicture()
    }

    /**
     * Also decodes stream [type] onto [surface] with its own decoder, one per [key], which
     * starts at the next keyframe it asks for; null stops it. The stream's own surface is not affected.
     */
    fun setMirrorSurface(type: Int, key: String, surface: Surface?) {
        synchronized(videoOwnershipLock) {
            if (videoClosed) return
            val id = type to key
            synchronized(mirrorLock) {
                mirrorDecoders.remove(id)?.close()
                if (surface == null) {
                    mirrorSurfaces.remove(id)
                    return
                }
                mirrorSurfaces[id] = surface
            }
            countVideoOutputAttached(type)
            lastVideoConfig[type]?.let { (codec, data) -> mirrorDecoders(type).forEach { it.configure(codec, data) } }
        }
    }

    private fun mirrorDecoders(type: Int): List<VideoDecoder> = synchronized(videoOwnershipLock) {
        if (videoClosed) return emptyList()
        synchronized(mirrorLock) {
            if (mirrorSurfaces.isEmpty()) return emptyList()
            mirrorSurfaces.filterKeys { it.first == type }.map { (id, surface) ->
                mirrorDecoders.getOrPut(id) { newVideoDecoder(type, surface, " stream=$type mirror=${id.second}") }
            }
        }
    }

    fun setScreenStreamActiveChangedListener(listener: ((Int, Boolean) -> Unit)?) {
        synchronized(screenStateLock) {
            screenStreamActiveChanged = listener
            activeScreenTypes.forEach { listener?.invoke(it, true) }
        }
    }

    override fun onVideoCodec(type: Int, codec: VideoCodec) {
        synchronized(videoOwnershipLock) {
            if (!videoClosed) pendingVideoCodec[type] = codec
        }
    }

    override fun onVideoConfig(type: Int, codecData: ByteArray) {
        synchronized(videoOwnershipLock) {
            if (videoClosed) return
            val codec = pendingVideoCodec[type] ?: VideoCodec.H264
            lastVideoConfig[type] = codec to codecData
            videoDecoder(type).configure(codec, codecData)
            mirrorDecoders(type).forEach { it.configure(codec, codecData) }
        }
    }

    override fun onVideoFrame(type: Int, naluBytes: ByteArray) {
        if (type == MAIN_SCREEN_TYPE) mainVideoReceived = true
        synchronized(videoOwnershipLock) {
            if (videoClosed) return
            videoDecoder(type).submit(naluBytes)
            mirrorDecoders(type).forEach { it.submit(naluBytes) }
        }
    }

    override fun onVideoFrame(type: Int, naluBytes: ByteArray, senderNanos: Long, arrivalNanos: Long) {
        if (type == MAIN_SCREEN_TYPE) mainVideoReceived = true
        synchronized(videoOwnershipLock) {
            if (videoClosed) return
            videoDecoder(type).submit(naluBytes, senderNanos, arrivalNanos)
            mirrorDecoders(type).forEach { it.submit(naluBytes) }
        }
    }

    override fun onScreenStreamActive(type: Int, active: Boolean) {
        synchronized(videoOwnershipLock) {
            if (videoClosed) return
            if (!active) {
                videoRecoveryHandlers.remove(type)
                videoDiagnosticHandlers.remove(type)
                videoDecoders[type]?.let { retire(type, it) }
                synchronized(mirrorLock) {
                    mirrorDecoders.keys.filter { it.first == type }.forEach { mirrorDecoders.remove(it)?.close() }
                }
                lastVideoConfig.remove(type)
                pendingVideoCodec.remove(type)
            }
        }
        synchronized(screenStateLock) {
            if (active) activeScreenTypes.add(type) else activeScreenTypes.remove(type)
            screenStreamActiveChanged?.invoke(type, active)
        }
    }

    override fun onAudioStarted(id: AudioStreamId, format: AudioFormat, firstSample: Int) {
        audioRenderer(id, format).start()
        if (format.audioType == "media") updateMediaAudio(id, true)
    }

    override fun onAudioRtp(id: AudioStreamId, format: AudioFormat, rtp: ByteArray, sample: Int) {
        audioRenderer(id, format).submit(rtp, sample)
    }

    override fun onAudioStopped(id: AudioStreamId) {
        synchronized(this) {
            audioRenderers.remove(id)?.close()
            callEchoReferences.remove(id)
        }
        updateMediaAudio(id, false)
    }

    private fun updateMediaAudio(id: AudioStreamId, active: Boolean) {
        val (before, after) = synchronized(mediaAudioTypes) {
            val before = mediaAudioTypes.isNotEmpty()
            if (active) mediaAudioTypes.add(id) else mediaAudioTypes.remove(id)
            before to mediaAudioTypes.isNotEmpty()
        }
        if (before != after) onMediaAudioChanged(after)
    }

    override fun onMicrophoneStarted(id: AudioStreamId, config: MicrophoneConfig) {
        // This callback runs on the downlink thread; microphone failures must not stop playback.
        try {
            val speakerphoneCall = config.audioType == "telephony" && callPlaysAsMedia()
            if (config.audioType == "telephony" && !speakerphoneCall) enterCommunicationMode(id)
            val uplink = microphoneUplinks.computeIfAbsent(id) {
                MicrophoneUplink(config, onAudioDiagnostic,
                    speakerphoneCall = speakerphoneCall,
                    echoReference = if (config.audioType == TELEPHONY_AUDIO_TYPE) callEchoReferences[id] else null,
                    audioManager = audioManager)
            }
            if (!uplink.start()) {
                microphoneUplinks.remove(id, uplink)
                restoreAudioMode(id)
            }
        } catch (error: Exception) {
            Log.e("xcertplay-usb", "microphone start failed stream=$id", error)
            MicrophoneCaptureStats.reportStartFailure(config, error, onAudioDiagnostic)
            onMicrophoneStopped(id)
        }
    }

    override fun onMicrophoneStopped(id: AudioStreamId) {
        try {
            microphoneUplinks.remove(id)?.close()
        } finally {
            restoreAudioMode(id)
        }
    }

    /**
     * A call plays on the media output, without Android's call mode, while DiPlay has paused the car Bluetooth (no
     * SCO), or when the driver chose it for a head unit whose call path stays silent although music plays (#1198,
     * #1214). The car's phone audio state needs the call mode, so it overrides the driver's choice.
     */
    private fun callPlaysAsMedia(): Boolean =
        (appContext != null && BydBluetoothSuspend.isSuspendedByUs(appContext)) ||
            (runCatching(callMediaOutput).getOrDefault(false) && !PhoneAudioRoute.carPlayCallsUseCarAudio())

    private fun enterCommunicationMode(id: AudioStreamId) {
        val manager = audioManager ?: return
        synchronized(audioModeLock) {
            if (communicationModeStream != null) return
            // Select the HAL communication path before AudioRecord is created.
            val before = manager.mode
            manager.mode = AudioManager.MODE_IN_COMMUNICATION
            communicationModeStream = id
            earpieceFallbackTried = false
            val speakerRequested = runCatching(callSpeakerphone).getOrDefault(false)
            if (speakerRequested) callSpeaker = CallSpeaker.on(manager)
            Log.i("xcertplay-usb", "audio mode $before -> ${manager.mode} for telephony stream=$id")
            // The report, not just logcat: a head unit left in the voice path plays no media,
            // and that cannot be diagnosed from a car without adb. A failing report must not
            // disturb the mode, so it is the last thing done and it cannot throw out of here.
            runCatching {
                onAudioDiagnostic("Audio: mode entered communication from=$before" +
                    " now=${manager.mode} stream=$id" +
                    if (speakerRequested) " loudspeaker=${callSpeaker != null}" else "")
            }
        }
    }

    /**
     * A head unit built on a phone chip plays communication audio on an earpiece, which nobody hears in a car: the
     * Podofo SM4250 in #782 routed a whole call there (`routeType=1`), and the navigation prompts during it. BYD
     * head units route calls to the loudspeaker (`routeType=2`) and never get here. Once a call's track is routed
     * to the earpiece, the call moves to the loudspeaker as **Calls on the loudspeaker** would, once per call.
     */
    private fun moveCallToLoudspeaker(id: AudioStreamId) {
        val manager = audioManager ?: return
        val line = synchronized(audioModeLock) {
            if (communicationModeStream != id || callSpeaker != null || earpieceFallbackTried) return
            earpieceFallbackTried = true
            callSpeaker = CallSpeaker.on(manager)
            "Audio: call routed to the earpiece; loudspeaker=${callSpeaker != null} stream=$id"
        }
        runCatching { onAudioDiagnostic(line) }
    }

    private fun restoreAudioMode(id: AudioStreamId?) {
        val manager = audioManager ?: return
        synchronized(audioModeLock) {
            val active = communicationModeStream ?: return
            if (id != null && id != active) return
            communicationModeStream = null
            callSpeaker?.restore()
            callSpeaker = null
            // The report is built inside the try but sent outside it: reporting from in there
            // would let a failing callback be caught as a failed restore.
            val line = try {
                // AudioService keeps one mode request per process and uses the newest. Setting back the mode found
                // at the start would keep DiPlay asking for it after the process that set it, such as the Telecom
                // call for the car's phone audio, lets go, and the head unit stays in the voice path (#987).
                // MODE_NORMAL withdraws DiPlay's request: the mode returns to another process's, or to normal.
                manager.mode = AudioManager.MODE_NORMAL
                Log.i("xcertplay-usb", "audio mode restored to ${manager.mode}")
                "Audio: mode restored requested=${AudioManager.MODE_NORMAL} now=${manager.mode} stream=$active"
            } catch (error: RuntimeException) {
                Log.w("xcertplay-usb", "could not restore audio mode", error)
                val currentMode = runCatching { manager.mode.toString() }.getOrDefault("unknown")
                "Audio: mode restore failed requested=${AudioManager.MODE_NORMAL} now=$currentMode" +
                    " error=${error.javaClass.simpleName}"
            }
            runCatching { onAudioDiagnostic(line) }
        }
    }

    fun close() {
        AmbientMusicController.closeSink(ambientSinkToken)
        synchronized(videoOwnershipLock) {
            videoClosed = true
            videoDecoders.entries.toList().forEach { (type, decoder) -> retire(type, decoder) }
            synchronized(mirrorLock) {
                mirrorDecoders.values.forEach(VideoDecoder::close)
                mirrorDecoders.clear()
                mirrorSurfaces.clear()
            }
        }
        synchronized(screenStateLock) {
            activeScreenTypes.forEach { screenStreamActiveChanged?.invoke(it, false) }
            activeScreenTypes.clear()
            screenStreamActiveChanged = null
        }
        videoRecoveryHandlers.clear()
        videoDiagnosticHandlers.clear()
        recoveryExecutor.shutdownNow()
        // Audio workers close asynchronously; none may reacquire focus after their sink closes.
        audioFocusCoordinator.close()
        navigationPromptFocus.close()
        audioRenderers.values.forEach(AudioRenderer::close)
        audioRenderers.clear()
        callEchoReferences.clear()
        val hadMedia = synchronized(mediaAudioTypes) { mediaAudioTypes.isNotEmpty().also { mediaAudioTypes.clear() } }
        if (hadMedia) onMediaAudioChanged(false)
        try {
            microphoneUplinks.values.forEach(MicrophoneUplink::close)
        } finally {
            microphoneUplinks.clear()
            restoreAudioMode(null)
        }
    }

    private fun videoDecoder(type: Int): VideoDecoder = synchronized(videoOwnershipLock) {
        videoDecoders[type] ?: run {
            // A decoder that replaces a closed one picks up the stream's codec configuration.
            val decoder = newVideoDecoder(type, surfaces[type] ?: defaultSurface, startImmediately = false)
            videoDecoders[type] = decoder
            lastVideoConfig[type]?.let { (codec, data) -> decoder.configure(codec, data) }
            decoder.start()
            decoder
        }
    }

    private fun newVideoDecoder(type: Int, surface: Surface?, statsLabel: String? = null, startImmediately: Boolean = true) = VideoDecoder(
        type,
        surface,
        videoWidth,
        videoHeight,
        preferSoftwareHevcDecoder,
        requestKeyFrame = { requestVideoRecovery(type) },
        report = { videoDiagnosticHandlers[type]?.invoke(it) },
        statsLabel = statsLabel,
        onExit = ::onVideoDecoderExit,
        // Only the main screen goes to the host's SurfaceView; mirrors and the cluster keep their path.
        pacingDelayNanos = if (type == MAIN_SCREEN_TYPE && statsLabel == null) videoPacingDelayMillis * 1_000_000L else 0L,
        operatingRate = videoOperatingRate(type, statsLabel, mainVideoFrameRate),
        vendorLowLatency = vendorLowLatencyDecoder,
        dedicatedOutputThread = vendorLowLatencyDecoder,
        framesAtOnce = type == MAIN_SCREEN_TYPE && statsLabel == null && videoPacingDelayMillis > 0,
        // Keep the experimental MTK mode on the main CarPlay picture only. Mirrors and the
        // cluster have separate timing and must retain their established decoder configuration.
        mtkDecoderTuningEnabled = mtkDecoderTuningEnabled && type == MAIN_SCREEN_TYPE && statsLabel == null,
    ).also { if (startImmediately) it.start() }

    @Synchronized
    private fun audioRenderer(id: AudioStreamId, format: AudioFormat): AudioRenderer {
        val existing = audioRenderers[id]
        if (existing?.format == format) return existing
        existing?.close()
        // A replacement owns a fresh ring: the old worker can still finish a blocking write.
        // The car's phone audio state cancels the echo itself; a second canceller would work against it.
        val echoReference = if (callEchoCancellation && format.audioType == TELEPHONY_AUDIO_TYPE && format.sampleRate > 0 &&
            !PhoneAudioRoute.carPlayCallsUseCarAudio()) {
            EchoReference(format.sampleRate).also { callEchoReferences[id] = it }
        } else {
            callEchoReferences.remove(id)
            null
        }
        return AudioRenderer(
            format,
            advancedAudioChannelMapping,
            audioFocusEnabled,
            mediaChannel,
            navigationChannel,
            audioFocusCoordinator,
            navigationStreamType,
            mediaBufferMillis,
            onAudioDiagnostic,
            ambientSinkToken,
            speakerphoneCall = format.audioType == "telephony" && callPlaysAsMedia(),
            echoReference = echoReference,
            voiceFilter = callVoiceFilter && format.audioType == TELEPHONY_AUDIO_TYPE,
        ).also {
            if (format.audioType == TELEPHONY_AUDIO_TYPE) it.callBufferMillis = callBufferMillis
            it.readMusicVolume = ::readMusicVolume
            it.setNavigationAttenuationDb(navigationAttenuationDb)
            it.setCallAttenuationDb(callAttenuationDb)
            if (format.audioType == TELEPHONY_AUDIO_TYPE) it.onRoutedToEarpiece = { moveCallToLoudspeaker(id) }
            audioRenderers[id] = it
            // Cover a Settings change made while this renderer was being prepared.
            it.setNavigationAttenuationDb(navigationAttenuationDb)
            it.setCallAttenuationDb(callAttenuationDb)
        }
    }

    private fun readMusicVolume(): MusicVolume? = audioManager?.let { manager ->
        runCatching {
            MusicVolume(
                value = manager.getStreamVolume(AudioManager.STREAM_MUSIC),
                max = manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                muted = manager.isStreamMute(AudioManager.STREAM_MUSIC),
                fixed = manager.isVolumeFixed,
            )
        }.getOrNull()
    }

    private companion object {
        const val TELEPHONY_AUDIO_TYPE = "telephony"
    }
}

/** CarPlay's main screen stream type. */
private const val MAIN_SCREEN_TYPE = 110

/**
 * An offscreen consumer a parked decoder renders to while its SurfaceView is gone. It drops each image
 * on its own thread, so it keeps draining while the main thread waits on a surface handoff. Only the
 * decoder worker creates and closes it, after the codec no longer renders to it.
 */
internal class ParkingOutput(width: Int, height: Int) {
    private val consumerLock = Any()
    private var closed = false
    private val thread = android.os.HandlerThread("carplay-video-parking").apply { start() }
    private val reader: android.media.ImageReader
    val surface: Surface
    /** The looper the consumer drains on, never the main one. */
    val listenerLooper: android.os.Looper get() = thread.looper

    init {
        try {
            reader = android.media.ImageReader.newInstance(
                width.coerceAtLeast(1), height.coerceAtLeast(1), android.graphics.ImageFormat.PRIVATE, 3,
            )
            reader.setOnImageAvailableListener({ source ->
                synchronized(consumerLock) {
                    if (!closed) source.acquireLatestImage()?.close()
                }
            }, android.os.Handler(thread.looper))
            surface = reader.surface
        } catch (error: Throwable) {
            thread.quitSafely()
            throw error
        }
    }

    fun close() {
        try {
            synchronized(consumerLock) {
                if (!closed) {
                    closed = true
                    reader.close()
                }
            }
        } finally {
            thread.quitSafely()
        }
    }
}

/**
 * The operating rate requested from a stream's decoder, 0 for none: the main screen asks for the frame
 * rate the iPhone is asked for ([frameRate], the frame-rate setting). At 60 fps on my Tang, the Qualcomm
 * decoder's median time from queueing a frame to dequeueing its output was 8.5–9 ms lower with it.
 * Mirrors and the cluster stream keep the format they had.
 */
internal fun videoOperatingRate(type: Int, statsLabel: String?, frameRate: Int): Int =
    if (type == MAIN_SCREEN_TYPE && statsLabel == null && frameRate > 0) frameRate else 0

internal data class DecoderAttempt(
    val codecName: String?,
    val tuned: Boolean,
    val operatingRate: Int = 0,
    val mtkMode: MtkDecoderMode = MtkDecoderMode.NONE,
)

/**
 * Configure attempts in order. Some vendor decoders (e.g. MediaTek c2.mtk.avc.decoder) reject the tuned
 * parameters with BAD_VALUE, so a minimal format and then software follow. An [operatingRate] is tried
 * first on its own, so a decoder that refuses it keeps the tuned format it gets without one. A
 * [lowLatencyDecoder] gets its tuned attempts before the default decoder's.
 */
/** CarLink: #26, hardware H.264 decoders that configure without error but output green frames (Huawei P20 Lite). */
internal fun greenOnlyAvcDecoder(codecName: String): Boolean = codecName.startsWith("OMX.IMG.MSVDX", ignoreCase = true)

/**
 * CarLink: the input buffer a decoder is asked for, DiAuto's `CodecInputSizePolicy` (ExoPlayer's rule):
 * the picture in whole macroblocks, 4:2:0, over the minimum compression ratio 2; 256 KB to 8 MB.
 * 1280x720 gives 675 KB instead of 8 MB per buffer.
 */
internal fun videoInputSize(width: Int, height: Int): Int {
    val w = (width + 15) / 16 * 16L
    val h = (height + 15) / 16 * 16L
    return (w * h * 3 / 2 / 2).coerceIn(256L * 1024, 8L * 1024 * 1024).toInt()
}

internal fun videoDecoderAttempts(
    operatingRate: Int,
    softwareDecoder: String?,
    lowLatencyDecoder: String? = null,
    maximumMtkMode: MtkDecoderMode = MtkDecoderMode.NONE,
): List<DecoderAttempt> = buildList {
    if (operatingRate > 0) lowLatencyDecoder?.let { add(DecoderAttempt(it, tuned = true, operatingRate)) }
    lowLatencyDecoder?.let { add(DecoderAttempt(it, tuned = true)) }
    val mtkModes = maximumMtkMode.attempts()
    if (operatingRate > 0) {
        mtkModes.forEach { add(DecoderAttempt(null, tuned = true, operatingRate, it)) }
    }
    mtkModes.forEach { add(DecoderAttempt(null, tuned = true, mtkMode = it)) }
    add(DecoderAttempt(codecName = null, tuned = false))
    softwareDecoder?.let { add(DecoderAttempt(it, tuned = false)) }
}

/**
 * The operating rate to ask for at the next configure: none once a later attempt ([used]) worked after
 * the rate was refused, so the refusal is not paid again; unchanged when every attempt failed.
 */
internal fun nextOperatingRate(requested: Int, used: DecoderAttempt?): Int =
    if (requested > 0 && used != null && used.operatingRate == 0) 0 else requested

/**
 * Qualcomm's vendor parameters that make its decoders output each frame as soon as it is decoded, in
 * decode order: without them c2.qti.avc.decoder released a frame only after about two more had been
 * queued (docs/SMOOTH_WIRELESS.md). Empty for other decoders. CarPlay's screen stream has no B-frames,
 * so decode order is display order.
 */
internal fun vendorLowLatencyKeys(codecName: String): List<String> =
    if (codecName.startsWith("c2.qti.") || codecName.startsWith("OMX.qcom.")) {
        listOf("vendor.qti-ext-dec-low-latency.enable", "vendor.qti-ext-dec-picture-order.enable")
    } else emptyList()

/** One regular decoder of the stream's type, as [lowLatencyDecoderName] sees it. */
internal data class DecoderCandidate(val name: String, val hardware: Boolean, val alias: Boolean, val lowLatency: Boolean)

/**
 * The decoder the main screen tries first with smooth video: the first hardware decoder (not an alias) that
 * advertises the low-latency feature, whose tuned format then asks for low latency. On my Tang this is
 * c2.qti.avc.decoder.low_latency; the default c2.qti.avc.decoder does not advertise the feature.
 */
internal fun lowLatencyDecoderName(candidates: List<DecoderCandidate>): String? =
    candidates.firstOrNull { it.lowLatency && it.hardware && !it.alias }?.name

/** The low-latency decoder to try at the next configure: none once another decoder ([used]) worked after it. */
internal fun nextLowLatencyDecoder(requested: String?, used: DecoderAttempt?): String? =
    if (requested != null && used != null && used.codecName != requested) null else requested

/**
 * Qualcomm's decoder parameter for output in decoding order. Without it my Tang's decoders released a frame
 * only once one or two later frames had been queued. Decoding order is the display order only for a stream
 * without reordered (B) frames; the iPhone's CarPlay H.264 had none. It is set only for the main screen's H.264
 * with smooth video, and only on a decoder that lists the parameter.
 */
internal const val PICTURE_ORDER_PARAMETER = "vendor.qti-ext-dec-picture-order.enable"

/** Serial MediaCodec video decoder: one worker owns configure and frame feeding. */
private class VideoDecoder(
    streamType: Int,
    surface: Surface?,
    private val width: Int,
    private val height: Int,
    private val preferSoftwareHevcDecoder: Boolean,
    private val requestKeyFrame: () -> Unit,
    private val report: (String) -> Unit,
    statsLabel: String? = null,
    pacingDelayNanos: Long = 0L,
    /** Called on the worker as its last step, after it has released its codec. */
    private val onExit: (VideoDecoder) -> Unit = {},
    operatingRate: Int = 0,
    /** Set [vendorLowLatencyKeys] on the tuned configure attempts. */
    private val vendorLowLatency: Boolean = false,
    /**
     * Release decoded frames from a thread that waits on the codec's output, instead of when the worker
     * next comes back from its queue or from feeding: a frame is shown as soon as it is decoded.
     */
    dedicatedOutputThread: Boolean = false,
    /**
     * The main screen with smooth video: for H.264, try a low-latency decoder first ([lowLatencyDecoderName]) and
     * ask decoders that list it for [PICTURE_ORDER_PARAMETER], so each frame leaves the decoder as soon as it can.
     */
    private val framesAtOnce: Boolean = false,
    private val mtkDecoderTuningEnabled: Boolean = false,
) : Closeable {
    private val pacer = FramePacer()
    private val pacingDelay = if (pacingDelayNanos > 0) PacingDelay(pacingDelayNanos) else null
    // Per queued presentation time (decode thread only): when it was queued, and whether it is a paced
    // frame's local time rather than the queue time.
    private val queuedPresentationUs = LongArray(64)
    private val queuedAtNanos = LongArray(64)
    private val queuedPaced = BooleanArray(64)
    // Set on the paced frames queued just before a pause in the iPhone's frames: the decoder releases a
    // frame only once about two more are queued, so they waited for that pause, which no display delay
    // can hide.
    private val queuedBeforePause = BooleanArray(64)
    private val recentPacedSlots = IntArray(PAUSE_HELD_FRAMES) { -1 }
    private var queuedSlot = 0
    // The decoder releases a frame only once later input arrives, so a frame queued before a still-screen
    // gap waits for the next one; such waits are not decode time and are left out of the stats.
    private var lastQueuedNanos = 0L
    private var resumedAtNanos = 0L
    private var lastQueuedLocalNanos = 0L
    private val queue = VideoDecodeQueue()
    @Volatile private var running = true
    @Volatile private var decoder: MediaCodec? = null
    private var outputSurface: Surface? = surface
    private var parking: ParkingOutput? = null
    private var lastConfig: VideoJob.Config? = null
    @Volatile private var renderedFrameLogged = false
    // The operating rate still asked for, dropped for this stream once a decoder refuses it; and the rate
    // the current codec was configured with.
    private var operatingRate = operatingRate
    private var configuredRate = 0
    private var maximumMtkMode = if (mtkDecoderTuningEnabled) {
        MtkDecoderMode.LOW_LATENCY_NO_REORDER
    } else MtkDecoderMode.NONE
    private var configuredMtkMode = MtkDecoderMode.NONE
    private var configuredMtkCodec2LowLatency = false
    // Whether the vendor low-latency parameters were set on the codec being configured.
    private var configuredVendorLowLatency = false
    // Likewise the low-latency decoder, not tried again once another decoder had to take over; and what the
    // codec that tryConfigure started last was given.
    private var lowLatencyDecoderRefused = false
    private var startedLowLatency = false
    private var startedPictureOrder = false
    private var submittedFrameLogged = false
    private var duplicateConfigLogged = false
    private var failureReports = 0
    // CarLink: #175. The main screen's hardware/software choice, which the mirrors and the cluster follow once hardware has failed.
    private val mainPicture = streamType == MAIN_SCREEN_TYPE && statsLabel == null
    private val avcFallback = AvcDecoderFallback.mainScreen
    private var openAvcIsSoftware: Boolean? = null // of the open decoder; null: none open, or not H.264
    private var openHasOptionalTuning = false // the attempt that opened it: the recovery above drops these one by one
    private var openFailure = AvcDecoderFallback.OpenFailure.OTHER
    private val referenceChain = VideoReferenceChain()
    private val backlogRecovery = VideoBacklogRecovery()
    private var lastKeyFrameRequestNs = 0L
    // The main screen keeps the historical log format; other screens are labelled.
    private val stats = VideoStats(statsLabel ?: if (streamType == MAIN_SCREEN_TYPE) "" else " stream=$streamType")
    // Running totals for the live FPS counter, read from the UI thread.
    private val liveReceived = AtomicLong()
    private val liveRendered = AtomicLong()
    private val liveDecodeNanos = AtomicLong()
    private val liveDecodeSamples = AtomicLong()

    fun liveCounters() = LiveVideoCounters(
        received = liveReceived.get(),
        rendered = liveRendered.get(),
        decodeNanos = liveDecodeNanos.get(),
        decodeSamples = liveDecodeSamples.get(),
    )
    private val thread = Thread(::run, "carplay-video").apply { isDaemon = true }
    private val outputThread = if (dedicatedOutputThread) {
        Thread(::runOutput, "carplay-video-output").apply { isDaemon = true }
    } else null
    // Guards the codec handoff between the worker and the output thread: [decoder] changes, [outputSurface]
    // and [parking] changes, the per-frame bookkeeping, and the output thread's handling of one buffer.
    // The output thread waits inside dequeueOutputBuffer without it.
    private val outputLock = Object()
    // The codec the output thread is waiting on; the worker waits for it to return before releasing that codec.
    private var dequeuing: MediaCodec? = null
    // A failure on the output thread, handled by the worker as if its own job had failed.
    @Volatile private var outputFailure: Exception? = null

    fun start() {
        thread.start()
        outputThread?.start()
    }

    fun configure(codec: VideoCodec, codecData: ByteArray) {
        queue.offer(VideoJob.Config(codec, codecData))
    }

    fun submit(nalus: ByteArray, senderNanos: Long = 0L, arrivalNanos: Long = 0L) {
        stats.onReceived(nalus.size, senderNanos, arrivalNanos)
        liveReceived.incrementAndGet()
        // Pacing runs on the worker, in queue order: callbacks of a replaced stream may still deliver here.
        queue.offer(VideoJob.Frame(nalus, senderNanos = senderNanos, arrivalNanos = arrivalNanos))
    }

    fun setSurface(surface: Surface?) {
        queue.offer(VideoJob.SurfaceChanged(surface))
    }

    /** Asks the worker to stop rendering to [surface], parking the codec when [park]. */
    fun requestDetach(surface: Surface, park: Boolean): SurfaceDetachRequest {
        check(Thread.currentThread() !== thread) { "detach from the decoder worker" }
        return SurfaceDetachRequest(surface, park).also { queue.offer(VideoJob.DetachSurface(it)) }
    }

    /** True once [request] is confirmed or the worker has exited; false when [deadlineNanos] passed first. */
    fun awaitDetach(request: SurfaceDetachRequest, deadlineNanos: Long): Boolean =
        request.await(deadlineNanos - System.nanoTime(), workerAlive = thread::isAlive)

    /** True once the worker has exited, so its codec is released. */
    val exited: Boolean get() = !thread.isAlive

    /**
     * After [close], waits until [deadlineNanos] for the worker to release its codec and exit. An
     * interrupt does not end the wait early; it is restored before returning.
     */
    fun awaitExitUntil(deadlineNanos: Long): Boolean {
        var interrupted = false
        try {
            while (thread.isAlive) {
                val leftMillis = (deadlineNanos - System.nanoTime()) / 1_000_000L
                if (leftMillis <= 0) break
                try { thread.join(leftMillis) } catch (_: InterruptedException) { interrupted = true }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
        return !thread.isAlive
    }

    fun refreshPicture() {
        queue.offer(VideoJob.RefreshPicture)
    }

    override fun close() {
        running = false
        thread.interrupt()
    }

    private fun run() {
        // CarLink: feeds the decoder and, without a dedicated output thread (the default), also releases
        // its frames; upstream left it at default priority while runOutput asks for DISPLAY.
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }
        try {
            while (running) {
                // CarLink: 5 ms only while a frame is inside the decoder and this loop drains it; otherwise
                // wake at most every 50 ms (200 wakeups a second on a still screen before, low-end round 5).
                val job = queue.poll(if (outputThread == null && framesInDecoder > 0) 5L else IDLE_POLL_MILLIS)
                outputFailure?.let { failure ->
                    outputFailure = null
                    onJobFailure("output", failure)
                }
                try {
                    when (job) {
                        is VideoJob.Config -> configureDecoder(job)
                        is VideoJob.Frame -> {
                            val backlog = queue.backlogAfterCurrent()
                            val overloaded = !referenceChain.needsKeyFrame && backlogRecovery.observe(
                                System.nanoTime(), job.receivedNs,
                                backlog.pendingFrames, backlog.newestPendingReceivedNs,
                            )
                            if (overloaded) {
                                recover("video backlog kept growing or exceeded hard limit")
                            } else feed(job.nalus, job.receivedNs, localTimeOf(job))
                        }
                        is VideoJob.SurfaceChanged -> changeSurface(job.surface)
                        is VideoJob.DetachSurface -> detach(job.request)
                        // Once per new surface, so it skips the rate limit an earlier request may still hold.
                        is VideoJob.RefreshPicture -> if (decoder != null) {
                            lastKeyFrameRequestNs = System.nanoTime()
                            requestKeyFrame()
                        }
                        is VideoJob.Resync -> recover("video queue overflow")
                        null -> Unit
                    }
                    if (outputThread == null) decoder?.let(::drainOutput)
                    stats.logIfDue()?.let(report)
                    if (referenceChain.needsKeyFrame && lastConfig != null && outputSurface != null) requestKeyFrameIfDue()
                } catch (error: Exception) {
                    onJobFailure(job?.javaClass?.simpleName ?: "drain", error)
                } catch (error: LinkageError) {
                    if (running) reportFailure("stage=${job?.javaClass?.simpleName ?: "drain"}", error)
                    throw error
                }
            }
        } catch (_: InterruptedException) {
            // Worker shut down.
        } finally {
            running = false
            releaseDecoder()
            outputThread?.let { output ->
                output.interrupt()
                joinUninterruptibly(output, OUTPUT_EXIT_WAIT_MS)
            }
            // The codec is gone, so nothing renders to any surface or to the parking consumer any more.
            parking?.close()
            parking = null
            queue.drain().forEach { (it as? VideoJob.DetachSurface)?.request?.complete(DetachOutcome.RELEASED) }
            runCatching { onExit(this) }
        }
    }

    private fun onJobFailure(stage: String, error: Exception) {
        if (running) Log.e(TAG, "video decoder job failed: $stage", error)
        if (running) reportFailure("stage=$stage", error)
        // MTK vendor failures may surface as CodecException or the broader IllegalStateException.
        // Retire the active experimental mode before recreating the decoder.
        if (error is IllegalStateException) {
            dropMtkTuning("codec failed during $stage")
            dropMtkCodec2LowLatency("codec failed during $stage")
        }
        // A codec can accept the rate and still fail once it runs (start errors may surface on
        // later calls): one that failed before its first frame with it is not given it again.
        if (configuredRate > 0 && !renderedFrameLogged && error is MediaCodec.CodecException) {
            dropOperatingRate("codec failed before its first frame")
        }
        // CarLink: #175
        if (mainPicture && running && !renderedFrameLogged && error is IllegalStateException) openAvcIsSoftware?.let { software ->
            val died = AvcDecoderFallback.serviceDied((error as? MediaCodec.CodecException)?.errorCode)
            when {
                // Upstream drops the MediaTek modes above, and the rate only after a CodecException.
                openHasOptionalTuning && !software ->
                    if (configuredRate > 0 && operatingRate > 0) dropOperatingRate("decoder failed before its first frame")
                softwareDecoderName(MediaFormat.MIMETYPE_VIDEO_AVC) == null ->
                    report("hardware H.264 decoder failed without a picture serviceDied=$died; this device has no software decoder")
                avcFallback.failedBeforeFirstFrame(software, died) ->
                    report("hardware H.264 decoder failed without a picture serviceDied=$died; using the software decoder")
            }
        }
        releaseDecoder()
        queue.discardCurrentChain()
        referenceChain.reset()
        requestKeyFrameIfDue()
    }

    /** The output thread: waits on the current codec's output and releases each frame as it comes. */
    private fun runOutput() {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) }
        val info = MediaCodec.BufferInfo()
        while (running) {
            val codec = synchronized(outputLock) {
                val current = decoder
                if (current == null || outputFailure != null) {
                    try { outputLock.wait(OUTPUT_IDLE_WAIT_MS) } catch (_: InterruptedException) { return }
                    null
                } else {
                    dequeuing = current
                    current
                }
            } ?: continue
            var index = MediaCodec.INFO_TRY_AGAIN_LATER
            var failure: Exception? = null
            try {
                index = codec.dequeueOutputBuffer(info, OUTPUT_TIMEOUT_US)
            } catch (error: Exception) {
                failure = error
            }
            synchronized(outputLock) {
                dequeuing = null
                outputLock.notifyAll()
                // A codec the worker released or replaced meanwhile has no buffers left to hand out.
                if (decoder === codec) {
                    try {
                        if (failure != null) throw failure
                        handleOutput(codec, index, info)
                    } catch (error: Exception) {
                        if (running) outputFailure = error
                    }
                }
            }
        }
    }

    private fun configureDecoder(config: VideoJob.Config) {
        val previous = lastConfig
        if (
            decoder != null &&
            previous?.codec == config.codec &&
            previous.codecData.contentEquals(config.codecData)
        ) {
            if (!duplicateConfigLogged) {
                duplicateConfigLogged = true
                Log.i(TAG, "video decoder config unchanged; keeping existing decoder")
            }
            return
        }
        lastConfig = config
        duplicateConfigLogged = false
        releaseDecoder()
        referenceChain.reset()
        val surface = outputSurface ?: return
        val codec = config.codec
        val codecData = config.codecData
        val mime = if (codec == VideoCodec.H265) MediaFormat.MIMETYPE_VIDEO_HEVC
        else MediaFormat.MIMETYPE_VIDEO_AVC
        val csd = if (codec == VideoCodec.H265) {
            MediaCodecSupport.hevcCodecSpecificData(codecData).takeIf { it.isNotEmpty() }
                ?.let { listOf(it) } ?: emptyList()
        } else {
            val (sps, pps) = MediaCodecSupport.avcParameterSets(codecData)
            listOfNotNull(
                sps.takeIf { it.isNotEmpty() }?.let { START_CODE + it },
                pps.takeIf { it.isNotEmpty() }?.let { START_CODE + it },
            )
        }
        val requestedRate = operatingRate
        val atOnce = framesAtOnce && codec == VideoCodec.H264
        val requestedMtkCodec2 = if (mtkDecoderTuningEnabled && !lowLatencyDecoderRefused) {
            MtkDecoderTuning.codec2LowLatencyDecoderName(mime)
        } else null
        val requestedLowLatency = requestedMtkCodec2
            ?: if (atOnce && !lowLatencyDecoderRefused) findLowLatencyDecoder(mime) else null
        val requestedMtkMode = if (mtkDecoderTuningEnabled &&
            MtkDecoderTuning.legacyAcodecDecoderName(mime) != null) maximumMtkMode else MtkDecoderMode.NONE
        val softwareDecoder = softwareDecoderName(mime)
        // CarLink: #175, upstream's loop over the attempts, or the software decoder alone after a fallback.
        val attempts = softwareFirstForGreenDecoder(mime, softwareDecoder, videoDecoderAttempts( // CarLink: #26
            requestedRate,
            softwareDecoder,
            requestedLowLatency,
            requestedMtkMode,
        ))
        val avc = codec == VideoCodec.H264
        val open = avcFallback.open(
            attempts, softwareDecoder.takeIf { avc }, HostVideo.softwareAvc && mainPicture, counts = mainPicture,
            tryOpen = { tryConfigure(mime, csd, surface, it, atOnce) },
            lastFailure = { openFailure },
            running = { running },
        )
        val configured: ConfiguredVideoDecoder? = open?.decoder
        val used = open?.attempt
        openAvcIsSoftware = configured?.codecName?.takeIf { avc }
            ?.let { it == softwareDecoder || AvcDecoderFallback.isSoftware(it) }
        if (configured == null) {
            queue.discardCurrentChain()
            report("decoder configuration failed mime=$mime size=${width}x$height")
        }
        if (nextOperatingRate(requestedRate, used) != requestedRate) dropOperatingRate("refused at configure")
        if (nextLowLatencyDecoder(requestedLowLatency, used) != requestedLowLatency) {
            report("low-latency decoder $requestedLowLatency dropped: refused at configure")
            lowLatencyDecoderRefused = true
        }
        renderedFrameLogged = false
        submittedFrameLogged = false
        synchronized(outputLock) {
            decoder = configured?.codec
            outputLock.notifyAll()
        }
        configuredRate = used?.operatingRate ?: 0
        configuredMtkMode = configured?.mtkMode ?: MtkDecoderMode.NONE
        configuredMtkCodec2LowLatency = configured != null && requestedMtkCodec2 != null &&
            configured.codecName.equals(requestedMtkCodec2, ignoreCase = true)
        openHasOptionalTuning = configuredRate > 0 || configuredMtkMode != MtkDecoderMode.NONE || configuredMtkCodec2LowLatency // CarLink: #175
        if (configured != null && MtkDecoderTuning.supportsLegacyAcodecKeys(configured.codecName) &&
            configuredMtkMode.ordinal < requestedMtkMode.ordinal) {
            report("MTK decoder tuning fell back at configure from=${requestedMtkMode.diagnosticName} " +
                "to=${configuredMtkMode.diagnosticName}")
            maximumMtkMode = configuredMtkMode
        }
        if (configured != null) {
            val rate = if (requestedRate > 0) " operatingRate=$configuredRate" else ""
            val lowLatency = if (vendorLowLatency) " vendorLowLatency=$configuredVendorLowLatency" else ""
            val output = if (outputThread != null) " outputThread=true" else ""
            val atOnceReport = if (atOnce) " lowLatency=$startedLowLatency pictureOrder=$startedPictureOrder" else ""
            val mtk = when {
                configuredMtkCodec2LowLatency -> " mtkTuning=codec2-low-latency"
                MtkDecoderTuning.isDecoderName(configured.codecName) ->
                    " mtkTuning=${configuredMtkMode.diagnosticName}"
                else -> ""
            }
            report("decoder=${configured.codecName} mime=$mime size=${width}x$height" +
                "$rate$lowLatency$output$atOnceReport$mtk")
            Log.i(
                TAG,
                "video decoder configured name=${configured.codecName} mime=$mime size=${width}x$height$mtk",
            )
        }
    }

    private fun dropOperatingRate(reason: String) {
        report("operating rate $operatingRate dropped: $reason")
        operatingRate = 0
    }

    private fun dropMtkTuning(reason: String) {
        val previous = configuredMtkMode
        if (previous == MtkDecoderMode.NONE) return
        val fallback = previous.fallback()
        if (fallback.ordinal < maximumMtkMode.ordinal) maximumMtkMode = fallback
        report("MTK decoder tuning ${previous.diagnosticName} dropped: $reason; " +
            "next=${fallback.diagnosticName}")
    }

    private fun dropMtkCodec2LowLatency(reason: String) {
        if (!configuredMtkCodec2LowLatency) return
        configuredMtkCodec2LowLatency = false
        lowLatencyDecoderRefused = true
        report("MTK Codec2 low-latency decoder dropped: $reason; next=default")
    }

    private fun buildFormat(
        mime: String,
        csd: List<ByteArray>,
        attempt: DecoderAttempt,
        mtkMode: MtkDecoderMode,
    ): MediaFormat =
        MediaFormat.createVideoFormat(mime, width, height).apply {
            if (attempt.tuned) {
                // CarLink: sized from the picture, not 8 MB for every decoder (each port allocates several).
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, if (inputSizeOverflowed) MAX_INPUT_SIZE else videoInputSize(width, height))
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (attempt.operatingRate > 0) setInteger(MediaFormat.KEY_OPERATING_RATE, attempt.operatingRate)
            }
            mtkMode.formatKeys().forEach { setInteger(it, 1) }
            csd.forEachIndexed { index, bytes -> setByteBuffer("csd-$index", ByteBuffer.wrap(bytes)) }
        }

    private data class ConfiguredVideoDecoder(
        val codec: MediaCodec,
        val codecName: String,
        val mtkMode: MtkDecoderMode,
    )

    private fun tryConfigure(
        mime: String,
        csd: List<ByteArray>,
        surface: Surface,
        attempt: DecoderAttempt,
        /** Ask for [PICTURE_ORDER_PARAMETER] when the decoder lists it ([framesAtOnce], H.264). */
        atOnce: Boolean = false,
    ): ConfiguredVideoDecoder? {
        var candidate: MediaCodec? = null
        var mtkMode = MtkDecoderMode.NONE
        var codecName = attempt.codecName ?: "default"
        var phase = "create"
        var phaseStartNs = System.nanoTime()
        val startedNs = phaseStartNs
        return try {
            val codec = attempt.codecName?.let { MediaCodec.createByCodecName(it) } ?: createDecoder(mime)
            candidate = codec
            val createdName = runCatching { codec.name }.getOrNull().orEmpty()
            codecName = createdName.ifEmpty { codecName }
            mtkMode = appliedMtkDecoderMode(attempt.mtkMode, createdName)
            val format = buildFormat(mime, csd, attempt, mtkMode)
            phase = "configure"
            phaseStartNs = System.nanoTime()
            val lowLatency = attempt.tuned && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                codec.codecInfo.getCapabilitiesForType(mime).isFeatureSupported("low-latency")
            if (lowLatency) format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            val vendorKeys = if (attempt.tuned && vendorLowLatency) vendorLowLatencyKeys(codec.name.orEmpty()) else emptyList()
            vendorKeys.forEach { format.setInteger(it, 1) }
            configuredVendorLowLatency = vendorKeys.isNotEmpty()
            val pictureOrder = attempt.tuned && atOnce && listsPictureOrder(codec)
            if (pictureOrder) format.setInteger(PICTURE_ORDER_PARAMETER, 1)
            codec.configure(format, surface, null, 0)
            phase = "start"
            phaseStartNs = System.nanoTime()
            codec.start()
            startedLowLatency = lowLatency
            startedPictureOrder = pictureOrder
            val configuredName = runCatching { codec.name }.getOrNull().orEmpty()
                .ifEmpty { createdName }
                .ifEmpty { attempt.codecName ?: "default" }
            ConfiguredVideoDecoder(codec, configuredName, mtkMode)
        } catch (error: Exception) {
            val phaseMs = (System.nanoTime() - phaseStartNs) / 1_000_000
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000
            openFailure = AvcDecoderFallback.openFailure(created = phase != "create", surfaceValid = surface.isValid) // CarLink: #175
            runCatching { candidate?.release() }.onFailure {
                Log.w(TAG, "video decoder candidate release failed name=$codecName", it)
            }
            reportFailure("stage=configure phase=$phase phaseMs=$phaseMs elapsedMs=$elapsedMs " +
                "tuned=${attempt.tuned} operatingRate=${attempt.operatingRate} " +
                "mtkTuning=${mtkMode.diagnosticName} mime=$mime", error)
            Log.w(
                TAG,
                "video decoder configure failed name=$codecName phase=$phase phaseMs=$phaseMs elapsedMs=$elapsedMs " +
                    "tuned=${attempt.tuned} operatingRate=${attempt.operatingRate} " +
                    "mtkTuning=${mtkMode.diagnosticName} mime=$mime size=${width}x$height",
                error,
            )
            null
        }
    }

    /** Android 11 added the low-latency feature; aliases and software-only flags exist from Android 10. */
    private fun findLowLatencyDecoder(mime: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return runCatching {
            lowLatencyDecoderName(MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && mime in it.supportedTypes }
                .map { info ->
                    DecoderCandidate(
                        name = info.name,
                        hardware = info.isHardwareAccelerated,
                        alias = info.isAlias,
                        lowLatency = info.getCapabilitiesForType(mime).isFeatureSupported("low-latency"),
                    )
                })
        }.getOrNull()
    }

    /** Android 12 lets a codec list its vendor parameters. */
    private fun listsPictureOrder(codec: MediaCodec): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            runCatching { PICTURE_ORDER_PARAMETER in codec.supportedVendorParameters }.getOrDefault(false)

    private fun softwareDecoderName(mime: String): String? {
        // CarLink: #26, before Android 10 there is no isSoftwareOnly; Android's own decoders are OMX.google.*.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .firstOrNull { !it.isEncoder && it.name.startsWith("OMX.google.") && mime in it.supportedTypes }?.name
        return MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
            !it.isEncoder && it.isSoftwareOnly && mime in it.supportedTypes
        }?.name
    }

    // CarLink: #26, a decoder that configures fine but draws only green goes after Android's software one.
    private fun softwareFirstForGreenDecoder(mime: String, software: String?, attempts: List<DecoderAttempt>): List<DecoderAttempt> {
        if (software == null || mime != MediaFormat.MIMETYPE_VIDEO_AVC) return attempts
        val default = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(MediaFormat.createVideoFormat(mime, width, height))
        }.getOrNull() ?: return attempts
        if (!greenOnlyAvcDecoder(default)) return attempts
        report("decoder $default draws only green on this device; using $software")
        return listOf(DecoderAttempt(software, tuned = false)) + attempts.filterNot { it.codecName == software }
    }

    private fun createDecoder(mime: String): MediaCodec {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            mime == MediaFormat.MIMETYPE_VIDEO_HEVC &&
            preferSoftwareHevcDecoder
        ) {
            val software = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull {
                !it.isEncoder && it.isSoftwareOnly && mime in it.supportedTypes
            }
            if (software != null) {
                try {
                    return MediaCodec.createByCodecName(software.name)
                } catch (error: Exception) {
                    Log.w(TAG, "software HEVC decoder unavailable name=${software.name}", error)
                }
            }
        }
        return MediaCodec.createDecoderByType(mime)
    }

    private fun localTimeOf(frame: VideoJob.Frame): Long =
        if (pacingDelay != null && frame.senderNanos > 0 && frame.arrivalNanos > 0) {
            pacer.localTime(frame.senderNanos, frame.arrivalNanos)
        } else 0L

    /** Completes [request] once the codec no longer renders to its surface, whatever happens here. */
    private fun detach(request: SurfaceDetachRequest): Unit = synchronized(outputLock) {
        var outcome = DetachOutcome.RELEASED
        try {
            outcome = detachAction(outputSurface, request.surface, request.park, decoder != null)
            when (outcome) {
                DetachOutcome.NOT_RENDERING -> Unit
                DetachOutcome.PARKED -> {
                    val consumer = parking ?: ParkingOutput(width, height).also { parking = it }
                    try {
                        checkNotNull(decoder).setOutputSurface(consumer.surface)
                        outputSurface = consumer.surface
                        Log.i(TAG, "video decoder parked off screen")
                    } catch (error: Exception) {
                        Log.w(TAG, "video decoder could not park; releasing it", error)
                        outcome = DetachOutcome.RELEASED
                        outputSurface = null
                        releaseDecoder()
                    }
                }
                DetachOutcome.RELEASED -> {
                    outputSurface = null
                    releaseDecoder()
                    Log.i(TAG, "video decoder detached from surface")
                }
            }
        } catch (error: Exception) {
            outcome = DetachOutcome.RELEASED
            outputSurface = null
            releaseDecoder()
            throw error
        } finally {
            request.complete(outcome)
        }
    }

    private fun changeSurface(surface: Surface?): Unit = synchronized(outputLock) {
        if (outputSurface === surface) return
        outputSurface = surface
        if (surface == null) {
            releaseDecoder()
            queue.discardCurrentChain()
            Log.i(TAG, "video decoder detached from surface")
            return
        }
        val codec = decoder
        if (codec != null) {
            try {
                codec.setOutputSurface(surface)
                Log.i(TAG, "video decoder output surface updated")
                return
            } catch (error: Exception) {
                Log.w(TAG, "video decoder output surface update failed; reconfiguring", error)
            }
        }
        releaseDecoder()
        queue.discardCurrentChain()
        referenceChain.reset()
        lastConfig?.let(::configureDecoder)
    }

    private fun feed(nalus: ByteArray, receivedNs: Long, presentNs: Long = 0L) {
        val annexB = MediaCodecSupport.toAnnexB(nalus)
        val config = lastConfig ?: return
        if (outputSurface == null) return
        if (annexB.isEmpty()) { recover("invalid video access unit"); return }
        if (!referenceChain.accepts(annexB, config.codec)) {
            requestKeyFrameIfDue()
            return
        }
        if (decoder == null) configureDecoder(config)
        val codec = decoder ?: return
        // A slow rebuild must not immediately restart on its obsolete triggering IDR.
        if (referenceChain.needsKeyFrame && VideoRecoveryFrameAge.isObsolete(
                System.nanoTime(), receivedNs, queue.backlogAfterCurrent(),
            )) {
            queue.discardCurrentChain()
            backlogRecovery.reset()
            requestKeyFrameIfDue()
            return
        }
        if (!submittedFrameLogged) {
            submittedFrameLogged = true
            Log.i(
                TAG,
                "video decoder first input avcc=${nalus.size} annexB=${annexB.size}",
            )
        }
        val index = DecoderInputPump.acquire(
            running = { running }, drain = { if (outputThread == null) drainOutput(codec) },
            dequeue = { codec.dequeueInputBuffer(INPUT_TIMEOUT_US) },
        )
        if (index < 0) {
            dropMtkTuning("video decoder input stalled")
            dropMtkCodec2LowLatency("video decoder input stalled")
            recover("video decoder input stalled")
            return
        }
        val input = checkNotNull(codec.getInputBuffer(index)) { "Decoder input buffer unavailable" }
        input.clear()
        if (annexB.size <= input.remaining()) {
            input.put(annexB)
            // A paced frame carries its local time; MediaCodec returns it with the decoded output.
            val presentationUs = if (presentNs > 0) presentNs / 1000 else System.nanoTime() / 1000
            // Recorded before queueing: the output thread may dequeue the frame as soon as it is queued.
            synchronized(outputLock) {
                val queuedNow = System.nanoTime()
                if (lastQueuedNanos != 0L && queuedNow - lastQueuedNanos > STILL_GAP_NS) resumedAtNanos = queuedNow
                lastQueuedNanos = queuedNow
                queuedPresentationUs[queuedSlot] = presentationUs
                queuedAtNanos[queuedSlot] = queuedNow
                queuedPaced[queuedSlot] = presentNs > 0
                queuedBeforePause[queuedSlot] = false
                if (presentNs > 0) {
                    // A gap between consecutive iPhone frame times, not a decoder backlog, marks a pause.
                    if (lastQueuedLocalNanos != 0L && presentNs - lastQueuedLocalNanos > SENDER_PAUSE_NS) {
                        recentPacedSlots.forEach { if (it >= 0) queuedBeforePause[it] = true }
                    }
                    lastQueuedLocalNanos = presentNs
                    recentPacedSlots.copyInto(recentPacedSlots, 1, 0, PAUSE_HELD_FRAMES - 1)
                    recentPacedSlots[0] = queuedSlot
                }
                queuedSlot = (queuedSlot + 1) % queuedPresentationUs.size
            }
            codec.queueInputBuffer(index, 0, annexB.size, presentationUs, 0)
            framesInDecoder++ // CarLink
            referenceChain.onQueued()
        } else {
            inputSizeOverflowed = true // CarLink: the recreated decoder asks for the full 8 MB from now on
            recover("video frame exceeded codec input capacity")
            return
        }
        if (outputThread == null) drainOutput(codec)
    }

    /** CarLink: frames queued to the decoder and not yet out; the video loop polls fast only while some are. */
    @Volatile private var framesInDecoder = 0

    /** CarLink: a frame did not fit the picture-sized input buffer; this sink asks for [MAX_INPUT_SIZE] again. */
    @Volatile private var inputSizeOverflowed = false

    private fun recover(reason: String) {
        Log.w(TAG, "Video recovery: $reason; waiting for keyframe")
        stats.onRecovery()
        report("recovery: $reason; waiting for keyframe")
        // Recreate with codec-specific data: flush can discard CSD before the first output.
        releaseDecoder()
        queue.discardCurrentChain()
        referenceChain.reset()
        requestKeyFrameIfDue()
    }

    private fun requestKeyFrameIfDue() {
        val now = System.nanoTime()
        if (lastKeyFrameRequestNs != 0L && now - lastKeyFrameRequestNs < 1_000_000_000L) return
        lastKeyFrameRequestNs = now
        requestKeyFrame()
    }

    private fun queuedSlotOf(presentationUs: Long): Int =
        queuedPresentationUs.indices.firstOrNull { queuedPresentationUs[it] == presentationUs } ?: -1

    private fun drainOutput(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (running) {
            if (!handleOutput(codec, codec.dequeueOutputBuffer(info, 0), info)) return
        }
    }

    /** Handles one dequeueOutputBuffer result; false when there is nothing more to drain for now. */
    private fun handleOutput(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo): Boolean {
        when {
            index == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
            index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> logOutputFormat(codec.outputFormat)
            index >= 0 -> {
                if (framesInDecoder > 0) framesInDecoder-- // CarLink
                val render = outputSurface != null
                // Parked output goes to the offscreen consumer: it keeps the codec's state, but it is
                // not shown, so it is neither paced nor counted.
                val shown = render && outputSurface !== parking?.surface
                val now = System.nanoTime()
                val slot = queuedSlotOf(info.presentationTimeUs)
                val queued = if (slot >= 0) queuedAtNanos[slot] else 0L
                val heldOverGap = queued in 1 until resumedAtNanos
                if (queued > 0 && !heldOverGap) {
                    stats.onDecodeLatency(now - queued)
                    liveDecodeNanos.addAndGet(now - queued)
                    liveDecodeSamples.incrementAndGet()
                }
                val delay = pacingDelay
                val paced = shown && delay != null && slot >= 0 && queuedPaced[slot]
                val localNs = info.presentationTimeUs * 1000
                val pauseHeld = paced && queuedBeforePause[slot]
                val targetNs = if (paced && delay != null) {
                    if (!heldOverGap && !pauseHeld) delay.onFrame(now - localNs)
                    stats.onPacingDelay(delay.nanos)
                    localNs + delay.nanos
                } else 0L
                if (targetNs - now in 1..MAX_PACING_AHEAD_NS) {
                    codec.releaseOutputBuffer(index, targetNs)
                } else {
                    if (shown && delay != null && !heldOverGap && !pauseHeld) stats.onLate()
                    codec.releaseOutputBuffer(index, render)
                }
                if (shown) {
                    stats.onRendered()
                    liveRendered.incrementAndGet()
                }
                if (shown && !renderedFrameLogged) {
                    renderedFrameLogged = true
                    if (mainPicture) openAvcIsSoftware?.let(avcFallback::firstFrame) // CarLink: #175
                    report("first frame rendered")
                    Log.i(TAG, "video decoder rendered first frame bytes=${info.size}")
                }
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return false
            }
            else -> return false
        }
        return true
    }

    private fun logOutputFormat(format: MediaFormat) {
        report("output format requested=${width}x${height} " +
            "coded=${format.intOrNull(MediaFormat.KEY_WIDTH)}x${format.intOrNull(MediaFormat.KEY_HEIGHT)} " +
            "crop=${format.intOrNull("crop-left")},${format.intOrNull("crop-top")}," +
            "${format.intOrNull("crop-right")},${format.intOrNull("crop-bottom")} " +
            "stride=${format.intOrNull(MediaFormat.KEY_STRIDE)} slice=${format.intOrNull(MediaFormat.KEY_SLICE_HEIGHT)} " +
            "color=${format.intOrNull(MediaFormat.KEY_COLOR_STANDARD)}/${format.intOrNull(MediaFormat.KEY_COLOR_RANGE)}/${format.intOrNull(MediaFormat.KEY_COLOR_TRANSFER)}")
        Log.i(
            TAG,
            "video decoder output format " +
                "size=${format.intOrNull(MediaFormat.KEY_WIDTH)}x" +
                "${format.intOrNull(MediaFormat.KEY_HEIGHT)} " +
                "stride=${format.intOrNull(MediaFormat.KEY_STRIDE)} " +
                "slice=${format.intOrNull(MediaFormat.KEY_SLICE_HEIGHT)} " +
                "standard=${format.intOrNull(MediaFormat.KEY_COLOR_STANDARD)} " +
                "range=${format.intOrNull(MediaFormat.KEY_COLOR_RANGE)} " +
                "transfer=${format.intOrNull(MediaFormat.KEY_COLOR_TRANSFER)}",
        )
    }

    private fun reportFailure(context: String, error: Throwable) {
        // A bad decoder can fail again on every frame; exported detail stays bounded per worker.
        if (failureReports >= 8) return
        failureReports++
        runCatching { report("decoder failed api=${Build.VERSION.SDK_INT} $context " +
            MediaFailureSummary.describe(error)) }
    }

    // Worker only; [outputLock] orders it against the output thread.
    private fun releaseDecoder() {
        backlogRecovery.reset()
        framesInDecoder = 0 // CarLink
        val codec: MediaCodec?
        synchronized(outputLock) {
            codec = decoder
            decoder = null
            // A failure reported for this codec must not retire its replacement.
            outputFailure = null
            // The output thread returns from dequeueOutputBuffer within its timeout and then sees no codec.
            awaitNotDequeuing(codec)
        }
        openAvcIsSoftware = null // CarLink: #175
        configuredRate = 0
        configuredMtkMode = MtkDecoderMode.NONE
        configuredMtkCodec2LowLatency = false
        if (codec != null) {
            try {
                codec.stop()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                codec.release()
            } catch (_: Exception) {
                // Best effort.
            }
        }
    }

    /** Waits, holding [outputLock], until the output thread no longer waits on [codec]; keeps an interrupt. */
    private fun awaitNotDequeuing(codec: MediaCodec?) {
        if (codec == null) return
        var interrupted = false
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(OUTPUT_EXIT_WAIT_MS)
        while (dequeuing === codec) {
            val leftMillis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (leftMillis <= 0) break
            try { outputLock.wait(leftMillis) } catch (_: InterruptedException) { interrupted = true }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private fun joinUninterruptibly(thread: Thread, timeoutMillis: Long) {
        var interrupted = false
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (thread.isAlive) {
            val leftMillis = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime())
            if (leftMillis <= 0) break
            try { thread.join(leftMillis) } catch (_: InterruptedException) { interrupted = true }
        }
        if (interrupted) Thread.currentThread().interrupt()
    }

    private companion object {
        const val TAG = "xcertplay-usb"
        const val MAX_INPUT_SIZE = 8 * 1024 * 1024
        /** CarLink: the video loop's wait with nothing in the decoder (stats and keyframe requests still run). */
        const val IDLE_POLL_MILLIS = 50L
        // The output thread's wait for a decoded frame; a release waits at most this long for it to return.
        const val OUTPUT_TIMEOUT_US = 10_000L
        const val OUTPUT_IDLE_WAIT_MS = 10L
        const val OUTPUT_EXIT_WAIT_MS = 500L
        const val INPUT_TIMEOUT_US = 10_000L
        // A paced frame more than this ahead is treated as a bad mapping and shown at once.
        const val MAX_PACING_AHEAD_NS = 1_000_000_000L
        // Longer input gaps are a still screen, not decoding work.
        const val STILL_GAP_NS = 500_000_000L
        // Consecutive frames this far apart in iPhone time are a pause in its frames: about four frame
        // intervals at 30 fps.
        const val SENDER_PAUSE_NS = 120_000_000L
        // Frames before a pause that wait for it: the decoder holds about two, sometimes three.
        const val PAUSE_HELD_FRAMES = 3
        val START_CODE = byteArrayOf(0x00, 0x00, 0x00, 0x01)
    }
}

/** Use the existing hard backlog age only when a newer frame remains in this control segment. */
internal object VideoRecoveryFrameAge {
    fun isObsolete(nowNs: Long, receivedNs: Long, backlog: VideoDecodeQueue.Backlog): Boolean =
        nowNs >= receivedNs && nowNs - receivedNs >= 1_500_000_000L &&
            backlog.pendingFrames > 0 && backlog.newestPendingReceivedNs?.let {
                it <= nowNs && it - receivedNs >= 100_000_000L
            } == true
}

private fun MediaFormat.intOrNull(key: String): Int? =
    if (!containsKey(key)) {
        null
    } else {
        try {
            getInteger(key)
        } catch (_: Exception) {
            null
        }
    }

/** Decodes AAC-LC/Opus to PCM and plays it, or plays wired LPCM directly. */
private class AudioRenderer(
    val format: AudioFormat,
    private val advancedAudioChannelMapping: Boolean,
    private val audioFocusEnabled: Boolean,
    private val mediaChannel: Int,
    private val navigationChannel: Int,
    private val audioFocusCoordinator: AudioFocusCoordinator,
    private val navigationStreamType: Int,
    private val mediaBufferMillis: Int,
    private val report: (String) -> Unit,
    private val ambientSinkToken: Long,
    private val speakerphoneCall: Boolean = false,
    /** Receives the played call audio so the call microphone can cancel its echo. */
    private val echoReference: EchoReference? = null,
    voiceFilter: Boolean = false,
) : Closeable {
    private data class AudioPacket(val rtp: ByteArray, val sample: Int, val arrivedNs: Long) {
        /** Packets Wi-Fi lost right before this one, by sequence number. */
        var lostBefore = 0
    }

    private val pcmChannels = if (format.channels >= 2) 2 else 1
    private val voiceFilter = if (voiceFilter && format.sampleRate > 0) VoiceFilter(format.sampleRate, pcmChannels) else null

    private var trackAttributes: AudioAttributes? = null
    @Volatile private var mappedChannel: AudioChannel? = null // CarLink: #97 also read by the pause report's thread
    private val navigationPlaybackToken = NavigationPlayback.open()
    private var actualLegacyStreamType: Int? = null
    // CarLink: #97 music: also room for the lag kept music adds (the lag guard, not this, bounds its latency).
    private val queue = RtpReorderQueue<AudioPacket>(
        if (format.audioType == "media" && mediaBufferMillis > MediaAudioBuffer.MOST_STABLE_MILLIS) MAX_QUEUED_MUSIC_PACKETS
        else MAX_QUEUED_PACKETS,
        { RtpReorderQueue.rtpSequence(it.rtp) }, AudioPacket::sample).apply {
        // CarLink: #97 music waits briefly at a hole for the packets the iPhone sends again (AudioResendTracker).
        format.resends?.takeIf { format.audioType == "media" }?.let { resends ->
            holeAwaited = resends::awaits
            holeWaitNanos = TimeUnit.MILLISECONDS.toNanos(RtpReorderQueue.resendHoleWaitMillis(mediaBufferMillis))
        }
    }
    /** Music with sustained decoder backpressure must not keep playing minutes-old packets. */
    private val mediaLagGuard = if (format.audioType == "media") MediaPacketLagGuard(format.rtpClockRate) else null
    // The newest RTP time that arrived; a reordered, late or duplicate packet does not move it back.
    @Volatile private var newestRtpSample = 0
    private var newestRtpSampleKnown = false
    private var lagRecoveryReports = 0
    private val lostMusicFill = if (format.audioType == "media") LostMusicFill(format.sampleRate) else null
    private val sequenceGap = if (lostMusicFill != null) RtpSequenceGap() else null
    private var underrunsAfterLastWrite = 0
    /** CarLink: #97 the iPhone's pauses this renderer has handled ([PhonePausedMusic]). */
    @Volatile private var pausesSeen = PhonePausedMusic.pauses
    /** CarLink: #97 since a pause dropped the buffer: the music still sent after it is held back. 0 when not. */
    private var pauseHoldSinceNs = 0L
    private var pauseHeldPackets = 0
    /** CarLink: #97 the pause report's thread paused the track; the worker drops what it holds. */
    @Volatile private var pauseDropPending = false
    private val onPhonePaused: () -> Unit = ::stopForPause
    /** CarLink: #97 the music last written to the track, so a pause can keep what was not heard yet. */
    private var writtenTail: PcmTail? = null
    /** CarLink: #97 music cut off by the pause before it reached the track; it follows the track's in what is kept. */
    private var cutAtPauseBytes = 0
    /** CarLink: #97 music kept at a pause waits for the iPhone to play again; until then silence is not written. */
    private var keptWaiting = false
    /** CarLink: #97 when this stream began to wait for the play report, for [MediaPacketLagGuard.allowanceNs]. */
    private var keptWaitStartNs = 0L
    /** CarLink: #97 digital silence that may still be skipped at the start of what follows the kept music. */
    private var leadSilenceLeftBytes = 0
    private var leadSilenceSkippedBytes = 0L
    /** CarLink: #97 the same for what is only quiet, as an app fades in; far less of it, it may be a passage. */
    private var leadQuietLeftBytes = 0
    private var leadQuietSkippedBytes = 0L
    /** CarLink: #97 a new stream with kept music waits this long for the play report before it takes packets. */
    private var keptWaitUntilNs = 0L
    /** CarLink: #97 what came while the kept music waited and the iPhone was paused (log only, and the lost-report rule). */
    private var waitingPeak = 0
    private var waitingSoundBytes = 0L
    private var waitingSoundSinceNs = 0L
    /** CarLink: #97 since the worker saw the play report without a position yet. */
    private var positionWaitSinceNs = 0L
    /** CarLink: #97 PCM held while the kept music waits, played after it (or instead of it). */
    private val heldWhileWaiting = java.io.ByteArrayOutputStream()
    private var rawScratch = ByteArray(0)
    /** CarLink: #97 how far a music stream that closed while playing had played ([playedAtClose]). */
    @Volatile private var headAtClose: Int? = null
    /** CarLink: #97 the NowPlaying title when this stream closed: the music it keeps is that title's. */
    @Volatile private var titleAtClose: String? = null
    /** CarLink: #97 the packets a closing music stream still queued, for [keepMusicOfClosedStream]. */
    @Volatile private var queuedAtClose: List<AudioPacket> = emptyList()
    /** CarLink: #97 [writePcm] keeps PCM here instead of playing it, while [decodeForKeep] runs. */
    private var keepCapture: java.io.ByteArrayOutputStream? = null
    @Volatile private var decodingForKeep = false
    private var silence = ByteArray(0)
    private var lostFramesFilled = 0L
    @Volatile private var running = true
    @Volatile private var started = false
    private var codec: MediaCodec? = null
    @Volatile private var track: AudioTrack? = null
    @Volatile private var navigationAttenuationDb = 0
    private var appliedNavigationAttenuationDb: Int? = null
    private var levelChannel = "" // CarLink: HostAudio.playbackPcm
    @Volatile private var callAttenuationDb = 0
    private var appliedCallAttenuationDb: Int? = null
    private var pcm = ByteArray(64 * 1024)
    private var playbackStarted = false
    private var prebufferBytes = 0
    private var startThresholdBytes = 0
    private var fadeApplied = false
    private var droppedPacketsLogged = false
    private var firstAacPayloadLogged = false
    private var firstOpusShortPacketLogged = false
    private var firstInputQueuedLogged = false
    private var inputQueued = 0
    private var inputDropped = 0
    private var shortOpusPackets = 0
    private var oversizeAacPackets = 0
    private var firstOversizeAacLogged = false
    /**
     * Start level for a call, set before [start]; 0 keeps the low-latency level. A property, not a
     * constructor parameter: tests find the constructor by its parameter count.
     */
    var callBufferMillis = 0
    private var decoderUnavailablePackets = 0
    private var outputBuffers = 0
    private var firstPcmLogged = false
    private val packetsReceived = AtomicInteger()
    private val packetsDropped = AtomicInteger()
    /** Packets dropped because the queue was full. */
    private val packetsDroppedTotal = AtomicInteger()
    private val packetsReordered = AtomicInteger()
    private val packetsReorderedTotal = AtomicInteger()
    private val packetsLateDropped = AtomicInteger()
    private val packetsLateDroppedTotal = AtomicInteger()
    /** Stale packets the lag guard discarded. */
    private val packetsDiscardedTotal = AtomicInteger()
    private val lastArrivalNs = AtomicLong()
    private val maxArrivalGapMs = AtomicLong()
    private val frameBytes = if (format.channels >= 2) 4 else 2
    private var totalWrittenFrames = 0L
    private val ambientMedia = AmbientMusicActivityPolicy.acceptsAudio(format.audioType, format.payloadType)
    private var ambientEnvelope = AmbientMusicEnvelope()
    private val ambientBass = AmbientMusicBassAnalyzer(format.sampleRate, pcmChannels)
    private val ambientBands = AmbientMusicBandAnalyzer(format.sampleRate, pcmChannels)
    @Volatile private var ambientRendererToken = 0L
    private var writtenFramesThisWindow = 0L
    private var writeErrorsThisWindow = 0
    private var lastWriteErrorCode: Int? = null
    private var zeroWritesThisWindow = 0
    private var partialWritesThisWindow = 0
    private var lastPlaybackHeadFrames: Long? = null
    private var maxWriteMs = 0L
    private var statsWindowStartNs = 0L
    private var statsLastUnderruns = 0
    private var bytesPerSecond = 0
    private var bufferProgress = AudioBufferProgress(frameBytes)
    private var underrunsAtPlaybackStart = 0
    private var headAtPlaybackStart = 0
    private var droppedAtLastTrim = 0
    private var discardedAtLastTrim = 0
    private var trimMeasuredReportCount = 0
    private var clockTrim: MediaClockTrim? = null
    /** Called when this call's track is routed to the earpiece; the sink moves the call to the loudspeaker. */
    @Volatile var onRoutedToEarpiece: (() -> Unit)? = null
    private var routingListener: AudioRouting.OnRoutingChangedListener? = null
    private var lastPcmWriteNs = 0L
    private var rebufferCount = 0
    private var rebufferPauseReportCount = 0
    private var rebufferRecoverReportCount = 0
    private var queueFullReportCount = 0
    /** Music only, set with the track; see [MediaTrackStall]. */
    @Volatile private var trackStall: MediaTrackStall? = null
    /** Set once, when [trackStall] asks for a new track; writes stop until the worker has built it. */
    @Volatile private var rebuildPending = false
    private var awaitingRebuiltTrack = false
    /**
     * Music only; see [MediaFocusRestart]. It exists before the track, so a gain between "Audio: starting" and the
     * track is kept. The channel is the one createTrack() maps: both depend only on what this renderer was built with.
     */
    private val focusRestart =
        if (!speakerphoneCall && mappedSelection().channel == AudioChannel.MEDIA) MediaFocusRestart() else null
    /** Reads Android's music volume for the report; a property like [callBufferMillis]. */
    var readMusicVolume: () -> MusicVolume? = { null }
    private var musicVolume: MusicVolume? = null
    private var mediaStartReported = false
    private var playbackStartedNs = 0L
    /** The clock of the stall and media-start checks; tests replace it. */
    private var nanoTime: () -> Long = System::nanoTime
    private var diagnosticStage = "starting"
    private var lastDecoderOutputMetadata: String? = null
    private var decoderOutputReports = 0
    private val thread = Thread(::run, "carplay-audio").apply { isDaemon = true }

    fun start() {
        queue.restartSequence()
        newestRtpSampleKnown = false // CarLink: a restarted stream must not keep the old newest RTP time for the lag guard
        if (started) return
        started = true
        if (dropsMusicOnPause()) PhonePausedMusic.listen(onPhonePaused) // CarLink: #97
        thread.start()
    }

    fun submit(rtp: ByteArray, sample: Int) {
        val now = System.nanoTime()
        if (started) {
            packetsReceived.incrementAndGet()
            val previous = lastArrivalNs.getAndSet(now)
            if (previous != 0L) maxArrivalGapMs.accumulateAndGet((now - previous) / 1_000_000L, ::maxOf)
            val ahead = sample - newestRtpSample // CarLink: keeps the newest sample across reordering
            // A jump further back than reordering explains is a new run of the stream.
            if (!newestRtpSampleKnown || ahead > 0 || ahead < -NEWEST_RTP_RESTART_FRAMES) {
                newestRtpSample = sample
                newestRtpSampleKnown = true
            }
            trackStall?.packetArrived(nanoTime(), ::interruptBlockedWrite)
            // Hold short Wi-Fi bursts intact. If compressed audio remains >1.5s behind for
            // another 1.5s, skip only stale undecoded packets to catch up to the live song.
            val removed = mediaLagGuard?.recover(queue, newestRtpSample, AudioPacket::sample, now) ?: 0
            if (removed > 0) {
                packetsDropped.addAndGet(removed)
                packetsDiscardedTotal.addAndGet(removed)
                if (lagRecoveryReports < MAX_REBUFFER_REPORTS) {
                    lagRecoveryReports++
                    report("Audio: stale media packet backlog recovered audioType=${format.audioType} " +
                        "packetsDiscarded=$removed remaining=${queue.size}")
                }
            }
        }
        if (!started) return
        when (queue.insert(AudioPacket(rtp, sample, now).apply { lostBefore = sequenceGap?.lostBefore(rtp) ?: 0 })) { // CarLink: RtpReorderQueue
            RtpReorderQueue.Placement.APPENDED -> Unit
            RtpReorderQueue.Placement.REORDERED -> {
                packetsReordered.incrementAndGet()
                packetsReorderedTotal.incrementAndGet()
            }
            RtpReorderQueue.Placement.LATE -> {
                packetsLateDropped.incrementAndGet()
                packetsLateDroppedTotal.incrementAndGet()
            }
            RtpReorderQueue.Placement.FULL -> {
                packetsDropped.incrementAndGet()
                packetsDroppedTotal.incrementAndGet()
                if (!droppedPacketsLogged) {
                    droppedPacketsLogged = true
                    Log.w(TAG, "audio queue full; dropping newest packets to bound latency")
                    if (queueFullReportCount < MAX_QUEUE_FULL_REPORTS) {
                        queueFullReportCount++
                        report("Audio: queue full audioType=${format.audioType} count=$queueFullReportCount")
                    }
                }
            }
        }
    }

    override fun close() {
        AmbientMusicController.closeRenderer(ambientRendererToken)
        PhonePausedMusic.unlisten(onPhonePaused) // CarLink: #97
        headAtClose = playedAtClose() // CarLink: #97 before the flush below
        titleAtClose = PhonePausedMusic.nowTitle // CarLink: #97 before a skip's title can come (#190 review)
        if (headAtClose != null) queuedAtClose = takeQueued() // CarLink: #97 decoded into the kept music
        running = false
        // Drop packets queued for this track. They belong to the song playing
        // before a skip or pause. Nothing replays them: the worker stops
        // reading once `running` is false, and the next renderer starts from
        // its own queue — clearing here only frees them early.
        queue.clear()
        // Silence the track now, on the calling thread. The worker thread only
        // flushes it in its finally block, after a blocking write returns —
        // on head units whose audio writes wait for room that can be long
        // after the next track has started on a fresh renderer, so the old
        // song is heard over the new one (#1031). pause() + flush() are
        // quick calls; they never wait for the worker thread or for the
        // vendor codec stop that release() may block in.
        stopTrackNow()
        NavigationPlayback.close(navigationPlaybackToken)
        thread.interrupt()
    }

    /**
     * CarLink: #97 the closing thread: a music stream that closes while it plays (Spotify, and the iPhone for Siri
     * and calls, close it just before they report a pause) stops its track here and says how far it played; the
     * worker keeps the rest in [keepMusicOfClosedStream]. Null when there is nothing to keep.
     */
    private fun playedAtClose(): Int? {
        // Only what this thread may read; the worker checks that the track played and kept music did not wait.
        if (!keepsMusic() || PhonePausedMusic.isPaused) return null
        val current = track ?: return null
        return runCatching { current.pause(); current.playbackHeadPosition }.getOrNull()
    }

    private fun takeQueued(): List<AudioPacket> = generateSequence { queue.poll() }.toList()

    /**
     * CarLink: #97 worker: decodes [packets], and what the decoder still holds, into PCM that is kept instead of
     * played ([keepCapture]). Also while the renderer closes: the decoder is released only after this.
     */
    private fun decodeForKeep(packets: List<AudioPacket>): ByteArray {
        val codec = codec
        if (packets.isEmpty() && codec == null) return ByteArray(0)
        val capture = java.io.ByteArrayOutputStream()
        keepCapture = capture
        decodingForKeep = true
        try {
            packets.forEach { runCatching { handle(it) } }
            if (codec != null) {
                // Hardware decoders give their last frames a few ms later.
                val until = System.nanoTime() + KEEP_DRAIN_NS
                while (System.nanoTime() < until) {
                    runCatching { drainCodec(codec) }
                    Thread.yield()
                }
            }
        } finally {
            keepCapture = null
            decodingForKeep = false
        }
        return capture.toByteArray()
    }

    /** CarLink: #97 worker, as it releases the track: keeps what [playedAtClose] found unplayed. */
    private fun keepMusicOfClosedStream() {
        val head = headAtClose ?: return
        headAtClose = null
        if (!playbackStarted || keptWaiting) return
        val tail = writtenTail ?: return
        if (bytesPerSecond <= 0) return
        val unheard = bufferProgress.queuedBytes(head) + cutAtPauseBytes
        val queued = queuedAtClose.also { queuedAtClose = emptyList() }
        val pcm = tail.last(unheard.coerceAtLeast(0L).toInt() / frameBytes * frameBytes) + decodeForKeep(queued)
        if (pcm.isEmpty()) return
        if (!PhonePausedMusic.keepBeforePause(pcm, format.sampleRate, frameBytes, nanoTime(), titleAtClose)) return
        runCatching { report("Audio: music stream closed while playing, kept audioType=${format.audioType} " +
            "keptMs=${pcm.size * 1000L / bytesPerSecond}") }
    }

    /**
     * Pause and discard the track's unplayed audio without taking the renderer
     * monitor or waiting for the worker thread. The worker's finally block
     * still runs release(), which repeats the pause/flush and releases the
     * track; both paths are idempotent.
     */
    private fun stopTrackNow() {
        val current = track ?: return
        runCatching { current.pause() }
        runCatching { current.flush() }
    }

    private fun run() {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) }
        try {
            runCatching { report("Audio: starting api=${Build.VERSION.SDK_INT} " +
                "audioType=${format.audioType} codec=${format.codec} rate=${format.sampleRate} channels=${format.channels} " +
                "mapping=${if (advancedAudioChannelMapping) "automotive" else "mobile"} " +
                "mediaChannel=$mediaChannel navigationChannel=$navigationChannel focus=$audioFocusEnabled") }
            when (format.codec) {
                AudioCodecKind.AAC_LC -> configureCodec(MediaFormat.MIMETYPE_AUDIO_AAC)
                AudioCodecKind.OPUS -> configureCodec(MediaFormat.MIMETYPE_AUDIO_OPUS)
                AudioCodecKind.LPCM -> Unit
            }
            createTrack()
            awaitKeptMusic() // CarLink: #97
            diagnosticStage = "focus"
            requestAudioFocus()
            // Read before playback: these are binder calls, and nothing can run dry yet.
            if (trackStall != null) musicVolume = runCatching { readMusicVolume() }.getOrNull()
            while (running) {
                // Report Settings changes from this worker, never from the UI thread, also between prompts.
                applyNavigationAttenuation()
                applyCallAttenuation()
                diagnosticStage = "packet"
                playKeptMusic() // CarLink: #97 before anything the decoder still holds
                if (waitsForPlay()) continue // CarLink: #97
                queue.poll(AUDIO_POLL_MILLIS, TimeUnit.MILLISECONDS)?.let { playKeptMusic(); if (!heldForPause()) handle(it) } // CarLink: #97
                // Output becomes ready asynchronously, including after the last packet of a burst.
                // Waiting for the next UDP packet can strand decoded sound for hundreds of ms.
                diagnosticStage = "decoder-output"
                codec?.let(::drainCodec)
                dropMusicOnPause() // CarLink: #97
                recoverStalledTrack()
                restartRefusedStart()
                reportMediaStart()
                diagnosticStage = "buffer-maintenance"
                maintainPlaybackBuffer()
                diagnosticStage = "stats"
                logStatsIfDue()
            }
        } catch (_: InterruptedException) {
            // Worker shut down.
        } catch (error: Exception) {
            if (running) {
                Log.e(TAG, "audio renderer worker failed", error)
                reportFailure(error)
            }
        } catch (error: LinkageError) {
            // Record an unsupported platform API without changing the existing crash semantics.
            if (running) reportFailure(error)
            throw error
        } finally {
            runCatching { reportMediaStart(force = true) }
            runCatching { logStatsIfDue(force = true) }
            release()
        }
    }

    private fun configureCodec(mime: String) {
        diagnosticStage = "decoder-format"
        val mediaFormat = MediaFormat().apply {
            setString(MediaFormat.KEY_MIME, mime)
            setInteger(MediaFormat.KEY_SAMPLE_RATE, format.sampleRate)
            setInteger(MediaFormat.KEY_CHANNEL_COUNT, format.channels)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                setInteger(MediaFormat.KEY_IS_ADTS, 1)
                setByteBuffer("csd-0", ByteBuffer.wrap(aacAudioSpecificConfig()))
            } else {
                setByteBuffer("csd-0", ByteBuffer.wrap(opusHead()))
                setByteBuffer("csd-1", ByteBuffer.wrap(opusCodecDelay()))
                setByteBuffer("csd-2", ByteBuffer.wrap(opusSeekPreRoll()))
            }
        }
        if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
            Log.i(
                TAG,
                "audio AAC config rate=${format.sampleRate} channels=${format.channels} " +
                    "csd0=${aacAudioSpecificConfig().toHexString()}",
            )
        }
        codec = try {
            MediaCodecStartup.create(
                create = { diagnosticStage = "decoder-create"; MediaCodec.createDecoderByType(mime) },
                configure = { diagnosticStage = "decoder-configure"; it.configure(mediaFormat, null, null, 0) },
                start = { diagnosticStage = "decoder-start"; it.start() },
                release = { it.release() },
            ).also {
                // A vendor name getter or diagnostic callback must not discard a started codec.
                runCatching {
                    val name = it.name
                    Log.i(TAG, "audio decoder configured mime=$mime name=$name")
                    report("Audio: decoder ready audioType=${format.audioType} codec=${format.codec} name=$name")
                }
            }
        } catch (error: Exception) {
            Log.e(TAG, "audio decoder configuration failed mime=$mime", error)
            reportFailure(error)
            null
        }
    }

    private fun createTrack() {
        diagnosticStage = "track-buffer-size"
        val encoding = AndroidAudioFormat.ENCODING_PCM_16BIT
        val channelMask = if (format.channels >= 2) AndroidAudioFormat.CHANNEL_OUT_STEREO
        else AndroidAudioFormat.CHANNEL_OUT_MONO
        val minBuffer = AudioTrack.getMinBufferSize(format.sampleRate, channelMask, encoding)
        if (minBuffer <= 0) {
            Log.e(TAG, "AudioTrack buffer size unavailable rate=${format.sampleRate} channels=${format.channels}")
            runCatching { report("Audio: track unavailable api=${Build.VERSION.SDK_INT} stage=$diagnosticStage " +
                "audioType=${format.audioType} codec=${format.codec} rate=${format.sampleRate} " +
                "channels=${format.channels} minBufferResult=$minBuffer") }
            return
        }
        val selection = mappedSelection()
        mappedChannel = selection.channel
        val streamOverride = channelOverride(selection.channel)
        actualLegacyStreamType = streamOverride.takeIf { it != 0 }
        var attributes = audioAttributesFor(selection, streamOverride)
        trackAttributes = attributes
        val plan = MediaAudioBuffer.plan(streamChannel() == AudioChannel.MEDIA,
            format.sampleRate, format.channels, minBuffer, mediaBufferMillis, callBufferMillis)
        bytesPerSecond = format.sampleRate * frameBytes
        val built: AudioTrack
        var routeLabel: String
        diagnosticStage = "track-build"
        if (streamOverride == 0) {
            attributes = audioAttributesFor(selection)
            routeLabel = "usage"
            built = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(pcmFormat(encoding, channelMask))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(plan.trackBufferBytes)
                .build()
        } else {
            val streamType = streamOverride
            routeLabel = "streamType=$streamType"
            built = LegacyAudioFallback.build(
                createLegacy = {
                    AudioTrack(streamType, format.sampleRate, channelMask, encoding,
                        plan.trackBufferBytes, AudioTrack.MODE_STREAM)
                },
                isInitialized = { it.state == AudioTrack.STATE_INITIALIZED },
                release = { it.release() },
                createFallback = {
                    diagnosticStage = "track-fallback-build"
                    routeLabel = "streamType=$streamType(fallback=usage)"
                    actualLegacyStreamType = null
                    Log.w(TAG, "streamType=$streamType rejected by this ROM; falling back to usage-based track")
                    attributes = audioAttributesFor(selection)
                    AudioTrack.Builder()
                        .setAudioAttributes(attributes)
                        .setAudioFormat(pcmFormat(encoding, channelMask))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .setBufferSizeInBytes(plan.trackBufferBytes)
                        .build()
                },
            )
        }
        track = built
        if (mappedChannel == AudioChannel.PHONE) {
            val listener = AudioRouting.OnRoutingChangedListener { routing -> checkCallRoute(routing.routedDevice) }
            if (runCatching { built.addOnRoutingChangedListener(listener, Handler(Looper.getMainLooper())) }.isSuccess) {
                routingListener = listener
            }
        }
        applyNavigationAttenuation()
        // A rebuild passes the lamps on itself, once it knows which track stays; see reopenAmbient().
        if (ambientMedia && !rebuildPending) {
            ambientRendererToken = AmbientMusicController.openRenderer(ambientSinkToken, ambientEnvelope) { ambientPlayback(built) }
        }
        diagnosticStage = "track-attributes"
        trackAttributes = audioTrackAttributesForFocus(built, attributes)
        diagnosticStage = "track-capacity"
        val capacityBytes = built.bufferSizeInFrames * frameBytes
        startThresholdBytes = MediaAudioBuffer.startBytesFor(plan.startBytes, capacityBytes, PREBUFFER_WRITE_CHUNK_BYTES)
        if (streamChannel() == AudioChannel.MEDIA && trackStall == null) trackStall = MediaTrackStall()
        // Only music plays long enough for the clocks to drift apart; calls keep their echo reference exact.
        clockTrim = if (streamChannel() == AudioChannel.MEDIA) MediaClockTrim(format.sampleRate, (startThresholdBytes / frameBytes).toLong(),
            measuresTarget = true) else null
        val trackMetadata = runCatching {
            "api=${Build.VERSION.SDK_INT} trackState=${built.state} trackRate=${built.sampleRate} " +
                "usage=${trackAttributes?.usage} contentType=${trackAttributes?.contentType} " +
                "attributesSource=${if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) "track" else "configured"}"
        }.getOrDefault("api=${Build.VERSION.SDK_INT} trackMetadata=unavailable")
        report("Audio: ready audioType=${format.audioType} codec=${format.codec} " +
            "rate=${format.sampleRate} channels=${format.channels} " +
            "route=$routeLabel " +
            "bufferMs=${capacityBytes * 1000L / bytesPerSecond} startMs=${startThresholdBytes * 1000L / bytesPerSecond} " +
            trackMetadata)
        Log.i(
            TAG,
            "audio track prepared type=${format.payloadType} audioType=${format.audioType} " +
                "codec=${format.codec} " +
                "rate=${format.sampleRate} channels=${format.channels} " +
                "route=$routeLabel " +
                "buffer=${capacityBytes * 1000L / bytesPerSecond}ms start=${startThresholdBytes * 1000L / bytesPerSecond}",
        )
        Log.i(
            TAG,
            "audio route type=${format.payloadType} audioType=${format.audioType} " +
                "mode=${if (advancedAudioChannelMapping) AudioChannelMappingMode.AUTOMOTIVE_BUS else AudioChannelMappingMode.MOBILE_COMPATIBLE} " +
                "channel=${selection.channel} usage=${usageFor(selection.channel)} " +
                "contentType=${contentTypeFor(selection.contentType)} " +
                "streamOverride=$streamOverride " +
                "focus=${if (audioFocusEnabled) "on" else "off"}",
        )
    }

    private fun ambientPlayback(track: AudioTrack): Pair<Int, Boolean> =
        track.playbackHeadPosition to (running && track.playState == AudioTrack.PLAYSTATE_PLAYING)

    /** 0 uses usage-based routing; 1–20 attempt legacy stream types supported by the head unit. */
    private fun channelOverride(channel: AudioChannel): Int = when (channel) {
        AudioChannel.MEDIA -> mediaChannel
        AudioChannel.NAVIGATION -> navigationChannel
        else -> 0
    }.takeIf { it != 0 } ?: HostAudio.legacyStreamTypes[channel.name] ?: 0 // CarLink: HostAudio.legacyStreamTypes

    fun setNavigationAttenuationDb(db: Int) {
        // The Settings callback must never wait for release(), which may be blocked in
        // vendor MediaCodec.stop()/release() while holding the renderer monitor.
        navigationAttenuationDb = NavigationAudioGain.clamp(db)
    }

    /**
     * Worker-thread only. The guidance is scaled in [attenuateNavigation] as it is written, not with
     * AudioTrack.setVolume: on a BYD DiLink 3.0 the track accepted every setVolume and the guidance on
     * stream 14 stayed as loud (#719). Each change is reported once, when it reaches this stream.
     */
    private fun applyNavigationAttenuation() {
        if (mappedChannel != AudioChannel.NAVIGATION) return
        val requestedDb = navigationAttenuationDb
        // Leave default playback exactly as it was before this setting existed.
        if (requestedDb == 0 && appliedNavigationAttenuationDb == null) return
        if (appliedNavigationAttenuationDb == requestedDb) return
        appliedNavigationAttenuationDb = requestedDb
        runCatching { report("Audio: navigation attenuation=" + requestedDb + "dB applied=true") }
    }

    /** Lowers navigation guidance in the PCM itself; other channels and 0 dB pass through untouched. */
    private fun attenuateNavigation(data: ByteArray, offset: Int, length: Int) {
        if (mappedChannel != AudioChannel.NAVIGATION) return
        NavigationAudioGain.scalePcm16(data, offset, length, navigationAttenuationDb)
    }

    fun setCallAttenuationDb(db: Int) {
        callAttenuationDb = NavigationAudioGain.clamp(db)
    }

    /** Worker-thread only. Reports each call level change once, when it reaches this call. */
    private fun applyCallAttenuation() {
        if (format.audioType != "telephony") return
        val requestedDb = callAttenuationDb
        if (requestedDb == 0 && appliedCallAttenuationDb == null) return
        if (appliedCallAttenuationDb == requestedDb) return
        appliedCallAttenuationDb = requestedDb
        runCatching { report("Audio: call attenuation=" + requestedDb + "dB channel=" + mappedChannel + " applied=true") }
    }

    /** Lowers a call in the PCM itself, whichever output it plays on; other streams and 0 dB pass through untouched. */
    private fun attenuateCall(data: ByteArray, offset: Int, length: Int) {
        if (format.audioType != "telephony") return
        NavigationAudioGain.scalePcm16(data, offset, length, callAttenuationDb)
    }

    private fun audioAttributesFor(
        selection: AudioChannelSelection,
        streamOverride: Int,
    ): AudioAttributes = LegacyAudioFallback.attributes(streamOverride) ?: audioAttributesFor(selection)

    private fun mappedSelection(): AudioChannelSelection {
        val mode = if (advancedAudioChannelMapping) {
            AudioChannelMappingMode.AUTOMOTIVE_BUS
        } else {
            AudioChannelMappingMode.MOBILE_COMPATIBLE
        }
        val selection = AudioChannelMapper.map(
            audioType = format.audioType,
            payloadType = format.payloadType,
            mode = mode,
        )
        levelChannel = selection.channel.name // CarLink: the level follows the stream's own kind
        return if (speakerphoneCall) AudioChannelMapper.playCallOnSpeaker(selection) else selection
    }

    /**
     * What the stream is, where [mappedChannel] is where it plays: a call on the media output still takes focus,
     * buffers and keeps its clock like a call, so the coordinator never mutes it and the echo reference stays exact.
     */
    private fun streamChannel(): AudioChannel? = if (speakerphoneCall) AudioChannel.PHONE else mappedChannel

    private fun audioAttributesFor(selection: AudioChannelSelection): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(usageFor(selection.channel))
            .setContentType(contentTypeFor(selection.contentType))
            .build()

    /**
     * Shares a sink-level focus request across all active non-navigation renderers.
     * Navigation guidance takes no focus here: it overlays media without ducking it. The opt-in
     * [NavigationPromptFocus] requests focus for each prompt, between duckAudio and unduckAudio.
     */
    private fun requestAudioFocus() {
        val channel = streamChannel() ?: return
        val attributes = trackAttributes ?: return
        if (channel == AudioChannel.NAVIGATION) {
            Log.i(TAG, "audio focus skipped channel=NAVIGATION; overlays without ducking")
            return
        }
        track?.let { audioFocusCoordinator.acquire(it, channel, attributes) }
    }

    private fun abandonAudioFocus() {
        track?.let(audioFocusCoordinator::release)
    }

    private fun pcmFormat(encoding: Int, channelMask: Int) = AndroidAudioFormat.Builder()
        .setSampleRate(format.sampleRate)
        .setChannelMask(channelMask)
        .setEncoding(encoding)
        .build()

    private fun streamType(): Int {
        val mode = if (advancedAudioChannelMapping) {
            AudioChannelMappingMode.AUTOMOTIVE_BUS
        } else {
            AudioChannelMappingMode.MOBILE_COMPATIBLE
        }
        return AudioChannelMapper.map(
            audioType = format.audioType,
            payloadType = format.payloadType,
            mode = mode,
            navigationStreamType = navigationStreamType,
        ).streamType
    }

    private fun aacAudioSpecificConfig(): ByteArray {
        val frequencyIndex = MediaCodecSupport.aacFrequencyIndex(format.sampleRate)
        val value = (AAC_OBJECT_TYPE_LC shl 11) or
            (frequencyIndex shl 7) or
            (format.channels.coerceIn(1, 7) shl 3)
        return byteArrayOf((value ushr 8).toByte(), value.toByte())
    }

    private fun usageFor(channel: AudioChannel): Int = when (channel) {
        AudioChannel.MEDIA -> AudioAttributes.USAGE_MEDIA
        AudioChannel.PHONE -> AudioAttributes.USAGE_VOICE_COMMUNICATION
        // Android 7.x has no assistant usage and would record the track as an unknown usage.
        AudioChannel.ASSISTANT -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            AudioAttributes.USAGE_ASSISTANT
        } else {
            AudioAttributes.USAGE_MEDIA
        }
        AudioChannel.NAVIGATION -> AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
    }

    private fun contentTypeFor(contentType: AudioContentType): Int = when (contentType) {
        AudioContentType.MUSIC -> AudioAttributes.CONTENT_TYPE_MUSIC
        AudioContentType.SPEECH -> AudioAttributes.CONTENT_TYPE_SPEECH
    }

    /** Minimal OpusHead CSD for the mono 48 kHz stream CarPlay negotiates. */
    private fun opusHead(): ByteArray {
        val head = ByteArray(19)
        "OpusHead".toByteArray(Charsets.US_ASCII).copyInto(head, 0)
        head[8] = 1
        head[9] = format.channels.toByte()
        head[10] = 0x38
        head[11] = 0x01
        head[12] = format.sampleRate.toByte()
        head[13] = (format.sampleRate ushr 8).toByte()
        head[14] = (format.sampleRate ushr 16).toByte()
        head[15] = (format.sampleRate ushr 24).toByte()
        return head
    }

    private fun opusCodecDelay(): ByteArray =
        java.nio.ByteBuffer.allocate(8)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putLong(OPUS_CODEC_DELAY_NANOS)
            .array()

    private fun opusSeekPreRoll(): ByteArray =
        java.nio.ByteBuffer.allocate(8)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putLong(OPUS_SEEK_PRE_ROLL_NANOS)
            .array()

    private fun handle(packet: AudioPacket) {
        if (queue.isEmpty()) {
            droppedPacketsLogged = false
        }
        val rtp = packet.rtp
        val timestampUs = sampleTimestampUs(packet.sample)
        if (packet.lostBefore > 0 && format.codec != AudioCodecKind.LPCM) lostMusicFill?.lossBefore(timestampUs, packet.lostBefore)
        when (format.codec) {
            AudioCodecKind.LPCM -> writePcm(byteSwapS16(rtp.copyOfRange(12, rtp.size)))
            AudioCodecKind.AAC_LC -> {
                val accessUnit = rtp.copyOfRange(12, rtp.size)
                if (accessUnit.isNotEmpty()) {
                    val frame =
                        MediaCodecSupport.adtsFrame(accessUnit, format.sampleRate, format.channels)
                    if (frame.isEmpty()) {
                        oversizeAacPackets++
                        if (!firstOversizeAacLogged) {
                            firstOversizeAacLogged = true
                            Log.i(
                                TAG,
                                "audio AAC skipping oversize access unit bytes=${accessUnit.size}",
                            )
                        }
                        return
                    }
                    if (!firstAacPayloadLogged) {
                        firstAacPayloadLogged = true
                        Log.i(
                            TAG,
                            "audio AAC access unit bytes=${accessUnit.size}",
                        )
                    }
                    feedCodec(frame, timestampUs)
                }
            }
            AudioCodecKind.OPUS -> {
                val accessUnit = rtp.copyOfRange(12, rtp.size)
                if (accessUnit.size < MIN_OPUS_PACKET_BYTES) {
                    shortOpusPackets++
                    if (!firstOpusShortPacketLogged) {
                        firstOpusShortPacketLogged = true
                        Log.i(
                            TAG,
                            "audio Opus skipping short packet bytes=${accessUnit.size}",
                        )
                    }
                    return
                }
                feedCodec(accessUnit, timestampUs)
            }
        }
    }

    private fun sampleTimestampUs(sample: Int): Long =
        (sample.toLong() and 0xffff_ffffL) * 1_000_000L / format.sampleRate

    private fun feedCodec(payload: ByteArray, presentationTimeUs: Long) {
        val codec = codec ?: run { decoderUnavailablePackets++; return }
        diagnosticStage = "decoder-input"
        // While a blocking track write holds this thread, decoded output fills up and the decoder
        // stops taking input. Dropping the packet after one 10 ms wait cut ~21 ms of music every
        // 10-20 s on DiLink 3.0 (#381); drain the output and wait again instead. One drain and
        // retry is enough for that, and the pump always makes it. Waiting the video's 500 ms
        // for every packet let a slowed decoder fall ever further behind instead: with the
        // CarPlay screen in the background, the queue grew to 190 packets and the track
        // underran every few seconds (#649).
        val index = DecoderInputPump.acquire(
            running = { running || decodingForKeep }, drain = { drainCodec(codec) }, // CarLink: #97 decodingForKeep
            dequeue = { codec.dequeueInputBuffer(INPUT_TIMEOUT_US) },
            timeoutNs = AUDIO_INPUT_WAIT_NS,
        )
        if (index < 0) {
            inputDropped++
            if (inputDropped == 1) {
                Log.w(
                    TAG,
                    "audio decoder input unavailable codec=${format.codec} " +
                        "queued=$inputQueued dropped=$inputDropped",
                )
            }
            return
        }
        val input = codec.getInputBuffer(index) ?: return
        input.clear()
        if (payload.size <= input.remaining()) {
            input.put(payload)
            codec.queueInputBuffer(index, 0, payload.size, presentationTimeUs, 0)
            inputQueued++
            if (!firstInputQueuedLogged) {
                firstInputQueuedLogged = true
                Log.i(
                    TAG,
                    "audio decoder first input codec=${format.codec} bytes=${payload.size}",
                )
            }
        } else {
            codec.queueInputBuffer(index, 0, 0, 0, 0)
            inputDropped++
        }
        drainCodec(codec)
    }

    private fun drainCodec(codec: MediaCodec) {
        diagnosticStage = "decoder-output"
        val info = MediaCodec.BufferInfo()
        while (running || decodingForKeep) { // CarLink: #97 decodingForKeep
            diagnosticStage = "decoder-output"
            val index = codec.dequeueOutputBuffer(info, 0)
            when {
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> return
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    // Vendor metadata inspection must not interrupt otherwise working playback.
                    if (decoderOutputReports < 4) runCatching {
                        val outputFormat = codec.outputFormat
                        val metadata = "rate=${outputFormat.intOrNull(MediaFormat.KEY_SAMPLE_RATE)} " +
                            "channels=${outputFormat.intOrNull(MediaFormat.KEY_CHANNEL_COUNT)} " +
                            "pcmEncoding=${outputFormat.intOrNull(MediaFormat.KEY_PCM_ENCODING)}"
                        if (metadata != lastDecoderOutputMetadata) {
                            lastDecoderOutputMetadata = metadata
                            decoderOutputReports++
                            report("Audio: decoded format audioType=${format.audioType} codec=${format.codec} $metadata")
                        }
                    }
                }
                index >= 0 -> {
                    val size = info.size
                    if (size > 0) {
                        outputBuffers++
                        if (outputBuffers == 1 || outputBuffers % DECODED_BUFFER_LOG_INTERVAL == 0) {
                            Log.i(
                                TAG,
                                "audio decoder output codec=${format.codec} " +
                                    "buffers=$outputBuffers bytes=$size " +
                                    "queued=$inputQueued dropped=$inputDropped",
                            )
                        }
                    }
                    var copied = false
                    try {
                        if (size > 0) {
                            val output = codec.getOutputBuffer(index)
                            if (output != null) {
                                if (size > pcm.size) pcm = ByteArray(size)
                                output.position(info.offset)
                                output.limit(info.offset + size)
                                output.get(pcm, 0, size)
                                copied = true
                            }
                        }
                    } finally {
                        codec.releaseOutputBuffer(index, false)
                    }
                    if (copied) {
                        val fill = lostMusicFill?.silenceBefore(info.presentationTimeUs, size / frameBytes, fillLimitFrames()) ?: 0
                        if (fill > 0) writeSilence(fill)
                        writePcm(pcm, 0, size)
                        if (lostMusicFill != null) underrunsAfterLastWrite = track?.underrunCount ?: 0
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                else -> return
            }
        }
    }

    /** The start level while the track still plays what it held before this buffer's hole, else 0. */
    private fun fillLimitFrames(): Int {
        val track = track ?: return 0
        if (!playbackStarted || track.underrunCount != underrunsAfterLastWrite) return 0
        return startThresholdBytes / frameBytes
    }

    private fun writeSilence(frames: Int) {
        val bytes = frames * frameBytes
        if (silence.size < bytes) silence = ByteArray(bytes) else silence.fill(0, 0, bytes)
        if (lostFramesFilled == 0L) Log.i(TAG, "audio first lost music filled frames=$frames")
        lostFramesFilled += frames
        writePcm(silence, 0, bytes)
    }

    private fun writePcm(data: ByteArray, offset: Int = 0, length: Int = data.size) {
        keepCapture?.let { it.write(data, offset, length); return } // CarLink: #97 decoding what a pause keeps
        val track = track ?: return
        // What is left of the stalled track's music; the rebuilt track starts with what comes next.
        if (rebuildPending) return
        if (pauseDropPending) { // CarLink: #97 decoded before the drop: it is kept with the track's music
            keepCut(data, offset, length)
            return
        }
        // CarLink: #97 what the decoder still held after a pause drop; started late, it was heard as a blip.
        if (pauseHoldSinceNs != 0L && PhonePausedMusic.isPaused) return
        // CarLink: #97 kept music waits for the play report and its position: what comes meanwhile is held, to
        // play after it (the play report can come just after the music, tablet test 2026-12-23).
        // Also once the play report came: until playKeptMusic writes it, nothing may play first (#190 review).
        if (keptWaiting) {
            holdWhileKeptWaits(data, offset, length)
            return
        }
        // CarLink: #97 after a call the iPhone started the stream with silence: right after the kept music that
        // was heard as a gap (#190, ADB tablet test). Digital silence, at most LEAD_SILENCE_MAX_MS of it; then what
        // is too quiet to hear, at most LEAD_QUIET_MAX_MS (Spotify fades in, tablet test 2026-12-26).
        if (leadSilenceLeftBytes > 0 || leadQuietLeftBytes > 0) {
            val silent = PcmTail.silentLead(data, offset, length, frameBytes, leadSilenceLeftBytes)
            leadSilenceSkippedBytes += silent
            leadSilenceLeftBytes -= silent
            var skip = silent
            if (silent < length) {
                leadSilenceLeftBytes = 0 // no longer digital silence: from here only the quiet's own limit counts
                val quiet = PcmTail.silentLead(data, offset + silent, length - silent, frameBytes, leadQuietLeftBytes,
                    KeptSilence.QUIET_PEAK - 1)
                leadQuietSkippedBytes += quiet
                leadQuietLeftBytes -= quiet
                skip += quiet
            }
            startLevelsOf(data, offset, skip)
            if (skip == length && (leadSilenceLeftBytes > 0 || leadQuietLeftBytes > 0)) return
            leadSilenceLeftBytes = 0
            leadQuietLeftBytes = 0
            if (leadSilenceSkippedBytes + leadQuietSkippedBytes > 0) runCatching { report("Audio: silence after the kept music skipped " +
                "audioType=${format.audioType} skippedMs=${leadSilenceSkippedBytes * 1000L / bytesPerSecond.coerceAtLeast(1)} " +
                "quietMs=${leadQuietSkippedBytes * 1000L / bytesPerSecond.coerceAtLeast(1)}") }
            if (skip == length) return
            return writePcm(data, offset + skip, length - skip)
        }
        startLevelsOf(data, offset, length) // CarLink: #97 log only; silence skipped above is counted there
        // CarLink: #97 the music before the level and attenuation below: what a pause keeps is played through
        // here again, and gets them once (#190 review).
        val raw = if (writtenTail != null || keepsMusic()) rawCopy(data, offset, length) else null
        diagnosticStage = "track-write"
        if (!firstPcmLogged && length > 0) {
            firstPcmLogged = true
            Log.i(
                TAG,
                "audio first PCM type=${format.payloadType} bytes=$length",
            )
        }
        voiceFilter?.process(data, offset, length)
        applyNavigationAttenuation()
        attenuateNavigation(data, offset, length)
        applyCallAttenuation()
        attenuateCall(data, offset, length)
        HostAudio.playbackPcm?.invoke(levelChannel, data, offset, length) // CarLink
        if (!fadeApplied) {
            applyFadeIn(data, offset, length)
            fadeApplied = true
        }
        var written = 0
        while (written < length && running && !rebuildPending && !pauseDropPending) { // CarLink: #97 pauseDropPending
            val writeLength = if (playbackStarted) {
                length - written
            } else {
                minOf(length - written, PREBUFFER_WRITE_CHUNK_BYTES)
            }
            val writeStarted = System.nanoTime()
            val stallWatch = trackStall?.takeIf { playbackStarted }
            val stallStartNs = if (stallWatch != null) nanoTime() else 0L
            stallWatch?.writeStarted()
            diagnosticStage = "track-write"
            val count = try {
                track.write(data, offset + written, writeLength, AudioTrack.WRITE_BLOCKING)
            } finally {
                stallWatch?.writeEnded()
            }
            maxWriteMs = maxOf(maxWriteMs, (System.nanoTime() - writeStarted) / 1_000_000L)
            if (count < 0) {
                writeErrorsThisWindow++
                lastWriteErrorCode = count
                break
            }
            if (count == 0) {
                zeroWritesThisWindow++
                if (playbackStarted) focusRestart?.refused()
                stallWatch?.let { noteRefusedWrite(it, track, stallStartNs) }
                break
            }
            trackStall?.clear()
            if (count < writeLength) partialWritesThisWindow++
            val framesWritten = count / frameBytes
            if (ambientMedia && AmbientMusicController.wantsPcm(ambientRendererToken)) {
                ambientEnvelope.append(totalWrittenFrames, framesWritten.toLong(),
                    AmbientMusicEnvelope.pcmRms(data, offset + written, count),
                    ambientBass.rms(data, offset + written, count),
                    if (AmbientMusicController.wantsBands(ambientRendererToken)) ambientBands.analyze(data, offset + written, count) else null)
            }
            if (raw != null) tailFor()?.append(raw, written, count) // CarLink: #97
            written += count
            totalWrittenFrames += framesWritten
            writtenFramesThisWindow += framesWritten
            bufferProgress.written(count)
            lastPcmWriteNs = System.nanoTime()
            if (playbackStarted) reportNavigationPlayback(track)
            if (playbackStarted) trimClock(track)
            if (!playbackStarted) {
                prebufferBytes += count
                if (prebufferBytes >= startThresholdBytes) {
                    startPlayback(track)
                    Log.i(TAG, "audio playback started type=${format.payloadType}")
                }
            }
            echoReference?.let { reference ->
                val pending = if (playbackStarted) {
                    totalWrittenFrames - (track.playbackHeadPosition.toLong() and 0xffffffffL)
                } else {
                    null
                }
                reference.append(data, offset + written - count, count, pcmChannels, pending, System.nanoTime())
            }
        }
        if (pauseDropPending && written < length && raw != null) keepCut(raw, written, length - written) // CarLink: #97
    }

    private fun startPlayback(track: AudioTrack) {
        if (pauseDropPending) return // CarLink: #97 the worker drops the music first
        diagnosticStage = "track-play"
        underrunsAtPlaybackStart = track.underrunCount
        headAtPlaybackStart = track.playbackHeadPosition
        clockTrim?.measureAgain()
        track.play()
        focusRestart?.played()
        playbackStarted = true
        trackStall?.clear()
        if (playbackStartedNs == 0L) playbackStartedNs = nanoTime()
        reportNavigationPlayback(track)
        if (rebufferCount > 0 && rebufferRecoverReportCount < MAX_REBUFFER_REPORTS) {
            rebufferRecoverReportCount++
            report("Audio: rebuffer recovered audioType=${format.audioType} rebufferCount=$rebufferCount")
        }
    }

    /** Worker: the playing track took nothing. Says so once the car has taken nothing for long enough. */
    private fun noteRefusedWrite(watch: MediaTrackStall, track: AudioTrack, startedNs: Long) {
        // A track that close() or the rebuffer paused refuses writes on purpose.
        if (!running || rebuildPending || track.playState != AudioTrack.PLAYSTATE_PLAYING) {
            watch.clear()
            return
        }
        reportStall(watch.refused(startedNs, nanoTime(), track.playbackHeadPosition) ?: return)
    }

    /** Network thread, while the worker's write is blocked: only a pause makes that write return. */
    private fun interruptBlockedWrite(stall: MediaTrackStall.Stall) {
        if (!running) return
        reportStall(stall)
        // As in close(): quick calls that never wait for the worker.
        if (stall.rebuild) runCatching { track?.pause() }
    }

    private fun reportStall(stall: MediaTrackStall.Stall) {
        if (stall.rebuild) rebuildPending = true
        val line = MediaAudioLines.notConsuming(stall.headFrames, stall.stalledNs, stall.zeroWrites, queue.size, stall.rebuild)
        Log.w(TAG, line)
        runCatching { report(line) }
    }

    /** Worker: replaces a track the car takes nothing from, once per stream, and reports whether that helped. */
    private fun recoverStalledTrack() {
        if (rebuildPending) {
            if (running) rebuildTrack()
            rebuildPending = false
        } else if (awaitingRebuiltTrack && playbackStarted) {
            val head = (track?.playbackHeadPosition ?: 0).toLong() and 0xffff_ffffL
            if (head == 0L) return
            awaitingRebuiltTrack = false
            runCatching { report(MediaAudioLines.consumingAgain(head)) }
        }
    }

    /** Any thread: DiPlay's music focus changed. */
    fun onMediaFocusChanged(change: Int) {
        focusRestart?.focusChanged(change)
    }

    /**
     * Worker: once DiPlay has music focus back, starts a track again whose start the car refused, and again a little
     * later while the car still refuses it. Only play() again: the track keeps what it holds, and [trackStall] keeps
     * its evidence and rebuild.
     */
    private fun restartRefusedStart() {
        val restart = focusRestart ?: return
        val track = track ?: return
        if (!running || rebuildPending) return
        val due = restart.due(nanoTime()) {
            (playbackStarted && track.playState == AudioTrack.PLAYSTATE_PLAYING) to track.playbackHeadPosition
        } ?: return
        diagnosticStage = "track-restart"
        underrunsAtPlaybackStart = track.underrunCount
        clockTrim?.measureAgain()
        // A track that cannot be told to play was not started again, so the report does not say it was.
        if (runCatching { track.play() }.isFailure) return
        restart.played()
        val line = MediaAudioLines.startNotAccepted(due.zeroWrites, due.number)
        Log.w(TAG, line)
        runCatching { report(line) }
    }

    /**
     * CarLink: #97 the iPhone paused its music: a buffer longer than [MediaAudioBuffer.MOST_STABLE_MILLIS] drops
     * the music it still holds, so it stops now and not seconds later. Like [rebuildTrack] on the same track.
     */
    private fun dropMusicOnPause() {
        // CarLink: #97 closed: keepMusicOfClosedStream keeps its music; the flushed head would read as a wrap.
        if (headAtClose != null) return
        val pauses = PhonePausedMusic.pauses
        val stopped = pauseDropPending
        val track = track
        if (pauses == pausesSeen) {
            // The report's thread stopped the track after this pause was already dropped (a race): only undo
            // the stop, so a pause is dropped once (#180 review).
            if (stopped) {
                pauseDropPending = false
                if (playbackStarted) runCatching { track?.play() }
                writeCut() // CarLink: #97
            }
            return
        }
        pausesSeen = pauses
        startLevelsPcm = null // CarLink: #97 log only: never two plays in one line
        leadSilenceLeftBytes = 0 // CarLink: #97 what was left to skip belonged to the last play
        leadQuietLeftBytes = 0
        pauseDropPending = false
        if (!dropsMusicOnPause() || track == null) return
        // Playing again before the worker got here: the stopped track keeps its music and plays on (#180 review).
        if (!PhonePausedMusic.isPaused) {
            if (stopped && playbackStarted) runCatching { track.play() }
            writeCut() // CarLink: #97 the music the stop cut off plays on, before what follows
            return
        }
        val droppedMs = if (bytesPerSecond > 0) bufferProgress.queuedBytes(track.playbackHeadPosition) * 1000L / bytesPerSecond else 0L
        val droppedPackets = queue.size
        diagnosticStage = "pause-drop"
        runCatching { track.pause() } // before the kept music is decoded, so it is not heard meanwhile (#190 review)
        val keptMs = keepUnheardMusic(track) // CarLink: #97
        queue.clear()
        runCatching { track.flush() }
        // A flushed track counts its frames from zero.
        playbackStarted = false
        prebufferBytes = 0
        totalWrittenFrames = 0L
        bufferProgress = AudioBufferProgress(frameBytes)
        lastPlaybackHeadFrames = null
        fadeApplied = false
        trackStall?.clear()
        reopenAmbient(track) // the flushed track counts from zero: the lamps follow it with an empty envelope
        pauseHoldSinceNs = nanoTime().coerceAtLeast(1L)
        pauseHeldPackets = 0
        runCatching { report("Audio: phone paused, music buffer dropped audioType=${format.audioType} droppedMs=$droppedMs droppedPackets=$droppedPackets keptMs=$keptMs") }
    }

    /** CarLink: #97 the tail of written music, made once the format's rate is known. */
    private fun tailFor(): PcmTail? {
        if (writtenTail == null && bytesPerSecond > 0 && keepsMusic()) writtenTail = PcmTail(bytesPerSecond * KEPT_TAIL_SECONDS / frameBytes * frameBytes)
        return writtenTail
    }

    /** CarLink: #97 no drop after all: the music the stop cut off goes to the track after all. */
    private fun writeCut() {
        val cut = cutAtPauseBytes
        cutAtPauseBytes = 0
        val tail = writtenTail ?: return
        if (cut <= 0) return
        val pcm = tail.last(cut)
        tail.dropLast(cut) // written again just below
        writePcm(pcm)
    }

    private fun keepCut(data: ByteArray, offset: Int, length: Int) {
        val tail = tailFor() ?: return
        tail.append(data, offset, length)
        cutAtPauseBytes += length
    }

    /**
     * CarLink: #97 worker, at a pause drop, before the flush: what the track holds and has not played, and what
     * the pause cut off before it got there, is kept to play first when the iPhone plays on from here. The music
     * the iPhone still sends after the report is not: apps step back a little on resume, and kept as well it
     * would make the buffer longer with every pause. Returns what was kept, in ms.
     */
    private fun keepUnheardMusic(track: AudioTrack): Long {
        val tail = writtenTail
        val cut = cutAtPauseBytes
        cutAtPauseBytes = 0
        if (tail == null || bytesPerSecond <= 0) return 0L
        val unheard = bufferProgress.queuedBytes(track.playbackHeadPosition) + cut
        // Paused again while kept music still waited: what came after the play was held, not played (#190 review).
        val held = if (keptWaiting) heldWhileWaiting.toByteArray().also { heldWhileWaiting.reset() } else ByteArray(0)
        // What arrived before the pause but was not decoded yet follows it (#190: about 1 s with Spotify).
        val pcm = held + tail.last(unheard.coerceAtLeast(0L).toInt() / frameBytes * frameBytes) + decodeForKeep(takeQueued())
        tail.clear()
        if (pcm.isEmpty()) return 0L
        PhonePausedMusic.keep(PhonePausedMusic.Kept(pcm, format.sampleRate, frameBytes, PhonePausedMusic.pauses, nanoTime()))
        startKeptWait()
        return pcm.size * 1000L / bytesPerSecond
    }

    /**
     * CarLink: #97 worker, before a new stream takes packets: the iPhone closes a stream a few seconds into a
     * pause and opens a new one when it plays again, so the music kept at that pause waits here for the play
     * report, for at most [KEPT_PLAY_WAIT_NS]; the packets wait in the queue meanwhile.
     */
    private fun awaitKeptMusic() {
        if (!keepsMusic()) return
        val kept = PhonePausedMusic.keptFor(format.sampleRate, frameBytes, nanoTime()) ?: return
        startKeptWait()
        keptWaitUntilNs = nanoTime() + KEPT_PLAY_WAIT_NS
        // While it waits, the stream's music queues up: not a stale backlog (#190, ADB tablet test). The longest
        // the kept music and the waits can delay it, until playKeptMusic or endKeptWait knows.
        keptWaitStartNs = nanoTime()
        mediaLagGuard?.allowanceNs = durationNs(kept.pcm.size) + KEPT_PLAY_WAIT_NS + KEPT_POSITION_WAIT_NS
    }

    /** The last [FADE_OUT_MS] of [pcm] fade out: kept music cut at [KEPT_EXTRA_DELAY_SECONDS] ends without a click. */
    private fun fadeOutEnd(pcm: ByteArray) {
        val samples = minOf(pcm.size / 2, format.sampleRate * (frameBytes / 2) * FADE_OUT_MS / 1000)
        val start = pcm.size - samples * 2
        for (n in 0 until samples) {
            val i = start + n * 2
            val v = ((pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8)).toShort().toInt()
            val scaled = v * (samples - n) / samples
            pcm[i] = scaled.toByte()
            pcm[i + 1] = (scaled shr 8).toByte()
        }
    }

    /** How long a new stream's packets queued while it waited for the play report. */
    private fun queuedWhileWaitingNs() = if (keptWaitStartNs == 0L) 0L else nanoTime() - keptWaitStartNs

    private fun durationNs(bytes: Int) = bytes * 1_000_000_000L / bytesPerSecond.coerceAtLeast(1)

    private fun startKeptWait() {
        keptWaiting = true
        keptWaitStartNs = 0L // a paused stream drops what comes while it waits; awaitKeptMusic sets it
        waitingPeak = 0
        waitingSoundBytes = 0L
        waitingSoundSinceNs = 0L
        positionWaitSinceNs = 0L
        heldWhileWaiting.reset()
    }

    private fun rawCopy(data: ByteArray, offset: Int, length: Int): ByteArray {
        if (rawScratch.size < length) rawScratch = ByteArray(length)
        System.arraycopy(data, offset, rawScratch, 0, length)
        return rawScratch
    }

    /**
     * CarLink: #97 worker: PCM that came while the kept music waits. Silence before any sound, while paused, is
     * dropped; from the first sound on everything is held, gaps too, for at most [KEPT_SOUND_WITHOUT_PLAY_NS]
     * from that first sound, which silence does not reset. Then the play report (or its position) is taken as
     * lost: the held sound plays, the kept music does not (#190 review).
     */
    private fun holdWhileKeptWaits(data: ByteArray, offset: Int, length: Int) {
        val peak = PcmTail.peak(data, offset, length)
        waitingPeak = maxOf(waitingPeak, peak)
        if (heldWhileWaiting.size() == 0 && peak <= PcmTail.SILENT_PEAK && PhonePausedMusic.isPaused) return
        if (waitingSoundSinceNs == 0L) waitingSoundSinceNs = nanoTime().coerceAtLeast(1L)
        heldWhileWaiting.write(data, offset, length)
        waitingSoundBytes += length
        val full = heldWhileWaiting.size() >= bytesPerSecond.coerceAtLeast(1) * HELD_MAX_SECONDS
        if (!full && nanoTime() - waitingSoundSinceNs < KEPT_SOUND_WITHOUT_PLAY_NS) return
        endKeptWait(if (PhonePausedMusic.isPaused) "sound-without-play" else "no-position")
    }

    /** CarLink: #97 the wait ends without the kept music: what was held meanwhile plays now. */
    private fun endKeptWait(reason: String) {
        mediaLagGuard?.allowanceNs = queuedWhileWaitingNs()
        forgetKeptMusic(reason)
        writeHeld()
    }

    private fun writeHeld() {
        if (heldWhileWaiting.size() == 0) return
        val pcm = heldWhileWaiting.toByteArray()
        heldWhileWaiting.reset()
        writePcm(pcm)
    }

    /** What came while waiting, for the log. */
    private fun waitedFor() = "waitedPeak=$waitingPeak waitedSoundMs=${waitingSoundBytes * 1000L / bytesPerSecond.coerceAtLeast(1)}"

    private fun waitsForPlay(): Boolean {
        if (keptWaitUntilNs == 0L) return false
        val waiting = PhonePausedMusic.isPaused || !PhonePausedMusic.resumeKnown
        if (waiting && nanoTime() < keptWaitUntilNs) {
            Thread.sleep(AUDIO_POLL_MILLIS)
            return true
        }
        keptWaitUntilNs = 0L
        // An app that sends no NowPlaying plays at once, not after another wait (#190 review).
        if (waiting && keptWaiting) endKeptWait(if (PhonePausedMusic.isPaused) "no-play-report" else "no-position")
        return false
    }

    /**
     * CarLink: #97 worker: the iPhone plays again. If it plays on from where it paused, the music kept at the
     * pause goes into the track first, so what was not heard before the pause is heard now.
     */
    private fun playKeptMusic() {
        if (!keptWaiting || PhonePausedMusic.isPaused) return
        if (!PhonePausedMusic.resumeKnown) {
            // Playing, but its position has not come yet: an update may carry it next (#190 review).
            if (positionWaitSinceNs == 0L) positionWaitSinceNs = nanoTime().coerceAtLeast(1L)
            if (nanoTime() - positionWaitSinceNs < KEPT_POSITION_WAIT_NS) return
            return endKeptWait("no-position")
        }
        keptWaiting = false
        keptWaitUntilNs = 0L
        val positions = "pauseMs=${PhonePausedMusic.pausedAtMillis} playMs=${PhonePausedMusic.playingAtMillis}"
        if (!PhonePausedMusic.resumesInPlace) return endKeptWait("moved $positions")
        val kept = PhonePausedMusic.takeKept(format.sampleRate, frameBytes, nanoTime())
        if (kept == null) {
            runCatching { report("Audio: no music kept at the pause audioType=${format.audioType}") }
            return writeHeld()
        }
        // More than the stream's start level of delay: the quiet stretches are shortened, so pauses do not add up.
        val waitedBytes = (queuedWhileWaitingNs() * bytesPerSecond / 1_000_000_000L).toInt()
        val trimmed = KeptSilence.trimEnd(kept.pcm, format.sampleRate, frameBytes)
        val shortened = KeptSilence.shorten(trimmed.pcm, format.sampleRate, frameBytes,
            trimmed.pcm.size + waitedBytes - startThresholdBytes)
        // Music without quiet stretches cannot be shortened: past a fixed limit its end gives way (#190 review).
        val limitBytes = startThresholdBytes + bytesPerSecond * KEPT_EXTRA_DELAY_SECONDS - waitedBytes
        val limitCut = (shortened.pcm.size - limitBytes.coerceAtLeast(0)).coerceAtLeast(0) / frameBytes * frameBytes
        val pcm = if (limitCut == 0) shortened.pcm else shortened.pcm.copyOf(shortened.pcm.size - limitCut).also { fadeOutEnd(it) }
        // The stream's own music now waits that much longer in the queue: not a backlog to skip (#190). Set
        // before the write, which blocks while the kept music does not fit the track.
        mediaLagGuard?.allowanceNs = durationNs(pcm.size) + queuedWhileWaitingNs()
        startLevelsPcm = null // CarLink: #97 the kept music itself is not the stream's start
        writePcm(pcm)
        startLevelsPcm = java.io.ByteArrayOutputStream()
        leadSilenceLeftBytes = (bytesPerSecond.toLong() * LEAD_SILENCE_MAX_MS / 1000).toInt() / frameBytes * frameBytes
        leadSilenceSkippedBytes = 0L
        leadQuietLeftBytes = (bytesPerSecond.toLong() * LEAD_QUIET_MAX_MS / 1000).toInt() / frameBytes * frameBytes
        leadQuietSkippedBytes = 0L
        runCatching { report("Audio: phone playing on, music kept at the pause played audioType=${format.audioType} " +
            "keptMs=${kept.pcm.size * 1000L / bytesPerSecond.coerceAtLeast(1)} " +
            "silenceCutMs=${shortened.removedBytes * 1000L / bytesPerSecond.coerceAtLeast(1)} " +
            "endCutMs=${trimmed.removedBytes * 1000L / bytesPerSecond.coerceAtLeast(1)} " +
            "limitCutMs=${limitCut * 1000L / bytesPerSecond.coerceAtLeast(1)} $positions ${waitedFor()} " +
            "endLevels=${KeptSilence.endLevels(kept.pcm, format.sampleRate, frameBytes)}") }
        writeHeld() // what came just before the play report follows the kept music
    }

    /** CarLink: #97 the stream's first PCM after kept music, until its levels are logged ([startLevelsOf]); null: not wanted. */
    private var startLevelsPcm: java.io.ByteArrayOutputStream? = null

    /** CarLink: #97 worker, log only: how loud the stream starts again after the kept music, silence included. */
    private fun startLevelsOf(data: ByteArray, offset: Int, length: Int) {
        val pcm = startLevelsPcm ?: return
        pcm.write(data, offset, length)
        if (pcm.size() < KeptSilence.startBytes(format.sampleRate, frameBytes)) return
        startLevelsPcm = null
        runCatching { report("Audio: stream after the kept music audioType=${format.audioType} " +
            "startLevels=${KeptSilence.startLevels(pcm.toByteArray(), format.sampleRate, frameBytes)}") }
    }

    private fun forgetKeptMusic(reason: String) {
        keptWaiting = false
        keptWaitUntilNs = 0L
        if (PhonePausedMusic.takeKept(format.sampleRate, frameBytes, nanoTime()) == null) return
        runCatching { report("Audio: music kept at the pause not played audioType=${format.audioType} reason=$reason ${waitedFor()}") }
    }

    /**
     * CarLink: #97 whether this renderer keeps what a pause drops. Not with "Buffered music" (payload type 103):
     * `BufferedAudioStream.restoreFedLocked()` sends the unheard frames again, so kept as well they played twice
     * (#190 review).
     */
    private fun keepsMusic() = dropsMusicOnPause() &&
        format.payloadType != com.shilapi.xcertplay.airplay.BufferedAudioStream.STREAM_TYPE

    private fun dropsMusicOnPause() = // CarLink: #97
        format.audioType == "media" && mediaBufferMillis > MediaAudioBuffer.MOST_STABLE_MILLIS &&
        mappedChannel.let { it == null || it == AudioChannel.MEDIA }

    /**
     * CarLink: #97 the pause report's thread. A blocking write into a full 3 s buffer can keep the worker for more
     * than a second, so the track is paused here, as [interruptBlockedWrite] does, which also makes that write
     * return; the worker then drops the music in [dropMusicOnPause].
     */
    private fun stopForPause() {
        if (!running || !dropsMusicOnPause() || mappedChannel == null) return
        if (pausesSeen == PhonePausedMusic.pauses) return // the worker already dropped it
        pauseDropPending = true
        runCatching { track?.pause() }
    }

    /**
     * CarLink: #97 after a pause the iPhone still sends up to about 2 s of the music it had queued, then
     * silence. Buffered, it was heard as a short burst seconds after the pause, so it is dropped until the
     * iPhone plays again, for at most [PAUSE_HOLD_NS] in case that report is late or lost.
     */
    private fun heldForPause(): Boolean {
        if (pauseHoldSinceNs == 0L) return false
        if (PhonePausedMusic.isPaused && nanoTime() - pauseHoldSinceNs < PAUSE_HOLD_NS) {
            pauseHeldPackets++
            return true
        }
        runCatching { report("Audio: music after the pause held back audioType=${format.audioType} packets=$pauseHeldPackets") }
        pauseHoldSinceNs = 0L
        pauseHeldPackets = 0
        return false
    }

    private fun rebuildTrack() {
        val old = track ?: return
        diagnosticStage = "track-rebuild"
        runCatching { old.pause() }
        runCatching { old.flush() }
        // A new or flushed track counts its frames from zero.
        playbackStarted = false
        prebufferBytes = 0
        totalWrittenFrames = 0L
        bufferProgress = AudioBufferProgress(frameBytes)
        lastPlaybackHeadFrames = null
        statsLastUnderruns = 0
        underrunsAfterLastWrite = 0
        fadeApplied = false
        trackStall?.clear()
        // Build the new track first: if the head unit refuses it, the old one is filled and started again.
        try {
            createTrack()
        } catch (error: Exception) {
            reportFailure(error)
        }
        val rebuilt = track
        val recreated = rebuilt != null && rebuilt !== old
        reopenAmbient(rebuilt ?: old)
        if (recreated) {
            audioFocusCoordinator.replace(old, rebuilt!!)
            runCatching { old.release() }
        } else {
            statsLastUnderruns = runCatching { old.underrunCount }.getOrDefault(0)
        }
        awaitingRebuiltTrack = true
        runCatching { report(MediaAudioLines.rebuilt(recreated)) }
    }

    /**
     * Worker, while rebuilding: [track], the new one or the kept one, counts its frames from zero, so the lamps follow
     * it with an empty envelope. Skipped once close() or a newer stream has taken the lamps from this one.
     */
    private fun reopenAmbient(track: AudioTrack) {
        if (!ambientMedia || !running) return
        val envelope = AmbientMusicEnvelope()
        val token = AmbientMusicController.reopenRenderer(ambientSinkToken, ambientRendererToken, envelope) { ambientPlayback(track) }
        if (token == 0L) return
        ambientRendererToken = token
        ambientEnvelope = envelope
    }

    /** Worker: once per music stream, the volume it started with and, once it has settled, where it plays. */
    private fun reportMediaStart(force: Boolean = false) {
        if (mediaStartReported || playbackStartedNs == 0L || trackStall == null) return
        if (!force && nanoTime() - playbackStartedNs < MEDIA_START_REPORT_NS) return
        mediaStartReported = true
        val line = MediaAudioLines.started(musicVolume, runCatching { track?.routedDevice?.type }.getOrNull(),
            actualLegacyStreamType ?: 0)
        Log.i(TAG, line)
        runCatching { report(line) }
    }

    private fun reportNavigationPlayback(track: AudioTrack) {
        if (!running || headAtClose != null) return // CarLink: #97 headAtClose
        val priorityVoice = mappedChannel == AudioChannel.PHONE || mappedChannel == AudioChannel.ASSISTANT
        if (mappedChannel != AudioChannel.NAVIGATION && !priorityVoice) return
        // The optional key-routing hint must never interrupt audio on unusual vendor ROMs.
        runCatching {
            val pendingFrames = bufferProgress.queuedBytes(track.playbackHeadPosition) / frameBytes
            val bufferedMillis = (pendingFrames * 1000L + format.sampleRate - 1L) / format.sampleRate
            NavigationPlayback.played(navigationPlaybackToken, actualLegacyStreamType, bufferedMillis, priorityVoice)
        }
    }

    private fun checkCallRoute(device: AudioDeviceInfo?) {
        if (device?.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) onRoutedToEarpiece?.invoke()
    }

    private fun trimClock(track: AudioTrack) {
        if (headAtClose != null) return // CarLink: #97 the flushed head would read as a wrap (#190 review)
        val trim = clockTrim ?: return
        val now = System.nanoTime()
        val compressedRtpFrames = mediaLagGuard?.pendingFrames(queue, newestRtpSample, AudioPacket::sample)
            ?: 0L
        val compressedPcmFrames = compressedRtpFrames * format.sampleRate /
            format.rtpClockRate.coerceAtLeast(1)
        // The lag guard cuts a second or more of queued music at once, which lowers the level for good: measure it
        // again. A full queue or a busy decoder drops one packet at a time. Measuring again on each of those kept the
        // trim at the slow rate it learned in a stall, so the queue stayed full and kept dropping (#1177).
        val discarded = packetsDiscardedTotal.get()
        if (discarded != discardedAtLastTrim) {
            discardedAtLastTrim = discarded
            trim.measureAgain(afterCut = true)
        }
        val head = track.playbackHeadPosition
        val queuedFrames = bufferProgress.queuedBytes(head) / frameBytes
        val dropped = packetsDroppedTotal.get()
        if (dropped != droppedAtLastTrim) {
            droppedAtLastTrim = dropped
            // Across an RTP timestamp restart the waiting packets read as no time at all, and the track alone is not
            // what overflowed: a target lowered to it would play music 1.5 % fast for a minute.
            if (compressedRtpFrames > 0L || queue.size <= 1) trim.overflowed(queuedFrames + compressedPcmFrames)
        }
        trim.sample(queuedFrames, now, compressedPcmFrames,
            headMoving = head != headAtPlaybackStart, arrivedFrameNs = queuedFrameNsSince(trim.lastSampleNs, now))
        reportTrimMeasured(trim)
        val rate = trim.rateDue(now) ?: return
        val result = runCatching { track.setPlaybackRate(rate) }.getOrDefault(AudioTrack.ERROR)
        if (result != AudioTrack.SUCCESS) {
            // The track keeps its rate; music then plays as it did before the trim.
            clockTrim = null
            report("Audio: clock trim off audioType=${format.audioType} rate=$rate result=$result")
        }
    }

    /**
     * Once per measurement that ended: the level the trim steers to and whether late music at the start raised it,
     * which the stats line cannot show (#1177). Its own line: the stats line is near the report's 700 characters.
     */
    private fun reportTrimMeasured(trim: MediaClockTrim) {
        val measured = trim.takeMeasured() ?: return
        if (trimMeasuredReportCount >= MAX_TRIM_MEASURED_REPORTS) return
        trimMeasuredReportCount++
        runCatching {
            report(MediaClockTrimLines.measured(measured.targetFrames, measured.startFrames, measured.shortfallFrames))
        }
    }

    /** For the packets queued since [sinceNs], the frames each adds to the queue times how long it has waited. */
    private fun queuedFrameNsSince(sinceNs: Long, nowNs: Long): Double {
        val clockRate = format.rtpClockRate.coerceAtLeast(1)
        var frameNs = 0.0
        var previousSample: Int? = null
        for (packet in queue) {
            val previous = previousSample
            previousSample = packet.sample
            if (previous == null || packet.arrivedNs <= sinceNs) continue
            // As in MediaPacketLagGuard.pendingFrames, a packet adds the RTP time since the one before it, and a
            // jump of more than a second is the iPhone restarting its timestamps, not audio.
            val rtpFrames = (packet.sample.toLong() - previous) and 0xffff_ffffL
            if (rtpFrames > clockRate) continue
            frameNs += rtpFrames.toDouble() * format.sampleRate / clockRate * (nowNs - packet.arrivedNs)
        }
        return frameNs
    }

    private fun maintainPlaybackBuffer() {
        val track = track ?: return
        if (headAtClose != null) return // CarLink: #97 the flushed head would read as a wrap (#190 review)
        if (bufferProgress.shouldRebuffer(streamChannel() == AudioChannel.MEDIA, playbackStarted,
                track.underrunCount > underrunsAtPlaybackStart, queue.isEmpty(), track.playbackHeadPosition,
                startThresholdBytes / 2L)) {
            // The hardware buffer has starved below the recovery floor. Pause without flushing
            // or discarding PCM, then use the configured start threshold again when music resumes.
            track.pause()
            playbackStarted = false
            // Pausing retains queued PCM. Count it toward the restart threshold so a
            // blocking write cannot fill the paused track before we call play().
            prebufferBytes = bufferProgress.queuedBytes(track.playbackHeadPosition)
                .coerceAtMost(startThresholdBytes.toLong()).toInt()
            lastPcmWriteNs = System.nanoTime()
            rebufferCount++
            if (rebufferPauseReportCount < MAX_REBUFFER_REPORTS) {
                rebufferPauseReportCount++
                val retainedMs = if (bytesPerSecond > 0) prebufferBytes * 1000L / bytesPerSecond else 0L
                report("Audio: rebuffer paused audioType=${format.audioType} rebufferCount=$rebufferCount retainedMs=$retainedMs")
            }
        }
        // A short final burst may never reach the start threshold. Play it after a bounded wait.
        if (!playbackStarted && prebufferBytes > 0 && queue.isEmpty() &&
            System.nanoTime() - lastPcmWriteNs >= BUFFER_TAIL_WAIT_NS) {
            startPlayback(track)
        }
    }

    // Persist counters even during packet starvation, and flush before disconnect releases the track.
    private fun logStatsIfDue(force: Boolean = false) {
        val now = System.nanoTime()
        if (statsWindowStartNs == 0L) statsWindowStartNs = now
        if (!force && now - statsWindowStartNs < STATS_WINDOW_NS) return
        val underruns = track?.underrunCount ?: 0
        val lastRx = lastArrivalNs.get()
        val currentTrack = track
        val playbackHeadFrames = currentTrack?.playbackHeadPosition
            ?.toLong()?.and(0xffff_ffffL)
        val playbackAdvanceFrames = playbackHeadFrames?.let { current ->
            val previous = lastPlaybackHeadFrames
            lastPlaybackHeadFrames = current
            previous?.let { (current - it) and 0xffff_ffffL }
        }
        val queuedFrames = playbackHeadFrames?.let { (totalWrittenFrames - it).coerceAtLeast(0L) }
        // A route decided before the listener was added reaches no callback; the stats see it.
        if (mappedChannel == AudioChannel.PHONE) runCatching { checkCallRoute(currentTrack?.routedDevice) }
        // "PHONE " marks the iPhone's own log lines, which the report drops, and it dropped every
        // call's playback line with it (#647).
        val channelName = if (mappedChannel == AudioChannel.PHONE) "CALL" else mappedChannel?.name
        val line = "audio stats audioType=${format.audioType} channel=$channelName " +
            "routeType=${currentTrack?.routedDevice?.type ?: -1} codec=${format.codec} " +
            "trackState=${currentTrack?.state ?: -1} playState=${currentTrack?.playState ?: -1} " +
            "sampleRate=${currentTrack?.sampleRate ?: format.sampleRate} " +
            "trackBufferFrames=${currentTrack?.bufferSizeInFrames ?: -1} " +
            "rx=${packetsReceived.getAndSet(0)} " +
            "dropped=${packetsDropped.getAndSet(0)} reordered=${packetsReordered.getAndSet(0)} " +
            "lateDropped=${packetsLateDropped.getAndSet(0)} underruns=+${underruns - statsLastUnderruns} queue=${queue.size} " +
            "playing=$playbackStarted maxGapMs=${maxArrivalGapMs.getAndSet(0)} " +
            "sinceRxMs=${if (lastRx == 0L) -1 else (now - lastRx) / 1_000_000L} maxWriteMs=$maxWriteMs " +
            "writtenFrames=$writtenFramesThisWindow totalWrittenFrames=$totalWrittenFrames " +
            "playbackHeadFrames=${playbackHeadFrames ?: -1} playbackAdvanceFrames=${playbackAdvanceFrames ?: -1} " +
            "estimatedQueuedFrames=${queuedFrames ?: -1} writeErrors=$writeErrorsThisWindow " +
            "lastWriteError=${lastWriteErrorCode ?: "none"} zeroWrites=$zeroWritesThisWindow " +
            "partialWrites=$partialWritesThisWindow " +
            "decoderDroppedTotal=$inputDropped outputBuffersTotal=$outputBuffers rebuffers=$rebufferCount " +
            "playbackRate=${clockTrim?.rate ?: -1} ended=$force"
        Log.i(STATS_TAG, line)
        report(line)
        if (format.codec != AudioCodecKind.LPCM) {
            // Keep this separate: the exported diagnostic recorder caps each line at 700 characters.
            val decoderLine = "Audio: decoder stats audioType=${format.audioType} codec=${format.codec} " +
                "inputQueuedTotal=$inputQueued inputDroppedTotal=$inputDropped " +
                "shortOpusPacketsTotal=$shortOpusPackets oversizeAacPacketsTotal=$oversizeAacPackets " +
                "decoderUnavailablePacketsTotal=$decoderUnavailablePackets " +
                "outputBuffersTotal=$outputBuffers reorderedTotal=${packetsReorderedTotal.get()} " +
                "lateDroppedTotal=${packetsLateDroppedTotal.get()} " +
                (if (lostMusicFill != null) "lostFramesFilledTotal=$lostFramesFilled " else "") + "ended=$force"
            Log.i(STATS_TAG, decoderLine)
            runCatching { report(decoderLine) }
        }
        statsLastUnderruns = underruns
        maxWriteMs = 0L
        writtenFramesThisWindow = 0L
        writeErrorsThisWindow = 0
        lastWriteErrorCode = null
        zeroWritesThisWindow = 0
        partialWritesThisWindow = 0
        statsWindowStartNs = now
    }

    private fun reportFailure(error: Throwable) {
        runCatching { report("Audio: renderer failed api=${Build.VERSION.SDK_INT} " +
            "audioType=${format.audioType} codec=${format.codec} stage=$diagnosticStage " +
            MediaFailureSummary.describe(error)) }
    }

    private fun applyFadeIn(data: ByteArray, offset: Int, length: Int) {
        val samples = (length - length % 2) / 2
        val fadeSamples = minOf(samples, maxOf(1, format.sampleRate / 100))
        for (index in 0 until fadeSamples) {
            val position = offset + index * 2
            val sample = (data[position].toInt() and 0xff) or (data[position + 1].toInt() shl 8)
            val scaled = (sample.toLong() * (index + 1) / fadeSamples).toInt()
            data[position] = scaled.toByte()
            data[position + 1] = (scaled shr 8).toByte()
        }
    }

    private fun byteSwapS16(source: ByteArray): ByteArray {
        for (index in 0 until source.size - 1 step 2) {
            val tmp = source[index]
            source[index] = source[index + 1]
            source[index + 1] = tmp
        }
        return source
    }

    @Synchronized
    private fun release() {
        runCatching { keepMusicOfClosedStream() } // CarLink: #97
        NavigationPlayback.close(navigationPlaybackToken)
        AmbientMusicController.closeRenderer(ambientRendererToken)
        abandonAudioFocus()
        val codec = codec
        this.codec = null
        if (codec != null) {
            try {
                codec.stop()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                codec.release()
            } catch (_: Exception) {
                // Best effort.
            }
        }
        val track = track
        this.track = null
        if (track != null) {
            routingListener?.let { listener -> runCatching { track.removeOnRoutingChangedListener(listener) } }
            routingListener = null
            try {
                track.pause()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                track.flush()
            } catch (_: Exception) {
                // Best effort.
            }
            try {
                track.release()
            } catch (_: Exception) {
                // Best effort.
            }
        }
    }

    private companion object {
        const val TAG = "xcertplay-usb"
        const val AAC_OBJECT_TYPE_LC = 2
        const val MIN_OPUS_PACKET_BYTES = 4
        const val OPUS_CODEC_DELAY_NANOS = 6_500_000L
        const val OPUS_SEEK_PRE_ROLL_NANOS = 80_000_000L
        const val INPUT_TIMEOUT_US = 10_000L
        /** CarLink: #97 the longest [heldForPause] drops music after a pause. */
        const val PAUSE_HOLD_NS = 4_000_000_000L
        /** CarLink: #97 how much written music [writtenTail] keeps: more than the longest buffer. */
        /** CarLink: #97 up to the start level plus [KEPT_EXTRA_DELAY_SECONDS] can be unheard at a pause (#190 review). */
        const val KEPT_TAIL_SECONDS = 7
        /** CarLink: #97 the most sound held while kept music waits for the play report. */
        const val HELD_MAX_SECONDS = 4
        /** CarLink: #97 how long a new stream waits for the play report before music kept at a pause. */
        const val KEPT_PLAY_WAIT_NS = 2_000_000_000L
        /** CarLink: #97 sound this long while paused means the play report was lost: the kept music is dropped. */
        const val KEPT_SOUND_WITHOUT_PLAY_NS = 3_000_000_000L
        /** CarLink: #97 how long a play report may wait for an update that carries its position. */
        const val KEPT_POSITION_WAIT_NS = 1_000_000_000L
        /** CarLink: #97 how long [decodeForKeep] waits for the decoder's last frames. */
        const val KEEP_DRAIN_NS = 30_000_000L
        /**
         * CarLink: #97 how much later than a fresh stream's start the music may play after kept music. Shortened
         * quiet stretches keep speech below it; music without any reaches it after about six pauses in a row.
         */
        const val KEPT_EXTRA_DELAY_SECONDS = 3
        const val FADE_OUT_MS = 10
        /** CarLink: #97 the most digital silence skipped after kept music. */
        const val LEAD_SILENCE_MAX_MS = 1_500
        /** CarLink: #97 the most quiet (below KeptSilence.QUIET_PEAK) skipped after that. */
        const val LEAD_QUIET_MAX_MS = 200
        const val AUDIO_INPUT_WAIT_NS = 100_000_000L
        const val AUDIO_POLL_MILLIS = 10L
        const val BUFFER_TAIL_WAIT_NS = 500_000_000L
        /** The route is only known once the track plays. */
        const val MEDIA_START_REPORT_NS = 1_000_000_000L
        // Holds a burst after a Wi-Fi gap (~4 s of AAC) instead of dropping it. Wired LPCM packets hold about 7 ms,
        // so the same count is only ~1.4 s of wired music (#1177).
        const val MAX_QUEUED_PACKETS = 192
        /** CarLink: #97 [MAX_QUEUED_PACKETS] and up to [PcmTail]'s 4 s of kept music in 1024-frame packets. */
        const val MAX_QUEUED_MUSIC_PACKETS = 192 + 192
        // RtpReorderQueue.MAX_REORDER_PACKETS packets of 1024-frame AAC.
        const val NEWEST_RTP_RESTART_FRAMES = RtpReorderQueue.MAX_REORDER_PACKETS * 1024
        const val PREBUFFER_WRITE_CHUNK_BYTES = 2 * 1024
        const val STATS_TAG = "DiPlay-AudioStats"
        const val STATS_WINDOW_NS = 5_000_000_000L
        const val DECODED_BUFFER_LOG_INTERVAL = 50
        const val MAX_REBUFFER_REPORTS = 5
        const val MAX_QUEUE_FULL_REPORTS = 5
        /** A measurement follows each play() and each lag-guard cut; a stream that keeps rebuffering stops adding lines. */
        const val MAX_TRIM_MEASURED_REPORTS = 10
    }
}
