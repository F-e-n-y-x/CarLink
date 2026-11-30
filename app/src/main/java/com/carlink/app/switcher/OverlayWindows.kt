package com.carlink.app.switcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import kotlin.math.abs

/**
 * The owners Compose needs in a window that no activity hosts. Resumed while the window is
 * attached, destroyed when it is removed.
 */
internal class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry
    override val viewModelStore = ViewModelStore()

    init {
        savedState.performRestore(null)
        registry.currentState = Lifecycle.State.RESUMED
    }

    fun attach(view: View) {
        view.setViewTreeLifecycleOwner(this)
        view.setViewTreeSavedStateRegistryOwner(this)
        view.setViewTreeViewModelStoreOwner(this)
    }

    fun destroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        viewModelStore.clear()
    }
}

@Suppress("DEPRECATION")
private val overlayType: Int
    get() = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    else WindowManager.LayoutParams.TYPE_PHONE

/** A Compose overlay window: its owners, adding, removing, and moving it back on top. */
@SuppressLint("ViewConstructor")
internal abstract class OverlayWindow(context: Context, protected val windowManager: WindowManager, content: @Composable () -> Unit) :
    FrameLayout(context) {
    private val owner = OverlayOwner()
    abstract val params: WindowManager.LayoutParams

    init {
        val compose = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent(content)
        }
        owner.attach(this)
        addView(compose, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    open fun show() = windowManager.addView(this, params)

    fun remove() {
        runCatching { windowManager.removeViewImmediate(this) }
        owner.destroy()
    }

    /** Back on top of overlays added since (the screen dimmer); its content is composed again. */
    fun restack() {
        if (!isAttachedToWindow) return
        runCatching {
            windowManager.removeViewImmediate(this)
            windowManager.addView(this, params)
        }
        if (isFocusableInTouchMode) requestFocus()
    }

    protected fun overlayParams(width: Int, height: Int, flags: Int, title: String) = WindowManager.LayoutParams(
        width, height, overlayType,
        flags or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        this.title = title
        if (Build.VERSION.SDK_INT >= 28) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }
}

/**
 * The floating button's window: [size] × [size] px, never focusable, so the projection keeps key
 * focus and every touch outside the button goes straight to it. A tap opens the panel; a press
 * held [LONG_PRESS_MS] lifts the button, and it then follows the finger anywhere. The container
 * handles touches with raw screen coordinates (the window moves under the finger, so view-relative
 * coordinates would jitter); the Compose content only draws.
 */
@SuppressLint("ViewConstructor")
internal class ButtonWindow(
    context: Context,
    windowManager: WindowManager,
    size: Int,
    spot: Spot,
    private val callbacks: Callbacks,
    content: @Composable () -> Unit,
) : OverlayWindow(context, windowManager, content) {
    interface Callbacks {
        fun onTap()
        fun onTouchStart()
        fun onDrag(x: Int, y: Int): Spot
        fun onRelease(x: Int, y: Int)
    }

    override val params = overlayParams(size, size, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, "CarLink switcher").apply {
        x = spot.x
        y = spot.y
    }

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val handler = Handler(Looper.getMainLooper())
    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false
    /** The finger moved before the long press: neither a tap nor a drag (a brush while reaching for the dock). */
    private var brushed = false
    private val lift = Runnable {
        dragging = true
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    init {
        isClickable = true
        isFocusable = false
    }

    val spot: Spot get() = Spot(params.x, params.y)

    fun moveTo(x: Int, y: Int) {
        if (params.x == x && params.y == y) return
        params.x = x
        params.y = y
        if (isAttachedToWindow) runCatching { windowManager.updateViewLayout(this, params) }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

    @SuppressLint("ClickableViewAccessibility") // performClick() is called for taps below.
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX; downRawY = event.rawY
                startX = params.x; startY = params.y
                dragging = false
                brushed = false
                handler.postDelayed(lift, LONG_PRESS_MS)
                callbacks.onTouchStart()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragging && !brushed && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                    brushed = true
                    handler.removeCallbacks(lift)
                }
                if (dragging) {
                    val spot = callbacks.onDrag(startX + dx.toInt(), startY + dy.toInt())
                    moveTo(spot.x, spot.y)
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(lift)
                when {
                    dragging -> callbacks.onRelease(params.x, params.y)
                    !brushed -> performClick()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(lift)
                if (dragging) callbacks.onRelease(params.x, params.y)
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        callbacks.onTap()
        return true
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(lift)
        super.onDetachedFromWindow()
    }

    companion object {
        /** How long a press is held before the button follows the finger. */
        const val LONG_PRESS_MS = 400L
    }
}

/**
 * The panel's and the switch prompt's window, focusable so Back and the wheel reach it (no text
 * field, so never the keyboard).
 *
 * - [place] null: full screen and transparent. Its content puts the card beside the button, and a
 *   touch anywhere else only closes it, so that tap never also presses the phone's picture.
 * - [place] given: the card's own size ([FLAG_NOT_TOUCH_MODAL]: touches outside it go to the
 *   picture), at the spot [place] picks for its measured size. Used by the switch prompt, which
 *   an outside tap must not answer.
 *
 * Every touch and key counts as activity ([onActivity]). Keys go through [keyFor] first: the
 * learned wheel buttons, translated as CarLink's own screens translate them.
 */
@SuppressLint("ViewConstructor")
internal class PanelWindow(
    context: Context,
    windowManager: WindowManager,
    private val place: ((width: Int, height: Int) -> Spot)?,
    private val onBack: () -> Unit,
    private val onClose: () -> Unit = {},
    private val onActivity: () -> Unit = {},
    private val keyFor: (Int) -> PanelKey = { PanelKey.Pass },
    content: @Composable () -> Unit,
) : OverlayWindow(context, windowManager, content) {
    override val params = overlayParams(
        if (place == null) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT,
        if (place == null) WindowManager.LayoutParams.MATCH_PARENT else WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM or (if (place != null) WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL else 0),
        if (place == null) "CarLink switcher panel" else "CarLink switch prompt",
    )

    init {
        isFocusableInTouchMode = true
        // The Compose content takes the key focus, so the wheel's keys reach its focus system
        // (a focused FrameLayout would keep them); dispatchKeyEvent below still sees every key first.
        descendantFocusability = FOCUS_AFTER_DESCENDANTS
        if (place != null) {
            // Hidden until measured and placed, so it never flashes in the corner.
            alpha = 0f
            addOnLayoutChangeListener { _, l, t, r, b, ol, ot, oldR, ob ->
                if (r - l == oldR - ol && b - t == ob - ot && alpha == 1f) return@addOnLayoutChangeListener
                val spot = place.invoke(r - l, b - t)
                params.x = spot.x
                params.y = spot.y
                runCatching { windowManager.updateViewLayout(this, params) }
                alpha = 1f
            }
        }
    }

    override fun show() {
        super.show()
        requestFocus()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        onActivity()
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        onActivity()
        val released = event.action == KeyEvent.ACTION_UP && !event.isCanceled
        return when (val key = keyFor(event.keyCode)) {
            PanelKey.Close -> { if (released) onClose(); true }
            PanelKey.Back -> { if (released) onBack(); true }
            is PanelKey.Step -> super.dispatchKeyEvent(KeyEvent(event.downTime, event.eventTime, event.action, KeyEvent.KEYCODE_TAB,
                event.repeatCount, if (key.by < 0) KeyEvent.META_SHIFT_ON else 0))
            is PanelKey.As -> super.dispatchKeyEvent(KeyEvent(event.downTime, event.eventTime, event.action, key.keyCode, event.repeatCount))
            PanelKey.Pass -> super.dispatchKeyEvent(event)
        }
    }
}
