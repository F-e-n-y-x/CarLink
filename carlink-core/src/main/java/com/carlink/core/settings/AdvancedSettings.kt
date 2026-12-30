package com.carlink.core.settings

import android.content.Context
import android.os.Bundle
import androidx.annotation.StringRes
import com.andrerinas.openheadunit.connection.QuickReconnectPolicy
import com.carlink.core.R
import com.carlink.core.core.Engine
import com.carlink.core.engine.AndroidAutoSettings
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.CarPlayDock
import com.shilapi.xcertplay.UsbChargingCurrent
import com.shilapi.xcertplay.airplay.AirPlayDisplaySettings

/** Where an Advanced or Lab setting appears (the same categories as the Essentials). */
enum class SettingsCategory { CONNECTION, DISPLAY, SOUND, NAVIGATION, CAR, GENERAL }

/** Advanced: shown with "Show advanced". Lab: experimental or debug, unlocked from About. */
enum class Tier { ADVANCED, LAB }

/** When a change takes effect, shown on the row so nothing surprises the driver. */
enum class Applies { NOW, NEXT_CONNECTION }

/** Which unified Essential an Advanced value overrides; editing it marks that Essential CUSTOM. */
enum class Overrides { PICTURE, INTERFACE_SIZE }

/** A text of a setting: a string resource (with a number in it, when [arg] is set), or [plain] when it is only a number or a name. */
data class SettingText(@param:StringRes val res: Int, val arg: Int? = null, val plain: String? = null) {
    constructor(plain: String) : this(0, null, plain)

    fun of(context: Context): String = plain ?: if (arg == null) context.getString(res) else context.getString(res, arg)
}

data class SettingOption(val value: String, val label: SettingText)

sealed class Control {
    /** [automatic]: CarLink switched it on by itself; the row then shows on with [automaticNote], encoded as [AUTOMATIC]. */
    class Toggle(
        val read: (EngineAccess) -> Boolean,
        val write: (EngineAccess, Boolean) -> Unit,
        val automatic: ((EngineAccess) -> Boolean)? = null,
        @param:StringRes val automaticNote: Int? = null,
    ) : Control() {
        /** The value as the row encodes it. */
        fun encoded(access: EngineAccess): String =
            if (automatic?.invoke(access) == true) AUTOMATIC else read(access).toString()

        companion object {
            const val AUTOMATIC = "automatic"
        }
    }
    /**
     * [offList] labels a value outside [options] that is still valid (the switcher's Custom size saves any
     * width), or returns null for one that is not; such a value is shown, kept and restored as it is.
     */
    class Choice(
        val options: List<SettingOption>,
        val read: (EngineAccess) -> String,
        val write: (EngineAccess, String) -> Unit,
        val offList: ((String) -> SettingText?)? = null,
    ) : Control() {
        /** The label of [value], or null when it is neither an option nor a valid [offList] value. */
        fun labelOf(value: String): SettingText? = options.firstOrNull { it.value == value }?.label ?: offList?.invoke(value)
    }
}

/** One engine-specific setting, edited natively in CarLink (design/REBUILD_PLAN.md "Advanced"). */
data class AdvancedSetting(
    val id: String,
    val engine: Engine,
    val category: SettingsCategory,
    val tier: Tier,
    @param:StringRes val title: Int,
    @param:StringRes val description: Int,
    val applies: Applies,
    val control: Control,
    val overrides: Overrides? = null,
)

/**
 * Reads and writes engine values. CarPlay settings belong to the main process, so they go
 * through DiPlay's own typed persistence. Android Auto settings belong to ":aa": they are read
 * once into [androidAuto] (call [loadAndroidAuto] off the main thread) and written through the
 * settings bridge.
 */
class EngineAccess(val context: Context) {
    @Volatile var androidAuto: Bundle = Bundle()
        private set

    /** False when they could not be read: every value then reads as its default. */
    fun loadAndroidAuto(): Boolean {
        val read = AndroidAutoSettings.readOrNull(context)
        androidAuto = read ?: Bundle()
        return read != null
    }

    fun aaInt(key: String, default: Int): Int = if (androidAuto.containsKey(key)) androidAuto.getInt(key, default) else default
    fun aaBool(key: String, default: Boolean): Boolean =
        if (androidAuto.containsKey(key)) androidAuto.getBoolean(key, default) else default
    fun aaString(key: String, default: String): String = androidAuto.getString(key) ?: default

    fun putAa(key: String, value: Any) {
        val bundle = Bundle()
        when (value) {
            is Int -> bundle.putInt(key, value)
            is Boolean -> bundle.putBoolean(key, value)
            is String -> bundle.putString(key, value)
        }
        androidAuto = Bundle(androidAuto).apply { putAll(bundle) }
        AndroidAutoSettings.write(context, bundle)
    }
}

/** Stored value to its label: a string resource, a number or codec name as it is, or a [SettingText]. */
private fun options(vararg pairs: Pair<Any, Any>) = pairs.map { (value, label) ->
    SettingOption(value.toString(), when (label) {
        is Int -> SettingText(label)
        is String -> SettingText(label)
        else -> label as SettingText
    })
}

private fun carPlayToggle(read: (Context) -> Boolean, write: (Context, Boolean) -> Unit) =
    Control.Toggle({ read(it.context) }, { access, value -> write(access.context, value) })

private fun carPlayIntChoice(options: List<SettingOption>, read: (Context) -> Int, write: (Context, Int) -> Unit) =
    Control.Choice(options, { read(it.context).toString() }, { access, value -> write(access.context, value.toInt()) })

private fun aaToggle(key: String, default: Boolean) =
    Control.Toggle({ it.aaBool(key, default) }, { access, value -> access.putAa(key, value) })

private fun aaIntChoice(key: String, default: Int, options: List<SettingOption>) =
    Control.Choice(options, { it.aaInt(key, default).toString() }, { access, value -> access.putAa(key, value.toInt()) })

private fun widthLabel(mm: Int) = SettingText(when (mm) {
    120 -> R.string.carlink_engine_option_mm_largest
    400 -> R.string.carlink_engine_option_mm_smallest
    else -> R.string.carlink_engine_option_mm
}, mm)

/** 10 mm steps where the presets sit (#83: the sweet spot was between Large's 150 and Medium's 180 mm), wider above. */
private val widthOptions = ((120..200 step 10) + listOf(220, 250, 300, 350, 400)).map {
    SettingOption(it.toString(), widthLabel(it))
}

/**
 * Any other width DiPlay stores: the switcher's Custom size saves widths between the options (e.g. 235 mm). DiPlay
 * snaps every saved width to its 5 mm grid within its range, so only a value that survives that is a width.
 */
private fun customWidthLabel(value: String): SettingText? = value.toIntOrNull()
    ?.takeIf { AirPlayDisplaySettings.sanitizeWidthPhysicalMm(it) == it }?.let { SettingText(R.string.carlink_engine_option_mm, it) }

/** Android audio stream choices DiPlay accepts (0 = by usage, otherwise a legacy stream type). */
private val audioStreams = options(0 to R.string.carlink_engine_option_automatic, 3 to R.string.carlink_engine_option_media,
    4 to R.string.carlink_engine_option_alarm, 5 to R.string.carlink_engine_option_notification,
    1 to R.string.carlink_engine_option_system, 10 to R.string.carlink_engine_option_accessibility)

/**
 * The curated engine settings (from the full inventories of both engines). Unsafe or
 * firmware-specific options (cluster geometry, ADB-only vehicle data, identity) stay out. The one
 * exception is the battery: Settings › Car › Share battery (BYD, issue #115) is a
 * first-class CarLink setting that drives DiPlay's `battery_to_iphone` and Android Auto's EV routing.
 */
object AdvancedSettings {
    val all: List<AdvancedSetting> = listOf(
        // ---------- CarPlay: display ----------
        AdvancedSetting("cp_scale", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_cp_scale, R.string.carlink_engine_cp_scale_detail,
            Applies.NEXT_CONNECTION, carPlayIntChoice(options(50 to "50%", 75 to "75%", 100 to "100%", 125 to "125%", 150 to "150%"),
                AirPlayPersistence::loadDisplayScalePercent, AirPlayPersistence::saveDisplayScalePercent), Overrides.PICTURE),
        AdvancedSetting("cp_fps", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_cp_fps, R.string.carlink_engine_cp_fps_detail,
            Applies.NEXT_CONNECTION, carPlayIntChoice(options(30 to SettingText(R.string.carlink_engine_option_fps, 30),
                60 to SettingText(R.string.carlink_engine_option_fps, 60)),
                AirPlayPersistence::loadFps, AirPlayPersistence::saveFps), Overrides.PICTURE),
        AdvancedSetting("cp_width", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_cp_width, R.string.carlink_engine_cp_width_detail,
            Applies.NEXT_CONNECTION, Control.Choice(widthOptions,
                { AirPlayPersistence.loadWidthPhysicalMm(it.context).toString() },
                { access, value -> AirPlayPersistence.saveWidthPhysicalMm(access.context, value.toInt()) }, ::customWidthLabel),
            Overrides.INTERFACE_SIZE),
        AdvancedSetting("cp_dock", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_cp_dock, R.string.carlink_engine_cp_dock_detail,
            Applies.NEXT_CONNECTION, Control.Choice(
                options(CarPlayDock.AUTOMATIC.name to R.string.carlink_engine_option_automatic,
                    CarPlayDock.DRIVER_SIDE.name to R.string.carlink_engine_option_driver_side,
                    CarPlayDock.BOTTOM.name to R.string.carlink_engine_option_bottom),
                { CarPlayDock.load(it.context).name }, { access, value -> CarPlayDock.save(access.context, CarPlayDock.valueOf(value)) })),
        AdvancedSetting("cp_hide_top", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_cp_hide_top, R.string.carlink_engine_cp_hide_top_detail, Applies.NOW,
            carPlayToggle(AirPlayPersistence::loadHideTopBar, AirPlayPersistence::saveHideTopBar)),
        AdvancedSetting("cp_hide_bottom", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_cp_hide_bottom, R.string.carlink_engine_cp_hide_bottom_detail, Applies.NOW,
            carPlayToggle(AirPlayPersistence::loadHideBottomBar, AirPlayPersistence::saveHideBottomBar)),
        AdvancedSetting("cp_hevc", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_cp_hevc, R.string.carlink_engine_cp_hevc_detail,
            // Automatic picture sets it per device (CarPlaySettingsPolicy.map), so an edit makes Picture Custom.
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadHevcEnabled, AirPlayPersistence::saveHevcEnabled),
            Overrides.PICTURE),
        AdvancedSetting("cp_adapt_pip", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_cp_adapt_pip, R.string.carlink_engine_cp_adapt_pip_detail,
            Applies.NOW, carPlayToggle(AirPlayPersistence::loadAdaptPipResolution, AirPlayPersistence::saveAdaptPipResolution)),
        // #244: DiPlay's own switch (#463), for launchers that show an app in a card on a display of their own (connection/CarPlayScreenStart).
        AdvancedSetting("cp_launcher_card", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_cp_launcher_card, R.string.carlink_engine_cp_launcher_card_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadCarPlaySameTask, AirPlayPersistence::saveCarPlaySameTask)),
        // iOS 27 black screen with sound (DiPlay #249, #975); less GPU work per frame. DiPlay reads it
        // each time its host opens. Automatic picture turns it on on slow hardware, so an edit makes Picture Custom.
        AdvancedSetting("cp_direct_output", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_cp_direct_output, R.string.carlink_engine_cp_direct_output_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadDirectVideoOutput, AirPlayPersistence::saveDirectVideoOutput),
            Overrides.PICTURE),
        // #175: DiPlay already changes to software by itself when the chip fails without a picture (AvcDecoderFallback).
        AdvancedSetting("cp_avc_sw", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_cp_avc_sw, R.string.carlink_engine_cp_avc_sw_detail,
            Applies.NEXT_CONNECTION, Control.Toggle({ CarPlaySoftwareVideo.load(it.context) }, { a, v -> CarPlaySoftwareVideo.save(a.context, v) },
                automatic = { CarPlaySoftwareVideo.automatic(it.context) },
                automaticNote = R.string.carlink_engine_cp_avc_sw_automatic)),
        AdvancedSetting("cp_hevc_sw", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.LAB,
            R.string.carlink_engine_cp_hevc_sw, R.string.carlink_engine_cp_hevc_sw_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadHevcSoftwareDecoderEnabled,
                AirPlayPersistence::saveHevcSoftwareDecoderEnabled)),
        AdvancedSetting("cp_smooth", Engine.CARPLAY, SettingsCategory.DISPLAY, Tier.LAB,
            R.string.carlink_engine_cp_smooth, R.string.carlink_engine_cp_smooth_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadSmoothVideo) { c, v ->
                c.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).edit().putBoolean("smooth_video", v).apply()
            }),

        // ---------- CarPlay: sound ----------
        AdvancedSetting("cp_media_stream", Engine.CARPLAY, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_cp_media_stream, R.string.carlink_engine_cp_media_stream_detail,
            Applies.NEXT_CONNECTION, carPlayIntChoice(audioStreams, AirPlayPersistence::loadMediaAudioChannel, AirPlayPersistence::saveMediaAudioChannel)),
        AdvancedSetting("cp_nav_stream", Engine.CARPLAY, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_cp_nav_stream, R.string.carlink_engine_cp_nav_stream_detail,
            Applies.NEXT_CONNECTION, carPlayIntChoice(audioStreams, AirPlayPersistence::loadNavigationAudioChannel,
                AirPlayPersistence::saveNavigationAudioChannel)),
        AdvancedSetting("cp_focus", Engine.CARPLAY, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_cp_focus, R.string.carlink_engine_cp_focus_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadAudioFocusEnabled, AirPlayPersistence::saveAudioFocusEnabled)),
        AdvancedSetting("cp_yield", Engine.CARPLAY, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_cp_yield, R.string.carlink_engine_cp_yield_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadAudioFocusAutoYield, AirPlayPersistence::saveAudioFocusAutoYield)),
        AdvancedSetting("cp_buffered_music", Engine.CARPLAY, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_cp_buffered_music, R.string.carlink_engine_cp_buffered_music_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadMainBufferedAudio) { c, v ->
                c.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).edit().putBoolean("main_buffered_audio", v).apply()
            }),
        // #83, DiPlay #148: on by default (CarPlaySettingsPolicy.apply); off is the way back if directions go silent.
        AdvancedSetting("cp_clear_prompts", Engine.CARPLAY, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_cp_clear_prompts, R.string.carlink_engine_cp_clear_prompts_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadSpeechWithout8And16Khz, AirPlayPersistence::saveSpeechWithout8And16Khz)),
        // #202: the iPhone is also paired with the car's own Bluetooth and plays there, or on this screen's. DiPlay's own opt-in.
        AdvancedSetting("cp_music_link_drop", Engine.CARPLAY, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_cp_music_link_drop, R.string.carlink_engine_cp_music_link_drop_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadCarMusicLinkDrop, AirPlayPersistence::saveCarMusicLinkDrop)),
        AdvancedSetting("cp_music_link_keep_off", Engine.CARPLAY, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_cp_music_link_keep_off, R.string.carlink_engine_cp_music_link_keep_off_detail,
            Applies.NOW, carPlayToggle(AirPlayPersistence::loadCarMusicLinkKeepOff, AirPlayPersistence::saveCarMusicLinkKeepOff)),
        AdvancedSetting("cp_echo", Engine.CARPLAY, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_cp_echo, R.string.carlink_engine_cp_echo_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadCallEchoCancellation, AirPlayPersistence::saveCallEchoCancellation)),
        AdvancedSetting("cp_voice", Engine.CARPLAY, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_cp_voice, R.string.carlink_engine_cp_voice_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadCallVoiceFilter, AirPlayPersistence::saveCallVoiceFilter)),

        // ZLink's is_cp_mic_force_8k and SpeedPlay's 8/16 kHz recorder (re-headunit-apps zlink.md, speedplay.md):
        // some stereos' microphones and echo cancellers work only at call rates. DiPlay's own opt-in, USB only.
        AdvancedSetting("cp_call_rate", Engine.CARPLAY, SettingsCategory.SOUND, Tier.LAB,
            R.string.carlink_engine_cp_call_rate, R.string.carlink_engine_cp_call_rate_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadCallAtCallRate, AirPlayPersistence::saveCallAtCallRate)),

        // ---------- CarPlay: connection, car, lab ----------
        AdvancedSetting("cp_p2p_channel", Engine.CARPLAY, SettingsCategory.CONNECTION, Tier.ADVANCED,
            R.string.carlink_engine_cp_p2p_channel, R.string.carlink_engine_cp_p2p_channel_detail,
            Applies.NEXT_CONNECTION, carPlayIntChoice(options(0 to R.string.carlink_engine_option_automatic,
                -5 to R.string.carlink_engine_option_automatic_5_ghz, -2 to R.string.carlink_engine_option_automatic_2_4_ghz,
                36 to R.string.carlink_engine_option_channel_36, 149 to R.string.carlink_engine_option_channel_149,
                1 to R.string.carlink_engine_option_channel_1, 6 to R.string.carlink_engine_option_channel_6,
                11 to R.string.carlink_engine_option_channel_11),
                AirPlayPersistence::loadWifiP2pPreferredChannel, AirPlayPersistence::saveWifiP2pPreferredChannel)),
        // Upstream DiPlay #514 / CarLink #11: a weak USB port drops the iPhone ("could not queue USBMUX read").
        AdvancedSetting("cp_usb_charging", Engine.CARPLAY, SettingsCategory.CONNECTION, Tier.ADVANCED,
            R.string.carlink_engine_cp_usb_charging, R.string.carlink_engine_cp_usb_charging_detail,
            Applies.NEXT_CONNECTION, Control.Choice(
                options(UsbChargingCurrent.NORMAL.key to R.string.carlink_engine_option_normal,
                    UsbChargingCurrent.REDUCED.key to R.string.carlink_engine_option_reduced_1_5_a,
                    UsbChargingCurrent.LOW.key to R.string.carlink_engine_option_low_0_5_a),
                { AirPlayPersistence.loadUsbChargingCurrent(it.context).key },
                { access, value ->
                    AirPlayPersistence.saveUsbChargingCurrent(access.context, UsbChargingCurrent.fromKey(value))
                    com.carlink.core.connection.WiredDrops.clear()
                })),
        AdvancedSetting("cp_fingers", Engine.CARPLAY, SettingsCategory.CAR, Tier.ADVANCED,
            R.string.carlink_engine_cp_fingers, R.string.carlink_engine_cp_fingers_detail,
            Applies.NOW, carPlayIntChoice(options(2 to R.string.carlink_engine_option_two_fingers,
                3 to R.string.carlink_engine_option_three_fingers, 4 to R.string.carlink_engine_option_four_fingers),
                AirPlayPersistence::loadSettingsGestureFingers) { c, v ->
                c.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE).edit().putInt("settings_gesture_fingers", v).apply()
            }),
        AdvancedSetting("cp_debug", Engine.CARPLAY, SettingsCategory.GENERAL, Tier.LAB,
            R.string.carlink_engine_cp_debug, R.string.carlink_engine_cp_debug_detail,
            Applies.NEXT_CONNECTION, carPlayToggle(AirPlayPersistence::loadDebugLogsEnabled, AirPlayPersistence::saveDebugLogsEnabled)),

        // ---------- Android Auto: display ----------
        AdvancedSetting("aa_resolution", Engine.ANDROID_AUTO, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_aa_resolution, R.string.carlink_engine_aa_resolution_detail,
            Applies.NEXT_CONNECTION, aaIntChoice("resolutionId", 0, options(0 to R.string.carlink_engine_option_automatic,
                1 to "800 × 480", 2 to "1280 × 720",
                3 to "1920 × 1080", 4 to "2560 × 1440")), Overrides.PICTURE),
        AdvancedSetting("aa_fps", Engine.ANDROID_AUTO, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_aa_fps, R.string.carlink_engine_aa_fps_detail,
            Applies.NEXT_CONNECTION, aaIntChoice("fps-limit", 60, options(30 to SettingText(R.string.carlink_engine_option_fps, 30),
                60 to SettingText(R.string.carlink_engine_option_fps, 60))), Overrides.PICTURE),
        AdvancedSetting("aa_dpi", Engine.ANDROID_AUTO, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_aa_dpi, R.string.carlink_engine_aa_dpi_detail,
            // 100: open-headunit #1101, DPI 103 or lower switches Android Auto to its wide layout on ultrawide screens.
            Applies.NEXT_CONNECTION, aaIntChoice("dpi-pixel-density", 0, options(0 to R.string.carlink_engine_option_automatic,
                100 to R.string.carlink_engine_option_100_widescreen_layout,
                120 to "120", 160 to "160",
                200 to "200", 240 to "240", 280 to "280", 320 to "320")), Overrides.INTERFACE_SIZE),
        AdvancedSetting("aa_codec", Engine.ANDROID_AUTO, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_aa_codec, R.string.carlink_engine_aa_codec_detail,
            Applies.NEXT_CONNECTION, Control.Choice(options("Auto" to R.string.carlink_engine_option_automatic, "H.264" to "H.264",
                "H.265" to "H.265"),
                { it.aaString("video-codec", "Auto").let { v -> if (v == "H.264" || v == "H.265") v else "Auto" } },
                // Always the canonical value: DiAuto's own picker stored a translated "Auto".
                // Automatic picture may pick the codec (AaSessionSettings.putPicture), so an edit makes Picture Custom.
                { access, value -> access.putAa("video-codec", value) }), Overrides.PICTURE),
        AdvancedSetting("aa_screen_mode", Engine.ANDROID_AUTO, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_aa_screen_mode, R.string.carlink_engine_aa_screen_mode_detail,
            Applies.NOW, aaIntChoice("fullscreen-mode", 1, options(1 to R.string.carlink_engine_option_full_screen,
                3 to R.string.carlink_engine_option_full_screen_avoid_the_notch,
                2 to R.string.carlink_engine_option_keep_the_status_bar, 0 to R.string.carlink_engine_option_keep_both_bars))),
        AdvancedSetting("aa_sw_decode", Engine.ANDROID_AUTO, SettingsCategory.DISPLAY, Tier.ADVANCED,
            R.string.carlink_engine_aa_sw_decode, R.string.carlink_engine_aa_sw_decode_detail,
            Applies.NEXT_CONNECTION, aaToggle("force-software-decoding", false)),
        AdvancedSetting("aa_view_mode", Engine.ANDROID_AUTO, SettingsCategory.DISPLAY, Tier.LAB,
            R.string.carlink_engine_aa_view_mode, R.string.carlink_engine_aa_view_mode_detail,
            // Automatic picture may pick SurfaceView (AaSessionSettings.putPicture), so an edit makes Picture Custom.
            Applies.NOW, aaIntChoice("view-mode", 1, options(0 to R.string.carlink_engine_option_surfaceview,
                1 to R.string.carlink_engine_option_textureview, 2 to R.string.carlink_engine_option_opengl)), Overrides.PICTURE),
        AdvancedSetting("aa_sw_decoder", Engine.ANDROID_AUTO, SettingsCategory.DISPLAY, Tier.LAB,
            R.string.carlink_engine_aa_sw_decoder, R.string.carlink_engine_aa_sw_decoder_detail,
            Applies.NEXT_CONNECTION, aaIntChoice("software-video-decoder", 1, options(0 to R.string.carlink_engine_option_own,
                1 to R.string.carlink_engine_option_built_in_ffmpeg))),

        // ---------- Android Auto: sound and voice ----------
        AdvancedSetting("aa_sink", Engine.ANDROID_AUTO, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_aa_sink, R.string.carlink_engine_aa_sink_detail,
            Applies.NEXT_CONNECTION, aaToggle("enable-audio-sink", true)),
        AdvancedSetting("aa_separate", Engine.ANDROID_AUTO, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_aa_separate, R.string.carlink_engine_aa_separate_detail,
            Applies.NEXT_CONNECTION, aaToggle("separate-audio-streams", false)),
        AdvancedSetting("aa_static_focus", Engine.ANDROID_AUTO, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_aa_static_focus, R.string.carlink_engine_aa_static_focus_detail,
            Applies.NEXT_CONNECTION, aaToggle("static-audio-focus", false)),
        AdvancedSetting("aa_playback_focus", Engine.ANDROID_AUTO, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_aa_playback_focus, R.string.carlink_engine_aa_playback_focus_detail,
            Applies.NEXT_CONNECTION, aaIntChoice("playback-focus-mode", 0, options(0 to R.string.carlink_engine_option_automatic,
                1 to R.string.carlink_engine_option_always, 2 to R.string.carlink_engine_option_never))),
        // #86: DiAuto's audio buffer (AudioTrack size = minimum × this; directions and Assistant are capped at 4×).
        AdvancedSetting("aa_audio_buffer", Engine.ANDROID_AUTO, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_aa_audio_buffer, R.string.carlink_engine_aa_audio_buffer_detail,
            Applies.NEXT_CONNECTION, aaIntChoice("audio-latency-multiplier", 8, options(1 to R.string.carlink_engine_option_1x_shortest_delay, 2 to "2×",
                4 to "4×", 8 to R.string.carlink_engine_option_8x_default_steadiest))),
        // #86: chunks waiting for the buffer; when full the phone's stream is slowed instead of piling up delay. 0 = unbounded.
        AdvancedSetting("aa_audio_queue", Engine.ANDROID_AUTO, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_aa_audio_queue, R.string.carlink_engine_aa_audio_queue_detail,
            Applies.NEXT_CONNECTION, aaIntChoice("audio-queue-capacity", 50, options(10 to R.string.carlink_engine_option_10_chunks_shortest_delay,
                20 to R.string.carlink_engine_option_20_chunks, 50 to R.string.carlink_engine_option_50_chunks_default,
                0 to R.string.carlink_engine_option_unlimited))),
        // Music, directions and Assistant volume are CarLink's Sound levels (UnifiedSettings), written each session.
        AdvancedSetting("aa_mic_source", Engine.ANDROID_AUTO, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_aa_mic_source, R.string.carlink_engine_aa_mic_source_detail,
            Applies.NOW, aaIntChoice("mic-input-source", 0, options(0 to R.string.carlink_engine_option_automatic,
                1 to R.string.carlink_engine_option_raw_microphone, 2 to R.string.carlink_engine_option_voice_recognition,
                3 to R.string.carlink_engine_option_voice_communication, 4 to R.string.carlink_engine_option_bluetooth_headset))),
        AdvancedSetting("aa_mic_aec", Engine.ANDROID_AUTO, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_aa_mic_aec, R.string.carlink_engine_aa_mic_aec_detail,
            Applies.NOW, aaToggle("mic-echo-canceler", false)),
        AdvancedSetting("aa_mic_ns", Engine.ANDROID_AUTO, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_aa_mic_ns, R.string.carlink_engine_aa_mic_ns_detail,
            Applies.NOW, aaToggle("mic-noise-suppressor", false)),
        AdvancedSetting("aa_mic_agc", Engine.ANDROID_AUTO, SettingsCategory.SOUND, Tier.ADVANCED,
            R.string.carlink_engine_aa_mic_agc, R.string.carlink_engine_aa_mic_agc_detail,
            Applies.NOW, aaToggle("mic-auto-gain-control", false)),
        AdvancedSetting("aa_aac", Engine.ANDROID_AUTO, SettingsCategory.SOUND, Tier.LAB,
            R.string.carlink_engine_aa_aac, R.string.carlink_engine_aa_aac_detail,
            Applies.NEXT_CONNECTION, aaToggle("use-aac-audio", false)),

        // ---------- Android Auto: car, connection, lab ----------
        AdvancedSetting("aa_rotary", Engine.ANDROID_AUTO, SettingsCategory.CAR, Tier.ADVANCED,
            R.string.carlink_engine_aa_rotary, R.string.carlink_engine_aa_rotary_detail,
            Applies.NEXT_CONNECTION, aaToggle("enable-rotary", false)),
        AdvancedSetting("aa_media_keys", Engine.ANDROID_AUTO, SettingsCategory.CAR, Tier.ADVANCED,
            R.string.carlink_engine_aa_media_keys, R.string.carlink_engine_aa_media_keys_detail,
            Applies.NOW, aaIntChoice("media-key-routing", 0, options(0 to R.string.carlink_engine_option_always,
                1 to R.string.carlink_engine_option_unless_bluetooth_audio_is_on, 2 to R.string.carlink_engine_option_never))),
        AdvancedSetting("aa_version_exchange", Engine.ANDROID_AUTO, SettingsCategory.CONNECTION, Tier.LAB,
            R.string.carlink_engine_aa_version_exchange, R.string.carlink_engine_aa_version_exchange_detail,
            Applies.NEXT_CONNECTION, aaToggle("native-wifi-version-exchange", false)),
        AdvancedSetting("aa_p2p_24", Engine.ANDROID_AUTO, SettingsCategory.CONNECTION, Tier.LAB,
            R.string.carlink_engine_aa_p2p_24, R.string.carlink_engine_aa_p2p_24_detail,
            Applies.NEXT_CONNECTION, aaToggle("debug-force-p2p-band-24", false)),
        AdvancedSetting("aa_quick_reconnect", Engine.ANDROID_AUTO, SettingsCategory.CONNECTION, Tier.LAB,
            R.string.carlink_engine_aa_quick_reconnect, R.string.carlink_engine_aa_quick_reconnect_detail,
            Applies.NEXT_CONNECTION, aaToggle(QuickReconnectPolicy.HOST_KEY, false)),
        AdvancedSetting("aa_fps_counter", Engine.ANDROID_AUTO, SettingsCategory.GENERAL, Tier.LAB,
            R.string.carlink_engine_aa_fps_counter, R.string.carlink_engine_aa_fps_counter_detail, Applies.NOW, aaToggle("show-fps-counter", false)),
        AdvancedSetting("aa_low_latency", Engine.ANDROID_AUTO, SettingsCategory.GENERAL, Tier.LAB,
            R.string.carlink_engine_aa_low_latency, R.string.carlink_engine_aa_low_latency_detail, Applies.NEXT_CONNECTION, aaToggle("debug-video-low-latency", false)),
    )

    fun forCategory(category: SettingsCategory, showAdvanced: Boolean, lab: Boolean): List<AdvancedSetting> =
        all.filter { it.category == category && ((it.tier == Tier.ADVANCED && showAdvanced) || (it.tier == Tier.LAB && lab)) }
}
