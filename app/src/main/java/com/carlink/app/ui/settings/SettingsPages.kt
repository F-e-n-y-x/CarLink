package com.carlink.app.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.carlink.app.R
import com.carlink.app.ui.Route
import com.carlink.app.ui.flow.flowColors
import com.carlink.app.ui.flow.flowSizes
import com.carlink.app.ui.flow.flowText
import com.carlink.app.ui.premium.IonButton
import com.carlink.app.ui.theme.RenderingMode
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfileMode
import com.carlink.core.connection.BoardMfi
import com.carlink.core.core.Engine
import com.carlink.core.settings.AdvancedSetting
import com.carlink.core.settings.AppLanguage
import com.carlink.core.settings.Applies
import com.carlink.core.settings.AudioDelay
import com.carlink.core.settings.ConnectionMethod
import com.carlink.core.settings.Control
import com.carlink.core.settings.DayNight
import com.carlink.core.settings.SettingsCategory
import com.carlink.core.settings.Tier

/** How many taps on the version (About) unlock Lab. */
internal const val LAB_TAPS = 7

/*
 * Settings pages in Concept E: each category is a lazy list of flat groups, ending in one
 * "Advanced" entry that opens the category's engine settings (one engine at a time). Exclusive
 * choices with a few short options are segmented controls; long lists and previews keep sheets.
 */

/** One category's everyday settings, as lazy-list items (one per group). */
internal fun LazyListScope.categoryPage(
    category: SettingsCategory,
    ui: SettingsUi,
    actions: SettingsActions,
    openSheet: (String) -> Unit,
    openAdvanced: () -> Unit,
) {
    when (category) {
        SettingsCategory.CONNECTION -> connectionPage(ui, actions, openSheet)
        SettingsCategory.DISPLAY -> displayPage(ui, actions, openSheet, openAdvanced)
        SettingsCategory.SOUND -> soundPage(ui, actions, openSheet)
        // Navigation folds into Car on screen; the category stays for deep links and the library.
        SettingsCategory.NAVIGATION, SettingsCategory.CAR -> carPage(ui, actions, openSheet)
        SettingsCategory.GENERAL -> generalPage(ui, actions, openSheet)
    }
    // Display's entry sits in its picture group, labelled by what is inside.
    if (category != SettingsCategory.DISPLAY && hasAdvanced(category, ui.unified.labUnlocked)) {
        item("advanced-entry") {
            SettingsGroup(null) {
                LinkRow(stringResource(R.string.carlink_settings_advanced), openAdvanced, stringResource(advancedSummary(category)))
            }
        }
    }
}

/** Whether a category has anything behind its Advanced entry. */
internal fun hasAdvanced(category: SettingsCategory, lab: Boolean): Boolean =
    category == SettingsCategory.CONNECTION || category == SettingsCategory.SOUND || category == SettingsCategory.CAR ||
        engineRows(category.onScreen, Tier.ADVANCED).isNotEmpty() || (lab && engineRows(category.onScreen, Tier.LAB).isNotEmpty())

/** The category a page shows: Navigation's rows live on Car's page. */
internal val SettingsCategory.onScreen: SettingsCategory
    get() = if (this == SettingsCategory.NAVIGATION) SettingsCategory.CAR else this

private fun advancedSummary(category: SettingsCategory): Int = when (category.onScreen) {
    SettingsCategory.CONNECTION -> R.string.carlink_settings_advanced_connection
    SettingsCategory.SOUND -> R.string.carlink_settings_advanced_sound
    SettingsCategory.CAR -> R.string.carlink_settings_advanced_car
    SettingsCategory.DISPLAY -> R.string.carlink_settings_picture_more_detail
    else -> R.string.carlink_settings_advanced_general
}

// ---- Everyday pages ---------------------------------------------------------------------------

private fun LazyListScope.connectionPage(ui: SettingsUi, actions: SettingsActions, openSheet: (String) -> Unit) {
    val c = ui.connection
    val method = ui.unified.connectionMethod
    if (c.autoConnectPaused) item("paused") { PausedCard(actions::resumeAutoConnect) }
    item("start") {
        SettingsGroup(stringResource(R.string.carlink_settings_group_start)) {
            SwitchRow(stringResource(R.string.carlink_settings_auto_bluetooth), c.autoConnectBluetooth, actions::setAutoConnectBluetooth,
                description = stringResource(R.string.carlink_settings_auto_bluetooth_detail))
            GroupDivider()
            SwitchRow(stringResource(R.string.carlink_settings_auto_usb), c.autoConnectUsb, actions::setAutoConnectUsb,
                description = stringResource(R.string.carlink_settings_auto_usb_detail))
            GroupDivider()
            SwitchRow(stringResource(R.string.carlink_settings_start_boot), c.startOnBoot, actions::setStartOnBoot,
                description = stringResource(R.string.carlink_settings_start_boot_detail))
            c.turnBluetoothOn?.let { on ->
                GroupDivider()
                SwitchRow(stringResource(R.string.carlink_settings_turn_bluetooth_on), on, actions::setTurnBluetoothOn,
                    description = stringResource(R.string.carlink_settings_turn_bluetooth_on_detail))
            }
        }
    }
    // A vendor projection app that takes the phone first (ZLink, FYT's Car Link): the way to turn it off.
    // The stereo's zLink is paused with its own command; its app info usually cannot disable it. On an FYT
    // unit CarLink can stand in for zLink towards the stereo (wheel voice and call keys).
    // Its Car Link 2.0 has a real off switch (connection/StereoCarLink), which shows Android's own state.
    if (ui.otherProjectionApps.isNotEmpty() || c.zLinkInstalled || c.zLinkBridgeOffered || c.stereoCarLinkOff != null) item("other-apps") {
        SettingsGroup(stringResource(R.string.carlink_settings_group_other_apps)) {
            c.stereoCarLinkOff?.let { off ->
                SwitchRow(stringResource(R.string.carlink_settings_stereo_car_link), off, actions::setStereoCarLinkOff,
                    description = stringResource(R.string.carlink_settings_stereo_car_link_detail))
                if (ui.otherProjectionApps.isNotEmpty() || c.zLinkInstalled || c.zLinkBridgeOffered) GroupDivider()
            }
            if (c.zLinkInstalled) {
                SwitchRow(stringResource(R.string.carlink_settings_pause_zlink), c.pauseZLink, actions::setPauseZLink,
                    description = stringResource(R.string.carlink_settings_pause_zlink_detail))
            }
            if (c.zLinkBridgeOffered) {
                if (c.zLinkInstalled) GroupDivider()
                SwitchRow(stringResource(R.string.carlink_settings_act_as_zlink), c.actAsZLink, actions::setActAsZLink,
                    description = stringResource(R.string.carlink_settings_act_as_zlink_detail))
            }
            if (ui.otherProjectionApps.isNotEmpty()) {
                if (c.zLinkInstalled || c.zLinkBridgeOffered) GroupDivider()
                LinkRow(stringResource(R.string.carlink_settings_other_apps_title, ui.otherProjectionApps.joinToString(", ")),
                    actions::openOtherProjectionApp, stringResource(R.string.carlink_settings_other_apps_detail), external = true)
            }
        }
    }
    item("wireless") {
        SettingsGroup(stringResource(R.string.carlink_settings_group_wireless)) {
            ChoiceRow(stringResource(R.string.carlink_settings_method), connectionMethodLabel(method),
                { openSheet(SheetKey.of(EssentialSheet.CONNECTION_METHOD)) }, description = stringResource(methodDetail(method)))
            if (SettingsVisibility.hotspotDetails(method, ui.wifiDirectMissing)) {
                GroupDivider()
                ChoiceRow(stringResource(R.string.carlink_settings_hotspot),
                    ui.unified.carHotspot.ssid.ifEmpty { stringResource(R.string.carlink_settings_not_set) },
                    { openSheet(SheetKey.of(EssentialSheet.CAR_HOTSPOT)) }, description = stringResource(R.string.carlink_settings_hotspot_detail))
            }
            if (SettingsVisibility.sameWifiDetails(method)) {
                GroupDivider()
                ChoiceRow(stringResource(R.string.carlink_settings_same_wifi),
                    com.carlink.core.settings.SameWifiNetworks.all(ui.unified).joinToString(", ") { it.ssid }.ifEmpty { stringResource(R.string.carlink_settings_not_set) },
                    { openSheet(SheetKey.of(EssentialSheet.SAME_WIFI)) }, description = stringResource(R.string.carlink_settings_same_wifi_detail))
            }
            // Only where the probe found an external Bluetooth module: keep it across restarts (Home's chooser).
            if (ui.stereoBluetoothExternal) {
                GroupDivider()
                SwitchRow(stringResource(R.string.carlink_settings_use_stereo_bt), c.useStereoBluetooth && !c.useAndroidBluetooth,
                    actions::setUseStereoBluetooth, description = stringResource(R.string.carlink_settings_use_stereo_bt_detail))
            }
        }
    }
    item("phones") {
        SettingsGroup(stringResource(R.string.carlink_settings_group_phones)) {
            // The same guided pairing as Home's "Add a new phone"; leaving it comes back here (CarLinkApp).
            LinkRow(stringResource(R.string.carlink_settings_bluetooth), { actions.navigate(Route.SETUP_PAIR) },
                stringResource(R.string.carlink_settings_pair_detail))
            GroupDivider()
            LinkRow(stringResource(R.string.carlink_settings_bluetooth_screen), actions::openBluetoothSettings,
                stringResource(R.string.carlink_settings_bluetooth_detail), external = true)
            GroupDivider()
            LinkRow(stringResource(R.string.carlink_settings_permissions), actions::openAppSettings,
                stringResource(R.string.carlink_settings_permissions_detail), external = true)
            if (ui.phones.isNotEmpty()) {
                var repairing by rememberSaveable { mutableStateOf(false) }
                GroupDivider()
                LinkRow(stringResource(R.string.carlink_repair_action), { repairing = true }, stringResource(R.string.carlink_repair_settings_detail))
                if (repairing) com.carlink.app.ui.home.ForgetRepairDialog(ui.phones, null,
                    { repairing = false; actions.forgetAndRepair(it) }, { repairing = false })
            }
        }
    }
}

private fun methodDetail(method: ConnectionMethod): Int = when (method) {
    ConnectionMethod.AUTOMATIC -> R.string.carlink_settings_method_auto_detail
    ConnectionMethod.SAME_WIFI -> R.string.carlink_settings_method_same_wifi_detail
    ConnectionMethod.CAR_HOTSPOT -> R.string.carlink_settings_method_hotspot_detail
    ConnectionMethod.WIFI_DIRECT -> R.string.carlink_settings_method_direct_detail
    ConnectionMethod.HEADUNIT_SERVER -> R.string.carlink_settings_method_server_detail
}

/** Shown while the driver's disconnect keeps automatic starts paused. */
@Composable
private fun PausedCard(onResume: () -> Unit) {
    val c = flowColors
    val s = flowSizes
    SettingsGroup(null) {
        GlassGroup {
            Column(Modifier.fillMaxWidth().padding(rowPadding)) {
                Text(stringResource(R.string.carlink_settings_paused_title), style = flowText(s.body), color = c.warn)
                Text(stringResource(R.string.carlink_settings_paused_body), style = flowText(s.label), color = c.dim,
                    modifier = Modifier.padding(top = 4.dp, bottom = s.gap))
                IonButton(stringResource(R.string.carlink_settings_resume), onResume)
            }
        }
    }
}

/** While a phone is connected: a tag on the rows the engines read only when a session starts. */
private fun nextConnection(ui: SettingsUi): (@Composable () -> Unit)? = if (ui.liveEngine != null) ({ NextConnectionTag() }) else null

private fun LazyListScope.displayPage(ui: SettingsUi, actions: SettingsActions, openSheet: (String) -> Unit, openAdvanced: () -> Unit) {
    val u = ui.unified
    val d = ui.display
    item("picture") {
        SettingsGroup(stringResource(R.string.carlink_settings_group_projection)) {
            ChoiceRow(stringResource(R.string.carlink_settings_picture), pictureLabel(u.picture), { openSheet(SheetKey.of(EssentialSheet.PICTURE)) },
                description = stringResource(R.string.carlink_settings_picture_detail))
            GroupDivider()
            // The settings power users change (resolution, 60 fps, HEVC, interface width), one tap away.
            LinkRow(stringResource(R.string.carlink_settings_picture_more), openAdvanced, stringResource(R.string.carlink_settings_picture_more_detail))
        }
    }
    // One place for day and night: the phone's maps and CarLink's own screens, side by side (#95).
    item("day-night") {
        SettingsGroup(stringResource(R.string.carlink_settings_daynight)) {
            SegmentedRow(stringResource(R.string.carlink_settings_daynight_projection),
                DayNight.entries.map { it to if (it == DayNight.AUTOMATIC) stringResource(R.string.carlink_settings_daynight_auto_short) else dayNightLabel(it) },
                u.dayNight,
                { mode -> actions.update { it.copy(dayNight = mode) } }, description = stringResource(dayNightDetailRes(u.dayNight)),
                tags = nextConnection(ui))
            if (u.dayNight == DayNight.SCHEDULE) {
                GroupDivider()
                ChoiceRow(stringResource(R.string.carlink_settings_night_start), clockText(u.nightStartMinute),
                    { openSheet(SheetKey.of(EssentialSheet.NIGHT_START)) }, tags = nextConnection(ui))
                GroupDivider()
                ChoiceRow(stringResource(R.string.carlink_settings_night_end), clockText(u.nightEndMinute),
                    { openSheet(SheetKey.of(EssentialSheet.NIGHT_END)) }, tags = nextConnection(ui))
            }
            GroupDivider()
            SegmentedRow(stringResource(R.string.carlink_settings_appearance_carlink),
                ThemeMode.entries.map { it to themeLabel(it) }, d.themeMode, actions::setThemeMode,
                description = stringResource(R.string.carlink_settings_appearance_detail))
        }
    }
    // One place for size: the phone's interface, CarLink's text, and what kind of screen this is.
    item("size") {
        SettingsGroup(stringResource(R.string.carlink_settings_group_size)) {
            ChoiceRow(stringResource(R.string.carlink_settings_carplay_size), interfaceSizeLabel(u.interfaceSize),
                { openSheet(SheetKey.of(EssentialSheet.INTERFACE_SIZE)) }, description = stringResource(R.string.carlink_settings_carplay_size_detail),
                tags = nextConnection(ui))
            GroupDivider()
            ChoiceRow(stringResource(R.string.carlink_settings_android_auto_size), interfaceSizeLabel(u.androidAutoSize),
                { openSheet(SheetKey.of(EssentialSheet.ANDROID_AUTO_SIZE)) }, description = stringResource(R.string.carlink_settings_android_auto_size_detail),
                tags = nextConnection(ui))
            GroupDivider()
            SegmentedRow(stringResource(R.string.carlink_settings_carlink_size), carLinkScales.map { it to carLinkScaleLabel(it) },
                nearestScale(d.interfaceScale), actions::setInterfaceScale, description = stringResource(R.string.carlink_settings_carlink_size_detail))
            GroupDivider()
            SegmentedRow(stringResource(R.string.carlink_settings_layout), UiProfileMode.entries.map { it to layoutLabel(it) },
                d.uiProfileMode, actions::setUiProfileMode, description = stringResource(layoutDetailRes(d.uiProfileMode)))
        }
    }
}

private fun LazyListScope.soundPage(ui: SettingsUi, actions: SettingsActions, openSheet: (String) -> Unit) {
    val u = ui.unified
    item("sound") {
        SettingsGroup(stringResource(R.string.carlink_settings_group_sound)) {
            SegmentedRow(stringResource(R.string.carlink_settings_sound),
                listOf(false to stringResource(R.string.carlink_settings_sound_carlink), true to stringResource(R.string.carlink_settings_sound_bluetooth_short)),
                u.soundThroughCarBluetooth, { on -> actions.update { it.copy(soundThroughCarBluetooth = on) } },
                description = stringResource(if (u.soundThroughCarBluetooth) R.string.carlink_settings_sound_bluetooth_detail else R.string.carlink_settings_sound_carlink_detail), tags = nextConnection(ui))
            GroupDivider()
            SwitchRow(stringResource(R.string.carlink_settings_resume_music), u.resumeMusic,
                { on -> actions.update { it.copy(resumeMusic = on) } }, description = stringResource(R.string.carlink_settings_resume_music_detail))
            GroupDivider()
            SwitchRow(stringResource(R.string.carlink_settings_duck_directions), u.duckMusicForDirections,
                { on -> actions.update { it.copy(duckMusicForDirections = on) } },
                description = stringResource(R.string.carlink_settings_duck_directions_detail))
        }
    }
    item("levels") {
        SettingsGroup(stringResource(R.string.carlink_settings_group_levels)) {
            val changed = listOf(u.mediaLevelDb, u.navigationLevelDb, u.callLevelDb).count { it != 0 }
            ChoiceRow(stringResource(R.string.carlink_settings_levels),
                if (changed == 0) stringResource(R.string.carlink_settings_level_normal)
                else pluralStringResource(R.plurals.carlink_settings_levels_changed, changed, changed),
                { openSheet(SheetKey.of(EssentialSheet.LEVELS)) }, description = stringResource(R.string.carlink_settings_levels_detail))
            GroupDivider()
            ChoiceRow(stringResource(R.string.carlink_settings_mic_gain), levelLabel(u.micGainDb),
                { openSheet(SheetKey.of(EssentialSheet.MIC_GAIN)) }, description = stringResource(R.string.carlink_settings_mic_gain_detail))
        }
    }
}

/** "Normal" for 0 dB, else a signed dB value. */
@Composable
internal fun levelLabel(db: Int): String =
    if (db == 0) stringResource(R.string.carlink_settings_level_normal)
    else stringResource(R.string.carlink_settings_level_db, if (db > 0) "+$db" else "−${-db}")

private fun LazyListScope.carPage(ui: SettingsUi, actions: SettingsActions, openSheet: (String) -> Unit) {
    val u = ui.unified
    item("car") {
        SettingsGroup(stringResource(R.string.carlink_settings_group_car)) {
            SegmentedRow(stringResource(R.string.carlink_settings_driving_side),
                listOf(false to stringResource(R.string.carlink_settings_drive_left), true to stringResource(R.string.carlink_settings_drive_right)),
                u.rightHandDrive, { right -> actions.update { it.copy(rightHandDrive = right) } },
                description = stringResource(R.string.carlink_settings_driving_side_detail), tags = nextConnection(ui))
            GroupDivider()
            ChoiceRow(stringResource(R.string.carlink_settings_car_brand), carBrandLabel(ui.carBrand ?: ui.detectedBrand),
                { openSheet(SheetKey.of(EssentialSheet.CAR_BRAND)) },
                description = stringResource(R.string.carlink_settings_car_brand_detail) + "\n" + detectedCarLabel(ui.detectedBrand))
            GroupDivider()
            val learned = u.wheelKeys.size + u.ignoredWheelKeys.size
            ChoiceRow(stringResource(R.string.carlink_wheel_keys),
                if (learned == 0) stringResource(R.string.carlink_settings_not_set)
                else pluralStringResource(R.plurals.carlink_wheel_keys_value, learned, learned),
                { openSheet(SheetKey.of(EssentialSheet.WHEEL_KEYS)) }, description = stringResource(R.string.carlink_wheel_keys_detail))
        }
    }
    item("location") {
        SettingsGroup(stringResource(R.string.carlink_settings_group_location)) {
            SwitchRow(stringResource(R.string.carlink_settings_location), u.sendCarLocation,
                { on -> actions.update { it.copy(sendCarLocation = on) } }, description = stringResource(R.string.carlink_settings_location_detail),
                tags = nextConnection(ui))
            if (ui.isByd) {
                GroupDivider()
                SwitchRow(stringResource(R.string.carlink_settings_byd), u.bydDirections,
                    { on -> actions.update { it.copy(bydDirections = on) } }, description = stringResource(R.string.carlink_settings_byd_detail))
            }
        }
    }
    if (ui.isByd) item("battery") { BatteryGroup(ui, actions, openSheet) }
}

@Composable
private fun boardMfiDetail(u: com.carlink.core.settings.UnifiedSettings, search: BoardMfi.Search): String {
    val path = (search as? BoardMfi.Search.Found)?.path ?: u.boardMfiPath
    return when {
        !u.useBoardMfi -> stringResource(R.string.carlink_settings_board_mfi_off)
        // Before the saved path: a chip that stopped answering was looked for again.
        search == BoardMfi.Search.NotFound -> stringResource(R.string.carlink_settings_board_mfi_not_found)
        search == BoardMfi.Search.NoAccess -> stringResource(R.string.carlink_settings_board_mfi_no_access)
        path.isNotBlank() -> stringResource(R.string.carlink_settings_board_mfi_found, path)
        else -> stringResource(R.string.carlink_settings_board_mfi_searching)
    }
}

/** Share battery (issue #115): CarPlay's battery and Android Auto's EV routing in Google Maps, BYD only. */
@Composable
private fun BatteryGroup(ui: SettingsUi, actions: SettingsActions, openSheet: (String) -> Unit) {
    val u = ui.unified
    val context = androidx.compose.ui.platform.LocalContext.current
    SettingsGroup(stringResource(R.string.carlink_settings_group_battery)) {
        SwitchRow(stringResource(R.string.carlink_settings_share_battery), u.shareBattery,
            { on -> actions.update { it.copy(shareBattery = on) } }, description = stringResource(R.string.carlink_settings_share_battery_detail))
        if (u.shareBattery) {
            GroupDivider()
            var check by rememberSaveable { mutableStateOf<String?>(null) }
            val checking = stringResource(R.string.carlink_settings_battery_checking)
            val texts = batteryCheckTexts()
            ChoiceRow(stringResource(R.string.carlink_settings_battery_check), check ?: stringResource(R.string.carlink_settings_battery_check_tap),
                {
                    if (check != checking) {
                        check = checking
                        actions.checkCarBattery { status -> check = texts(status) }
                    }
                },
                description = stringResource(R.string.carlink_settings_battery_check_detail))
            GroupDivider()
            val pack = com.carlink.core.connection.aa.evCapacityText(context, u.evModel)
            ChoiceRow(stringResource(R.string.carlink_settings_ev_model),
                if (u.evModel == com.carlink.core.ev.EvCarModel.AUTOMATIC) {
                    pack?.let { stringResource(R.string.carlink_settings_ev_model_learned, it) }
                        ?: stringResource(R.string.carlink_settings_ev_model_automatic)
                } else u.evModel.label,
                { openSheet(SheetKey.of(EssentialSheet.EV_MODEL)) },
                description = stringResource(if (u.evModel == com.carlink.core.ev.EvCarModel.AUTOMATIC && pack == null) {
                    R.string.carlink_settings_ev_model_unknown_detail
                } else R.string.carlink_settings_ev_model_detail))
            GroupDivider()
            SegmentedRow(stringResource(R.string.carlink_settings_charging_plugs),
                com.carlink.core.ev.EvPlugs.entries.map { it to chargingPlugsLabel(it) }, u.chargingPlugs,
                { plugs -> actions.update { it.copy(chargingPlugs = plugs) } }, description = stringResource(R.string.carlink_settings_charging_plugs_detail))
        }
    }
}

/** A language in its own name; null follows the system. */
@Composable
internal fun languageLabel(tag: String?): String = tag?.let(AppLanguage::nameOf) ?: stringResource(R.string.carlink_settings_language_system)

/** The battery check's result as the row's value. */
@Composable
private fun batteryCheckTexts(): (com.shilapi.xcertplay.hud.BydAdbAccess.Status?) -> String {
    val ready = stringResource(R.string.carlink_settings_battery_ready)
    val noReading = stringResource(R.string.carlink_settings_battery_no_reading)
    val approve = stringResource(R.string.carlink_settings_battery_approve)
    val adbOff = stringResource(R.string.carlink_settings_battery_adb_off)
    val pairing = stringResource(R.string.carlink_settings_battery_pairing)
    val failed = stringResource(R.string.carlink_settings_battery_failed)
    return { status ->
        when (status?.state) {
            null -> failed
            com.shilapi.xcertplay.hud.BydAdbAccess.State.READY ->
                status.batteryPercent?.let { ready.format(java.util.Locale.ROOT, kotlin.math.round(it).toInt()) } ?: noReading
            com.shilapi.xcertplay.hud.BydAdbAccess.State.NOT_APPROVED -> approve
            com.shilapi.xcertplay.hud.BydAdbAccess.State.ADB_OFF -> adbOff
            com.shilapi.xcertplay.hud.BydAdbAccess.State.PAIRING_ONLY -> pairing
        }
    }
}

private fun LazyListScope.generalPage(ui: SettingsUi, actions: SettingsActions, openSheet: (String) -> Unit) {
    val d = ui.display
    item("carlink") {
        SettingsGroup(stringResource(R.string.carlink_settings_group_carlink)) {
            if (ui.languages.size > 1) {
                ChoiceRow(stringResource(R.string.carlink_settings_language), languageLabel(AppLanguage.match(ui.languages, ui.language)),
                    { openSheet(SheetKey.of(EssentialSheet.LANGUAGE)) }, description = stringResource(R.string.carlink_settings_language_detail))
                GroupDivider()
            }
            SegmentedRow(stringResource(R.string.carlink_settings_rendering), RenderingMode.entries.map { it to renderingLabel(it) },
                d.renderingMode, actions::setRenderingMode,
                description = if (d.renderingMode == RenderingMode.AUTO) stringResource(
                    if (d.autoLite) R.string.carlink_settings_rendering_auto_detail_lite else R.string.carlink_settings_rendering_auto_detail_full)
                else stringResource(R.string.carlink_settings_rendering_detail))
            GroupDivider()
            SwitchRow(stringResource(R.string.carlink_settings_floating_switcher), ui.connection.floatingSwitcher,
                actions::setFloatingSwitcher, description = stringResource(R.string.carlink_settings_floating_switcher_detail))
            if (ui.connection.floatingSwitcher && !ui.overlayAllowed) {
                GroupDivider()
                LinkRow(stringResource(R.string.carlink_settings_floating_switcher_permission), actions::openOverlayPermission,
                    stringResource(R.string.carlink_settings_floating_switcher_permission_detail), external = true)
            }
        }
    }
    item("help") {
        SettingsGroup(stringResource(R.string.carlink_settings_group_help)) {
            LinkRow(stringResource(R.string.carlink_settings_setup_again), { actions.navigate(Route.SETUP) },
                stringResource(R.string.carlink_settings_setup_again_detail))
            GroupDivider()
            LinkRow(stringResource(R.string.carlink_settings_backup_restore), { openSheet(SheetKey.of(EssentialSheet.BACKUP)) },
                stringResource(R.string.carlink_settings_backup_restore_detail))
            // The version and its seven-tap Lab unlock live on About now.
            if (ui.unified.labUnlocked) {
                GroupDivider()
                SwitchRow(stringResource(R.string.carlink_settings_lab_toggle), true, { on -> actions.update { it.copy(labUnlocked = on) } },
                    description = stringResource(R.string.carlink_settings_lab_toggle_detail))
            }
        }
    }
}

// ---- Advanced ---------------------------------------------------------------------------------

/** The engines a category's Advanced view offers a tab for (only those with rows). */
internal fun advancedEngines(category: SettingsCategory, lab: Boolean): List<Engine> = Engine.entries.filter { engine ->
    // Sound's CarPlay tab holds the audio delay and call audio; Car's Android Auto tab the Back button.
    (category.onScreen == SettingsCategory.SOUND && engine == Engine.CARPLAY) ||
        (category.onScreen == SettingsCategory.CAR && engine == Engine.ANDROID_AUTO) ||
        engineRows(category.onScreen, Tier.ADVANCED).any { it.first == engine } ||
        (lab && engineRows(category.onScreen, Tier.LAB).any { it.first == engine })
}

/** A category's Advanced view for one [engine]: CarLink's own advanced rows, the engine's, then Lab's. */
internal fun LazyListScope.advancedPage(category: SettingsCategory, engine: Engine?, ui: SettingsUi, actions: SettingsActions,
                                        openSheet: (String) -> Unit, engineTitle: Boolean = true) {
    val page = category.onScreen
    val u = ui.unified
    val c = ui.connection
    item("advanced-intro") {
        Text(stringResource(R.string.carlink_settings_advanced_intro), style = flowText(flowSizes.label), color = flowColors.dim,
            modifier = Modifier.padding(start = rowPadding, end = rowPadding, bottom = flowSizes.gap))
    }
    if (page == SettingsCategory.CONNECTION) {
        val method = u.connectionMethod
        val rootShown = SettingsVisibility.rootMode(c.rootMode, ui.rootAvailable)
        val hotspotShown = SettingsVisibility.carHotspotSwitch(method, ui.wifiDirectMissing)
        val aaShown = SettingsVisibility.androidAutoOnScreen(c.androidAutoInstalled, c.androidAutoCanRunCar)
        val wiredShown = method == ConnectionMethod.SAME_WIFI
        val mfiShown = SettingsVisibility.boardMfi(u.useBoardMfi, ui.i2cBusOpen)
        if (rootShown || hotspotShown || aaShown || wiredShown || mfiShown || ui.stereoBluetoothExternal) item("advanced-carlink") {
            val rows = buildList<@Composable () -> Unit> {
                // #87: Automatic never picks Same Wi-Fi, so only the explicit choice shows the cable option.
                if (wiredShown) add {
                    SwitchRow(stringResource(R.string.carlink_settings_same_wifi_wired), u.sameWifiWired,
                        { on -> actions.update { it.copy(sameWifiWired = on) } }, description = stringResource(R.string.carlink_settings_same_wifi_wired_detail))
                }
                if (ui.stereoBluetoothExternal) add {
                    // #132: Home's "this screen's Bluetooth" overrides this switch (DeviceEnvironment.effective); say so under it.
                    val detail = listOfNotNull(stringResource(R.string.carlink_settings_external_bt_overridden).takeIf { c.useAndroidBluetooth },
                        stringResource(R.string.carlink_settings_external_bt_detail),
                        stringResource(R.string.carlink_settings_external_bt_fyt_note).takeIf { ui.stereoBluetoothFyt }).joinToString("\n")
                    SwitchRow(stringResource(R.string.carlink_settings_external_bt), c.wirelessOnExternalBluetooth, actions::setWirelessOnExternalBluetooth,
                        description = detail)
                }
                if (hotspotShown) add {
                    SwitchRow(stringResource(R.string.carlink_settings_auto_hotspot), c.autoCarHotspot, actions::setAutoCarHotspot,
                        description = stringResource(R.string.carlink_settings_auto_hotspot_detail))
                }
                if (hotspotShown && c.autoCarHotspot && !ui.systemSettingsAllowed) add {
                    LinkRow(stringResource(R.string.carlink_settings_auto_hotspot_permission), { actions.setAutoCarHotspot(true) },
                        stringResource(R.string.carlink_settings_auto_hotspot_permission_detail), external = true)
                }
                if (rootShown) add {
                    SwitchRow(stringResource(R.string.carlink_settings_root), c.rootMode, actions::setRootMode,
                        description = stringResource(R.string.carlink_settings_root_detail))
                }
                if (aaShown) add {
                    SwitchRow(stringResource(R.string.carlink_settings_aa_on_screen), c.androidAutoOnScreen, actions::setAndroidAutoOnScreen,
                        description = stringResource(R.string.carlink_settings_aa_on_screen_detail))
                }
                if (mfiShown) add {
                    SwitchRow(stringResource(R.string.carlink_settings_board_mfi), u.useBoardMfi,
                        { on -> actions.update { it.copy(useBoardMfi = on, boardMfiPath = if (on) it.boardMfiPath else "") } },
                        description = boardMfiDetail(u, ui.boardMfi))
                }
            }
            SettingsGroup(stringResource(R.string.carlink_settings_group_this_stereo)) { Rows(rows) }
        }
    }
    if (engine == null) return
    val rows = engineRows(page, Tier.ADVANCED).firstOrNull { it.first == engine }?.second.orEmpty()
    item("advanced-$engine") {
        val all = buildList<@Composable () -> Unit> {
            if (page == SettingsCategory.SOUND && engine == Engine.CARPLAY) {
                add {
                    SegmentedRow(stringResource(R.string.carlink_settings_audio_delay), AudioDelay.entries.map { it to audioDelayLabel(it) },
                        u.audioDelay, { delay -> actions.update { it.copy(audioDelay = delay) } },
                        description = stringResource(audioDelayDetailRes(u.audioDelay)))
                }
                add {
                    SegmentedRow(stringResource(R.string.carlink_settings_call_stream),
                        listOf(false to stringResource(R.string.carlink_settings_call_stream_phone), true to stringResource(R.string.carlink_settings_call_stream_media)),
                        u.callAudioAsMedia, { media -> actions.update { it.copy(callAudioAsMedia = media) } },
                        description = stringResource(if (u.callAudioAsMedia) R.string.carlink_settings_call_stream_media_detail
                            else R.string.carlink_settings_call_stream_detail))
                }
            }
            if (page == SettingsCategory.CAR && engine == Engine.ANDROID_AUTO) add {
                SwitchRow(stringResource(R.string.carlink_settings_aa_back), u.androidAutoBack,
                    { on -> actions.update { it.copy(androidAutoBack = on) } }, description = stringResource(R.string.carlink_settings_aa_back_detail))
            }
            rows.forEach { setting -> add { EngineSettingRow(setting, ui.advancedValues, actions, openSheet, overrideNote(setting, u)) } }
        }
        // With a CarPlay | Android Auto tab above, the tab already names the engine.
        SettingsGroup(if (engineTitle) com.carlink.app.ui.components.engineName(engine) else null) { Rows(all) }
    }
    if (u.labUnlocked) {
        val lab = engineRows(page, Tier.LAB).firstOrNull { it.first == engine }?.second.orEmpty()
        if (lab.isNotEmpty()) item("lab-$engine") {
            SettingsGroup(stringResource(R.string.carlink_settings_experimental)) {
                Text(stringResource(R.string.carlink_settings_lab_detail), style = flowText(flowSizes.label), color = flowColors.dim,
                    modifier = Modifier.padding(horizontal = rowPadding))
                lab.forEach { setting ->
                    GroupDivider()
                    EngineSettingRow(setting, ui.advancedValues, actions, openSheet, overrideNote(setting, u))
                }
            }
        }
    }
}

/** Rows with hairlines between them. */
@Composable
private fun Rows(rows: List<@Composable () -> Unit>) = rows.forEachIndexed { index, row ->
    if (index > 0) GroupDivider()
    row()
}

/** Engine choices short enough to show in full as a segmented control (the audit's list). */
internal val SEGMENTED_IDS = setOf("cp_fps", "aa_fps", "cp_dock", "aa_codec", "aa_playback_focus", "cp_usb_charging", "cp_fingers")

@Composable
internal fun EngineSettingRow(setting: AdvancedSetting, values: Map<String, String>?, actions: SettingsActions, openSheet: (String) -> Unit,
                              @androidx.annotation.StringRes note: Int? = null) {
    val title = stringResource(setting.title)
    val description = listOfNotNull(stringResource(setting.description), note?.let { stringResource(it) }).joinToString(" ")
    val value = values?.get(setting.id)
    val loaded = value != null
    val tags: (@Composable () -> Unit)? = if (setting.applies == Applies.NOW) ({ AppliesNowTag() }) else null
    when (val control = setting.control) {
        is Control.Toggle -> SwitchRow(title, value == "true" || value == Control.Toggle.AUTOMATIC, { on -> actions.setAdvanced(setting, on.toString()) },
            description = control.automaticNote?.takeIf { value == Control.Toggle.AUTOMATIC }?.let { stringResource(it) } ?: description, enabled = loaded, tags = tags)
        is Control.Choice -> if (setting.id in SEGMENTED_IDS) {
            SegmentedRow(title, control.options.map { it.value to settingText(it.label) }, value,
                { v -> actions.setAdvanced(setting, v) }, description = description, enabled = loaded, tags = tags)
        } else {
            ChoiceRow(title, advancedValueLabel(setting, value)?.let { settingText(it) } ?: stringResource(R.string.carlink_settings_loading),
                { openSheet(SheetKey.of(setting)) }, description = description, enabled = loaded, tags = tags)
        }
    }
}

/** What editing [setting] changes besides itself ([Overrides]), said on its row before the tap; null once it is so already. */
internal fun overrideNote(setting: AdvancedSetting, u: com.carlink.core.settings.UnifiedSettings): Int? = when (setting.overrides) {
    com.carlink.core.settings.Overrides.PICTURE ->
        R.string.carlink_settings_overrides_picture.takeIf { u.picture != com.carlink.core.settings.Picture.CUSTOM }
    com.carlink.core.settings.Overrides.INTERFACE_SIZE ->
        R.string.carlink_settings_overrides_size.takeIf { u.sizeOf(setting.engine) != com.carlink.core.settings.InterfaceSize.CUSTOM }
    null -> null
}

/** Which rows apply on this stereo with these choices: hidden rows are only hidden, never deleted. */
internal object SettingsVisibility {
    /** The car hotspot's name and password: the methods that can use it. */
    fun hotspotDetails(method: ConnectionMethod, wifiDirectMissing: Boolean = false) = method == ConnectionMethod.AUTOMATIC ||
        method == ConnectionMethod.CAR_HOTSPOT || wifiDirectMissing && method == ConnectionMethod.WIFI_DIRECT // #179

    /** Same Wi-Fi's network: only when chosen (Automatic never picks it). */
    fun sameWifiDetails(method: ConnectionMethod) = method == ConnectionMethod.SAME_WIFI

    /** "Switch the car hotspot on" (#36): only for the methods that use the hotspot. */
    fun carHotspotSwitch(method: ConnectionMethod, wifiDirectMissing: Boolean = false) = hotspotDetails(method, wifiDirectMissing)

    /** Root mode: where an `su` binary exists, or while it is on (so it can be turned off). */
    fun rootMode(on: Boolean, suPresent: Boolean) = on || suPresent

    /** This device's MFi chip (#39): where CarLink may open an I2C bus, or while it is on (so it can be turned off). */
    fun boardMfi(on: Boolean, busOpen: Boolean) = on || busOpen

    /** Android Auto on this screen: only where Android Auto is installed and can run its car mode here. */
    fun androidAutoOnScreen(installed: Boolean, canRunCar: Boolean) = installed && canRunCar
}

// ---- Icons ----------------------------------------------------------------------------------

internal fun methodIcon(method: ConnectionMethod): Int = when (method) {
    ConnectionMethod.AUTOMATIC -> R.drawable.carlink_ic_sync
    ConnectionMethod.SAME_WIFI -> R.drawable.carlink_ic_wifi
    ConnectionMethod.CAR_HOTSPOT -> R.drawable.carlink_ic_wifi_tethering
    ConnectionMethod.WIFI_DIRECT -> R.drawable.carlink_ic_p2p
    ConnectionMethod.HEADUNIT_SERVER -> R.drawable.carlink_ic_phone_android
}

internal fun dayNightIcon(mode: DayNight): Int = when (mode) {
    DayNight.AUTOMATIC -> R.drawable.carlink_ic_brightness_auto
    DayNight.SYSTEM -> R.drawable.carlink_ic_android
    DayNight.DAY -> R.drawable.carlink_ic_light_mode
    DayNight.NIGHT -> R.drawable.carlink_ic_dark_mode
    DayNight.SCHEDULE -> R.drawable.carlink_ic_schedule
}

internal fun themeIcon(mode: ThemeMode): Int = when (mode) {
    ThemeMode.FOLLOW_SYSTEM -> R.drawable.carlink_ic_brightness_auto
    ThemeMode.DARK -> R.drawable.carlink_ic_dark_mode
    ThemeMode.LIGHT -> R.drawable.carlink_ic_light_mode
}

internal fun layoutIcon(mode: UiProfileMode): Int = when (mode) {
    UiProfileMode.AUTO -> R.drawable.carlink_ic_devices
    UiProfileMode.CAR -> R.drawable.carlink_ic_directions_car
    UiProfileMode.HANDHELD -> R.drawable.carlink_ic_tablet_android
}
