package com.carlink.core.connection

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.HostIntegration
import com.andrerinas.openheadunit.aap.AapService

/**
 * A Reglink stereo's headlight/illumination (ILL) state. `DisplayController` in
 * `com.reglink.services` sets the shared variable `day_mode` (true = day, false = night) and sends
 * the AutoNavi headlight broadcast (`KEY_TYPE` 10017, `EXTRA_HEADLIGHT_STATE` 1 day / 0 night) on
 * every lamp change. The stereo's own launcher, settings and CarPlay app all follow `day_mode`.
 *
 * CarLink reads the initial value from the exported shared-variable provider and follows the
 * broadcast after that. Main process: [HeadUnitSignals] (CarPlay's `stereoNight` and CarLink's own
 * theme). ":aa": DiAuto's `HostIntegration.carSignalNight` (its CAR_SIGNAL night mode).
 */
internal object ReglinkLights {
    private const val PROVIDER = "content://com.reglink.services.provider.sharedvar"
    private const val KEY_DAY_MODE = "day_mode"
    private const val ACTION_HEADLIGHT = "AUTONAVI_STANDARD_BROADCAST_RECV"
    private const val KEY_TYPE = "KEY_TYPE"
    private const val TYPE_HEADLIGHT = 10017
    private const val EXTRA_HEADLIGHT_STATE = "EXTRA_HEADLIGHT_STATE"

    private val main by lazy { Handler(Looper.getMainLooper()) }

    @Volatile private var night: Boolean? = null
    @Volatile private var installed = false

    /** The head unit runs `com.reglink.services`. */
    fun present(context: Context): Boolean = ReglinkHeadUnit.present(context)

    /** Night (true) or day (false); null off a Reglink unit or before the stereo has a value. */
    fun lightsNight(context: Context): Boolean? {
        if (!present(context)) return null
        night?.let { return it }
        return read(context)?.also { night = it }
    }

    /** `day_mode` is day = true; the stereo's night is its inverse. */
    internal fun nightFromDayMode(day: Boolean): Boolean = !day

    /** The AutoNavi headlight extra: 1 = day, 0 = night; null for anything else. */
    internal fun nightFromHeadlightState(state: Int): Boolean? = when (state) {
        1 -> false
        0 -> true
        else -> null
    }

    /** Reads `day_mode` from the exported shared-variable provider; null before it exists. */
    private fun read(context: Context): Boolean? {
        val request = Bundle().apply { putInt("value_type", 2) }
        val reply = runCatching {
            context.contentResolver.call(Uri.parse(PROVIDER), "get", KEY_DAY_MODE, request)
        }.getOrNull() ?: return null
        if (!reply.containsKey("value")) return null
        return nightFromDayMode(reply.getBoolean("value", true))
    }

    /** Both processes, once. Main: CarLink/CarPlay follow it; ":aa": Android Auto's CAR_SIGNAL follows it. */
    fun install(context: Context) {
        val app = context.applicationContext
        if (installed || !present(app)) return
        installed = true
        val androidAutoProcess = CarLinkCore.isAndroidAutoProcess(app)

        fun publish(value: Boolean?) {
            if (value == null || night == value) return
            night = value
            if (androidAutoProcess) {
                HostIntegration.carSignalNight = value
                // NightModeManager reads the hook on its next update; ask the running service now.
                app.sendBroadcast(Intent(AapService.ACTION_REQUEST_NIGHT_MODE_UPDATE).setPackage(app.packageName))
            } else {
                HeadUnitSignals.publish(value)
            }
        }

        // The provider may not be ready in the first moments after boot; retry a few times. Read off
        // the main thread: the provider waits up to 4 s for the shared-variable service.
        fun refresh() = Thread({ publish(read(app)) }, "carlink-reglink-lights").start()
        refresh()
        main.postDelayed({ refresh() }, RETRY_MILLIS)
        main.postDelayed({ refresh() }, RETRY_MILLIS * 3)

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getIntExtra(KEY_TYPE, -1) != TYPE_HEADLIGHT) return
                val state = intent.getIntExtra(EXTRA_HEADLIGHT_STATE, -1)
                publish(nightFromHeadlightState(state) ?: read(app))
            }
        }
        runCatching {
            ContextCompat.registerReceiver(app, receiver, IntentFilter(ACTION_HEADLIGHT), ContextCompat.RECEIVER_EXPORTED)
        }
    }

    private const val RETRY_MILLIS = 1_500L
}
