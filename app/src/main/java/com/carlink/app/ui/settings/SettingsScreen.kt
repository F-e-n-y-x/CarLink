package com.carlink.app.ui.settings

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.carlink.app.R
import com.carlink.app.diagnostics.AppInfo
import com.carlink.app.diagnostics.CheckFix
import com.carlink.app.diagnostics.Checks
import com.carlink.app.ui.CarLinkViewModel
import com.carlink.app.ui.Route
import com.carlink.app.ui.flow.FlowMaterial
import com.carlink.app.ui.flow.FlowSegmented
import com.carlink.app.ui.flow.Hairline
import com.carlink.app.ui.flow.flowColors
import com.carlink.app.ui.flow.flowSizes
import com.carlink.app.ui.flow.flowText
import com.carlink.app.ui.premium.IonButton
import com.carlink.app.ui.theme.CarMotion
import com.carlink.app.ui.theme.LocalLiteRendering
import com.carlink.app.ui.theme.LocalReduceMotion
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfileMode
import com.carlink.core.core.Engine
import com.carlink.core.settings.AdvancedSetting
import com.carlink.core.settings.AdvancedSettings
import com.carlink.core.settings.AppLanguage
import com.carlink.core.settings.Control
import com.carlink.core.settings.EngineAccess
import com.carlink.core.settings.InterfaceSize
import com.carlink.core.settings.Overrides
import com.carlink.core.settings.SettingsCategory
import com.carlink.core.settings.UnifiedSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * CarLink's Settings, entirely native: one set of Essentials for both engines, every engine
 * option under "Show advanced", and a hidden Lab (design/REBUILD_PLAN.md, RESEARCH_PREMIUM_UX §8).
 * The engines' own settings screens are never opened.
 */
@Composable
fun SettingsScreen(vm: CarLinkViewModel, onBack: () -> Unit, navigate: (Route) -> Unit, startCategory: SettingsCategory? = null) {
    val unified by vm.unified.collectAsStateWithLifecycle()
    val connection by vm.connection.collectAsStateWithLifecycle()
    val display by vm.display.collectAsStateWithLifecycle()
    val network by vm.network.collectAsStateWithLifecycle()
    val vehicle by vm.vehicle.collectAsStateWithLifecycle()
    val stereoBluetooth by vm.stereoBluetooth.collectAsStateWithLifecycle()
    val link by vm.link.collectAsStateWithLifecycle()
    val home by vm.home.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val access = remember { EngineAccess(context.applicationContext) }
    val engineValues = remember { mutableStateOf<Map<String, String>?>(null) }

    // Engine values are only needed while an Advanced view is open. Android Auto's come over IPC
    // from ":aa", so read everything on a background dispatcher. A Picture change, or a change of
    // CarPlay's or Android Auto's own Interface size, writes no engine value here: Connection
    // writes them right before the next session starts, so until then the rows show the values
    // stored now; re-reading would show nothing new.
    var wantsEngineValues by remember { mutableStateOf(false) }
    // Root mode is offered where an `su` binary exists (a file check: running su would prompt);
    // a vendor projection app that takes the phone first is named with the way to turn it off.
    var rootAvailable by remember { mutableStateOf(false) }
    var i2cBusOpen by remember { mutableStateOf(false) }
    val settingsContext = androidx.compose.ui.platform.LocalContext.current
    val wifiDirectMissing = remember { com.carlink.core.connection.WifiDirectSupport.missing(settingsContext) }
    val boardMfi by com.carlink.core.connection.BoardMfi.search.collectAsStateWithLifecycle()
    var otherApps by remember { mutableStateOf<com.carlink.app.diagnostics.CheckResult?>(null) }
    // Re-read on every resume too: the driver turns the other app off in Android's app info.
    var resumes by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { resumes++; onPauseOrDispose { } }
    LaunchedEffect(resumes) {
        withContext(Dispatchers.IO) {
            rootAvailable = suBinaryPresent()
            i2cBusOpen = com.carlink.core.connection.BoardMfi.mayOpenABus()
            otherApps = runCatching { Checks.competingApps(context.applicationContext,
                except = setOf(com.andrerinas.openheadunit.connection.blink.StockCarLink.PACKAGE)) }.getOrNull()
        }
    }
    LaunchedEffect(unified.useBoardMfi, boardMfi) {
        withContext(Dispatchers.IO) { com.carlink.core.connection.BoardMfi.searchIfNeeded(context) }
    }
    LaunchedEffect(wantsEngineValues) {
        if (!wantsEngineValues) return@LaunchedEffect
        engineValues.value = withContext(Dispatchers.IO) { readEngineValues(access) }
    }

    // Re-read on every resume: the driver grants "Display over other apps" in Android's settings.
    var overlayAllowed by remember { mutableStateOf(true) }
    var systemSettingsAllowed by remember { mutableStateOf(true) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        overlayAllowed = Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(context)
        systemSettingsAllowed = android.provider.Settings.System.canWrite(context)
        onPauseOrDispose { }
    }

    // Back up and Restore: the passwords question, the file pickers, then a confirm before writing.
    var askPasswords by remember { mutableStateOf(false) }
    var withPasswords by remember { mutableStateOf(false) }
    var pendingRestore by remember { mutableStateOf<SettingsBackup.Backup?>(null) }
    var restoreError by remember { mutableStateOf<Throwable?>(null) }
    val toast = { res: Int -> android.widget.Toast.makeText(context, res, android.widget.Toast.LENGTH_SHORT).show() }
    val saveBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val brand = vehicle.brand
        vm.viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    val text = SettingsBackup.export(context, brand, readEngineValues(access), withPasswords)
                    context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
                }.isSuccess
            }
            toast(if (saved) R.string.carlink_backup_done else R.string.carlink_backup_failed)
        }
    }
    val openBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        vm.viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { SettingsBackup.parse(readSmallText(context, uri)) } }
                .onSuccess { pendingRestore = it }
                .onFailure { restoreError = it }
        }
    }

    val goTo = navigate
    val actions = remember(vm) {
        object : SettingsActions {
            override fun update(change: (UnifiedSettings) -> UnifiedSettings) = vm.updateSettings(change)
            override fun checkCarBattery(done: (com.shilapi.xcertplay.hud.BydAdbAccess.Status?) -> Unit) = vm.checkCarBattery(done)
            override fun setAutoConnectBluetooth(on: Boolean) = vm.setAutoConnectBluetooth(on)
            override fun setAutoConnectUsb(on: Boolean) = vm.setAutoConnectUsb(on)
            override fun setStartOnBoot(on: Boolean) = vm.setStartOnBoot(on)
            override fun setFloatingSwitcher(on: Boolean) = vm.setFloatingSwitcher(on)
            override fun setWirelessOnExternalBluetooth(on: Boolean) = vm.setWirelessOnExternalBluetooth(on)
            override fun setUseStereoBluetooth(on: Boolean) = vm.setUseStereoBluetooth(on)
            override fun setRootMode(on: Boolean) = vm.setRootMode(on)
            override fun setAutoCarHotspot(on: Boolean) = vm.setAutoCarHotspot(on)
            override fun setAndroidAutoOnScreen(on: Boolean) = vm.setAndroidAutoOnScreen(on)
            override fun openOverlayPermission() = vm.fix(com.carlink.core.core.LinkProblem.OVERLAY)
            override fun resumeAutoConnect() = vm.resumeAutoConnect()
            override fun setThemeMode(mode: ThemeMode) = vm.setThemeMode(mode)
            override fun setLanguage(tag: String) {
                if (tag == AppLanguage.current(context)) return
                AppLanguage.choose(context, tag)
                // Android 13+ recreates CarLink's screen by itself; the projection keeps running either way.
                if (Build.VERSION.SDK_INT < 33) context.findActivity()?.recreate()
            }
            override fun setUiProfileMode(mode: UiProfileMode) = vm.setUiProfileMode(mode)
            override fun setInterfaceScale(scale: Float) = vm.setInterfaceScale(scale)
            override fun setRenderingMode(mode: com.carlink.app.ui.theme.RenderingMode) = vm.setRenderingMode(mode)
            override fun openBluetoothSettings() = vm.openBluetoothSettings()
            override fun openAppSettings() = vm.openAppSettings()
            override fun setCarBrand(brand: com.carlink.core.settings.CarBrand) = vm.setCarBrand(brand)
            override fun navigate(route: Route) = goTo(route)
            override fun returnToProjection() { vm.settingsFromCar.value = false; vm.returnToProjection() }
            override suspend fun readCarHotspot() = vm.readCarHotspot()
            override suspend fun readSavedWifiPassword(ssid: String) = vm.readSavedWifiPassword(ssid)
            override fun saveCarHotspot(details: com.carlink.core.settings.WifiDetails) = vm.saveCarHotspot(details)
            override fun forgetAndRepair(phone: com.carlink.core.detect.PairedPhone) = vm.forgetAndRepair(phone)
            override fun backupSettings() { askPasswords = true }
            override fun openOtherProjectionApp() {
                (otherApps?.fix as? CheckFix.OpenAppDetails)?.let { vm.openAppDetails(it.packageName) }
            }
            override fun setPauseZLink(on: Boolean) { vm.setPauseZLink(on); resumes++ }
            override fun setActAsZLink(on: Boolean) = vm.setActAsZLink(on)
            override fun setTurnBluetoothOn(on: Boolean) = vm.setTurnBluetoothOn(on)
            override fun setStereoCarLinkOff(off: Boolean) = vm.setStereoCarLinkOff(off)
            override fun engineRowsVisible(visible: Boolean) { wantsEngineValues = visible }
            override fun restoreSettings() = runCatching { openBackup.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                .getOrElse { toast(R.string.carlink_backup_failed) }

            override fun setAdvanced(setting: AdvancedSetting, value: String) {
                // An exact per-engine value replaces the unified preset: mark it Custom first so
                // the settings applier stops writing the preset over it. From Automatic, its values
                // are stored first (vm.overridePicture queues them on EngineWrites).
                val seeded = when (setting.overrides) {
                    Overrides.PICTURE -> vm.overridePicture()
                    Overrides.INTERFACE_SIZE -> { vm.updateSettings { it.withSize(setting.engine, InterfaceSize.CUSTOM) }; false }
                    null -> false
                }
                engineValues.value = engineValues.value.orEmpty() + (setting.id to value)
                // One queue for every engine write, in the order made: an edit during the seed lands after it
                // (#126). It outlives Settings, so leaving never cancels a pending write.
                com.carlink.core.connection.EngineWrites.submit {
                    writeEngineValue(access, setting, value)
                    // The other picture rows now show Automatic's values.
                    if (seeded) engineValues.value = readEngineValues(access)
                }
            }
        }
    }

    val ui = SettingsUi(
        unified = unified, connection = connection, display = display,
        joinedWifi = network?.joinedSsid,
        missingWifi = com.carlink.core.settings.ConnectionMethod.entries.filter { network?.missesWifi(it) == true }.toSet(),
        // The BYD-only rows follow the car brand the driver chose (or the detected one).
        isByd = vehicle.profile == com.carlink.core.settings.VehicleProfile.BYD_DILINK,
        versionName = AppInfo.versionName,
        advancedValues = engineValues.value,
        overlayAllowed = overlayAllowed,
        systemSettingsAllowed = systemSettingsAllowed,
        carBrand = vehicle.brand,
        detectedBrand = vehicle.detected,
        // The module's own markers: the rows stay offered where a phone bonded to Android made the
        // probe call the module a likely false positive.
        stereoBluetoothExternal = stereoBluetooth?.moduleOnly?.blocksWireless == true,
        stereoBluetoothFyt = stereoBluetooth?.classification == com.carlink.core.detect.StereoBluetooth.FYT_MODULE,
        liveEngine = link.engine?.takeIf { link.stage == com.carlink.core.core.LinkStage.CONNECTED },
        language = remember { AppLanguage.current(context) },
        phones = home.phones,
        rootAvailable = rootAvailable,
        i2cBusOpen = i2cBusOpen,
        wifiDirectMissing = wifiDirectMissing,
        boardMfi = boardMfi,
        // zLink has its own switch (ConnectionPrefs.pauseZLink); the app-info row is for the others.
        otherProjectionApps = otherApps?.takeIf { it.fix is CheckFix.OpenAppDetails }?.apps.orEmpty(),
    )
    SettingsContent(ui, actions, onBack, startCategory)
    val stereoCarLink by vm.stereoCarLinkResult.collectAsStateWithLifecycle()
    stereoCarLink?.let { result ->
        StereoCarLinkDialog(result, off = connection.stereoCarLinkOff == true, onDismiss = vm::closeStereoCarLinkResult,
            onOpenApp = { vm.closeStereoCarLinkResult(); vm.openAppDetails(com.andrerinas.openheadunit.connection.blink.StockCarLink.PACKAGE) })
    }
    if (askPasswords) BackupPasswordsDialog(onChoose = { include ->
        askPasswords = false
        withPasswords = include
        runCatching { saveBackup.launch("carlink-settings.json") }.onFailure { toast(R.string.carlink_backup_failed) }
    }, onDismiss = { askPasswords = false })
    pendingRestore?.let { backup ->
        RestoreConfirmDialog(backup, onConfirm = {
            pendingRestore = null
            // Engine values go through the same writer as the Advanced rows, after the preferences and before the
            // refresh, so a blocked start retried by the restore sees them; the toast comes once all is written.
            vm.restoreSettings(backup, writeAdvanced = {
                backup.advanced.forEach { (id, value) ->
                    AdvancedSettings.all.firstOrNull { it.id == id }?.let { runCatching { restoreEngineValue(access, it, value) } }
                }
                engineValues.value = readEngineValues(access)
            }, done = { toast(R.string.carlink_restore_done) })
        }, onDismiss = { pendingRestore = null })
    }
    restoreError?.let { RestoreErrorDialog(it) { restoreError = null } }
}

/** An `su` binary on one of the usual paths. Never runs it (that would show the root manager's prompt). */
private fun suBinaryPresent(): Boolean =
    listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su", "/system/sbin/su", "/vendor/bin/su", "/data/adb/magisk",
        "/data/adb/ksu", "/data/adb/ap").any { runCatching { java.io.File(it).exists() }.getOrDefault(false) }

/** A backup file's text, refusing anything larger than a backup can be. Blocking. */
private fun readSmallText(context: android.content.Context, uri: android.net.Uri): String {
    val limit = 256 * 1024
    val bytes = context.contentResolver.openInputStream(uri)!!.use { input ->
        val buffer = ByteArray(limit + 1)
        var n = 0
        while (n < buffer.size) { val read = input.read(buffer, n, buffer.size - n); if (read < 0) break; n += read }
        if (n > limit) throw SettingsBackup.NotABackup(SettingsBackup.Problem.TOO_LARGE)
        buffer.copyOf(n)
    }
    return String(bytes, Charsets.UTF_8)
}

/** Every Advanced and Lab value as the row encodes it. Blocking (IPC to ":aa"). */
internal fun readEngineValues(access: EngineAccess): Map<String, String> {
    runCatching { access.loadAndroidAuto() }
    return AdvancedSettings.all.mapNotNull { setting ->
        runCatching {
            setting.id to when (val control = setting.control) {
                is Control.Toggle -> control.encoded(access)
                is Control.Choice -> control.read(access)
            }
        }.getOrNull()
    }.toMap()
}

/** [writeEngineValue] from a backup: its "off" is no wish to end what CarLink switched on by itself on this stereo. */
internal fun restoreEngineValue(access: EngineAccess, setting: AdvancedSetting, value: String) {
    val control = setting.control
    if (value == "false" && control is Control.Toggle && control.encoded(access) == Control.Toggle.AUTOMATIC) return
    writeEngineValue(access, setting, value)
}

/** Blocking (IPC to ":aa" for Android Auto settings). */
internal fun writeEngineValue(access: EngineAccess, setting: AdvancedSetting, value: String) {
    when (val control = setting.control) {
        is Control.Toggle -> control.write(access, value.toBoolean())
        is Control.Choice -> control.write(access, value)
    }
}


/**
 * Stateless Settings, used by the screen, previews and the screenshot gallery (Concept E).
 *
 * Wide windows (≥720dp: head unit, tablet, phone landscape) show an icon rail (Back, the
 * categories, then Diagnostics and About) beside the selected category's lazy list. Narrow
 * windows show the rail as a list, then drill in; Back returns to the list first. Each page ends
 * in an "Advanced" entry that opens its engine settings with a CarPlay | Android Auto tab.
 *
 * [initialAdvanced] opens the start category's Advanced view on that engine (gallery, previews).
 */
@Composable
fun SettingsContent(
    ui: SettingsUi,
    actions: SettingsActions,
    onBack: () -> Unit,
    startCategory: SettingsCategory? = null,
    initialSheet: String? = null,
    initialAdvanced: Engine? = null,
    /** The start page's first visible list item (the gallery shows groups below the fold). */
    initialItem: Int = 0,
) = FlowMaterial {
    var selected by rememberSaveable(startCategory) { mutableStateOf(startCategory?.onScreen) }
    var sheet by rememberSaveable { mutableStateOf(initialSheet) }
    // The Advanced view open on the selected page, and the engine its tab shows.
    var advanced by rememberSaveable(selected) { mutableStateOf(initialAdvanced != null && selected == startCategory?.onScreen) }
    var engine by rememberSaveable { mutableStateOf(initialAdvanced ?: ui.liveEngine ?: Engine.CARPLAY) }
    LaunchedEffect(advanced) { actions.engineRowsVisible(advanced) }
    BackHandler(enabled = advanced) { advanced = false }

    val pane: @Composable (SettingsCategory, Modifier, (() -> Unit)?) -> Unit = { category, modifier, backToList ->
        val engines = advancedEngines(category, ui.unified.labUnlocked)
        val shownEngine = if (engine in engines) engine else engines.firstOrNull()
        SettingsPane(category, advanced, ui, actions, modifier, openSheet = { sheet = it }, openAdvanced = { advanced = true },
            closeAdvanced = { advanced = false }, engines = engines, engine = shownEngine, onEngine = { engine = it },
            backToList = backToList, initialItem = if (category == startCategory?.onScreen) initialItem else 0)
    }
    Box(Modifier.fillMaxSize().background(flowColors.bg)) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val wide = maxWidth >= 720.dp
            BackHandler(enabled = !wide && selected != null && !advanced) { selected = null }
            if (wide) {
                WideSettings(selected ?: SettingsCategory.CONNECTION, ui, actions, onSelect = { selected = it }, onBack = onBack,
                    pane = pane, maxWidth = maxWidth)
            } else {
                NarrowSettings(selected, ui, actions, onSelect = { selected = it }, onBack = onBack, pane = pane)
            }
        }
    }
    SettingsSheetHost(sheet, ui, actions, onDismiss = { sheet = null })
}

@Composable
private fun WideSettings(
    selected: SettingsCategory, ui: SettingsUi, actions: SettingsActions, onSelect: (SettingsCategory) -> Unit, onBack: () -> Unit,
    pane: @Composable (SettingsCategory, Modifier, (() -> Unit)?) -> Unit, maxWidth: Dp,
) {
    val c = flowColors
    val s = flowSizes
    val railWidth = (if (isCar) 360.dp else 250.dp).coerceAtMost(maxWidth * 0.3f)
    val first = remember { FocusRequester() }
    val inputMode = LocalInputModeManager.current.inputMode
    // Wheel and D-pad start on the selected category; touch never shows a ring.
    LaunchedEffect(inputMode) { if (inputMode == InputMode.Keyboard) runCatching { first.requestFocus() } }
    Row(Modifier.fillMaxSize()) {
        Column(
            Modifier.width(railWidth).fillMaxHeight().focusRestorer().focusGroup().verticalScroll(rememberScrollState())
                .padding(start = s.margin * 0.5f, end = s.gap, top = s.gap, bottom = s.gap),
            verticalArrangement = Arrangement.spacedBy(if (isCar) 6.dp else 4.dp),
        ) {
            RailTile(stringResource(R.string.carlink_settings_title), R.drawable.carlink_ic_arrow_back, false, onBack)
            ui.liveEngine?.let { live ->
                IonButton(stringResource(R.string.carlink_home_return, com.carlink.app.ui.components.engineName(live)), actions::returnToProjection, Modifier.fillMaxWidth().padding(vertical = 6.dp))
            }
            Spacer(Modifier.height(s.gap * 0.5f))
            categoryOrder.forEach { category ->
                RailTile(stringResource(category.title), category.icon, category == selected, { onSelect(category) },
                    if (category == selected) Modifier.focusRequester(first) else Modifier)
            }
            Spacer(Modifier.height(s.gap))
            Hairline()
            Spacer(Modifier.height(s.gap * 0.5f))
            RailFooter(actions)
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(c.line))
        CategorySwap(selected, Modifier.weight(1f).fillMaxHeight()) { category -> pane(category, Modifier.fillMaxSize(), null) }
    }
}

/** Diagnostics and About at the foot of the rail (the board's dock has them too). */
@Composable
private fun RailFooter(actions: SettingsActions) {
    RailTile(stringResource(R.string.carlink_settings_diagnostics), R.drawable.carlink_ic_monitor_heart, false,
        { actions.navigate(Route.DIAGNOSTICS) })
    RailTile(stringResource(R.string.carlink_settings_about), R.drawable.carlink_ic_info, false, { actions.navigate(Route.ABOUT) })
}

@Composable
private fun NarrowSettings(
    selected: SettingsCategory?, ui: SettingsUi, actions: SettingsActions, onSelect: (SettingsCategory?) -> Unit, onBack: () -> Unit,
    pane: @Composable (SettingsCategory, Modifier, (() -> Unit)?) -> Unit,
) {
    val s = flowSizes
    CategorySwap(selected, Modifier.fillMaxSize()) { category ->
        if (category == null) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = s.margin * 0.6f, vertical = s.gap),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                RailTile(stringResource(R.string.carlink_settings_title), R.drawable.carlink_ic_arrow_back, false, onBack)
                ui.liveEngine?.let { live ->
                    IonButton(stringResource(R.string.carlink_home_return, com.carlink.app.ui.components.engineName(live)), actions::returnToProjection, Modifier.fillMaxWidth().padding(vertical = 6.dp))
                }
                Spacer(Modifier.height(s.gap * 0.5f))
                categoryOrder.forEach { item ->
                    RailTile(stringResource(item.title), item.icon, false, { onSelect(item) }, trailingIcon = R.drawable.carlink_ic_chevron_right)
                }
                Spacer(Modifier.height(s.gap))
                Hairline()
                Spacer(Modifier.height(s.gap * 0.5f))
                RailFooter(actions)
            }
        } else {
            pane(category, Modifier.fillMaxSize()) { onSelect(null) }
        }
    }
}

/** Swaps the pane: a short fade, none on lite rendering or with "Remove animations". */
@Composable
private fun <T> CategorySwap(target: T, modifier: Modifier, content: @Composable (T) -> Unit) {
    val still = LocalReduceMotion.current || LocalLiteRendering.current
    AnimatedContent(target, modifier, transitionSpec = {
        if (still) EnterTransition.None togetherWith ExitTransition.None
        else fadeIn(tween(CarMotion.SHORT)) togetherWith fadeOut(tween(CarMotion.SHORT / 2))
    }, label = "settings-pane") { content(it) }
}

/** One category: its title (or the way back from Advanced), then its groups as a lazy list. */
@Composable
private fun SettingsPane(
    category: SettingsCategory, advanced: Boolean, ui: SettingsUi, actions: SettingsActions, modifier: Modifier,
    openSheet: (String) -> Unit, openAdvanced: () -> Unit, closeAdvanced: () -> Unit,
    engines: List<Engine>, engine: Engine?, onEngine: (Engine) -> Unit,
    /** Narrow windows: the way back to the category list (touch-only screens have no other). */
    backToList: (() -> Unit)?,
    initialItem: Int = 0,
) {
    val c = flowColors
    val s = flowSizes
    // Room for the focus ring around rows: the list clips at its edges.
    LazyColumn(
        modifier.focusRestorer().focusGroup(),
        state = rememberLazyListState(initialItem),
        contentPadding = PaddingValues(start = s.margin * 0.6f, end = s.endMargin, top = s.gap, bottom = s.gap * 2),
    ) {
        item("title") {
            Column(Modifier.padding(bottom = s.gap)) {
                if (advanced) {
                    SettingsRow(stringResource(category.title), onClick = closeAdvanced, role = Role.Button, icon = R.drawable.carlink_ic_arrow_back)
                    Text(stringResource(if (category.onScreen == SettingsCategory.DISPLAY) R.string.carlink_settings_picture_more
                        else R.string.carlink_settings_advanced), style = flowText(s.heading), color = c.fg,
                        modifier = Modifier.padding(start = rowPadding, top = s.gap * 0.5f).semantics { heading() })
                    if (engines.size > 1 && engine != null) {
                        Spacer(Modifier.height(s.gap))
                        Box(Modifier.padding(horizontal = rowPadding)) {
                            FlowSegmented(engines.map { it to com.carlink.app.ui.components.engineName(it) }, engine, onEngine)
                        }
                    }
                } else if (backToList != null) {
                    SettingsRow(stringResource(R.string.carlink_settings_title), onClick = backToList, role = Role.Button,
                        icon = R.drawable.carlink_ic_arrow_back)
                    Text(stringResource(category.title), style = flowText(s.heading), color = c.fg,
                        modifier = Modifier.padding(start = rowPadding, top = s.gap * 0.5f).semantics { heading() })
                } else {
                    Text(stringResource(category.title), style = flowText(s.heading), color = c.fg,
                        modifier = Modifier.padding(start = rowPadding).semantics { heading() })
                }
            }
        }
        if (advanced) advancedPage(category, engine, ui, actions, openSheet, engineTitle = engines.size < 2)
        else categoryPage(category, ui, actions, openSheet, openAdvanced)
    }
}

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}
