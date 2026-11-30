package com.carlink.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import com.carlink.core.ev.EvDebugReading
import com.carlink.core.ev.EvReading

/**
 * Debug builds only: sets or clears the EV test reading ([EvDebugReading]); see the debug manifest.
 *
 * `adb shell am broadcast -n com.carlink.app.hudtest/com.carlink.app.debug.EvDebugReceiver --ef percent 64 --ei range_km 310`
 * (no percent clears it). The reading lives in the main process until it restarts.
 */
class EvDebugReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val percent = intent.getFloatExtra("percent", -1f)
        EvDebugReading.reading = if (percent in 0f..100f) {
            EvReading(percent.toDouble(), null, intent.getIntExtra("range_km", 300), intent.getBooleanExtra("charging", false),
                SystemClock.elapsedRealtime())
        } else null
        Log.i("CarLink-EV", "debug reading: ${EvDebugReading.reading ?: "cleared"}")
    }
}
