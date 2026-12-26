package com.carlink.core.connection

import android.content.Context
import com.carlink.core.settings.AudioDelay
import com.carlink.core.settings.AudioLevels
import com.carlink.core.settings.DayNight
import com.carlink.core.settings.InterfaceSize
import com.carlink.core.settings.Picture
import com.carlink.core.settings.UnifiedSettings
import com.carlink.core.settings.VehicleProfile
import com.carlink.core.settings.WheelKeys
import com.carlink.core.settings.WifiDetails
import com.carlink.core.settings.WirelessPath
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.AppAppearance
import com.shilapi.xcertplay.CarPlayHostIntegration
import com.shilapi.xcertplay.CarPlayNightMode
import com.shilapi.xcertplay.CarPlayNightSchedule
import com.shilapi.xcertplay.hud.BydOemClusterHold
import com.shilapi.xcertplay.media.MediaAudioBuffer
import com.shilapi.xcertplay.media.HostAudio
import com.shilapi.xcertplay.hud.BydOutputSettings
import com.shilapi.xcertplay.network.CarHotspotSettings
import com.shilapi.xcertplay.orchestration.ManualHotspotValidation
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode

/**
 * Everything CarLink writes into DiPlay for one session (or, with no path, after a settings
 * change). Null means "leave DiPlay's value alone". Built by [CarPlaySettingsPolicy.map], written
 * by [CarPlaySettingsPolicy.apply]. DiPlay reads all of it from its preferences when the host
 * opens (DIPLAY.md §6: "every connection setting is read from SharedPreferences").
 */
data class CarPlayEngineSettings(
    /** DiPlay's Wi-Fi backend for [WirelessPath]; null without a session path. */
    val wirelessMode: WirelessHotspotMode?,
    val displayScalePercent: Int?,
    val fps: Int?,
    /** DiPlay's HEVC switch; false only when Automatic picture found no hardware HEVC decoder ([PicturePolicy]). */
    val hevc: Boolean? = null,
    /** DiPlay's Direct video output; true only when Automatic picture found slow hardware ([PicturePolicy]). */
    val directVideoOutput: Boolean? = null,
    val widthPhysicalMm: Int?,
    /** DiPlay's night-mode key: system, day, night or schedule. */
    val nightModeKey: String,
    /** Under "system": the stereo's headlight signal first (Automatic), or only Android's dark theme (System). */
    val followStereoNight: Boolean = true,
    val nightStartMinute: Int,
    val nightEndMinute: Int,
    /** DiPlay's `app_appearance` key (dark, light or auto): its own screens follow CarLink's theme. */
    val appearanceKey: String = AppAppearance.DARK.key,
    val rightHandDrive: Boolean,
    val carBluetoothAudio: Boolean,
    /** DiPlay's music buffer per transport, from [AudioDelay] (`MediaAudioBuffer` presets). */
    val wiredMediaBufferMillis: Int = MediaAudioBuffer.DEFAULT_MILLIS,
    val wirelessMediaBufferMillis: Int = MediaAudioBuffer.DEFAULT_MILLIS,
    /** iAP2 location; only with the permission, so the host never asks before a start (F17). */
    val locationReporting: Boolean,
    /** Mirrored as they are, so DiPlay never keeps details CarLink no longer has (F17). */
    val carHotspot: WifiDetails,
    val homeWifi: WifiDetails,
    val vehicle: CarPlayVehicleSettings,
    /** Learned steering-wheel buttons, physical key code → standard key code ([WheelKeys.remap]), for the CarPlay screen. */
    val wheelKeyRemap: Map<Int, Int> = emptyMap(),
    /** Learned navigation buttons (left to home), physical key codes: CarPlay's knob takes them even on a touchscreen. */
    val wheelKnobKeys: Set<Int> = emptySet(),
    /** DiPlay answers and ends CarPlay calls with the call keys (`BydOutputSettings.carPlayCallControls`). */
    val callKeys: Boolean = false,
    /** Levels in dB for DiPlay's media, navigation (and Siri) and call streams, and the call microphone. */
    val mediaLevelDb: Int = 0,
    val navigationLevelDb: Int = 0,
    val callLevelDb: Int = 0,
    val micGainDb: Int = 0,
    /** Calls play as media (DiPlay's "Calls through the media output", `AirPlayPersistence.saveCallMediaOutput`, GitHub #32). */
    val callAudioAsMedia: Boolean = false,
    val resumeMusic: Boolean = false,
    /** Sign with this device's MFi chip ([BoardMfi]); [boardMfiPath] empty starts a search. */
    val useBoardMfi: Boolean = false,
    val boardMfiPath: String = "",
    /** Music lowered during navigation prompts (`HostAudio.duckMediaForPrompts`, GitHub #83). */
    val duckMusicForDirections: Boolean = true,
    /** Same Wi-Fi over this screen's Ethernet: DiPlay attaches to that interface, not to Wi-Fi (#87). */
    val sameWifiWired: Boolean = false,
    /** Stream types per DiPlay audio channel for a stereo that sorts sources by stream (Joying, [QzdHeadUnit.audioStreams]). */
    val legacyStreamTypes: Map<String, Int> = emptyMap(),
    /** Why a Picture preset was cut to what this screen's decoder carries ([PicturePolicy.fitCarPlay], #126); logged when written. */
    val pictureNote: String? = null,
    /**
     * Custom's cut for this session only (`CarPlayHostIntegration.sessionPicture`, #126): the stored
     * values stay the driver's. Null when nothing is cut; [CarPlaySettingsPolicy.apply] always sets it,
     * so a cut never outlives its session's write.
     */
    val sessionPicture: CarPlayHostIntegration.SessionPicture? = null,
)

/** DiPlay's stored picture (size, frame rate, HEVC switch), which Custom keeps unless the decoder cannot carry it (#126). */
data class StoredCarPlayPicture(val scalePercent: Int, val fps: Int, val hevc: Boolean)

/** The vehicle-profile part of [CarPlayEngineSettings] (DIPLAY.md §12, F5). */
data class CarPlayVehicleSettings(
    /** `CarPlayHostIntegration.vehicleIntegrations`: BYD bridges, wheel codes, adb helpers. */
    val integrations: Boolean,
    /** BYD HUD/cluster turn-by-turn output (`BydOutputSettings.navigation_enabled`, default on in DiPlay). */
    val navigationOutput: Boolean,
    /**
     * Switch off every other BYD output and dashboard feature (battery, wheel speed, video while
     * parked, cluster/HUD song, calls, OEM cluster hold, cluster map, centre map, adb cluster,
     * car-hotspot adb auto-start). False leaves the driver's own choices (BYD profile).
     */
    val forceBydExtrasOff: Boolean,
    /** BYD: CarPlay gets the car's battery (DiPlay's `battery_to_iphone`), from Share battery (#115). */
    val shareBattery: Boolean = false,
    val chargingPlugs: com.carlink.core.ev.EvPlugs = com.carlink.core.ev.EvPlugs.CCS2_TYPE2,
    /** The car brand the iPhone shows (DiPlay's `oem_label`, which defaults to "BYD"). */
    val oemLabel: String,
    /** Saved labels that are a default, not a driver's choice, and may be replaced by [oemLabel]. */
    val replaceableOemLabels: Set<String>,
)

/**
 * CarLink's colour theme. The app owns it (its own screen preferences), so it reaches the backend
 * through [CarPlaySettingsPolicy.appearance].
 */
enum class CarLinkAppearance { FOLLOW_SYSTEM, DARK, LIGHT }

/** Pure translation from CarLink's settings to DiPlay's, so every rule is unit tested. */
object CarPlaySettingsPolicy {

    /**
     * CarLink's theme at the time of a write; the app sets it at start-up. The default, dark,
     * is DiPlay's own default, so a host that never sets it changes nothing.
     */
    @Volatile
    var appearance: () -> CarLinkAppearance = { CarLinkAppearance.DARK }

    /** "Resume music after reconnecting", as last written by [apply]; read at each first picture. */
    @Volatile
    var resumeMusic: Boolean = false
        private set

    private const val DIPLAY_PREFS = "xcertplay_airplay"
    private const val CLEAR_PROMPTS_DEFAULTED = "carlink_clear_prompts_defaulted"

    /** DiPlay's own default OEM label (AirPlayPersistence.DEFAULT_OEM_LABEL, DIPLAY.md §12 row 15). */
    const val DIPLAY_DEFAULT_OEM_LABEL = "BYD"

    /** The screen width told to the iPhone for [size]; null leaves DiPlay's own (Custom). */
    /** The switcher's Custom size range for CarPlay (DiPlay accepts 100-400 mm in 5 mm steps). */
    /** DiPlay's whole range (AirPlayDisplaySettings sanitizes the saved width to it). */
    val CUSTOM_WIDTH_RANGE_MM = com.shilapi.xcertplay.airplay.AirPlayDisplaySettings.MIN_WIDTH_PHYSICAL_MM..
        com.shilapi.xcertplay.airplay.AirPlayDisplaySettings.MAX_WIDTH_PHYSICAL_MM

    /**
     * The widths each session declares as areas, so the switcher changes size live: the presets, the saved
     * width and its neighbours 5 and 10 % either way (the switcher's steps), so stepping around a custom size stays
     * live. Kept short: every width is one more view area in the iPhone's display description.
     */
    fun liveWidthsMm(savedMm: Int): List<Int> {
        val percent = percentForWidth(savedMm)
        return (InterfaceSize.entries.mapNotNull(::widthMm) + savedMm +
            listOf(-10, -5, 5, 10).map { widthForPercent(percent + it) }).distinct()
    }

    /**
     * The switcher's Custom size for CarPlay as a percent, the unit Android Auto's uses: 100 % is Small
     * (220 mm), and CarPlay draws larger in proportion as the width it is told shrinks.
     */
    fun percentForWidth(widthMm: Int): Int = Math.round(SIZE_PERCENT_BASE_MM * 100f / widthMm)

    fun widthForPercent(percent: Int): Int =
        Math.round(SIZE_PERCENT_BASE_MM * 100f / percent.coerceAtLeast(1)).coerceIn(CUSTOM_WIDTH_RANGE_MM)

    private const val SIZE_PERCENT_BASE_MM = 220

    /** DiPlay's whole width range (400 to 100 mm) as percents: about 55 to 220 %. */
    val CUSTOM_PERCENT_RANGE: IntRange get() = percentForWidth(CUSTOM_WIDTH_RANGE_MM.last)..percentForWidth(CUSTOM_WIDTH_RANGE_MM.first)

    fun widthMm(size: InterfaceSize): Int? = when (size) {
        // Shifted up two steps on 2026-11-18 (the driver's call on the tablet): 350 and 300 mm drew
        // CarPlay too small to use, so Small starts at 220 mm. Android Auto shifted one step (AaSessionSettings).
        InterfaceSize.SMALL -> 220
        InterfaceSize.MEDIUM -> 180 // #83: 220 was still small on a 10" stereo
        InterfaceSize.LARGE -> 150
        InterfaceSize.EXTRA_LARGE -> 120
        InterfaceSize.CUSTOM -> null
    }

    fun map(
        settings: UnifiedSettings,
        path: WirelessPath?,
        profile: VehicleProfile,
        fineLocationGranted: Boolean,
        brandName: String = "CarLink",
        picture: PictureChoice = PicturePolicy.ENGINE_DEFAULTS,
        appearance: CarLinkAppearance = runCatching { this.appearance() }.getOrDefault(CarLinkAppearance.DARK),
        audioStreams: Map<String, Int> = emptyMap(),
        /** This screen's decoders, so a Picture preset or Custom never asks for more than they carry (#126); null: no probe. */
        decoder: DeviceCapabilities? = null,
        /** DiPlay's stored picture under Custom, cut for this session where [decoder] reports less ([customCut]); null leaves it. */
        customPicture: StoredCarPlayPicture? = null,
    ): CarPlayEngineSettings {
        // Picture and size: v1's settings mapping (verified correct, F17); Automatic follows the
        // device's decoder ([PicturePolicy]: DiPlay's own 100 % / 30 fps unless the decoder needs less).
        // The presets are cut to what this screen's decoder carries ([PicturePolicy.fitCarPlay], #126).
        val preset = when (settings.picture) {
            Picture.AUTOMATIC, Picture.CUSTOM -> null
            Picture.BEST -> PicturePolicy.fitCarPlay(decoder, 100, 60)
            Picture.BALANCED -> PicturePolicy.fitCarPlay(decoder, 100, 30)
            Picture.LIGHT -> PicturePolicy.fitCarPlay(decoder, 75, 30)
        }
        val custom = if (settings.picture == Picture.CUSTOM) customPicture?.let { customCut(decoder, it) } else null
        val (scale, fps) = when (settings.picture) {
            Picture.AUTOMATIC -> picture.carPlayScalePercent to picture.carPlayFps
            Picture.CUSTOM -> null to null // never saved: a cut goes to sessionPicture
            else -> preset?.scalePercent to preset?.fps
        }
        val widthMm = widthMm(settings.interfaceSize)
        val byd = profile == VehicleProfile.BYD_DILINK
        return CarPlayEngineSettings(
            wirelessMode = when (path) {
                WirelessPath.SAME_WIFI -> WirelessHotspotMode.EXISTING_WIFI
                WirelessPath.CAR_HOTSPOT -> WirelessHotspotMode.MANUAL
                WirelessPath.WIFI_DIRECT -> WirelessHotspotMode.WIFI_P2P
                WirelessPath.HEADUNIT_SERVER, null -> null // Android Auto only
            },
            displayScalePercent = scale,
            fps = fps,
            hevc = when (settings.picture) {
                Picture.AUTOMATIC -> picture.carPlayHevc
                Picture.CUSTOM -> null
                else -> preset?.hevc
            },
            directVideoOutput = if (settings.picture == Picture.AUTOMATIC) picture.carPlayDirectVideo else null,
            widthPhysicalMm = widthMm,
            followStereoNight = settings.dayNight != DayNight.SYSTEM,
            nightModeKey = when (settings.dayNight) {
                DayNight.AUTOMATIC, DayNight.SYSTEM -> "system"
                DayNight.DAY -> "day"
                DayNight.NIGHT -> "night"
                DayNight.SCHEDULE -> "schedule"
            },
            nightStartMinute = settings.nightStartMinute,
            nightEndMinute = settings.nightEndMinute,
            // DiPlay's chrome (the CarPlay menu, waiting screen and panels) in CarLink's theme.
            // "Auto" follows the car's day/night as CarPlay does: the live CarPlay night mode,
            // else the night mode above, which is the system's under CarLink's Automatic.
            appearanceKey = when (appearance) {
                CarLinkAppearance.FOLLOW_SYSTEM -> AppAppearance.AUTO.key
                CarLinkAppearance.DARK -> AppAppearance.DARK.key
                CarLinkAppearance.LIGHT -> AppAppearance.LIGHT.key
            },
            rightHandDrive = settings.rightHandDrive,
            carBluetoothAudio = settings.soundThroughCarBluetooth,
            // Wired USB has no radio gaps, so Low can go short; wireless keeps DiPlay's 300 ms floor.
            wiredMediaBufferMillis = when (settings.audioDelay) {
                AudioDelay.LOW -> 100
                AudioDelay.NORMAL -> MediaAudioBuffer.DEFAULT_MILLIS
                AudioDelay.HIGH, AudioDelay.VERY_HIGH -> 500
            },
            wirelessMediaBufferMillis = when (settings.audioDelay) {
                AudioDelay.LOW, AudioDelay.NORMAL -> MediaAudioBuffer.DEFAULT_MILLIS
                AudioDelay.HIGH -> MediaAudioBuffer.MOST_STABLE_MILLIS
                // Wi-Fi that stops for more than a second (#97); a pause on the iPhone still stops music at once.
                AudioDelay.VERY_HIGH -> MediaAudioBuffer.VERY_HIGH_MILLIS
            },
            // F17: CarLink defaults this on, DiPlay off; without the permission the host would ask
            // before every start and save false, and CarLink would write true again.
            locationReporting = settings.sendCarLocation && fineLocationGranted,
            carHotspot = settings.carHotspot,
            homeWifi = settings.homeWifi,
            vehicle = CarPlayVehicleSettings(
                integrations = byd,
                // F5: DiPlay and UnifiedSettings both default the BYD output on; only BYD keeps it.
                navigationOutput = byd && settings.bydDirections,
                forceBydExtrasOff = !byd,
                shareBattery = byd && settings.shareBattery,
                chargingPlugs = settings.chargingPlugs,
                oemLabel = if (byd) DIPLAY_DEFAULT_OEM_LABEL else brandName,
                replaceableOemLabels = setOf(DIPLAY_DEFAULT_OEM_LABEL, brandName, ""),
            ),
            wheelKeyRemap = WheelKeys.remap(settings.wheelKeys),
            wheelKnobKeys = WheelKeys.carPlayKnobKeys(settings.wheelKeys),
            // Only CarLink sets it (no CarLink screen shows DiPlay's switch): on exactly when a call key is learned.
            callKeys = WheelKeys.needsCarPlayCallKeys(settings.wheelKeys),
            mediaLevelDb = settings.mediaLevelDb,
            navigationLevelDb = settings.navigationLevelDb,
            callLevelDb = settings.callLevelDb,
            micGainDb = settings.micGainDb,
            callAudioAsMedia = settings.callAudioAsMedia,
            resumeMusic = settings.resumeMusic,
            useBoardMfi = settings.useBoardMfi,
            boardMfiPath = settings.boardMfiPath,
            duckMusicForDirections = settings.duckMusicForDirections,
            sameWifiWired = settings.sameWifiWired,
            legacyStreamTypes = audioStreams,
            pictureNote = custom?.note ?: preset?.note?.let { "Picture ${settings.picture.name.lowercase()}: $it" },
            sessionPicture = custom?.let { CarPlayHostIntegration.SessionPicture(it.scalePercent, it.fps, it.hevc) },
        )
    }

    /** Only what Custom must change this session: null fields keep DiPlay's stored value. */
    private data class CustomCut(val scalePercent: Int?, val fps: Int?, val hevc: Boolean?, val note: String)

    /**
     * Custom keeps DiPlay's stored picture; where the decoder reports less ([PicturePolicy.fitCustomCarPlay])
     * this session runs at what it reports (#126: an Advanced edit made Custom from a stale 100 % / HEVC,
     * which the FYT unit's decoder could not open). The stored values are never changed, so the driver's
     * choice stays theirs to keep or change.
     */
    private fun customCut(decoder: DeviceCapabilities?, stored: StoredCarPlayPicture): CustomCut? {
        val fit = PicturePolicy.fitCustomCarPlay(decoder, stored.scalePercent, stored.fps, stored.hevc)
        val note = fit.note ?: return null
        return CustomCut(fit.scalePercent.takeIf { it != stored.scalePercent }, fit.fps.takeIf { it != stored.fps },
            fit.hevc.takeIf { it != stored.hevc }, "Picture custom: $note (this session; the saved values stay)")
    }

    /**
     * Share battery for CarPlay: one CarLink switch serves both engines, so it overwrites a choice
     * made in DiPlay before. Also called when the driver changes the switch, so it holds before the
     * next CarPlay start.
     */
    fun applyBattery(context: Context, share: Boolean, plugs: com.carlink.core.ev.EvPlugs) {
        if (BydOutputSettings.batteryToIphone(context) != share) BydOutputSettings.setBatteryToIphone(context, share)
        val connectors = com.shilapi.xcertplay.transport.EvChargingConnectors.valueOf(plugs.name)
        if (BydOutputSettings.chargingConnectors(context) != connectors) BydOutputSettings.setChargingConnectors(context, connectors)
    }

    /**
     * Writes [values] into DiPlay's preferences and the process-wide host hooks, before the host
     * opens. Call off the main thread: some of DiPlay's setters commit synchronously.
     */
    fun apply(context: Context, values: CarPlayEngineSettings) {
        values.wirelessMode?.let { AirPlayPersistence.saveWirelessHotspotMode(context, it) }
        values.pictureNote?.let { com.carlink.core.diagnostics.EventLog.add("CarLink", it) }
        values.displayScalePercent?.let { AirPlayPersistence.saveDisplayScalePercent(context, it) }
        values.fps?.let { AirPlayPersistence.saveFps(context, it) }
        values.hevc?.let { AirPlayPersistence.saveHevcEnabled(context, it) }
        values.directVideoOutput?.let { AirPlayPersistence.saveDirectVideoOutput(context, it) }
        CarPlayHostIntegration.sessionPicture = com.carlink.core.settings.CarPlaySoftwareVideo.prepare(context, values.sessionPicture,
            AirPlayPersistence.loadDisplayScalePercent(context), AirPlayPersistence.loadFps(context)) { // #175
            CarPlayHostIntegration.offersHevc(context, values.sessionPicture?.hevc)
        }
        values.widthPhysicalMm?.let { AirPlayPersistence.saveWidthPhysicalMm(context, it) }
        CarPlayHostIntegration.followStereoNight = values.followStereoNight
        AirPlayPersistence.saveCarPlayNightMode(context, CarPlayNightMode.fromKey(values.nightModeKey))
        AirPlayPersistence.saveAppAppearance(context, AppAppearance.fromKey(values.appearanceKey))
        runCatching {
            AirPlayPersistence.saveCarPlayNightSchedule(context, CarPlayNightSchedule(values.nightStartMinute, values.nightEndMinute))
        }
        AirPlayPersistence.saveRightHandDrive(context, values.rightHandDrive)
        AirPlayPersistence.saveCarBluetoothAudio(context, values.carBluetoothAudio)
        AirPlayPersistence.saveCallMediaOutput(context, values.callAudioAsMedia)
        AirPlayPersistence.saveMediaBufferMillis(context, wireless = true, millis = values.wirelessMediaBufferMillis)
        AirPlayPersistence.saveMediaBufferMillis(context, wireless = false, millis = values.wiredMediaBufferMillis)
        AirPlayPersistence.saveLocationReportingEnabled(context, values.locationReporting)

        // Car hotspot: name, password and the security they imply. The band and channel are the
        // driver's (DiPlay menu) and are no longer forced to AUTO on every write (F17).
        AirPlayPersistence.saveManualHotspotSsid(context, values.carHotspot.ssid)
        AirPlayPersistence.saveManualHotspotPassphrase(context, values.carHotspot.password)
        AirPlayPersistence.saveManualHotspotSecurity(context, ManualHotspotValidation.securityFor(values.carHotspot.password))
        // Same Wi-Fi: always CarLink's values, also when cleared (F17: stale details).
        AirPlayPersistence.saveExistingWifiCredentials(context, values.homeWifi.ssid, values.homeWifi.password)
        // DiPlay's explicit interface skips its Wi-Fi checks; empty keeps its own Wi-Fi selection.
        AirPlayPersistence.saveExistingWifiInterface(context,
            if (values.sameWifiWired) WiredNetwork.interfaceName(context).orEmpty() else "")

        // #83: over USB the iPhone chose 8 kHz phone-quality PCM for directions and Siri's replies, the lowest
        // rate offered. DiPlay's opt-in stops offering 8 and 16 kHz there (24 kHz in a BYD, DiPlay #1186).
        // CarLink turns it on once; the Advanced switch (cp_clear_prompts) can turn it off again.
        val diPlayPrefs = context.getSharedPreferences(DIPLAY_PREFS, Context.MODE_PRIVATE)
        if (!diPlayPrefs.getBoolean(CLEAR_PROMPTS_DEFAULTED, false)) {
            AirPlayPersistence.saveSpeechWithout8And16Khz(context, true)
            diPlayPrefs.edit().putBoolean(CLEAR_PROMPTS_DEFAULTED, true).apply()
        }

        CarPlayHostIntegration.liveSizeWidthsMm = liveWidthsMm(AirPlayPersistence.loadWidthPhysicalMm(context))
        CarPlayHostIntegration.keyRemap = values.wheelKeyRemap
        CarPlayHostIntegration.knobKeys = values.wheelKnobKeys
        // Read by each new audio stream and microphone; null hooks leave DiPlay's audio untouched.
        HostAudio.playbackPcm = AudioLevels.carPlayPlayback(values.mediaLevelDb, values.navigationLevelDb, values.callLevelDb)
        HostAudio.microphonePcm = AudioLevels.pcmGain(values.micGainDb)
        HostAudio.duckMediaForPrompts = values.duckMusicForDirections
        HostAudio.legacyStreamTypes = values.legacyStreamTypes
        resumeMusic = values.resumeMusic
        if (BydOutputSettings.carPlayCallControls(context) != values.callKeys) {
            BydOutputSettings.setCarPlayCallControls(context, values.callKeys)
        }

        val vehicle = values.vehicle
        CarPlayHostIntegration.vehicleIntegrations = vehicle.integrations
        BydOutputSettings.setEnabled(context, vehicle.navigationOutput)
        if (!vehicle.forceBydExtrasOff) applyBattery(context, vehicle.shareBattery, vehicle.chargingPlugs)
        if (vehicle.forceBydExtrasOff) {
            // Written only when on: several of DiPlay's setters commit synchronously.
            fun off(isOn: (Context) -> Boolean, set: (Context, Boolean) -> Unit) { if (isOn(context)) set(context, false) }
            off(BydOutputSettings::batteryToIphone, BydOutputSettings::setBatteryToIphone)
            off(BydOutputSettings::wheelSpeedToIphone, BydOutputSettings::setWheelSpeedToIphone)
            off(BydOutputSettings::videoWhileParked, BydOutputSettings::setVideoWhileParked)
            off(BydOutputSettings::clusterSong, BydOutputSettings::setClusterSong)
            off(BydOutputSettings::hudSong, BydOutputSettings::setHudSong)
            off(BydOutputSettings::carPlayCalls, BydOutputSettings::setCarPlayCalls)
            off(AirPlayPersistence::loadClusterMapEnabled, AirPlayPersistence::saveClusterMapEnabled)
            off(AirPlayPersistence::loadCenterMapOverlay, AirPlayPersistence::saveCenterMapOverlay)
            off(AirPlayPersistence::loadAdbClusterEnabled, AirPlayPersistence::saveAdbClusterEnabled)
            off(CarHotspotSettings::enabled, CarHotspotSettings::setEnabled)
            if (BydOutputSettings.oemClusterHold(context) != BydOemClusterHold.OFF) {
                BydOutputSettings.setOemClusterHold(context, BydOemClusterHold.OFF)
            }
        }
        BoardMfi.select(context, values.useBoardMfi, values.boardMfiPath)
        // Replace only a default label, so a name the driver typed in the CarPlay menu stays.
        if (AirPlayPersistence.loadOemLabel(context) in vehicle.replaceableOemLabels) {
            AirPlayPersistence.saveOemLabel(context, vehicle.oemLabel)
        }
    }
}
