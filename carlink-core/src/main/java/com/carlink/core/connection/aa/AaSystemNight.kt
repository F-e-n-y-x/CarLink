package com.carlink.core.connection.aa

import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.util.Log
import com.andrerinas.openheadunit.HostIntegration
import com.andrerinas.openheadunit.aap.AapService

/**
 * ":aa" process: Android Auto's day and night from Android's dark theme (`DayNight.SYSTEM`, #227), for stereos that
 * switch Android itself with the headlights but have no signal CarLink knows. DiAuto asks [HostIntegration.systemNight]
 * at each of its own checks; a change of the theme asks it to check at once.
 */
internal object AaSystemNight {
    fun install(app: Context, prefs: SharedPreferences) {
        HostIntegration.systemNight = { if (on(prefs)) night(current()) else null }
        var last = night(current())
        app.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                val now = night(newConfig.uiMode)
                if (now == last) return
                last = now
                if (!on(prefs)) return
                Log.i("CarLink-AA2", "Android's theme is ${if (now == true) "dark" else "light"} now")
                // AapService listens for this package-local broadcast while it runs.
                app.sendBroadcast(Intent(AapService.ACTION_REQUEST_NIGHT_MODE_UPDATE).setPackage(app.packageName))
            }

            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = Unit
        })
    }

    private fun on(prefs: SharedPreferences) = prefs.getBoolean(AaSessionSettings.NIGHT_SYSTEM_KEY, false)

    /** The system's own configuration: an app theme (DiAuto sets one through AppCompat) never changes it. */
    private fun current() = Resources.getSystem().configuration.uiMode

    /** Dark (true) or light; null where Android does not say, and DiAuto's own choice stands. */
    fun night(uiMode: Int): Boolean? = when (uiMode and Configuration.UI_MODE_NIGHT_MASK) {
        Configuration.UI_MODE_NIGHT_YES -> true
        Configuration.UI_MODE_NIGHT_NO -> false
        else -> null
    }
}
