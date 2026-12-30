package com.shilapi.xcertplay

import android.content.Context

/**
 * CarLink (#244): a stereo's home screen that shows CarPlay in a card. The card is a smaller window; some
 * launchers report it as multi-window (Topway), others not. CarPlay only shrank its picture there, or reconnected. With "Keep CarPlay in the launcher
 * card" and "Fit CarPlay to a split screen" both on, the card gets a view area of its own ([CarPlayViewAreas]), like
 * the head unit's split screen, and CarPlay moves between the card and the whole screen without reconnecting.
 */
internal object LauncherCardWindow {
    private const val PREFS = "carlink_launcher_card"
    /** Bars and camera strips shorten a full window on one side; a card is clearly smaller both ways. */
    private const val MAX_PERCENT = 85
    /** Both system bars take about 18 % of a 600 px high screen. */
    private const val FULL_PERCENT = 80

    fun enabled(context: Context): Boolean =
        AirPlayPersistence.loadCarPlaySameTask(context) && AirPlayPersistence.loadAdaptPipResolution(context)

    /** Whether a [width]x[height] window on a [screenWidth]x[screenHeight] screen is a card. */
    fun isCard(width: Int, height: Int, screenWidth: Int, screenHeight: Int): Boolean =
        width > 0 && height > 0 && screenWidth > 0 && screenHeight > 0 &&
            width * 100L < screenWidth * MAX_PERCENT.toLong() && height * 100L < screenHeight * MAX_PERCENT.toLong()

    /** Whether the window fills the screen but for its bars; a camera strip or a wide card is neither this nor [isCard]. */
    fun isFull(width: Int, height: Int, screenWidth: Int, screenHeight: Int): Boolean =
        screenWidth > 0 && screenHeight > 0 &&
            width * 100L >= screenWidth * FULL_PERCENT.toLong() && height * 100L >= screenHeight * FULL_PERCENT.toLong()

    /** The whole-screen window CarPlay had last on a screen turned this way: a start in the card makes its canvas that big. */
    fun fullWindow(context: Context, portrait: Boolean): Pair<Int, Int>? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val width = prefs.getInt("${key(portrait)}_width", 0)
        val height = prefs.getInt("${key(portrait)}_height", 0)
        return if (width > 0 && height > 0) width to height else null
    }

    fun saveFullWindow(context: Context, portrait: Boolean, width: Int, height: Int) {
        if (width <= 0 || height <= 0 || fullWindow(context, portrait) == width to height) return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("${key(portrait)}_width", width).putInt("${key(portrait)}_height", height).apply()
    }

    private fun key(portrait: Boolean) = if (portrait) "portrait" else "landscape"
}
