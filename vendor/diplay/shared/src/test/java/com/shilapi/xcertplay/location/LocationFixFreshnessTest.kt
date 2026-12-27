package com.shilapi.xcertplay.location

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationFixFreshnessTest {
    private val age = 30_000L
    private val receivedAt = 10_000_000_000L
    private val now = receivedAt + 5_000_000_000L

    @Test fun liveFixIsFreshByArrivalTimeEvenWhenTheWallClockIsBehind() {
        assertTrue(isLocationFixFresh(
            liveUpdate = true,
            receivedAtNanos = receivedAt,
            locationTimeMillis = 2_000_000_000_000L,
            nowNanos = now,
            nowMillis = 1_000_000_000_000L,
            maxAgeMillis = age,
        ))
    }

    @Test fun oldLiveFixIsStaleByArrivalTimeEvenWhenTheWallClockIsAhead() {
        assertFalse(isLocationFixFresh(
            liveUpdate = true,
            receivedAtNanos = receivedAt,
            locationTimeMillis = 1_000_000_000_000L,
            nowNanos = receivedAt + 31_000_000_000L,
            nowMillis = 2_000_000_000_000L,
            maxAgeMillis = age,
        ))
    }

    @Test fun liveFixAtTheAgeLimitIsStillFresh() {
        assertTrue(isLocationFixFresh(
            liveUpdate = true,
            receivedAtNanos = receivedAt,
            locationTimeMillis = 0L,
            nowNanos = receivedAt + age * 1_000_000L,
            nowMillis = 0L,
            maxAgeMillis = age,
        ))
    }

    @Test fun seededFixStillUsesTheProviderTimestamp() {
        assertTrue(isLocationFixFresh(
            liveUpdate = false,
            receivedAtNanos = receivedAt,
            locationTimeMillis = 1_000_000L,
            nowNanos = now,
            nowMillis = 1_020_000L,
            maxAgeMillis = age,
        ))
        assertFalse(isLocationFixFresh(
            liveUpdate = false,
            receivedAtNanos = receivedAt,
            locationTimeMillis = 1_000_000L,
            nowNanos = now,
            nowMillis = 1_040_000L,
            maxAgeMillis = age,
        ))
    }
}
