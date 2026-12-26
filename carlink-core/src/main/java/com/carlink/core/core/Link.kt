package com.carlink.core.core

/** The projection engine that serves a phone. */
enum class Engine {
    /** Apple CarPlay, provided by the DiPlay engine (main process). */
    CARPLAY,

    /** Android Auto, provided by the DiAuto engine (":aa" process). */
    ANDROID_AUTO,
}

/** How the phone reaches the head unit. */
enum class Transport { USB, WIRELESS }

/** What CarLink concluded about a phone. */
enum class PhoneKind {
    IPHONE,
    ANDROID,

    /** Not enough evidence yet; never start an engine for this. */
    UNKNOWN,
    ;

    val engine: Engine?
        get() = when (this) {
            IPHONE -> Engine.CARPLAY
            ANDROID -> Engine.ANDROID_AUTO
            UNKNOWN -> null
        }
}

/** Where a session is in its life, in the driver's terms. */
enum class LinkStage {
    /** No engine is running. */
    IDLE,

    /** An engine is armed and waiting for the phone (wireless listener, USB permission). */
    WAITING,

    /** The phone answered; authentication, network and video are being set up. */
    CONNECTING,

    /** Projection is running. */
    CONNECTED,

    /** The last attempt failed; [LinkState.detail] says why. */
    FAILED,
}

/**
 * Why an attempt could not start or failed, so the UI can offer the matching fix
 * (DESIGN_SPEC §4.2). [ENGINE] means the engine reported a failure; see [LinkState.detail].
 */
enum class LinkProblem {
    CARPLAY_AUTH_MISSING,
    NO_IPHONE_SELECTED,
    CAR_HOTSPOT_DETAILS_MISSING,
    CAR_HOTSPOT_OFF,
    SAME_WIFI_DETAILS_MISSING,
    /** Same Wi-Fi is chosen, but this device is not on the saved network. */
    SAME_WIFI_NOT_JOINED,
    /** Same Wi-Fi is chosen, but this device is on the phone's own hotspot, which the phone cannot join. */
    SAME_WIFI_PHONE_HOTSPOT,
    // Pre-flight (connection v2): each has a one-tap fix.
    BLUETOOTH_OFF,
    PHONE_NOT_PAIRED,
    /** Android 16+ lost the phone's Bluetooth key: forget this screen on the phone and pair again. */
    PAIRING_LOST,
    WIFI_OFF,
    LOCATION_OFF,
    PERMISSIONS,
    OVERLAY,
    VPN_CONSENT,
    // Session failures (connection v2), precise enough to say what to do.
    PHONE_REFUSED_WIFI,
    PHONE_NEVER_REACHED_CAR,
    /** The iPhone took the Wi-Fi details but never joined the car's Wi-Fi; the cause is not known. */
    PHONE_DID_NOT_JOIN,
    /** This screen could not bring its own Wi-Fi link up (Wi-Fi Direct group, hotspot). */
    CAR_WIFI_SETUP_FAILED,
    /** Another Wi-Fi Direct connection is still open on this screen (another app's, or an older CarLink's). */
    WIFI_DIRECT_TAKEN,
    /** CarPlay's sign-in (MFi authentication) failed while running; not the pre-flight missing-files check. */
    CARPLAY_AUTH_FAILED,

    /** CarPlay signs with this device's own MFi chip, and it does not answer. */
    MFI_CHIP_SILENT,
    LINK_TOO_WEAK,
    /** This screen's video decoder could not show CarPlay's picture at the size asked for (#126). */
    PICTURE_DECODER,
    PHONE_DID_NOT_ANSWER,
    BLUETOOTH,
    /** The phone is the other kind than the engine started for it ([LinkState.likelyKind]); the driver chose its type. */
    WRONG_PHONE_TYPE,
    /** This unit's own Bluetooth cannot reach phones, and no external module was detected; a cable works. */
    BLUETOOTH_UNUSABLE,
    USB,
    ENGINE,
    /**
     * This stereo's Bluetooth is a separate module apps cannot use, so wireless CarPlay and
     * Android Auto cannot start (pre-flight or engine-reported); a USB cable works.
     */
    EXTERNAL_BLUETOOTH,
    /** Wireless through the stereo's Bluetooth module was tried (opt-in) and could not reach it; USB works. */
    EXTERNAL_MODULE,
    /** Android Auto on this screen: Android Auto's head unit server (its developer settings) is off. */
    HEAD_UNIT_SERVER_OFF,
    /** Android Auto's head unit server took the connection and never answered; it needs a restart. */
    HEAD_UNIT_SERVER_STUCK,
    /** A USB phone is blocked by Android while Microphone access (Quick settings) is off. */
    MIC_PRIVACY,
    /** A USB phone is blocked by Android while Camera access is off. */
    CAMERA_PRIVACY,
}

/**
 * The single status CarLink shows for both engines.
 *
 * [step] and [stepCount] place [LinkStage.CONNECTING] on the stage timeline; [detail] is the
 * engine's own, already localized or technical, description of the current step or failure.
 */
data class LinkState(
    val stage: LinkStage = LinkStage.IDLE,
    val engine: Engine? = null,
    val transport: Transport? = null,
    val phoneName: String? = null,
    val step: Int = 0,
    val stepCount: Int = 0,
    val detail: String? = null,
    val problem: LinkProblem? = null,
    /** Why the attempt is taking long and what is being done about it; null while on time. */
    val notice: LinkNotice? = null,
    /** The wireless path of the running (or failed) session; null for a cable or before a session. */
    val path: com.carlink.core.settings.WirelessPath? = null,
    /** How long each finished step (1-4, as [step]) of the attempt took, in ms. */
    val stepMillis: Map<Int, Long> = emptyMap(),
    /** When the picture came, on the uptime clock (`SystemClock.uptimeMillis`); null unless [LinkStage.CONNECTED]. */
    val connectedAt: Long? = null,
    /**
     * The session's phone by its Bluetooth address; null for a cable session (it has none). Match a
     * listed phone with `PhonesRepository.isSessionPhone`, not by [phoneName]: the list adds an
     * address ending to phones that share a name.
     */
    val phoneAddress: String? = null,
    /** After a Bluetooth failure: the kind the phone's own signals point to, when not the engine's. */
    val likelyKind: PhoneKind? = null,
    /** Wireless attempts in a row this phone did not answer, this failure included. */
    val bluetoothFailures: Int = 0,
    /** After a Wi-Fi failure on Same Wi-Fi: the network's name when it may be the phone's own hotspot. */
    val ownHotspot: String? = null,
    /** A failed wired CarPlay session that had started CarPlay and then lost it, once or more (connection/WiredDrops). */
    val wiredDrops: Boolean = false,
    /** The driver took Wi-Fi Direct for this attempt only; the saved connection type is another one. */
    val directOnce: Boolean = false,
    /** The wireless paths this request tried before it failed or was blocked. */
    val tried: List<com.carlink.core.settings.WirelessPath> = emptyList(),
) {
    val isActive: Boolean get() = stage != LinkStage.IDLE && stage != LinkStage.FAILED

    companion object {
        val Idle = LinkState()
    }
}

/**
 * Why an attempt waits, in terms the screens word for the driver (never an engine string):
 * the session layer's notice, or a retry it is running.
 */
data class LinkNotice(
    val kind: LinkNoticeKind,
    /** What is being done about it, when something is. */
    val recovery: LinkRecovery? = null,
    /** For [LinkNoticeKind.RETRYING]: what went wrong, when known. */
    val reason: LinkProblem? = null,
)

enum class LinkNoticeKind {
    /** The phone has been silent for a while (wireless or USB). */
    NOT_ANSWERING,
    /** Wired CarPlay started and was lost again and again (connection/WiredDrops): charging the iPhone more slowly may help. */
    USB_DROPPING,
    /** A later step is slower than this phone usually is. */
    SLOW,
    /** A step passed its deadline and a recovery ([LinkNotice.recovery]) runs. */
    RECOVERING,
    /** The engine is trying again after [LinkNotice.reason]. */
    RETRYING,
    /**
     * CarPlay is late in the picture step: on iOS 27 the iPhone plays sound but never sends a frame
     * (DiPlay #249, #975). Offered only while DiPlay's Direct video output is off.
     */
    NO_PICTURE,
    /** The car hotspot was off and CarLink is switching it on before it starts. */
    TURNING_ON_HOTSPOT,
    /** The phone turned out to be the other kind, so CarLink switched engines by itself. */
    TYPE_CORRECTED,
}

/** What CarLink does about a slow step, as the driver is told it. */
enum class LinkRecovery {
    WAKE_PHONE,
    RESTART_USB,
    RETRY,
    FRESH_WIFI_DIRECT,
    TRY_WIFI_DIRECT,
    TRY_CAR_HOTSPOT,
    TRY_SAME_WIFI,
    /** Some other connection (the next path is not known). */
    TRY_OTHER_PATH,
    REPLUG,
}
