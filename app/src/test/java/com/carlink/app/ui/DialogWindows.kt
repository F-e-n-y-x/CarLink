package com.carlink.app.ui

import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.AndroidComposeTestRule

/** The root view of every open window, the newest last. */
@Suppress("UNCHECKED_CAST")
internal fun windowRoots(): List<View> {
    val type = Class.forName("android.view.WindowManagerGlobal")
    val global = type.getMethod("getInstance").invoke(null)
    val root = type.getMethod("getRootView", String::class.java)
    return (type.getMethod("getViewRootNames").invoke(global) as Array<String>).mapNotNull { root.invoke(global, it) as View? }
}

/**
 * Makes the open dialogs as wide as the screen, so that the compose rule comes to rest below 600dp with
 * a dialog that has a text field. Call it before the first waitForIdle.
 *
 * There Android measures a dialog window twice per layout: at its preferred width (320 or 440dp), then
 * wider. The second pass leaves Compose with a measure to do. A device does it with its next frame, but
 * waitForIdle asks for a new layout instead, which measures twice again, and never ends. A window as wide
 * as the screen is measured once. Only for dialogs that fill their width anyway: one with a few words
 * becomes wider than on a device.
 */
internal fun <A : ComponentActivity> AndroidComposeTestRule<*, A>.measureDialogsOnce() = runOnUiThread {
    windowRoots().filter { it.layoutParams.width == WindowManager.LayoutParams.WRAP_CONTENT }.forEach { dialog ->
        dialog.layoutParams.width = WindowManager.LayoutParams.MATCH_PARENT
        activity.windowManager.updateViewLayout(dialog, dialog.layoutParams)
    }
}
