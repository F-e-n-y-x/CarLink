package com.shilapi.xcertplay.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.shilapi.xcertplay.transport.CarPlayLocationFix
import com.shilapi.xcertplay.transport.Iap2LocationProvider
import com.shilapi.xcertplay.transport.NmeaLocationEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground Android location source for iAP2 LocationInformation.
 *
 * The freshest usable fix from GPS, fused, or network location is sent.
 */
class AndroidCarPlayLocationProvider(
    context: Context,
    private val preferredLocationAgeMillis: Long = DEFAULT_PREFERRED_LOCATION_AGE_MILLIS,
) : Iap2LocationProvider {
    private val locationManager =
        context.applicationContext.getSystemService(LocationManager::class.java)
    private val stateLock = Any()
    private val preferredProviders = buildList {
        add(LocationManager.GPS_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(LocationManager.FUSED_PROVIDER)
        }
        add(LocationManager.NETWORK_PROVIDER)
    }.filter { it in locationManager.allProviders }
    private val latestFixes = ConcurrentHashMap<String, RecordedLocationFix>() // CarLink: upstream PR #1480
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val provider = location.provider ?: return
            if (provider in preferredProviders) {
                latestFixes[provider] = RecordedLocationFix( // CarLink: upstream PR #1480
                    location = location,
                    receivedAtNanos = liveFixArrival(latestFixes[provider], location, SystemClock.elapsedRealtimeNanos()), // CarLink
                    liveUpdate = true,
                )
            }
        }

        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        override fun onStatusChanged(provider: String, status: Int, extras: Bundle?) = Unit
    }

    private var started = false

    @SuppressLint("MissingPermission")
    override fun start(): Boolean = synchronized(stateLock) {
        if (started) {
            true
        } else {
            seedLastKnownLocations()
            var subscribedProviders = 0
            for (provider in preferredProviders) {
                try {
                    locationManager.requestLocationUpdates(
                        provider,
                        UPDATE_INTERVAL_MILLIS,
                        MIN_DISTANCE_METERS,
                        listener,
                        Looper.getMainLooper(),
                    )
                    subscribedProviders++
                } catch (error: Exception) {
                    Log.w(TAG, "Could not subscribe to Android location provider $provider", error)
                }
            }
            started = subscribedProviders > 0
            if (!started) {
                Log.w(TAG, "No Android location provider could be started")
            }
            started
        }
    }

    @SuppressLint("MissingPermission")
    private fun seedLastKnownLocations() {
        for (provider in preferredProviders) {
            val location = try {
                locationManager.getLastKnownLocation(provider)
            } catch (error: Exception) {
                Log.w(TAG, "Could not read last known location from $provider", error)
                null
            } ?: continue
            latestFixes[provider] = RecordedLocationFix( // CarLink: upstream PR #1480
                location = location,
                receivedAtNanos = SystemClock.elapsedRealtimeNanos(),
                liveUpdate = false,
            )
            Log.i(
                TAG,
                "Seeded $provider location ageMs=${(System.currentTimeMillis() - location.time).coerceAtLeast(0)}",
            )
        }
    }

    override fun stop() {
        val shouldUnregister = synchronized(stateLock) {
            val wasStarted = started
            started = false
            wasStarted
        }
        if (!shouldUnregister) return
        try {
            locationManager.removeUpdates(listener)
        } catch (_: Exception) {
            // Already unregistered.
        }
    }

    override fun latestNmea(): String? {
        val fix = latestFix() ?: return null
        return try {
            NmeaLocationEncoder.encode(
                CarPlayLocationFix(
                    latitudeDegrees = fix.latitude,
                    longitudeDegrees = fix.longitude,
                    altitudeMeters = fix.altitude.takeIf { fix.hasAltitude() }?.toDouble(),
                    bearingDegrees = fix.bearing.takeIf { fix.hasBearing() }?.toDouble(),
                    speedMetersPerSecond = fix.speed.takeIf { fix.hasSpeed() }?.toDouble(),
                    accuracyMeters = fix.accuracy.takeIf { fix.hasAccuracy() }?.toDouble(),
                    timestampMillis = fix.time,
                ),
            )
        } catch (error: Throwable) {
            Log.w(TAG, "Could not encode Android location as NMEA", error)
            null
        }
    }

    // CarLink: upstream PR #1480
    private fun latestFix(): Location? = freshestLocationFix(
        preferredProviders.mapNotNull(latestFixes::get),
        nowNanos = SystemClock.elapsedRealtimeNanos(),
        nowMillis = System.currentTimeMillis(),
        maxAgeMillis = preferredLocationAgeMillis,
    )

    companion object {
        private const val TAG = "CarPlayLocation"
        private const val UPDATE_INTERVAL_MILLIS = 1_000L
        private const val MIN_DISTANCE_METERS = 0f
        private const val DEFAULT_PREFERRED_LOCATION_AGE_MILLIS = 30_000L
    }
}

/** CarLink: upstream PR #1480. [receivedAtNanos] is on the elapsedRealtime clock. */
internal data class RecordedLocationFix(
    val location: Location,
    val receivedAtNanos: Long,
    val liveUpdate: Boolean,
)

/**
 * CarLink: upstream PR #1480, on elapsedRealtimeNanos: the PR's System.nanoTime() stops in deep sleep, so a
 * position from before the sleep looked fresh on waking.
 *
 * A live fix is as old as the time since it arrived, not as old as the system clock
 * says it is: a head unit RTC that resets and later jumps must not hide fresh fixes
 * or keep stale ones alive. Seeded fixes have no arrival time to use, so they keep
 * the provider timestamp comparison against the wall clock.
 */
internal fun isLocationFixFresh(
    liveUpdate: Boolean,
    receivedAtNanos: Long,
    locationTimeMillis: Long,
    nowNanos: Long,
    nowMillis: Long,
    maxAgeMillis: Long,
): Boolean = if (liveUpdate) {
    (nowNanos - receivedAtNanos).coerceAtLeast(0L) / 1_000_000L <= maxAgeMillis
} else {
    nowMillis - locationTimeMillis <= maxAgeMillis
}

/**
 * CarLink: the newest usable fix. A live one comes before a seeded one. Seeded fixes all arrive at the start, so
 * among them the provider's own time decides, not the order they were read in (the PR's rule).
 */
internal fun freshestLocationFix(
    fixes: List<RecordedLocationFix>,
    nowNanos: Long,
    nowMillis: Long,
    maxAgeMillis: Long,
): Location? = fixes
    .filter { isLocationFixFresh(it.liveUpdate, it.receivedAtNanos, it.location.time, nowNanos, nowMillis, maxAgeMillis) }
    .maxWithOrNull(compareBy<RecordedLocationFix>({ it.liveUpdate }, { if (it.liveUpdate) it.receivedAtNanos else it.location.time }))
    ?.location

/**
 * CarLink: when a live fix arrived. A GPS driver that repeats its last fix delivers it anew each second; one with the
 * same elapsed time and place as the [previous] fix of its provider keeps that one's arrival, so it grows old. The two times are
 * only compared for equality, never with our clock: a GPS clock that stops in deep sleep lags behind it for good.
 */
internal fun liveFixArrival(previous: RecordedLocationFix?, location: Location, nowNanos: Long): Long =
    previous?.takeIf {
        location.elapsedRealtimeNanos > 0 && it.location.elapsedRealtimeNanos == location.elapsedRealtimeNanos &&
            it.location.latitude == location.latitude && it.location.longitude == location.longitude
    }?.receivedAtNanos ?: nowNanos
