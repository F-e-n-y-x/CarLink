package com.carlink.core.perf

/**
 * The audio delay told to the iPhone in /info while `cp-audio-latency` is on (docs/perf/LEDGER.md).
 * An estimate from the device's own buffer facts, not a measurement: four output periods, at least
 * 20 ms and at most 80 ms. The hidden `AudioTrack.getLatency` is not used. Input uses the same figure.
 */
object PerfAudioLatency {
    const val FLOOR_US = 20_000L
    const val CAP_US = 80_000L
    const val PERIODS = 4

    fun estimateMicros(framesPerBuffer: Int, sampleRate: Int): Long {
        if (framesPerBuffer <= 0 || sampleRate <= 0) return FLOOR_US
        val periods = PERIODS * framesPerBuffer * 1_000_000L / sampleRate
        return periods.coerceIn(FLOOR_US, CAP_US)
    }

    fun estimate(facts: PerfDeviceFacts): Pair<Long, Long> {
        val us = estimateMicros(facts.audioFramesPerBuffer, facts.audioSampleRate)
        return us to us
    }
}
