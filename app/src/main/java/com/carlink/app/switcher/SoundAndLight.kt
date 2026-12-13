package com.carlink.app.switcher

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import kotlin.math.roundToInt

/**
 * The switcher's Volume and Brightness bars (#161): the screen's own volume and brightness, set
 * from the floating panel, so the driver need not reach for the stereo's buttons or leave the picture.
 *
 * Volume is the stream that is playing: the call's during a call, music's otherwise (CarPlay's and
 * Android Auto's media, directions and prompts play on it). It is changed without the system's
 * volume bar, which would cover the picture. Brightness is the system setting, which needs
 * "Modify system settings" once; [brightnessPercent] is null until it is granted. Main thread.
 */
object SoundAndLight {
    /** Brightness never goes below this share of its range, so the screen stays readable (the dimmer goes further). */
    private const val MIN_BRIGHTNESS_SHARE = 0.04f

    /** The system brightness setting's range (Settings.System.SCREEN_BRIGHTNESS). */
    private const val BRIGHTNESS_MAX = 255

    private fun audio(context: Context): AudioManager? = context.getSystemService(AudioManager::class.java)

    /** True while a call holds the audio: the bar then sets the call's volume. */
    fun inCall(context: Context): Boolean = audio(context)?.mode.let {
        it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_IN_COMMUNICATION
    }

    private fun stream(context: Context): Int = if (inCall(context)) AudioManager.STREAM_VOICE_CALL else AudioManager.STREAM_MUSIC

    /** The playing stream's volume in percent, or null when the stereo does not report one. */
    fun volumePercent(context: Context): Int? {
        val audio = audio(context) ?: return null
        val stream = stream(context)
        return runCatching {
            val min = if (Build.VERSION.SDK_INT >= 28) audio.getStreamMinVolume(stream) else 0
            percent(audio.getStreamVolume(stream), min, audio.getStreamMaxVolume(stream))
        }.getOrNull()
    }

    /** True when the playing stream is muted. */
    fun muted(context: Context): Boolean = runCatching { audio(context)?.isStreamMute(stream(context)) == true }.getOrDefault(false)

    /** Sets the playing stream to [percent] (unmuting it), without the system's volume bar. Returns the level it took. */
    fun setVolume(context: Context, percent: Int): Int? {
        val audio = audio(context) ?: return null
        val stream = stream(context)
        runCatching {
            val min = if (Build.VERSION.SDK_INT >= 28) audio.getStreamMinVolume(stream) else 0
            if (audio.isStreamMute(stream)) audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
            audio.setStreamVolume(stream, index(percent, min, audio.getStreamMaxVolume(stream)), 0)
        }.onFailure { Log.w(TAG, "cannot change the volume", it) }
        return volumePercent(context)
    }

    /** Mutes or unmutes the playing stream, as the bar's speaker icon does. */
    fun toggleMute(context: Context) {
        runCatching { audio(context)?.adjustStreamVolume(stream(context), AudioManager.ADJUST_TOGGLE_MUTE, 0) }
            .onFailure { Log.w(TAG, "cannot mute", it) }
    }

    /** True when CarLink may change the system brightness ("Modify system settings"). */
    fun canSetBrightness(context: Context): Boolean = runCatching { Settings.System.canWrite(context) }.getOrDefault(false)

    /** The system brightness in percent, or null when CarLink may not change it. */
    fun brightnessPercent(context: Context): Int? {
        if (!canSetBrightness(context)) return null
        return runCatching {
            percent(Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS), 0, BRIGHTNESS_MAX)
        }.getOrNull()
    }

    /**
     * Sets the system brightness to [percent]. Automatic brightness is turned off first: it would
     * undo the level at its next reading. Returns the level it took, or null when CarLink may not change it.
     */
    fun setBrightness(context: Context, percent: Int): Int? {
        if (!canSetBrightness(context)) return null
        val resolver = context.contentResolver
        return runCatching {
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            val value = brightnessValue(percent, BRIGHTNESS_MAX)
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value)
            percent(value, 0, BRIGHTNESS_MAX)
        }.onFailure { Log.w(TAG, "cannot change the brightness", it) }.getOrNull()
    }

    /** Opens Android's "Modify system settings" page for CarLink, the one-time grant brightness needs. */
    fun askBrightnessPermission(context: Context) {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Log.w(TAG, "cannot open Modify system settings", it) }
    }

    /** [value] in [min]..[max] as a percent. */
    internal fun percent(value: Int, min: Int, max: Int): Int =
        if (max <= min) 0 else ((value - min).coerceIn(0, max - min) * 100f / (max - min)).roundToInt()

    /** The stream index for [percent] of [min]..[max]. */
    internal fun index(percent: Int, min: Int, max: Int): Int =
        if (max <= min) min else min + (percent.coerceIn(0, 100) / 100f * (max - min)).roundToInt()

    /** The brightness setting for [percent] of [max], never under [MIN_BRIGHTNESS_SHARE] of it. */
    internal fun brightnessValue(percent: Int, max: Int): Int {
        val floor = (max * MIN_BRIGHTNESS_SHARE).roundToInt().coerceAtLeast(1)
        return (percent.coerceIn(0, 100) / 100f * max).roundToInt().coerceIn(floor, max)
    }

    private const val TAG = "CarLink-Switcher"
}
