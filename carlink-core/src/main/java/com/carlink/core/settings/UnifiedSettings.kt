package com.carlink.core.settings

import android.content.Context
import com.carlink.core.core.Engine
import com.shilapi.xcertplay.AirPlayPersistence

/**
 * The settings a driver sets once for both CarPlay and Android Auto (design/REBUILD_PLAN.md,
 * "Essentials"). Each value says what the driver wants; `connection/CarPlaySettings` and
 * `connection/aa/AaSessionSettings` translate it into each
 * engine's own storage. [Picture.CUSTOM] and [InterfaceSize.CUSTOM] mean an Advanced, per-engine
 * value was set and the unified choice must not overwrite it.
 */
data class UnifiedSettings(
    val connectionMethod: ConnectionMethod = ConnectionMethod.AUTOMATIC,
    val carHotspot: WifiDetails = WifiDetails(),
    /** The first saved Same Wi-Fi network; the others are [moreWifis] (see [SameWifiNetworks]). */
    val homeWifi: WifiDetails = WifiDetails(),
    val moreWifis: List<WifiDetails> = emptyList(),
    val picture: Picture = Picture.AUTOMATIC,
    /** CarPlay's size. Each engine keeps its own: the same step rarely suits both phones on one screen (#97). */
    val interfaceSize: InterfaceSize = InterfaceSize.MEDIUM,
    /** Android Auto's size; until it is saved once, the size both engines shared before. */
    val androidAutoSize: InterfaceSize = InterfaceSize.MEDIUM,
    val dayNight: DayNight = DayNight.AUTOMATIC,
    /** Minutes after midnight, for [DayNight.SCHEDULE]. */
    val nightStartMinute: Int = 19 * 60,
    val nightEndMinute: Int = 7 * 60,
    val rightHandDrive: Boolean = false,
    val soundThroughCarBluetooth: Boolean = false,
    /** How far CarPlay music and video sound is buffered behind the picture ([AudioDelay]). */
    val audioDelay: AudioDelay = AudioDelay.NORMAL,
    val sendCarLocation: Boolean = true,
    val bydDirections: Boolean = true,
    val showAdvanced: Boolean = false,
    val labUnlocked: Boolean = false,
    /** Learned steering-wheel buttons ([WheelKeys]); applies from the next connection. */
    val wheelKeys: Map<WheelAction, Int> = emptyMap(),
    /** Sound levels in dB against the engines' own ([AudioLevels.PLAYBACK_DB]); from the next connection. */
    val mediaLevelDb: Int = 0,
    val navigationLevelDb: Int = 0,
    val callLevelDb: Int = 0,
    /** CarPlay calls play as media instead of as a phone call (GitHub #32); opt-in, may bring echo. */
    val callAudioAsMedia: Boolean = false,
    /** Press play once a session is back when the phone was playing music as the last one ended. */
    val resumeMusic: Boolean = false,
    /**
     * Android Auto on FCE head units: press play when the phone leaves the music paused after its voice
     * assistant. Off by default: CarLink cannot tell that from a driver who said "pause the music".
     */
    val resumeAfterAssistant: Boolean = false,
    /** Sign CarPlay with this device's own MFi chip over I2C (issue #39), such as an AI box's. */
    val useBoardMfi: Boolean = false,
    /** The `/dev/i2c-N` where [useBoardMfi] found the chip; empty until found. Saved with [UnifiedSettingsStore.saveBoardMfiPath] only. */
    val boardMfiPath: String = "",
    /** CarPlay lowers its own music while a navigation prompt plays (GitHub #83). */
    val duckMusicForDirections: Boolean = true,
    /** CarPlay's Same Wi-Fi reaches the network over this screen's wired Ethernet, not its Wi-Fi (GitHub #87). */
    val sameWifiWired: Boolean = false,
    /** Software gain on the microphone sent to the phone ([AudioLevels.MIC_DB]). */
    val micGainDb: Int = 0,
    /**
     * Android Auto's size, percent of its Automatic density, with [androidAutoSize] [InterfaceSize.CUSTOM] while the Advanced
     * DPI stays Automatic (set from the switcher's Custom size). CarPlay's custom size is DiPlay's own width.
     */
    val customSizePercent: Int = 100,
    /** The head unit's Back key goes back inside Android Auto (GitHub #72); off, it opens the session menu. */
    val androidAutoBack: Boolean = true,
    /**
     * BYD: tell the phone the car's battery (DiPlay's reader over local ADB), so Apple Maps warns at
     * a low charge and Android Auto plans charging stops in Google Maps (issue #115). Off by default.
     */
    val shareBattery: Boolean = false,
    /** The car's model for Android Auto's energy model and pack size ([com.carlink.core.ev.EvCarModel]). */
    val evModel: com.carlink.core.ev.EvCarModel = com.carlink.core.ev.EvCarModel.AUTOMATIC,
    /** The charging inlets both phones are told about. */
    val chargingPlugs: com.carlink.core.ev.EvPlugs = com.carlink.core.ev.EvPlugs.CCS2_TYPE2,
) {
    fun sizeOf(engine: Engine): InterfaceSize = if (engine == Engine.CARPLAY) interfaceSize else androidAutoSize

    /** [size] for [engine] only; for both when no engine is known yet. */
    fun withSize(engine: Engine?, size: InterfaceSize): UnifiedSettings = when (engine) {
        Engine.CARPLAY -> copy(interfaceSize = size)
        Engine.ANDROID_AUTO -> copy(androidAutoSize = size)
        null -> copy(interfaceSize = size, androidAutoSize = size)
    }

    /**
     * Setup's size step: the engine whose size alone it sets ([withSize]), or null when it sets both. Both
     * while CarPlay's and Android Auto's sizes are the same preset, as on a fresh install, so the size chosen
     * with one phone also fits the other. The connected [engine]'s only once they differ, or when they are
     * Custom: two Custom sizes are separate Advanced values (a CarPlay width, Android Auto's dpi).
     * No phone ([engine] null) sets both. Setup keeps the answer in a [SetupSizeScope], not on each tap.
     */
    fun setupSizeEngineOnly(engine: Engine?): Engine? =
        engine.takeIf { interfaceSize != androidAutoSize || interfaceSize == InterfaceSize.CUSTOM }

    /**
     * Setup's size decision for [engine], the phone connected now. [previous] is kept while no phone is connected
     * (a phone that drops and comes back) or the same one is: a tap that made the sizes equal must not make the
     * next tap set both. Decided again only when a different phone connects (#182 review).
     */
    fun setupSizeScope(previous: SetupSizeScope?, engine: Engine?): SetupSizeScope =
        if (previous != null && (engine == null || engine == previous.decidedFor)) previous
        else SetupSizeScope(engine, setupSizeEngineOnly(engine))
}

/** Setup's size step: decided for [decidedFor] (null: no phone yet), it sets [engineOnly]'s size, or both when null. */
data class SetupSizeScope(val decidedFor: Engine?, val engineOnly: Engine?)

/** [security] is [OPEN] (the driver saved it without a password) or "" (unknown); [lastUsed] is when a saved Same Wi-Fi network was last saved. */
data class WifiDetails(val ssid: String = "", val password: String = "", val security: String = "", val lastUsed: Long = 0) {
    companion object { const val OPEN = "OPEN" }
}

/** [HEADUNIT_SERVER] is Android Auto only; CarPlay treats it as [AUTOMATIC]. */
enum class ConnectionMethod { AUTOMATIC, SAME_WIFI, CAR_HOTSPOT, WIFI_DIRECT, HEADUNIT_SERVER }

/** Quality versus load; [CUSTOM] when Advanced picked exact per-engine values. */
enum class Picture { AUTOMATIC, BEST, BALANCED, LIGHT, CUSTOM }

/** [EXTRA_LARGE] for screens read from further away (GitHub #83); [CUSTOM] when Advanced set exact per-engine values. */
enum class InterfaceSize { SMALL, MEDIUM, LARGE, EXTRA_LARGE, CUSTOM }

/** [SYSTEM]: Android's dark theme, which many stereos switch with the headlights, and nothing else. */
enum class DayNight { AUTOMATIC, SYSTEM, DAY, NIGHT, SCHEDULE }

/** CarPlay's music buffer: lower keeps sound in step with the picture, higher rides out Wi-Fi gaps. */
enum class AudioDelay { LOW, NORMAL, HIGH, VERY_HIGH }

/** Main-process storage for [UnifiedSettings]. */
class UnifiedSettingsStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // The single entry older versions kept loads as the first saved network (migration).
    /** False: [UnifiedSettings.rightHandDrive] is what the stereo reported, or the default. */
    val driveSideChosen: Boolean get() =
        prefs.getBoolean(KEY_DRIVE_SIDE_CHOSEN, false) || prefs.getBoolean("right_hand_drive", false) // as in driveSide()

    fun load(): UnifiedSettings {
        val savedWifis = SameWifiNetworks.merge(SameWifiNetworks.decode(prefs.getString("home_wifis", null)),
            WifiDetails(prefs.getString("home_wifi_ssid", "")!!, prefs.getString("home_wifi_password", "")!!))
        return UnifiedSettings(
        connectionMethod = enumOr(prefs.getString("connection_method", null), ConnectionMethod.AUTOMATIC),
        carHotspot = WifiDetails(prefs.getString("car_hotspot_ssid", "")!!, prefs.getString("car_hotspot_password", "")!!),
        homeWifi = savedWifis.firstOrNull() ?: WifiDetails(),
        moreWifis = savedWifis.drop(1),
        picture = enumOr(prefs.getString("picture", null), Picture.AUTOMATIC),
        interfaceSize = enumOr(prefs.getString("interface_size", null), InterfaceSize.MEDIUM),
        androidAutoSize = enumOr(prefs.getString("android_auto_size", null) ?: prefs.getString("interface_size", null),
            InterfaceSize.MEDIUM),
        dayNight = enumOr(prefs.getString("day_night", null), DayNight.AUTOMATIC),
        nightStartMinute = prefs.getInt("night_start", 19 * 60),
        nightEndMinute = prefs.getInt("night_end", 7 * 60),
        rightHandDrive = driveSide(prefs.getBoolean(KEY_DRIVE_SIDE_CHOSEN, false), prefs.getBoolean("right_hand_drive", false),
            if (prefs.contains(KEY_STEREO_RIGHT)) prefs.getBoolean(KEY_STEREO_RIGHT, false) else null),
        soundThroughCarBluetooth = prefs.getBoolean("sound_car_bluetooth", false),
        // Until saved once, follow the Music buffer an earlier version set in DiPlay (500 ms or 1 s was High).
        audioDelay = enumOr(prefs.getString("audio_delay", null),
            if (AirPlayPersistence.loadMediaBufferMillis(appContext, wireless = true) >= 500) AudioDelay.HIGH else AudioDelay.NORMAL),
        sendCarLocation = prefs.getBoolean("send_location", true),
        bydDirections = prefs.getBoolean("byd_directions", true),
        showAdvanced = prefs.getBoolean("show_advanced", false),
        labUnlocked = prefs.getBoolean("lab_unlocked", false),
        wheelKeys = WheelKeys.decode(prefs.getString("wheel_keys", null)),
        mediaLevelDb = prefs.getInt("media_level_db", 0),
        navigationLevelDb = prefs.getInt("navigation_level_db", 0),
        callLevelDb = prefs.getInt("call_level_db", 0),
        callAudioAsMedia = prefs.getBoolean("call_audio_as_media", false),
        resumeMusic = prefs.getBoolean("resume_music", false),
        resumeAfterAssistant = prefs.getBoolean("resume_after_assistant", false),
        useBoardMfi = prefs.getBoolean("use_board_mfi", false),
        boardMfiPath = prefs.getString("board_mfi_path", "")!!,
        duckMusicForDirections = prefs.getBoolean("duck_music_directions", true),
        sameWifiWired = prefs.getBoolean("same_wifi_wired", false),
        micGainDb = prefs.getInt("mic_gain_db", 0),
        customSizePercent = prefs.getInt("custom_size_percent", 100),
        androidAutoBack = prefs.getBoolean("android_auto_back", true),
        shareBattery = prefs.getBoolean("share_battery", false),
        evModel = com.carlink.core.ev.EvCarModel.fromName(prefs.getString("ev_model", null)),
        chargingPlugs = com.carlink.core.ev.EvPlugs.fromName(prefs.getString("charging_plugs", null)),
    )
    }

    /**
     * Saves [settings], edited from [shown]: the copy the caller loaded and showed. The driving side counts as
     * chosen once the driver changes it from what CarLink showed; comparing with [shown], not with a fresh
     * load, keeps a copy loaded before the stereo reported its side from counting as a choice of the old one.
     * Callers that load right before saving may leave [shown] out.
     */
    fun save(settings: UnifiedSettings, shown: UnifiedSettings? = null) {
        val sideChosen = prefs.getBoolean(KEY_DRIVE_SIDE_CHOSEN, false) || settings.rightHandDrive != (shown ?: load()).rightHandDrive
        prefs.edit()
            .putBoolean(KEY_DRIVE_SIDE_CHOSEN, sideChosen)
            .putString("connection_method", settings.connectionMethod.name)
            .putString("car_hotspot_ssid", settings.carHotspot.ssid)
            .putString("car_hotspot_password", settings.carHotspot.password)
            .putString("home_wifi_ssid", settings.homeWifi.ssid)
            .putString("home_wifi_password", settings.homeWifi.password)
            .putString("home_wifis", SameWifiNetworks.encode(SameWifiNetworks.all(settings)))
            .putString("picture", settings.picture.name)
            .putString("interface_size", settings.interfaceSize.name)
            .putString("android_auto_size", settings.androidAutoSize.name)
            .putString("day_night", settings.dayNight.name)
            .putInt("night_start", settings.nightStartMinute)
            .putInt("night_end", settings.nightEndMinute)
            // Unchosen, the stored side stays as it was: writing the stereo's default would make it look chosen.
            .apply { if (sideChosen) putBoolean("right_hand_drive", settings.rightHandDrive) }
            .putBoolean("sound_car_bluetooth", settings.soundThroughCarBluetooth)
            .putString("audio_delay", settings.audioDelay.name)
            .putBoolean("send_location", settings.sendCarLocation)
            .putBoolean("byd_directions", settings.bydDirections)
            .putBoolean("show_advanced", settings.showAdvanced)
            .putBoolean("lab_unlocked", settings.labUnlocked)
            .putString("wheel_keys", WheelKeys.encode(settings.wheelKeys))
            .putInt("media_level_db", settings.mediaLevelDb)
            .putInt("navigation_level_db", settings.navigationLevelDb)
            .putInt("call_level_db", settings.callLevelDb)
            .putBoolean("call_audio_as_media", settings.callAudioAsMedia)
            .putBoolean("resume_music", settings.resumeMusic)
            .putBoolean("resume_after_assistant", settings.resumeAfterAssistant)
            .putBoolean("use_board_mfi", settings.useBoardMfi)
            .putBoolean("duck_music_directions", settings.duckMusicForDirections)
            .putBoolean("same_wifi_wired", settings.sameWifiWired)
            .putInt("mic_gain_db", settings.micGainDb)
            .putInt("custom_size_percent", settings.customSizePercent)
            .putBoolean("android_auto_back", settings.androidAutoBack)
            .putBoolean("share_battery", settings.shareBattery)
            .putString("ev_model", settings.evModel.name)
            .putString("charging_plugs", settings.chargingPlugs.name)
            .apply()
    }

    private inline fun <reified T : Enum<T>> enumOr(name: String?, default: T): T =
        name?.let { runCatching { enumValueOf<T>(it) }.getOrNull() } ?: default

    /** Where the MFi chip was found, or empty. Not part of [save]: the search ends in the background, and a copy loaded before must not undo it. */
    fun saveBoardMfiPath(path: String) {
        prefs.edit().putString("board_mfi_path", path).apply()
    }

    /** The driver side an FYT/Joying stereo reported (HeadUnitSignals); the default until the driver chooses. */
    fun saveStereoDriveSide(right: Boolean) {
        prefs.edit().putBoolean(KEY_STEREO_RIGHT, right).apply()
    }

    companion object {
        private const val PREFS = "carlink_unified"
        private const val KEY_DRIVE_SIDE_CHOSEN = "drive_side_chosen"
        private const val KEY_STEREO_RIGHT = "stereo_right_hand_drive"

        /**
         * Right-hand drive: the driver's choice once made, or a stored right (before the marker existed,
         * right could only be the driver's choice), else the stereo's driver side, else left.
         */
        fun driveSide(chosen: Boolean, storedRight: Boolean, stereoRight: Boolean?): Boolean =
            if (chosen || storedRight) storedRight else stereoRight ?: false
    }
}
