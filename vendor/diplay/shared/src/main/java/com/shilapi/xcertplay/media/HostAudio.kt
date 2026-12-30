package com.shilapi.xcertplay.media

/**
 * CarLink: new file. Audio hooks a host app sets; standalone DiPlay leaves them unset and plays and
 * records exactly as upstream.
 */
object HostAudio {
    /**
     * Scales played PCM in place before it is written to the track. The first argument is the
     * stream's own channel (`AudioChannel` name: MEDIA, PHONE, ASSISTANT, NAVIGATION), also when a
     * call plays as media.
     */
    @Volatile
    @JvmStatic
    var playbackPcm: ((channel: String, data: ByteArray, offset: Int, length: Int) -> Unit)? = null

    /** Scales each microphone frame in place before it is encoded and sent to the iPhone. */
    @Volatile
    @JvmStatic
    var microphonePcm: ((data: ByteArray, offset: Int, length: Int) -> Unit)? = null

    /**
     * Legacy stream types by `AudioChannel` name, used where DiPlay's own stream choice is automatic (0).
     * Joying/QZD CarService sorts sources by stream type (CarLink).
     */
    @Volatile
    @JvmStatic
    var legacyStreamTypes: Map<String, Int> = emptyMap()

    /** Lowers CarPlay's own music while the iPhone ducks audio for a navigation prompt (CarLink #83). */
    @Volatile
    @JvmStatic
    var duckMediaForPrompts: Boolean = false

    /**
     * How long a CarPlay music stream must stay open before the media keys take audio focus for it (CarLink #126).
     * After a call the iPhone can open one for under 0.1 s without playing; the permanent focus taken for it
     * can stop the stereo's own player for good. 0: at once, as upstream.
     */
    @Volatile
    @JvmStatic
    var mediaFocusDelayMillis: Long = 0L
}
