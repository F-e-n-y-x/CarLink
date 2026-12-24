package com.andrerinas.openheadunit.location

import android.location.Location
import android.os.SystemClock
import com.andrerinas.openheadunit.utils.Settings

/**
 * CarLink: stores the last known position, which only sunrise/sunset reads. The GPS gives a new one
 * every second while driving, and each save rewrites the whole settings file on the stereo's slow
 * storage. 10 km moves the sunset by well under a minute.
 */
internal class SavedLocation(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private var savedAt: Long? = null

    fun onFix(settings: Settings, location: Location) {
        if (location.latitude == 0.0 || location.longitude == 0.0) return
        val stored = settings.lastKnownLocation
        if (stored.latitude == location.latitude && stored.longitude == location.longitude) return
        val now = clock()
        val last = savedAt
        if (last != null && now - last < SAVE_INTERVAL_MS && stored.distanceTo(location) < SAVE_DISTANCE_METERS) return
        settings.lastKnownLocation = location
        savedAt = now
    }

    private companion object {
        const val SAVE_INTERVAL_MS = 10 * 60_000L
        const val SAVE_DISTANCE_METERS = 10_000f
    }
}
