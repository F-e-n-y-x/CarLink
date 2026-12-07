package com.shilapi.xcertplay.airplay

import org.junit.Assert.*
import org.junit.Test

class KeepAliveStatsTest {
    private fun ms(v: Long) = v * 1_000_000L

    private val config = AirPlayConfig(
        deviceName = "test", deviceId = "02:00:00:00:00:02", btMac = "02:00:00:00:00:02",
        sourceVersion = "366.0", main = AirPlayDisplayConfig(widthPixels = 1280, heightPixels = 720),
    )

    @Test fun infoAdvertisesTheKeepaliveOnlyWhenAsked() {
        val off = AirPlayInfoPlist.build(config, keepAlive = false)
        assertEquals(false, off["keepAliveLowPower"])
        assertEquals(false, off["keepAliveSendStatsAsBody"])
        val on = AirPlayInfoPlist.build(config, keepAlive = true)
        assertEquals(true, on["keepAliveLowPower"])
        assertEquals(true, on["keepAliveSendStatsAsBody"])
        // Nothing else moves.
        val rest = { m: Map<String, Any?> -> m.filterKeys { !it.startsWith("keepAlive") && it != "hidDevices" } } // descriptors are arrays
        assertEquals(rest(off), rest(on))
    }

    @Test fun infoAdvertisesTheAudioLatencyOnlyWhenGiven() {
        fun latencies(m: Map<String, Any?>) = (m["audioLatencies"] as List<*>).map { (it as Map<*, *>) }
        assertTrue(latencies(AirPlayInfoPlist.build(config, keepAlive = false, audioLatency = null)).all {
            it["inputLatencyMicros"] == 0L && it["outputLatencyMicros"] == 0L })
        val set = latencies(AirPlayInfoPlist.build(config, keepAlive = false,
            audioLatency = com.shilapi.xcertplay.media.AudioLatencyMicros(30_000, 40_000)))
        assertEquals(9, set.size)
        assertTrue(set.all { it["inputLatencyMicros"] == 30_000L && it["outputLatencyMicros"] == 40_000L })
    }

    @Test fun windowCountsBeaconsAndTheLargestGap() {
        val stats = KeepAliveStats(0)
        assertNull(stats.window(ms(4_000)))
        stats.onBeacon(ms(1_000), 40)
        stats.onBeacon(ms(2_000), 40)
        stats.onBeacon(ms(4_500), 41)
        assertEquals("PERF cp-keepalive window 5.0s beacons=3 bytes=121 gap-max=2500", stats.window(ms(5_000)))
        // The next window starts empty; a gap still open at its end is counted.
        assertEquals("PERF cp-keepalive window 5.0s beacons=0 bytes=0 gap-max=5500", stats.window(ms(10_000)))
    }

    @Test fun aSilentIphoneShowsAsAGapFromTheStart() {
        val stats = KeepAliveStats(ms(1_000))
        assertEquals("PERF cp-keepalive window 6.0s beacons=0 bytes=0 gap-max=6000", stats.window(ms(7_000)))
        assertEquals(6_000, stats.sinceLastMs(ms(7_000)))
    }

    @Test fun endLineSaysWhetherTcpLivenessEndedTheSession() {
        val stats = KeepAliveStats(0)
        stats.onBeacon(ms(1_000), 40)
        assertEquals("PERF cp-keepalive end asked=true reason=control_I/O_failed:_Connection_timed_out beacons=1 since-last-ms=19000 tcp-liveness=fired",
            stats.end(ms(20_000), "control I/O failed: Connection timed out"))
        assertTrue(stats.end(ms(20_000), "peer EOF").endsWith("tcp-liveness=no"))
        assertFalse(KeepAliveStats.tcpLivenessFired("session closed"))
        assertTrue(KeepAliveStats.tcpLivenessFired("failed: ETIMEDOUT (Connection timed out)"))
    }

    @Test fun endLineSaysWhenTheIphoneNeverAskedForTheKeepalive() {
        assertEquals("PERF cp-keepalive end asked=false reason=peer_EOF beacons=0 since-last-ms=3000 tcp-liveness=no",
            KeepAliveStats(0).end(ms(3_000), "peer EOF", asked = false))
    }
}
