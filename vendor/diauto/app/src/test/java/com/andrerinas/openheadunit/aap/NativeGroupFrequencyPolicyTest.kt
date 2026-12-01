package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertEquals
import org.junit.Test

class NativeGroupFrequencyPolicyTest {
    @Test fun prefersAssociatedNonDfsChannel() {
        for (frequency in listOf(5180, 5200, 5240, 5745, 5825))
            assertEquals(frequency, NativeGroupFrequencyPolicy.preferredFrequency(frequency, true, false, 0, 0))
    }
    @Test fun leavesUnsupportedAndDfsChannelsToDriver() {
        for (frequency in listOf(0, 2412, 5260, 5500, 5181, 5955))
            assertEquals(0, NativeGroupFrequencyPolicy.preferredFrequency(frequency, true, false, 0, 0))
    }
    @Test fun preservesForcedBandAndFallsBackOnRecovery() {
        assertEquals(0, NativeGroupFrequencyPolicy.preferredFrequency(5200, false, false, 0, 0))
        assertEquals(0, NativeGroupFrequencyPolicy.preferredFrequency(5200, true, true, 0, 0))
        assertEquals(0, NativeGroupFrequencyPolicy.preferredFrequency(5200, true, false, 1, 0))
        assertEquals(0, NativeGroupFrequencyPolicy.preferredFrequency(5200, true, false, 0, 1))
    }

    // CarLink: a kept group follows the car's network, and leaves 2.4 GHz once none is wanted.
    @Test fun keepsLiveGroupOnlyOnTheWantedChannel() {
        assertEquals(true, NativeGroupFrequencyPolicy.keepsLiveGroup(5200, 5200, false))
        assertEquals(false, NativeGroupFrequencyPolicy.keepsLiveGroup(5240, 5200, false))
        assertEquals(false, NativeGroupFrequencyPolicy.keepsLiveGroup(2437, 5200, false))
        assertEquals(true, NativeGroupFrequencyPolicy.keepsLiveGroup(5240, 0, false))
        assertEquals(false, NativeGroupFrequencyPolicy.keepsLiveGroup(2437, 0, false))
        assertEquals(true, NativeGroupFrequencyPolicy.keepsLiveGroup(2437, 0, true))
        assertEquals(true, NativeGroupFrequencyPolicy.keepsLiveGroup(0, 2437, false))
    }

    // CarLink: a radio without 5 GHz can only make a 2.4 GHz group, so that group is kept.
    @Test fun keepsA24GroupWhenTheRadioHasNo5GHz() {
        assertEquals(true, NativeGroupFrequencyPolicy.keepsLiveGroup(2437, 0, false, band5Supported = false))
        assertEquals(false, NativeGroupFrequencyPolicy.keepsLiveGroup(2437, 0, false, band5Supported = true))
    }
}
