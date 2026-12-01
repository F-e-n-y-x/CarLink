package com.carlink.core.perf

import com.shilapi.xcertplay.media.HostPerf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CarLink's experiment keys and the engine's are the same strings, and the registry lists each. */
class PerfCarPlayKeysTest {
    @Test fun engineKeysMatchTheRegistry() {
        assertEquals(HostPerf.KEEPALIVE, Perf.CP_KEEPALIVE)
        assertEquals(HostPerf.AUDIO_LATENCY, Perf.CP_AUDIO_LATENCY)
    }

    @Test fun everyCarPlayKeyIsRegisteredOffByDefault() {
        val keys = Perf.EXPERIMENTS.map { it.key }
        assertTrue(keys.containsAll(listOf(Perf.CP_AUDIO_LATENCY, Perf.CP_KEEPALIVE)))
        assertTrue(Perf.EXPERIMENTS.none { it.defaultOn })
        assertEquals(keys.sorted(), keys)
    }
}
