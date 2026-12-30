package com.carlink.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import com.carlink.core.settings.WheelAction
import com.carlink.app.ui.about.AboutScreen
import com.carlink.app.ui.diagnostics.DiagnosticsScreen
import com.carlink.app.ui.home.HomeScreen
import com.carlink.app.ui.settings.SettingsScreen
import com.carlink.app.ui.theme.CarMotion
import com.carlink.app.ui.theme.LocalReduceMotion
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.carlink.core.core.LinkStage
import com.carlink.core.settings.SettingsCategory

/** CarLink's screens (DESIGN_SPEC §4.1). Home is the hub; everything is one level below it. */
enum class Route {
    HOME, SETTINGS, DIAGNOSTICS, ABOUT,
    /** First-time setup from its welcome (first launch, Settings › General › Set up again). */
    SETUP,
    /** The setup's pairing step (Home's "Pair a phone"). */
    SETUP_PAIR,
    /** The setup's finish-up list (Home's "Finish setup" card). */
    SETUP_FINISH,
}

/**
 * Where an update offer ("Version x is available") may open: Home and About. Setup, Settings and
 * Diagnostics are never covered by it; a download the driver started shows anywhere.
 */
internal fun offersUpdateOn(route: Route) = route == Route.HOME || route == Route.ABOUT

/**
 * A wheel knob in CarLink's own screens (#106): when the driver learned Left and Right but not Up and
 * Down, the two keys are a knob's turns, so they step focus to the previous (-1) or next (+1) element
 * in reading order; a real four-way pad (Up and Down learned too) keeps plain directional moves (0).
 */
internal fun knobStep(keys: Map<WheelAction, Int>, keyCode: Int): Int {
    if (WheelAction.UP in keys || WheelAction.DOWN in keys) return 0
    return when (keyCode) {
        keys[WheelAction.LEFT] -> -1
        keys[WheelAction.RIGHT] -> 1
        else -> 0
    }
}

/** Where one of Home's sheets, asked for by CarPlay's waiting view, takes the back stack: Home, but a setup under way stays (null). */
internal fun stackForHomeSheet(stack: List<Route>): List<Route>? =
    if (stack.none { it == Route.SETUP || it == Route.SETUP_PAIR || it == Route.SETUP_FINISH }) listOf(Route.HOME) else null

@Composable
fun CarLinkApp(vm: CarLinkViewModel, onExitToCarHome: () -> Unit) {
    // Back stack of routes; Home is always at the bottom. The first-time setup runs over Home at
    // the first launch (and when the driver asks); Home still asks for permissions inline.
    var stack by rememberSaveable { mutableStateOf(if (vm.setupNeeded()) listOf(Route.HOME, Route.SETUP) else listOf(Route.HOME)) }
    // The Settings category another screen asked to open (Diagnostics), or null for the default.
    var settingsStart by rememberSaveable { mutableStateOf<SettingsCategory?>(null) }
    val route = stack.last()
    // Written during composition's apply step, so the first frame of a first-launch setup is already known.
    androidx.compose.runtime.SideEffect { vm.route.value = route }
    val navigate: (Route) -> Unit = { target ->
        if (target == Route.SETTINGS) settingsStart = null
        stack = when {
            target == Route.HOME -> listOf(Route.HOME)
            // Connecting replaces itself; one attempt screen at a time.
            target == route -> stack
            else -> stack + target
        }
    }
    // The car tile in CarPlay / Android Auto (HomeActivity) opens Settings over the live session.
    // Back from there goes to Home, which has Return to CarPlay as Settings does (#130).
    val fromCar by vm.settingsFromCar.collectAsStateWithLifecycle()
    val link by vm.link.collectAsStateWithLifecycle()
    LaunchedEffect(fromCar) { if (fromCar && route != Route.SETTINGS) navigate(Route.SETTINGS) }
    // CarPlay's waiting view asked for one of Home's sheets: show Home, which opens it. The setup shows its own steps instead.
    val homeSheet by vm.homeSheet.collectAsStateWithLifecycle()
    LaunchedEffect(homeSheet) { if (homeSheet != null) stackForHomeSheet(stack)?.let { stack = it } ?: run { vm.homeSheet.value = null } }
    val back: () -> Unit = {
        if (route == Route.SETTINGS) vm.settingsFromCar.value = false
        stack = if (stack.size > 1) stack.dropLast(1) else listOf(Route.HOME)
    }

    val openSettings: (SettingsCategory) -> Unit = { category -> navigate(Route.SETTINGS); settingsStart = category }
    BackHandler(enabled = route != Route.HOME) { back() }
    // A failure on Home: Back closes it first (the screen's own "Back" button does the same); a second Back leaves.
    BackHandler(enabled = route == Route.HOME) {
        if (link.stage == LinkStage.FAILED) vm.dismissFailure() else onExitToCarHome()
    }

    // A short cross-fade, or none on lite rendering and with "Remove animations": a full-screen
    // slide and fade per route was the most expensive frame CarLink drew on weak head units.
    val still = LocalReduceMotion.current || com.carlink.app.ui.theme.LocalLiteRendering.current
    // A Surface (not a plain background) so every screen's text defaults to onBackground.
    androidx.compose.material3.Surface(
        Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        // Every screen draws its atmosphere behind the system bars and pads its own content.
        val wheelKeys = vm.unified.collectAsStateWithLifecycle().value.wheelKeys
        val focusManager = LocalFocusManager.current
        Box(Modifier.fillMaxSize().onPreviewKeyEvent { event ->
            val step = knobStep(wheelKeys, event.nativeKeyEvent.keyCode)
            if (step == 0) return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyDown) {
                focusManager.moveFocus(if (step < 0) FocusDirection.Previous else FocusDirection.Next)
            }
            true
        }) {
            AnimatedContent(
                targetState = route,
                transitionSpec = {
                    if (still) EnterTransition.None togetherWith ExitTransition.None
                    else fadeIn(tween(CarMotion.SHORT)) togetherWith fadeOut(tween(CarMotion.SHORT / 2))
                },
                label = "route",
            ) { current ->
                when (current) {
                    Route.HOME -> HomeScreen(vm, navigate = navigate, openSettings = openSettings)
                    Route.SETTINGS -> SettingsScreen(vm, onBack = back, navigate = navigate, startCategory = settingsStart)
                    Route.DIAGNOSTICS -> DiagnosticsScreen(vm, onBack = back, openSettings = openSettings)
                    Route.ABOUT -> {
                        val unified by vm.unified.collectAsStateWithLifecycle()
                        AboutScreen(onBack = back, labUnlocked = unified.labUnlocked,
                            onUnlockLab = { vm.updateSettings { it.copy(labUnlocked = true) } })
                    }
                    Route.SETUP, Route.SETUP_PAIR, Route.SETUP_FINISH -> com.carlink.app.ui.setup.SetupScreen(vm,
                        start = when (current) {
                            Route.SETUP_PAIR -> com.carlink.app.ui.setup.SetupStep.PAIR
                            Route.SETUP_FINISH -> com.carlink.app.ui.setup.SetupStep.DONE
                            else -> com.carlink.app.ui.setup.SetupStep.HELLO
                        },
                        // Pairing opened from Settings goes back there; every other setup ends on Home.
                        onExit = { stack = if (current == Route.SETUP_PAIR && Route.SETTINGS in stack) stack - Route.SETUP_PAIR else listOf(Route.HOME) })
                }
            }
        }
    }
}
