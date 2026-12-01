package com.andrerinas.openheadunit.aap

/** Prefer the associated station channel only on the initial native group attempt. */
object NativeGroupFrequencyPolicy {
    private val STATION_5 = setOf(5180, 5200, 5220, 5240, 5745, 5765, 5785, 5805, 5825)

    fun preferredFrequency(stationFrequency: Int, associated: Boolean, force24: Boolean,
                           retryCount: Int, recreateCount: Int): Int {
        if (!associated || force24 || retryCount != 0 || recreateCount != 0) return 0
        // Non-DFS 20 MHz primary channels; let the driver enforce its regulatory domain.
        return if (stationFrequency in STATION_5) stationFrequency else 0
    }

    /**
     * CarLink: whether a kept group may be read as it stands. Not when the car's own network now
     * wants another channel ([preferred] > 0), nor when the group sits on 2.4 GHz: wireless Android
     * Auto closes a 2.4 GHz link 3 s after it opens (S24, DiLink 3 Tang, 2026-12-01).
     * 0 = frequency unknown: keep it. A radio without 5 GHz ([band5Supported] false) can only make
     * a 2.4 GHz group, so there it is kept: remaking it on every start would only repeat the create.
     */
    fun keepsLiveGroup(liveFrequency: Int, preferred: Int, force24: Boolean, band5Supported: Boolean = true): Boolean = when {
        liveFrequency <= 0 -> true
        preferred > 0 -> liveFrequency == preferred
        else -> force24 || !band5Supported || liveFrequency !in 2400..2500
    }
}
