package com.carlink.core.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HostFactsTest {
    private fun kind(e: HostEvidence) = HostFacts.classify(e).kind

    @Test fun automotiveAndKnownStereosAreHeadUnitsWithHighConfidence() {
        assertEquals(HostFacts(HostKind.HEAD_UNIT, Confidence.HIGH, listOf("Android Automotive feature")),
            HostFacts.classify(HostEvidence(automotive = true)))
        val fyt = HostFacts.classify(HostEvidence(stereoMarker = "FYT", telephony = true, smallestWidthDp = 720))
        assertEquals(HostKind.HEAD_UNIT, fyt.kind)
        assertTrue(fyt.evidence.single().contains("FYT"))
    }

    @Test fun noBatteryAndNoRadioIsAHeadUnit() {
        assertEquals(Confidence.MEDIUM, HostFacts.classify(HostEvidence(battery = false, telephony = false)).confidence)
        assertEquals(Confidence.HIGH, HostFacts.classify(HostEvidence(battery = false, telephony = false, accelerometer = false)).confidence)
    }

    @Test fun aCellularTabletIsATabletAndAPhoneIsAPhone() {
        assertEquals(HostKind.TABLET, kind(HostEvidence(telephony = true, battery = true, smallestWidthDp = 800))) // Redmi Pad Pro 5G
        assertEquals(HostKind.TABLET, kind(HostEvidence(telephony = false, battery = true, smallestWidthDp = 800)))
        assertEquals(HostKind.PHONE, kind(HostEvidence(telephony = true, battery = true, smallestWidthDp = 411)))
    }

    @Test fun carUiModeAloneDoesNotMakeAPhoneACar() { // Galaxy S25 entered it while plugged in
        assertEquals(HostKind.PHONE, kind(HostEvidence(carUiMode = true, telephony = true, battery = true, smallestWidthDp = 411)))
    }

    @Test fun theDriversScreenTypeWins() {
        assertEquals(HostKind.HEAD_UNIT, kind(HostEvidence(telephony = true, battery = true, smallestWidthDp = 800, forcedHandheld = false)))
        assertEquals(HostKind.TABLET, kind(HostEvidence(battery = false, forcedHandheld = true, smallestWidthDp = 720)))
    }
}
