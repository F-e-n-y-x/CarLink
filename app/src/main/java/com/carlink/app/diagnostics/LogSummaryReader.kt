package com.carlink.app.diagnostics

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import com.carlink.app.R
import com.carlink.app.ui.UiPreferences
import com.carlink.app.ui.settings.audioDelayLabelRes
import com.carlink.app.ui.settings.carLinkScaleLabelRes
import com.carlink.app.ui.settings.chargingPlugsLabelRes
import com.carlink.app.ui.settings.clockText
import com.carlink.app.ui.settings.connectionMethodLabelRes
import com.carlink.app.ui.settings.dayNightLabelRes
import com.carlink.app.ui.settings.interfaceSizeLabelRes
import com.carlink.app.ui.settings.layoutLabelRes
import com.carlink.app.ui.settings.pictureLabelRes
import com.carlink.app.ui.settings.renderingLabelRes
import com.carlink.app.ui.settings.themeLabelRes
import com.carlink.core.connection.WifiDirectSupport
import com.carlink.core.core.Engine
import com.carlink.core.detect.ExternalBluetoothProbe
import com.carlink.core.detect.SystemProps
import com.carlink.core.ev.EvCarModel
import com.carlink.core.settings.AdvancedSettings
import com.carlink.core.settings.AppLanguage
import com.carlink.core.settings.CarBrandStore
import com.carlink.core.settings.CarLinkPreferences
import com.carlink.core.settings.Control
import com.carlink.core.settings.DayNight
import com.carlink.core.settings.EngineAccess
import com.carlink.core.settings.InterfaceSize
import com.carlink.core.settings.Overrides
import com.carlink.core.settings.Picture
import com.carlink.core.settings.SameWifiNetworks
import com.carlink.core.settings.UnifiedSettingsStore
import com.carlink.core.settings.WifiEnvironmentReader
import com.shilapi.xcertplay.network.CarHotspotStatus
import java.util.TimeZone
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/**
 * Reads this stereo for [LogSummary]. Every part is on its own: one that throws, or does not answer
 * in [PART_TIMEOUT_MS] (a frozen Android Auto process, a hung system service), says "unknown" and the
 * rest of the log is written as always. Call off the main thread.
 */
internal object LogSummaryReader {
    private const val PART_TIMEOUT_MS = 2_000L

    /** [events] of the earlier processes and this one; [hide] what no line may show; [carPlay], [androidAuto] and [carLink] are the file's lines, [logcat] its last block. */
    fun block(context: Context, hide: PrivateNames, events: ConnectionLog.Events, carLink: List<LogLine>, carPlay: List<LogLine>, androidAuto: List<LogLine>,
              logcat: String): String {
        val zone = TimeZone.getDefault()
        val now = System.currentTimeMillis()
        val processAge = SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
        val parts = listOf(
            part("Android") { LogSummary.stereo(Build.VERSION.RELEASE.orEmpty(), Build.VERSION.SDK_INT, "${AppInfo.manufacturer} ${AppInfo.model}", chip()) },
            part("Connection tries") { LogSummary.tryLines(LogSummary.tries(events.earlier, events.current), processAge, now, zone, hide) },
            part("Phone") { LogSummary.phones(ConnectionLog.merge(carPlay, androidAuto)) },
            part("Settings changed from their defaults") {
                val androidAuto = guarded(PART_TIMEOUT_MS / 2) { EngineAccess(context).also { check(it.loadAndroidAuto()) } }
                LogSummary.settings(settingRows(context, androidAuto), settingRows(DefaultsContext(context), null), androidAutoRead = androidAuto != null)
            },
            part("Wi-Fi") { LogSummary.wifi(wifi(context)) },
            part("Other CarPlay/Android Auto apps") { otherApps(context) },
            part("CarLink's processes ended before") { LogSummary.exits(exits(context), zone) },
            part("This log covers") { LogSummary.coverage(carLink, carPlay, androidAuto, logcat, zone) },
        )
        return LogSummary.compose(parts, hide)
    }

    internal fun part(name: String, read: () -> List<String>): List<String> = guarded(read) ?: listOf("$name: unknown")

    /** [read]'s answer, or null when it threw or took longer than [timeoutMs]. */
    internal fun <T> guarded(read: () -> T): T? = guarded(PART_TIMEOUT_MS, read)

    internal fun <T> guarded(timeoutMs: Long, read: () -> T): T? {
        val task = FutureTask(read)
        return runCatching {
            Thread(task, "carlink-log-summary").apply { isDaemon = true }.start()
            task.get(timeoutMs, TimeUnit.MILLISECONDS)
        }.getOrNull()
    }

    private fun chip(): String = listOfNotNull(
        if (Build.VERSION.SDK_INT >= 31) "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else null,
        SystemProps.get("ro.board.platform"), Build.HARDWARE, Build.BOARD,
    ).map { it.trim() }.filter { it.isNotEmpty() && it != Build.UNKNOWN && it != "unknown unknown" }.distinct().joinToString(" / ")

    // ---- Settings ------------------------------------------------------------------------

    /**
     * CarLink's settings as the rows Settings shows, name to value. Read through [DefaultsContext]
     * the same code gives the defaults, so there is no second list of them to keep right. Network
     * names are never values: only whether one is set. [androidAuto] holds the Android Auto process's own
     * settings once they are read; null for the defaults, or when that process did not answer.
     */
    internal fun settingRows(context: Context, androidAuto: EngineAccess?): List<Pair<String, String>> {
        val stored = context !is DefaultsContext
        val english = AppLanguage.english(context) // the developers read it
        fun s(id: Int) = english.getString(id)
        fun on(value: Boolean) = if (value) "on" else "off"
        fun db(value: Int) = if (value == 0) s(R.string.carlink_settings_level_normal) else "$value dB"
        val store = UnifiedSettingsStore(context)
        val u = store.load()
        val c = CarLinkPreferences(context)
        val ui = UiPreferences(context)
        val rows = mutableListOf(
            s(R.string.carlink_settings_language) to ((if (stored) AppLanguage.current(context) else "").ifEmpty { "the system's" }),
            s(R.string.carlink_settings_method) to s(connectionMethodLabelRes(u.connectionMethod)),
            s(R.string.carlink_settings_hotspot) to if (u.carHotspot.ssid.isEmpty()) "not set" else "set",
            s(R.string.carlink_settings_same_wifi) to "${SameWifiNetworks.all(u).count { it.ssid.isNotEmpty() }} saved",
            s(R.string.carlink_settings_same_wifi_wired) to on(u.sameWifiWired),
            s(R.string.carlink_settings_auto_bluetooth) to on(c.autoConnectBluetooth),
            s(R.string.carlink_settings_auto_usb) to on(c.autoConnectUsb),
            s(R.string.carlink_settings_start_boot) to on(c.startOnBoot),
            s(R.string.carlink_settings_turn_bluetooth_on) to on(c.turnBluetoothOn),
            s(R.string.carlink_settings_pause_zlink) to on(c.pauseZLink),
            s(R.string.carlink_settings_act_as_zlink) to on(c.actAsZLink),
            s(R.string.carlink_settings_use_stereo_bt) to on(c.useStereoBluetooth),
            "Bluetooth chosen on Home" to if (c.useAndroidBluetooth) "this screen's own" else "automatic",
            s(R.string.carlink_settings_external_bt) to on(c.wirelessOnExternalBluetooth),
            s(R.string.carlink_settings_auto_hotspot) to on(c.autoCarHotspot),
            s(R.string.carlink_settings_root) to on(c.rootMode),
            s(R.string.carlink_settings_board_mfi) to on(u.useBoardMfi) + if (u.boardMfiPath.isEmpty()) "" else ", chip on ${u.boardMfiPath}",
            s(R.string.carlink_settings_aa_on_screen) to on(c.androidAutoOnScreen),
            s(R.string.carlink_settings_picture) to s(pictureLabelRes(u.picture)),
            s(R.string.carlink_settings_carplay_size) to s(interfaceSizeLabelRes(u.interfaceSize)),
            s(R.string.carlink_settings_android_auto_size) to s(interfaceSizeLabelRes(u.androidAutoSize)) +
                if (u.androidAutoSize == InterfaceSize.CUSTOM && u.customSizePercent != 100) " ${u.customSizePercent}%" else "",
            s(R.string.carlink_settings_daynight) to s(dayNightLabelRes(u.dayNight)) +
                if (u.dayNight == DayNight.SCHEDULE) " ${clockText(u.nightStartMinute)}-${clockText(u.nightEndMinute)}" else "",
            s(R.string.carlink_settings_sound) to s(if (u.soundThroughCarBluetooth) R.string.carlink_settings_sound_bluetooth else R.string.carlink_settings_sound_carlink),
            s(R.string.carlink_settings_audio_delay) to s(audioDelayLabelRes(u.audioDelay)),
            s(R.string.carlink_settings_call_stream) to s(if (u.callAudioAsMedia) R.string.carlink_settings_call_stream_media else R.string.carlink_settings_call_stream_phone),
            s(R.string.carlink_settings_resume_music) to on(u.resumeMusic),
            s(R.string.carlink_settings_duck_directions) to on(u.duckMusicForDirections),
            s(R.string.carlink_settings_levels) to "media ${db(u.mediaLevelDb)}, navigation ${db(u.navigationLevelDb)}, calls ${db(u.callLevelDb)}",
            s(R.string.carlink_settings_mic_gain) to db(u.micGainDb),
            s(R.string.carlink_settings_driving_side) to s(if (u.rightHandDrive && store.driveSideChosen) R.string.carlink_settings_drive_right else R.string.carlink_settings_drive_left),
            s(R.string.carlink_settings_car_brand) to (CarBrandStore(context).chosen()?.displayName ?: "not chosen"),
            "Steering-wheel buttons learned" to "${u.wheelKeys.size}",
            "Steering-wheel buttons ignored" to "${u.ignoredWheelKeys.size}",
            s(R.string.carlink_settings_aa_back) to on(u.androidAutoBack),
            s(R.string.carlink_settings_location) to on(u.sendCarLocation),
            s(R.string.carlink_settings_byd) to on(u.bydDirections),
            s(R.string.carlink_settings_share_battery) to on(u.shareBattery),
            s(R.string.carlink_settings_ev_model) to (if (u.evModel == EvCarModel.AUTOMATIC) s(R.string.carlink_settings_ev_model_automatic) else u.evModel.label),
            s(R.string.carlink_settings_charging_plugs) to s(chargingPlugsLabelRes(u.chargingPlugs)),
            s(R.string.carlink_about_auto_updates) to on(ui.autoCheckUpdates),
            s(R.string.carlink_about_channel) to s(if (ui.testVersions) R.string.carlink_about_channel_beta else R.string.carlink_about_channel_stable),
            s(R.string.carlink_settings_floating_switcher) to on(ui.floatingSwitcher),
            s(R.string.carlink_settings_layout) to s(layoutLabelRes(ui.uiProfileMode)),
            s(R.string.carlink_settings_carlink_size) to s(carLinkScaleLabelRes(ui.interfaceScale)),
            s(R.string.carlink_settings_appearance) to s(themeLabelRes(ui.themeMode)),
            s(R.string.carlink_settings_rendering) to s(renderingLabelRes(ui.renderingMode)),
        )
        val access = androidAuto ?: EngineAccess(context)
        for (setting in AdvancedSettings.all) {
            if (setting.engine == Engine.ANDROID_AUTO && stored && androidAuto == null) continue
            // Unless the Essential is Custom, CarLink writes these itself: they are not the driver's.
            if (setting.overrides == Overrides.PICTURE && u.picture != Picture.CUSTOM) continue
            if (setting.overrides == Overrides.INTERFACE_SIZE && u.sizeOf(setting.engine) != InterfaceSize.CUSTOM) continue
            val name = "${if (setting.engine == Engine.CARPLAY) "CarPlay" else "Android Auto"} ${s(setting.title)}"
            val value = runCatching {
                when (val control = setting.control) {
                    is Control.Toggle -> on(control.read(access))
                    is Control.Choice -> control.read(access).let { control.labelOf(it)?.of(english) ?: it }
                }
            }.getOrDefault("unknown")
            // CarLink switches this one on once, before the first CarPlay session (CarPlaySettingsPolicy.apply):
            // off is the driver's choice only after that.
            if (setting.id == "cp_clear_prompts" && !(stored && value == "off" && context.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)
                    .getBoolean("carlink_clear_prompts_defaulted", false))) continue
            rows += name to value
        }
        return rows
    }

    /**
     * [base] with nothing saved: every preferences file reads as empty. A real, empty file of its own
     * stands in for all of them, so a default that is saved as it is read touches no setting.
     */
    private class DefaultsContext(base: Context) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            super.getSharedPreferences("carlink_defaults_view", MODE_PRIVATE).also { if (it.all.isNotEmpty()) it.edit().clear().commit() }
    }

    // ---- Wi-Fi, apps, exits --------------------------------------------------------------

    @SuppressLint("MissingPermission") // without the permission each read gives null
    @Suppress("DEPRECATION") // connectionInfo is the API-25-compatible way
    private fun wifi(context: Context): LogSummary.Wifi {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val info = runCatching { wifi?.connectionInfo }.getOrNull()
        val joined = runCatching { WifiEnvironmentReader.read(context).joinedNetworks > 0 }.getOrNull()
        val direct = runCatching { context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT) }.getOrNull()
        return LogSummary.Wifi(
            on = runCatching { wifi?.isWifiEnabled }.getOrNull(),
            joined = joined,
            frequencyMhz = info?.frequency?.takeIf { it > 0 },
            // The last scan's own list, no new scan. The address only picks the entry; it is not kept.
            capabilities = runCatching { wifi?.scanResults?.firstOrNull { it.BSSID != null && it.BSSID.equals(info?.bssid, ignoreCase = true) }?.capabilities }.getOrNull(),
            securityType = if (Build.VERSION.SDK_INT >= 31) runCatching { info?.currentSecurityType }.getOrNull() else null,
            hotspotOn = runCatching { CarHotspotStatus.isEnabled(context) }.getOrNull(),
            fiveGhz = runCatching { wifi?.is5GHzBandSupported }.getOrNull(),
            wifiDirect = direct,
            wifiDirectSkipped = runCatching { !WifiDirectSupport.supported(context) }.getOrDefault(false),
        )
    }

    private fun otherApps(context: Context): List<String> {
        val report = ExternalBluetoothProbe.await(context, PART_TIMEOUT_MS / 2)
        val now = ExternalBluetoothProbe.live(context).packages
        val apps = (now + if (report.complete) report.packages else emptyList()).distinctBy { it.packageName }.sortedBy { it.packageName }
        // Most Android versions list only our own processes here; then nothing is said about running.
        val running = runCatching {
            context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().flatMap { it.pkgList.orEmpty().toList() }.toSet()
        }.getOrDefault(emptySet())
        val stopped = apps.map { it.packageName }.filter { name ->
            runCatching { context.packageManager.getApplicationInfo(name, 0).flags and ApplicationInfo.FLAG_STOPPED != 0 }.getOrDefault(false)
        }.toSet()
        return LogSummary.otherApps(apps.takeIf { it.isNotEmpty() || report.complete }, running, stopped)
    }

    private fun exits(context: Context): List<LogSummary.Exit>? {
        if (Build.VERSION.SDK_INT < 30) return null
        return context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 5)
            .map { LogSummary.Exit(it.processName, it.timestamp, it.reason, it.status, it.importance) }
    }
}
