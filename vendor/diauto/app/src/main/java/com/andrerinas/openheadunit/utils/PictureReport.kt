package com.andrerinas.openheadunit.utils

import android.app.Activity
import android.graphics.Bitmap
import android.os.Build
import android.view.TextureView
import android.view.View
import android.view.WindowInsets
import kotlin.math.abs

/**
 * CarLink (#174): log lines that tell apart "Android Auto sends an almost empty picture" from "the picture is
 * drawn wrongly here". Numbers only: nothing of what is on the screen can be read back from them.
 */
object PictureReport {
    private const val BANDS = 10
    private const val W = 90
    private const val H = 160
    /** How far a pixel's brightness (0-255) is from its band's usual one before it counts as something drawn. */
    private const val DIFFERENT = 24

    /** For each tenth of the picture, top to bottom: its usual brightness and the percentage of pixels that differ from it. */
    fun bands(pixels: IntArray, width: Int, height: Int): String = (0 until BANDS).joinToString(" ") { band ->
        val from = height * band / BANDS * width
        val to = height * (band + 1) / BANDS * width
        val luma = IntArray(to - from) { i ->
            val p = pixels[from + i]
            ((p shr 16 and 255) * 3 + (p shr 8 and 255) * 6 + (p and 255)) / 10
        }
        val usual = luma.sorted()[luma.size / 2]
        "$usual/${luma.count { abs(it - usual) > DIFFERENT } * 100 / luma.size}%"
    }

    /** The decoded picture as it came, before this app scales it. Only a TextureView can be read; main thread. */
    fun logPicture(view: View) {
        if (view !is TextureView || !view.isAvailable) return
        try {
            val bitmap = view.getBitmap(Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)) ?: return
            val pixels = IntArray(W * H)
            bitmap.getPixels(pixels, 0, W, 0, 0, W, H)
            bitmap.recycle()
            AppLog.i("[Picture] brightness/detail per tenth, top to bottom: ${bands(pixels, W, H)}")
        } catch (e: Throwable) {
            AppLog.w("[Picture] could not be read: $e")
        }
    }

    /** What Android says about the window against where the projection view really is. */
    fun logWindow(activity: Activity, view: View) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            val metrics = activity.windowManager.currentWindowMetrics
            val at = IntArray(2).also { view.getLocationOnScreen(it) }
            val dm = activity.resources.displayMetrics
            val insets = metrics.windowInsets
            AppLog.i("[Window] bounds=${metrics.bounds} view=${view.width}x${view.height} at ${at[0]},${at[1]} " +
                "metrics=${dm.widthPixels}x${dm.heightPixels}@${dm.densityDpi} " +
                "bars=${insets.getInsets(WindowInsets.Type.systemBars())} " +
                "barsWhenShown=${insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars())} " +
                "cutout=${insets.getInsets(WindowInsets.Type.displayCutout())}")
        } catch (e: Exception) {
            AppLog.w("[Window] could not be read: $e")
        }
    }
}
