package com.carlink.app.switcher

import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState
import android.view.KeyEvent
import com.carlink.app.ui.knobStep
import com.carlink.core.core.Engine
import com.carlink.core.settings.WheelAction
import com.carlink.core.settings.WheelKeys
import kotlin.math.roundToInt

/**
 * When the floating switcher may be on screen. Pure, so every combination is unit-tested.
 *
 * The button belongs to a running projection: it rests on screen only while a session is CONNECTED
 * and that session's own projection (CarPlayHostActivity for CarPlay, AapProjectionActivity for
 * Android Auto) is in front, never over CarLink's own screens (Home already offers every action),
 * and only when the driver left the setting on and Android lets CarLink draw over other apps.
 *
 * An open panel follows its session through a reconnect or a failure while that projection stays
 * in front (it then shows the live steps or the problem), and the button stays beside it. No
 * signal says the phone's picture is still on screen while a session is not connected (CarPlay's
 * waiting view and Android Auto's loading view cover it), so the resting button keeps the old rule.
 */
object SwitcherRules {
    fun shouldShow(
        session: SessionState,
        /** Engines whose projection activity is resumed right now. */
        projectionsInFront: Set<Engine>,
        /** A CarLink screen (Home, Settings, …) is resumed; it wins over the projection. */
        carLinkScreenInFront: Boolean,
        canDrawOverlays: Boolean,
        enabled: Boolean,
        /** The panel is open (by a tap or the wheel): the button stays as its anchor. */
        panelOpen: Boolean = false,
    ): Boolean {
        if (!enabled) return false
        if (panelOpen) return panelMayShow(session, projectionsInFront, carLinkScreenInFront, canDrawOverlays)
        if (!canDrawOverlays || carLinkScreenInFront) return false
        val active = session as? SessionState.Active ?: return false
        if (active.phase != SessionState.Phase.Connected) return false
        return active.request.engine in projectionsInFront
    }

    /**
     * The panel (and the wheel's "CarLink controls" key) works over a session's own projection in
     * any phase, failed included, whatever the button's setting: where the button is off by default
     * (constrained units) the wheel is the driver's only way to it.
     */
    fun panelMayShow(session: SessionState, projectionsInFront: Set<Engine>, carLinkScreenInFront: Boolean,
                     canDrawOverlays: Boolean): Boolean {
        if (!canDrawOverlays || carLinkScreenInFront) return false
        val engine = when (session) {
            is SessionState.Active -> session.request.engine
            is SessionState.Failed -> session.request.engine
            else -> return false
        }
        return engine in projectionsInFront
    }

    /**
     * The "Switch to <phone>?" prompt (another phone plugged in during a session) shows whenever
     * the session offers a switch and CarLink may draw over other apps: over the projection, over
     * CarLink's own screens, and independent of the floating-switcher setting (it is a question,
     * not a convenience). Without the permission, Home asks instead.
     */
    fun shouldShowSwitchPrompt(pendingSwitch: SessionRequest?, canDrawOverlays: Boolean): Boolean =
        pendingSwitch != null && canDrawOverlays

    /** The prompt declines by itself after this long, so an unattended car keeps its session. */
    const val SWITCH_PROMPT_TIMEOUT_MS = 30_000L

    /** The panel closes by itself after this long without a touch or a key. */
    const val PANEL_IDLE_MS = 8_000L

    /** The button's resting spot is kept per engine and orientation: CarPlay's and Android Auto's chrome differ. */
    fun positionKey(engine: Engine, landscape: Boolean): String =
        "${if (engine == Engine.CARPLAY) "carplay" else "aa"}_${if (landscape) "land" else "port"}"
}

/** The parts of the screen covered by system bars and cut-outs, in pixels. */
data class SafeInsets(val left: Int = 0, val top: Int = 0, val right: Int = 0, val bottom: Int = 0)

/**
 * The screen's system bars and cut-out, each in pixels whether shown or not, and whether each bar is
 * on screen right now (a full-screen projection hides them).
 */
data class ScreenBars(
    val statusBar: SafeInsets = SafeInsets(),
    val navigationBar: SafeInsets = SafeInsets(),
    val cutout: SafeInsets = SafeInsets(),
    val statusBarShown: Boolean = true,
    val navigationBarShown: Boolean = true,
) {
    /**
     * What the floating button and its panel keep clear of. Over CarLink's screens: every bar, shown
     * or not (a swipe brings them back over the button). Over a projection: only the bars on screen,
     * so over a full-screen CarPlay or Android Auto the button goes up to the very top (#130). The
     * cut-out always counts: nothing can be tapped under a camera hole.
     */
    fun keepClear(projectionInFront: Boolean): SafeInsets {
        val status = if (statusBarShown || !projectionInFront) statusBar else SafeInsets()
        val navigation = if (navigationBarShown || !projectionInFront) navigationBar else SafeInsets()
        return SafeInsets(
            left = maxOf(status.left, navigation.left, cutout.left),
            top = maxOf(status.top, navigation.top, cutout.top),
            right = maxOf(status.right, navigation.right, cutout.right),
            bottom = maxOf(status.bottom, navigation.bottom, cutout.bottom),
        )
    }
}

/** A window's top-left corner in screen pixels. */
data class Spot(val x: Int, val y: Int)

/**
 * The floating button's geometry. All values are pixels; the button's touch window is [button] ×
 * [button] with its top-left corner at (x, y) on a [screenWidth] × [screenHeight] screen.
 *
 * It rests where the driver lets go, only kept clear of [insets] (the bars it must not sit under,
 * [ScreenBars.keepClear]) and [edge] from every side.
 * It may cover CarPlay's dock or Android Auto's rail if the driver puts it there (#130); only the
 * first spot keeps to the passenger's side.
 * The spot is stored as fractions of the free area, so it survives a change of screen size or bars.
 */
data class ButtonGeometry(
    val screenWidth: Int,
    val screenHeight: Int,
    val button: Int,
    val edge: Int,
    val rightHandDrive: Boolean,
    val insets: SafeInsets = SafeInsets(),
) {
    val landscape: Boolean get() = screenWidth >= screenHeight
    private val minX get() = insets.left + edge
    private val maxX get() = (screenWidth - insets.right - edge - button).coerceAtLeast(minX)
    private val minY get() = insets.top + edge
    private val maxY get() = (screenHeight - insets.bottom - edge - button).coerceAtLeast(minY)

    /** Where a button dropped with its top-left corner at ([x], [y]) rests: right there, or just inside the bars and edges. */
    fun snapClear(x: Int, y: Int): Spot = Spot(x.coerceIn(minX, maxX), y.coerceIn(minY, maxY))

    /** Keeps a button being dragged on screen (it may cross a bar while the finger moves it). */
    fun clampDrag(x: Int, y: Int): Spot =
        Spot(x.coerceIn(0, (screenWidth - button).coerceAtLeast(0)), y.coerceIn(0, (screenHeight - button).coerceAtLeast(0)))

    /** (0, 0) at the free area's top-left spot, (1, 1) at its bottom-right one. */
    fun fractionOf(spot: Spot): Pair<Float, Float> = fraction(spot.x, minX, maxX) to fraction(spot.y, minY, maxY)

    fun fromFraction(fx: Float, fy: Float): Spot =
        Spot(minX + ((maxX - minX) * fx.coerceIn(0f, 1f)).roundToInt(), minY + ((maxY - minY) * fy.coerceIn(0f, 1f)).roundToInt())

    /** The first spot: the passenger's side, a third of the way down. */
    fun default(): Spot = fromFraction(if (rightHandDrive) 0f else 1f, DEFAULT_Y)

    private fun fraction(v: Int, min: Int, max: Int) = if (max == min) 0f else ((v - min).toFloat() / (max - min)).coerceIn(0f, 1f)

    companion object {
        /** The closest the button rests to a screen edge, in CarLink dp. */
        const val EDGE_DP = 8
        /** The button: a 72 dp disc in a 76 dp touch window. */
        const val DISC_DP = 72
        const val TOUCH_DP = 76
        const val DEFAULT_Y = 0.33f
    }
}

/**
 * Where the panel (or the switch prompt) opens: beside the button on the side with more room, its
 * middle level with the button's, [gap] inside the screen and its bars. Pixels in, the panel's
 * top-left corner out. Shared by the overlay windows and the screenshot gallery.
 */
fun panelSpot(button: Spot, buttonSize: Int, panelWidth: Int, panelHeight: Int,
              screenWidth: Int, screenHeight: Int, insets: SafeInsets, gap: Int): Spot {
    val roomRight = screenWidth - insets.right - (button.x + buttonSize)
    val roomLeft = button.x - insets.left
    val x = if (roomRight >= roomLeft) button.x + buttonSize + gap else button.x - gap - panelWidth
    val y = button.y + buttonSize / 2 - panelHeight / 2
    val minX = insets.left + gap
    val minY = insets.top + gap
    return Spot(x.coerceIn(minX, (screenWidth - insets.right - gap - panelWidth).coerceAtLeast(minX)),
        y.coerceIn(minY, (screenHeight - insets.bottom - gap - panelHeight).coerceAtLeast(minY)))
}

/** What a key does in the open panel. */
sealed interface PanelKey {
    /** The learned "CarLink controls" button: closes the panel it opened. */
    data object Close : PanelKey
    data object Back : PanelKey
    /** A turn-only knob: the previous (-1) or next (+1) stop, as in CarLink's own screens (#106). */
    data class Step(val by: Int) : PanelKey
    /** A learned button acts as this standard key (a learned Up as D-pad up, Select as D-pad centre). */
    data class As(val keyCode: Int) : PanelKey
    data object Pass : PanelKey
}

/**
 * The learned "CarLink controls" button, asked on every path a key takes to the phone: both projection
 * screens' key dispatch, CarPlay's media session, and DiAuto's `CommManager.sendKey` (its stereo key
 * receivers, FYT, media session and media button broadcasts). Null: [keyCode] is not it ([learned] null
 * or 0 = none learned), the engine keeps the key. Otherwise CarLink claims it so the phone never gets it,
 * and true means this delivery toggles the panel: the release, as opening on the press would hand its
 * release to the new panel.
 */
fun controlsKeyToggles(learned: Int?, keyCode: Int, released: Boolean, canceled: Boolean = false): Boolean? =
    if (learned == null || learned == 0 || keyCode != learned) null else released && !canceled

/**
 * One press of the controls button can arrive more than once: a stereo that sends a broadcast and a
 * KeyEvent, DiAuto's car-key receivers that call sendKey and re-broadcast the key. Toggles closer
 * together than [windowMs] count as one.
 */
class ToggleGate(private val windowMs: Long = 300) {
    private var last: Long? = null

    /** Whether a toggle at [now] (uptime ms) acts; it then starts a new window. */
    fun accept(now: Long): Boolean {
        val previous = last
        if (previous != null && now - previous < windowMs) return false
        last = now
        return true
    }
}

/** [keyCode] in the open panel, with the driver's learned wheel buttons [keys]. Pure, so it is unit-tested. */
fun panelKey(keys: Map<WheelAction, Int>, keyCode: Int): PanelKey {
    if (keyCode == keys[WheelAction.CARLINK]) return PanelKey.Close
    if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE || keyCode == keys[WheelAction.BACK]) return PanelKey.Back
    val step = knobStep(keys, keyCode)
    if (step != 0) return PanelKey.Step(step)
    return WheelKeys.remap(keys)[keyCode]?.let { PanelKey.As(it) } ?: PanelKey.Pass
}
