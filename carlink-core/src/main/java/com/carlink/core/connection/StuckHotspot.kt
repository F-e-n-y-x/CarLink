package com.carlink.core.connection

import android.content.Context
import com.carlink.core.core.Engine
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.settings.CarLinkPreferences
import com.carlink.core.settings.WirelessPath
import com.shilapi.xcertplay.network.CarHotspotRestart
import com.shilapi.xcertplay.network.CarHotspotTethering
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Whether DiPlay may restart a car hotspot that Android calls on while no interface carries it (seen on a Topway TS18
 * after sleep). A restart cuts off every device on the hotspot, so only with "Switch the car hotspot on", only while a
 * CarPlay start over the car hotspot waits for it, and once per start: the engine's own retries and CarLink's
 * recoveries belong to the same start.
 */
internal class StuckHotspot(
    private val enabled: () -> Boolean,
    private val state: () -> SessionState,
    private val permitted: () -> Boolean,
    private val canStartAgain: () -> Boolean,
    private val restartHotspot: (cancelled: () -> Boolean) -> Boolean,
    private val log: (String) -> Unit,
) {
    private val unused = AtomicBoolean(false)

    /** A new start (not a retry of one). */
    fun newStart() = unused.set(true)

    /** Called by the engine, off the main thread, once the hotspot stayed stuck. True when it is on again. */
    fun restart(cancelled: () -> Boolean): Boolean {
        val no = when {
            !enabled() -> "\"Switch the car hotspot on\" is off"
            !waiting(state()) -> "no CarPlay start is waiting for it"
            !permitted() -> "\"Modify system settings\" is not allowed"
            !canStartAgain() -> "CarLink has not switched it on by itself on this stereo yet, so it might stay off"
            !unused.getAndSet(false) -> "it was already restarted for this start"
            else -> null
        }
        log("the car hotspot is on but no interface carries it; " + (no?.let { "not restarting: $it" } ?: "restarting it once"))
        return no == null && restartHotspot(cancelled).also { log(if (it) "the car hotspot was restarted" else "the car hotspot restart did not finish") }
    }

    private fun waiting(state: SessionState) = state is SessionState.Active && state.request.engine == Engine.CARPLAY &&
        state.path == WirelessPath.CAR_HOTSPOT && state.phase != SessionState.Phase.Connected

    companion object {
        @Volatile private var instance: StuckHotspot? = null

        fun get(context: Context): StuckHotspot = instance ?: synchronized(this) {
            instance ?: create(context.applicationContext).also { instance = it }
        }

        private fun create(app: Context): StuckHotspot {
            val log = { message: String -> EventLog.add("CarLink", message) }
            return StuckHotspot(
                enabled = { CarLinkPreferences(app).autoCarHotspot },
                state = { Connection.get(app).state.value },
                permitted = { CarHotspotTethering.permitted(app) },
                canStartAgain = { CarHotspotRestart.canStartAgain(app) },
                restartHotspot = { cancelled -> CarHotspotRestart.restart(app, cancelled, log) },
                log = log,
            )
        }
    }
}
