package com.carlink.core.perf

import org.junit.Assert.assertEquals
import org.junit.Test

class PerfAudioLatencyTest {
    @Test fun fourPeriodsOfTheDevicesBuffer() {
        assertEquals(40_000L, PerfAudioLatency.estimateMicros(480, 48_000)) // 10 ms periods
    }

    @Test fun neverBelowTheFloorOrAboveTheCap() {
        assertEquals(PerfAudioLatency.FLOOR_US, PerfAudioLatency.estimateMicros(64, 48_000))
        assertEquals(PerfAudioLatency.CAP_US, PerfAudioLatency.estimateMicros(4_096, 48_000))
    }

    @Test fun unknownFactsGiveTheFloor() {
        assertEquals(PerfAudioLatency.FLOOR_US, PerfAudioLatency.estimateMicros(0, 0))
    }
}
