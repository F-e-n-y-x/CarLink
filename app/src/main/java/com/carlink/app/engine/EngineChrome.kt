package com.carlink.app.engine

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Resources
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.TextClock
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.andrerinas.openheadunit.HostIntegration
import com.carlink.app.R
import com.carlink.app.ui.UiPreferences
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfile
import com.carlink.app.ui.theme.UiProfileDetector
import com.carlink.core.connection.CarLinkAppearance
import com.carlink.core.connection.CarPlaySettingsPolicy
import com.shilapi.xcertplay.CarPlayHostIntegration
import com.shilapi.xcertplay.CarPlayHostIntegration.MenuItem
import com.shilapi.xcertplay.DiPlayPalette
import kotlin.math.roundToInt
import com.andrerinas.openheadunit.R as AaR
import com.shilapi.xcertplay.host.R as CpR

/**
 * The only engine UI the driver sees is drawn around and over the projected picture: CarPlay's
 * waiting screen, in-session menu, side panel, picture and safe-area panels, and Android Auto's
 * loading and reconnecting screen, renderer banner and exit menu. This dresses them in Flow Pro
 * (ui/flow/FlowTheme.kt, the same tokens): flat ink canvas, panel fill with a hairline, Geist,
 * rounded-rectangle buttons (blue for the one next step, grey fill for the rest), CarLink's mark.
 *
 * The engines build these screens from plain Views, so this works on the built View tree through
 * the engines' host hooks; it never changes what a control does.
 */
object EngineChrome {

    /**
     * Flow Pro for DiPlay's chrome; stable instances, DiPlay compares them by identity. DiPlay uses
     * [DiPlayPalette.accent] for text as well as fills, so it is Flow's accent text colour.
     */
    private val carPlayDark = DiPlayPalette(
        background = 0xFF0D0D0E.toInt(), surface = 0xFF161618.toInt(), button = 0xFF202023.toInt(),
        outline = 0xFF2A2A2D.toInt(), railSelected = 0xFF202023.toInt(), railSelectedOutline = 0xFF3E6AE1.toInt(),
        primaryText = 0xFFF2F2F0.toInt(), secondaryText = 0xFF9C9C97.toInt(),
        accent = 0xFF7C9BFF.toInt(), onAccent = 0xFF0D0D0E.toInt(), accentTrack = 0xFF3E6AE1.toInt(),
        trackOff = 0xFF2A2A2D.toInt(), warning = 0xFFE9B44C.toInt(), success = 0xFF5CC98A.toInt(),
        danger = 0xFFEF6461.toInt(), ripple = 0x337C9BFF, focusRing = 0xFFF2F2F0.toInt(),
        systemBar = 0xFF0D0D0E.toInt(), systemBarIconsAreDark = false,
        overlayBackground = 0xFF0D0D0E.toInt(), overlayPrimaryText = 0xFFF2F2F0.toInt(),
        overlaySecondaryText = 0xFF9C9C97.toInt(), overlayAccent = 0xFF7C9BFF.toInt(),
        overlayOnAccent = 0xFF0D0D0E.toInt(), overlayAccentTrack = 0xFF3E6AE1.toInt(),
        overlayTrackOff = 0xFF2A2A2D.toInt(), overlayDanger = 0xFFC2352B.toInt(),
    )
    private val carPlayLight = DiPlayPalette(
        background = 0xFFF4F4F2.toInt(), surface = 0xFFFFFFFF.toInt(), button = 0xFFECECE9.toInt(),
        outline = 0xFFDCDCD8.toInt(), railSelected = 0xFFECECE9.toInt(), railSelectedOutline = 0xFF2F5BD3.toInt(),
        primaryText = 0xFF121213.toInt(), secondaryText = 0xFF5E5E5A.toInt(),
        accent = 0xFF2F5BD3.toInt(), onAccent = Color.WHITE, accentTrack = 0xFF2F5BD3.toInt(),
        trackOff = 0xFFDCDCD8.toInt(), warning = 0xFF8A5A00.toInt(), success = 0xFF1E7A3C.toInt(),
        danger = 0xFFB42318.toInt(), ripple = 0x332F5BD3, focusRing = 0xFF121213.toInt(),
        systemBar = 0xFFF4F4F2.toInt(), systemBarIconsAreDark = true,
        overlayBackground = 0xFFF4F4F2.toInt(), overlayPrimaryText = 0xFF121213.toInt(),
        overlaySecondaryText = 0xFF5E5E5A.toInt(), overlayAccent = 0xFF2F5BD3.toInt(),
        overlayOnAccent = Color.WHITE, overlayAccentTrack = 0xFF2F5BD3.toInt(),
        overlayTrackOff = 0xFFDCDCD8.toInt(), overlayDanger = 0xFFC2352B.toInt(),
    )

    /**
     * The CarPlay menu keeps only what belongs to the running session or has no CarLink setting.
     * Hidden, and why:
     * - WIRELESS, WIFI_METHOD, LOCATION, DRIVING_SIDE, RESOLUTION, FRAME_RATE, PHYSICAL_LENGTH:
     *   CarLink writes these into DiPlay before every session (CarPlaySettingsPolicy in
     *   connection/CarPlaySettings.kt, applied from Connection), so an edit here would silently come undone; they live in CarLink Settings.
     * - PHYSICAL_SIZE_BASIS: CarLink's Interface size writes a screen width in millimetres; with
     *   "Longest height" DiPlay would read that number as the height and CarPlay would change size.
     * - MFI_TARGET: CarLink picks it (the offline identity, or the device's own chip: BoardMfi); USB/CH341 needs an
     *   MFi chip on a serial adapter, and picking it breaks CarPlay.
     * - HOTSPOT_STATUS: DiPlay's own Wi-Fi state line; CarLink's Home shows the connection.
     * - SETTINGS_SUMMARY: DiPlay's read-only summary of its handshake values (resolution, OEM
     *   label, physical size, transport), engine detail rather than something to act on.
     * - DOCK, HEVC, SYSTEM_BARS, DEBUG_LOGS, GESTURE_FINGERS: CarLink Settings › Advanced has them.
     * - AUTO_START: DiPlay's boot receiver is not used; CarLink's own auto-start applies.
     * - LANGUAGE: CarLink ships in English only.
     * - EXIT_APPLICATION: kills the whole CarLink process (Home and the SessionManager with it);
     *   CarLink's Disconnect ends a session.
     * Kept: the side panel, audio channel mapping, the car's name (CarPlaySettingsPolicy keeps a
     * name typed here) and button icon, the picture safe area, and the button back to CarLink.
     * The Connection page is left empty and DiPlay then drops it from the rail and chips.
     */
    private val carPlayMenu = setOf(
        MenuItem.SIDE_PANEL, MenuItem.AUDIO_MAPPING, MenuItem.VEHICLE_IDENTITY, MenuItem.CAR_BUTTON_ICON,
        MenuItem.SAFE_AREA, MenuItem.HOME,
    )

    fun install(context: Context) {
        val app = context.applicationContext
        CarPlayHostIntegration.palette = { night -> if (night) carPlayDark else carPlayLight }
        CarPlayHostIntegration.menuItems = carPlayMenu
        CarPlayHostIntegration.chromeStyler = { root, chrome, night -> styleCarPlay(root, chrome, tokens(night)) }
        // DiPlay's chrome is dark unless told otherwise; written before every session in CarLink's theme.
        CarPlaySettingsPolicy.appearance = {
            when (UiPreferences(app).themeMode) {
                ThemeMode.FOLLOW_SYSTEM -> CarLinkAppearance.FOLLOW_SYSTEM
                ThemeMode.DARK -> CarLinkAppearance.DARK
                ThemeMode.LIGHT -> CarLinkAppearance.LIGHT
            }
        }
        // Android Auto's Quick Settings is DiAuto's own settings screen; CarLink Settings owns them.
        HostIntegration.exitMenuHomeLabel = app.getString(R.string.carlink_engine_open_carlink)
        HostIntegration.chromeStyler = { root, chrome -> styleAndroidAuto(root, chrome, tokens(night = true)) }
    }

    // ---------------------------------------------------------------- tokens

    /** ui/flow/FlowTheme.kt's FlowDark / FlowLight, as View colours. */
    private class Tokens(val night: Boolean) {
        val base = if (night) 0xFF0D0D0E.toInt() else 0xFFF4F4F2.toInt()
        /** Panels (cards, menus, fields). */
        val panel = if (night) 0xFF161618.toInt() else 0xFFFFFFFF.toInt()
        /** The raised grey of quiet buttons. */
        val raised = if (night) 0xFF202023.toInt() else 0xFFECECE9.toInt()
        val line = if (night) 0xFF2A2A2D.toInt() else 0xFFDCDCD8.toInt()
        val text = if (night) 0xFFF2F2F0.toInt() else 0xFF121213.toInt()
        val textSecondary = if (night) 0xFF9C9C97.toInt() else 0xFF5E5E5A.toInt()
        /** Accent as text, marks and tints (equals the palette's accent: styleTree compares it). */
        val accent = if (night) 0xFF7C9BFF.toInt() else 0xFF2F5BD3.toInt()
        /** Accent as a button fill, always with white text. */
        val fill = if (night) 0xFF3E6AE1.toInt() else 0xFF2F5BD3.toInt()
        val fault = if (night) 0xFFEF6461.toInt() else 0xFFB42318.toInt()
        /** The filled Disconnect/stop button (DiPlay's overlay danger). */
        val danger = 0xFFC2352B.toInt()
        val ripple = if (night) 0x1AFFFFFF else 0x1A000000
    }

    private val dark = Tokens(true)
    private val day = Tokens(false)
    private fun tokens(night: Boolean) = if (night) dark else day

    private enum class Weight(val font: Int) {
        // Geist ships Light, Regular and Medium only (FlowTheme.kt): Medium is the heavy face.
        REGULAR(R.font.carlink_geist_regular), MEDIUM(R.font.carlink_geist_medium),
        SEMIBOLD(R.font.carlink_geist_medium), DISPLAY(R.font.carlink_geist_light),
    }

    private val fonts = HashMap<Weight, Typeface?>()

    private fun font(context: Context, weight: Weight): Typeface? = fonts.getOrPut(weight) {
        runCatching { ResourcesCompat.getFont(context, weight.font) }.getOrNull()
    }

    private fun View.dp(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()

    // ---------------------------------------------------------------- CarPlay (DiPlay)

    private fun styleCarPlay(root: View, chrome: CarPlayHostIntegration.Chrome, t: Tokens) {
        // DiPlay paints the waiting screen once before it adds the content; style it once it is there.
        if (root is ViewGroup && root.childCount == 0) {
            root.background = if (chrome == CarPlayHostIntegration.Chrome.WAITING) atmosphere(t) else root.background
            root.post { if (root.childCount > 0) styleCarPlay(root, chrome, t) }
            return
        }
        val primary = setOfNotNull(
            root.context.getString(CpR.string.back_to_diplay).takeIf { chrome == CarPlayHostIntegration.Chrome.WAITING },
            root.context.getString(CpR.string.save_and_reconnect),
            root.context.getString(CpR.string.picture_done),
            root.context.getString(CpR.string.save).takeIf { chrome == CarPlayHostIntegration.Chrome.SAFE_AREA_EDITOR },
            root.context.getString(CpR.string.side_panel_full_screen).takeIf { chrome == CarPlayHostIntegration.Chrome.SIDE_PANEL },
        )
        when (chrome) {
            CarPlayHostIntegration.Chrome.WAITING -> {
                root.background = atmosphere(t)
                root.walk().filterIsInstance<ImageView>().forEach { icon ->
                    icon.setImageDrawable(mark(icon.context, t))
                    icon.contentDescription = icon.context.getString(R.string.app_name)
                }
                // The title is the first text under the mark; DiPlay sizes it, CarLink sets the face.
                root.walk().filterIsInstance<TextView>().firstOrNull { it !is Button }?.let {
                    it.typeface = font(it.context, Weight.DISPLAY)
                    it.letterSpacing = -0.01f
                }
            }
            CarPlayHostIntegration.Chrome.MENU -> {
                root.background = atmosphere(t)
                // Since DiPlay 0.2.19 the menu is a floating panel (header, category rail or chips,
                // page, footer) over a scrim. The panel keeps a surface, CarLink's glass, so the page
                // between the header and the footer does not open onto the canvas.
                ((root as? ViewGroup)?.getChildAt(0))?.background = glass(t, root.dp(MENU_PANEL_RADIUS_DP).toFloat())
                enlargeMenuTargets(root)
            }
            CarPlayHostIntegration.Chrome.SIDE_PANEL, CarPlayHostIntegration.Chrome.SAFE_AREA_EDITOR ->
                root.setBackgroundColor(t.base)
            CarPlayHostIntegration.Chrome.PICTURE_PANEL -> {
                root.background = glass(t, root.dp(22f).toFloat())
                root.setPadding(root.dp(20f), root.dp(16f), root.dp(20f), root.dp(16f))
                root.walk().filterIsInstance<TextView>().firstOrNull { it !is Button }?.let {
                    it.typeface = font(it.context, Weight.SEMIBOLD)
                    it.textSize = 20f
                    it.setPadding(0, 0, 0, it.dp(8f))
                }
                root.walk().filterIsInstance<Button>().forEach { button ->
                    val row = button.parent as? LinearLayout ?: return@forEach
                    if (row.orientation == LinearLayout.HORIZONTAL && row.indexOfChild(button) > 0) {
                        (button.layoutParams as? ViewGroup.MarginLayoutParams)?.marginStart = button.dp(12f)
                    }
                }
            }
        }
        styleTree(root, t, primary, skipFirstTitle = chrome == CarPlayHostIntegration.Chrome.WAITING ||
            chrome == CarPlayHostIntegration.Chrome.PICTURE_PANEL)
    }

    /**
     * DiPlay sizes its menu for handhelds: 48dp category buttons and about 32dp radio rows. The
     * menu is used while parked, but often on a head unit at arm's length, so every control gets
     * at least 48dp, and 64dp on a car display (CarLink's car profile). DiPlay's buttons repaint
     * their corners from their new height.
     */
    private fun enlargeMenuTargets(root: View) {
        val context = root.context
        val car = runCatching {
            UiProfileDetector.detect(context, UiPreferences(context).uiProfileMode) == UiProfile.CAR
        }.getOrDefault(false)
        val target = root.dp(if (car) MENU_CAR_TARGET_DP else MENU_MIN_TARGET_DP)
        // Radio buttons and switches are Buttons too.
        root.walk().filterIsInstance<Button>().forEach { if (it.minHeight < target) it.minHeight = target }
    }

    // ---------------------------------------------------------------- Android Auto (DiAuto)

    private fun styleAndroidAuto(root: View, chrome: HostIntegration.Chrome, t: Tokens) {
        val context = root.context
        when (chrome) {
            HostIntegration.Chrome.LOADING -> {
                val content = root.findViewById<LinearLayout>(AaR.id.loading_default_content) ?: return
                calmUsbReconnect(root)
                // Custom loading media (an Android Auto option) keeps its own black stage.
                if (content.visibility == View.VISIBLE) {
                    root.background = atmosphere(t).apply { alpha = 0xF2 }
                }
                if (content.findViewWithTag<View>(MARK_TAG) == null) {
                    content.addView(ImageView(context).apply {
                        tag = MARK_TAG
                        setImageDrawable(mark(context, t))
                        contentDescription = context.getString(R.string.app_name)
                    }, 0, LinearLayout.LayoutParams(content.dp(72f), content.dp(72f)).apply {
                        bottomMargin = content.dp(28f)
                    })
                }
                root.findViewById<TextView>(AaR.id.overlay_text)?.apply {
                    typeface = font(context, Weight.SEMIBOLD)
                    setTextColor(t.text)
                }
                root.findViewById<TextView>(AaR.id.loading_custom_text)?.typeface = font(context, Weight.MEDIUM)
                root.findViewById<TextView>(AaR.id.overlay_detail)?.apply {
                    typeface = font(context, Weight.REGULAR)
                    setTextColor(t.textSecondary)
                    textSize = 18f
                }
                root.findViewById<Button>(AaR.id.disconnect_button)?.apply {
                    pill(this, t, PillKind.GLASS)
                    minHeight = dp(56f)
                    textSize = 18f
                    (layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin = dp(28f)
                }
                root.walk().filterIsInstance<ProgressBar>().forEach {
                    it.indeterminateTintList = ColorStateList.valueOf(t.accent)
                }
            }
            HostIntegration.Chrome.RENDERER_BANNER -> {
                root.background = glass(t, root.dp(22f).toFloat())
                root.setPadding(root.dp(24f), root.dp(12f), root.dp(12f), root.dp(12f))
                (root.layoutParams as? FrameLayout.LayoutParams)?.let {
                    it.setMargins(root.dp(16f), 0, root.dp(16f), root.dp(16f))
                    root.layoutParams = it
                }
                val yes = context.getString(AaR.string.renderer_confirm_yes)
                styleTree(root, t, setOf(yes))
                root.walk().filterIsInstance<Button>().forEach {
                    (it.layoutParams as? ViewGroup.MarginLayoutParams)?.marginStart = it.dp(12f)
                }
            }
            HostIntegration.Chrome.EXIT_MENU -> {
                val stop = context.getString(AaR.string.exit_dialog_stop)
                fun styleMenu() {
                    styleTree(root, t, emptySet(), flatButtons = true)
                    root.walk().filterIsInstance<ListView>().forEach { list ->
                        list.divider = null
                        list.walk().forEach { styleExitRow(it, t, stop) }
                    }
                }
                styleMenu()
                // The rows are laid out after show(); color them as they arrive. Their size and font
                // come from CarLink's dialog_exit_item override: ListView measures fresh rows.
                root.walk().filterIsInstance<ListView>().forEach { list ->
                    list.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                        override fun onChildViewAdded(parent: View, child: View) {
                            child.walk().forEach { styleExitRow(it, t, stop) }
                        }
                        override fun onChildViewRemoved(parent: View, child: View) = Unit
                    })
                }
                root.post { styleMenu() }
            }
        }
    }

    /**
     * The engine shows "Connection lost" the moment a session drops. On a USB session that is
     * nearly always the cable being pulled, and CarLink then ends the session and opens Home within
     * about a second (SessionManager's USB grace), so the screen would flash for a moment and be
     * replaced. Hold it back: the last picture stays up for [USB_CALM_MILLIS], then the overlay
     * fades in if the drop was a real stall. The styler runs on every show, so each show resets it.
     */
    private fun calmUsbReconnect(root: View) {
        root.animate().cancel()
        val reconnecting = root.findViewById<TextView>(AaR.id.overlay_text)?.text?.toString() ==
            root.context.getString(AaR.string.connection_interrupted)
        if (reconnecting && HostIntegration.usbOnlySession) {
            root.alpha = 0f
            root.animate().alpha(1f).setStartDelay(USB_CALM_MILLIS).setDuration(200).start()
        } else {
            root.alpha = 1f
        }
    }

    private fun styleExitRow(view: View, t: Tokens, stop: String) {
        val row = view as? ViewGroup ?: return
        val text = row.walk().filterIsInstance<TextView>().firstOrNull() ?: return
        val icon = row.walk().filterIsInstance<ImageView>().firstOrNull()
        val isStop = text.text?.toString() == stop
        text.typeface = font(text.context, Weight.MEDIUM)
        text.setTextColor(if (isStop) t.fault else t.text)
        if (text.text?.toString() == HostIntegration.exitMenuHomeLabel) {
            icon?.clearColorFilter()
            icon?.setImageDrawable(mark(icon.context, t))
        } else {
            icon?.setColorFilter(if (isStop) t.fault else t.textSecondary)
        }
    }

    // ---------------------------------------------------------------- shared

    private enum class PillKind { ION, GLASS, DANGER }

    private fun styleTree(root: View, t: Tokens, primary: Set<String>, skipFirstTitle: Boolean = false,
                          flatButtons: Boolean = false) {
        var titleSkipped = !skipFirstTitle
        for (view in root.walk()) {
            when (view) {
                is RadioButton -> {
                    view.typeface = font(view.context, Weight.REGULAR)
                    view.buttonTintList = ColorStateList.valueOf(t.accent)
                }
                is CompoundButton -> view.typeface = font(view.context, Weight.REGULAR)
                is Button -> {
                    view.typeface = font(view.context, Weight.MEDIUM)
                    view.isAllCaps = false
                    if (flatButtons) {
                        view.setTextColor(t.accent)
                        continue
                    }
                    val label = view.text?.toString().orEmpty()
                    when {
                        label == "X" -> closeButton(view, t)
                        label in primary -> pill(view, t, PillKind.ION)
                        tintOf(view) == 0xFFC2352B.toInt() -> pill(view, t, PillKind.DANGER)
                        else -> pill(view, t, PillKind.GLASS)
                    }
                }
                is EditText -> {
                    view.typeface = font(view.context, Weight.REGULAR)
                    view.setTextColor(t.text)
                    view.setHintTextColor(t.textSecondary)
                    view.backgroundTintList = null
                    view.background = glass(t, view.dp(14f).toFloat())
                    view.setPadding(view.dp(16f), view.dp(12f), view.dp(16f), view.dp(12f))
                }
                is TextClock -> {
                    view.typeface = font(view.context, Weight.DISPLAY)
                    view.setTextColor(t.text)
                }
                is TextView -> {
                    if (!titleSkipped) { titleSkipped = true; continue }
                    val bold = view.typeface?.isBold == true
                    view.typeface = font(view.context, if (bold) Weight.SEMIBOLD else Weight.REGULAR)
                    // The accent is for what can be tapped: DiPlay's accent headers become eyebrows and
                    // its accent status lines plain secondary text.
                    if (view.currentTextColor == t.accent) {
                        view.setTextColor(t.textSecondary)
                        if (bold) {
                            view.isAllCaps = true
                            view.letterSpacing = 0.08f
                        }
                    }
                }
                is SeekBar -> {
                    view.progressTintList = ColorStateList.valueOf(t.accent)
                    view.thumbTintList = ColorStateList.valueOf(t.accent)
                    view.progressBackgroundTintList = ColorStateList.valueOf(t.textSecondary)
                }
            }
        }
    }

    private fun tintOf(view: View): Int? = view.backgroundTintList?.defaultColor
        ?: (view.background as? GradientDrawable)?.color?.defaultColor

    private fun pill(button: Button, t: Tokens, kind: PillKind) {
        val radius = button.dp(BUTTON_RADIUS_DP).toFloat()
        // FlowButton: blue for the one next step, the raised grey for the rest.
        val shape = when (kind) {
            PillKind.ION -> GradientDrawable().apply { cornerRadius = radius; setColor(t.fill) }
            PillKind.DANGER -> GradientDrawable().apply { cornerRadius = radius; setColor(t.danger) }
            PillKind.GLASS -> GradientDrawable().apply { cornerRadius = radius; setColor(t.raised) }
        }
        val mask = GradientDrawable().apply { cornerRadius = radius; setColor(Color.WHITE) }
        button.backgroundTintList = null
        button.background = RippleDrawable(ColorStateList.valueOf(t.ripple), shape, mask)
        button.stateListAnimator = null
        button.elevation = 0f
        button.setTextColor(when (kind) { PillKind.ION, PillKind.DANGER -> Color.WHITE; PillKind.GLASS -> t.text })
        if (button.paddingStart < button.dp(20f)) {
            button.setPaddingRelative(button.dp(24f), button.paddingTop, button.dp(24f), button.paddingBottom)
        }
    }

    private fun closeButton(button: Button, t: Tokens) {
        val icon = button.context.getDrawable(R.drawable.carlink_ic_close)?.mutate()?.apply { setTint(t.text) }
        val circle = glass(t, button.dp(BUTTON_RADIUS_DP).toFloat())
        val inset = button.dp(12f)
        button.text = ""
        button.backgroundTintList = null
        button.background = RippleDrawable(ColorStateList.valueOf(t.ripple),
            if (icon == null) circle else LayerDrawable(arrayOf(circle, InsetDrawable(icon, inset))), null)
        button.stateListAnimator = null
    }

    /** A panel: [Tokens.panel] inside a 1dp hairline. */
    private fun glass(t: Tokens, radius: Float): Drawable = GradientDrawable().apply {
        cornerRadius = radius
        setColor(t.panel)
        setStroke(Resources.getSystem().displayMetrics.density.roundToInt().coerceAtLeast(1), t.line)
    }

    /** The canvas: Flow's flat ink (or paper by day), no light. */
    private fun atmosphere(t: Tokens): Drawable = ColorDrawable(t.base)

    /** CarLink's mark: the frame in text color and the phone in the accent, as in Compose's CarLinkMark. */
    private fun mark(context: Context, t: Tokens): Drawable? {
        val frame = context.getDrawable(R.drawable.carlink_logo_mark_primary)?.mutate()?.apply { setTint(t.text) }
        val phone = context.getDrawable(R.drawable.carlink_logo_mark_accent)?.mutate()?.apply { setTint(t.accent) }
        return if (frame == null || phone == null) frame ?: phone else LayerDrawable(arrayOf(frame, phone))
    }

    private fun View.walk(): Sequence<View> = sequence {
        yield(this@walk)
        if (this@walk is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).walk())
    }

    private const val MARK_TAG = "carlink_mark"
    /** Longer than SessionManager's USB_GONE_CONNECTED_GRACE_MILLIS (1.2 s) plus the stop and the Home launch. */
    private const val USB_CALM_MILLIS = 2_500L
    /** FlowSizes.radius on the car canvas. */
    private const val BUTTON_RADIUS_DP = 14f
    /** DiPlay's own SWIPE_PANEL_RADIUS_DP, so the glass follows the panel's clip. */
    private const val MENU_PANEL_RADIUS_DP = 28f
    private const val MENU_MIN_TARGET_DP = 48f
    private const val MENU_CAR_TARGET_DP = 64f
}
