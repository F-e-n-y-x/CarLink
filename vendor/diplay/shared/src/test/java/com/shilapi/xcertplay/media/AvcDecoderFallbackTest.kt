package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.media.AvcDecoderFallback.OpenFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CarLink: #175, a hardware H.264 decoder that opens but never decodes gives way to the software one. */
class AvcDecoderFallbackTest {
    private val software = "OMX.google.h264.decoder"
    private val attempts = videoDecoderAttempts(operatingRate = 30, softwareDecoder = software)
    private val told = mutableListOf<HostVideo.AvcMemory>()
    private val fallback = AvcDecoderFallback().apply { onMemory = { told += it } }
    private val px3Memory = HostVideo.AvcMemory(softwareRuns = 1, serviceDied = true)

    /**
     * The PX3's media service as in the log of 2026-12-23: the hardware decoder's first frame ends it, init starts it
     * again no sooner than 5 s after its last start, it loads for 1 s, and a creation meanwhile gives up after 5 s.
     */
    private inner class Px3(private var lastStart: Long) {
        var now = 0L
        var hardwareOpens = 0
        var softwareOpens = 0
        private var readyAt = 0L
        var failure = OpenFailure.OTHER

        fun open(attempt: DecoderAttempt): String? {
            if (readyAt > now + 5_000) { now += 5_000; failure = OpenFailure.CREATE; return null }
            now = maxOf(now, readyAt) + 100
            return if (attempt.codecName == software) { softwareOpens++; software } else { hardwareOpens++; "OMX.rk.video_decoder.avc" }
        }

        fun firstFrameKillsTheService() {
            val start = maxOf(now, lastStart + 5_000)
            lastStart = start
            readyAt = start + 1_000
        }
    }

    /** Feeds frames until one is shown, as the sink does; the time it took, or null when none was within the deadline. */
    private fun Px3.play(): Long? {
        var rate = 30 // as on the reporter's unit
        while (now < 20_000) {
            val opened = fallback.open(videoDecoderAttempts(rate, software), software, false, true, ::open, { failure }, { true },
                { now * 1_000_000 }, { now += it })
            if (opened == null) { now += 33; continue }
            if (opened.decoder == software) { fallback.firstFrame(software = true); return now }
            firstFrameKillsTheService()
            // The sink drops the operating rate first, and counts only a decoder without it.
            if (opened.attempt.operatingRate > 0) rate = 0
            else { rate = 0; fallback.failedBeforeFirstFrame(software = false, serviceDied = true) }
        }
        return null
    }

    @Test fun theReportersSequenceShowsAPictureWithinOneConnection() {
        val px3 = Px3(lastStart = -600_000) // the service had run for long: init restarts it at once
        val shown = px3.play()!!
        assertTrue("$shown ms", shown < 8_000)
        assertEquals("with the operating rate, then without", 2, px3.hardwareOpens)
        assertEquals(listOf(px3Memory), told)
    }

    @Test fun aCreationThatTimesOutWhileTheServiceRestartsIsRetriedInSoftware() {
        fallback.failedBeforeFirstFrame(software = false, serviceDied = true)
        val px3 = Px3(lastStart = 1) // just restarted: init waits 5 s and the service loads for 1 s, so the first creation times out
        px3.firstFrameKillsTheService()
        val shown = px3.play()!!
        assertTrue("$shown ms", shown in 5_000..8_000)
        assertEquals("the hardware decoder is not opened again", 0, px3.hardwareOpens)
        assertEquals(1, px3.softwareOpens)
    }

    @Test fun aLaterRunStartsInSoftwareAtOnce() {
        fallback.begin(px3Memory, 100)
        val px3 = Px3(lastStart = 0)
        assertEquals(100L, px3.play())
        assertEquals(0, px3.hardwareOpens)
    }

    @Test fun otherFailuresGetASecondTry() {
        assertFalse(fallback.failedBeforeFirstFrame(software = false, serviceDied = false))
        assertFalse(fallback.active)
        assertTrue(fallback.failedBeforeFirstFrame(software = false, serviceDied = false))
        assertTrue(fallback.active)
    }

    @Test fun hardwareThatHasShownAPictureNeedsRepeatedFailures() {
        fallback.firstFrame(software = false)
        assertEquals(listOf(HostVideo.AvcMemory(hardwareWorked = true)), told)
        repeat(2) { assertFalse(fallback.failedBeforeFirstFrame(software = false, serviceDied = true)) }
        fallback.firstFrame(software = false) // a picture in between starts the count again
        repeat(2) { assertFalse(fallback.failedBeforeFirstFrame(software = false, serviceDied = true)) }
        assertTrue(fallback.failedBeforeFirstFrame(software = false, serviceDied = true))
    }

    @Test fun aPictureInAnEarlierRunCountsToo() {
        fallback.begin(HostVideo.AvcMemory(hardwareWorked = true), 100)
        repeat(2) { assertFalse(fallback.failedBeforeFirstFrame(software = false, serviceDied = true)) }
        assertFalse(fallback.active)
    }

    /** One run of the app on a chip that worked before and now dies: what it leaves for the next. */
    private fun brokenRun(saved: HostVideo.AvcMemory): HostVideo.AvcMemory {
        val run = AvcDecoderFallback()
        run.begin(saved, 100)
        assertFalse(run.active)
        repeat(3) { run.failedBeforeFirstFrame(software = false, serviceDied = true) }
        assertTrue(run.active)
        repeat(2) { run.firstFrame(software = true) } // a second connection in the same run
        return run.memory()
    }

    @Test fun aChipThatWorkedIsGivenUpAfterTwoRunsInARow() {
        val first = brokenRun(HostVideo.AvcMemory(hardwareWorked = true))
        assertFalse("one bad run is not enough", first.software)
        val second = brokenRun(first)
        assertTrue(second.software)
        fallback.begin(second, 100)
        assertTrue("the third run starts in software", fallback.active)
        fallback.firstFrame(software = true)
        assertEquals(second, fallback.memory())
        fallback.backToHardware()
        assertFalse(fallback.active)
        assertFalse(fallback.memory().software)
        fallback.begin(second, 100)
        assertFalse("nor by the next connection of this run", fallback.active)
    }

    @Test fun aHardwarePictureBetweenTwoBadRunsStartsTheCountAgain() {
        val run = AvcDecoderFallback()
        run.begin(brokenRun(HostVideo.AvcMemory(hardwareWorked = true)), 100)
        run.firstFrame(software = false)
        assertEquals(HostVideo.AvcMemory(hardwareWorked = true), run.memory().copy(scalePercent = 0))
        assertFalse(brokenRun(run.memory()).software)
    }

    @Test fun aFallbackWithoutASoftwarePictureIsNotKept() {
        fallback.begin(HostVideo.AvcMemory(), 100)
        fallback.failedBeforeFirstFrame(software = false, serviceDied = true)
        assertTrue(fallback.active)
        assertFalse(fallback.memory().software)
        fallback.firstFrame(software = true)
        assertTrue(fallback.memory().software)
    }

    @Test fun anotherPictureSizeGivesADecoderThatRefusedThisOneAnotherTry() {
        fallback.begin(HostVideo.AvcMemory(), 100)
        repeat(2) { fallback.failedBeforeFirstFrame(software = false, serviceDied = false) }
        fallback.begin(HostVideo.AvcMemory(), 100)
        assertTrue("same size", fallback.active)
        fallback.firstFrame(software = true)
        fallback.begin(fallback.memory(), 75)
        assertFalse(fallback.active)
        // The same from an earlier run.
        val later = AvcDecoderFallback()
        later.begin(HostVideo.AvcMemory(softwareRuns = 1, scalePercent = 100), 75)
        assertFalse(later.active)
    }

    @Test fun aServiceThatDiedKeepsSoftwareAtAnySize() {
        fallback.begin(px3Memory.copy(scalePercent = 100), 50)
        assertTrue(fallback.active)
    }

    @Test fun theDriverCanGoBackToHardware() {
        fallback.begin(px3Memory, 100)
        fallback.backToHardware()
        assertFalse(fallback.active)
        assertFalse(fallback.memory().software)
    }

    @Test fun theClusterFollowsButDoesNotJudgeSoftware() {
        fallback.begin(px3Memory, 100)
        val tried = mutableListOf<String?>()
        repeat(3) {
            fallback.open<String>(attempts, software, false, false, { tried += it.codecName; null }, { OpenFailure.OTHER }, { true })
        }
        assertEquals("never the hardware decoder", List(3) { software }, tried)
        assertTrue(fallback.active)
    }

    @Test fun aReleasedSurfaceIsNotASoftwareFailure() {
        // 16:36:31 in the log: the session was over, and every decoder failed with "The surface has been released".
        fallback.begin(px3Memory, 100)
        repeat(5) {
            assertNull(fallback.open<String>(attempts, software, false, true, { null }, { OpenFailure.SURFACE }, { true }))
        }
        assertTrue(fallback.active)
    }

    @Test fun aFormatSoftwareRefusesIsItsFailure() {
        fallback.begin(px3Memory, 100)
        repeat(2) {
            assertNull(fallback.open<String>(attempts, software, false, true, { null },
                { AvcDecoderFallback.openFailure(created = true, surfaceValid = true) }, { true }))
        }
        assertFalse(fallback.active)
        assertEquals(listOf(HostVideo.AvcMemory()), told)
    }

    @Test fun aLostSurfaceIsToldFromTheOtherFailures() {
        assertEquals(OpenFailure.SURFACE, AvcDecoderFallback.openFailure(created = true, surfaceValid = false))
        assertEquals("no use waiting for the service", OpenFailure.SURFACE, AvcDecoderFallback.openFailure(created = false, surfaceValid = false))
        assertEquals(OpenFailure.CREATE, AvcDecoderFallback.openFailure(created = false, surfaceValid = true))
    }

    @Test fun softwareThatFailsTooGivesHardwareItsTurnBack() {
        fallback.begin(px3Memory, 100)
        fallback.failedBeforeFirstFrame(software = true, serviceDied = true)
        assertTrue(fallback.active)
        fallback.failedBeforeFirstFrame(software = true, serviceDied = true)
        assertFalse(fallback.active)
        assertEquals(listOf(HostVideo.AvcMemory()), told)
    }

    @Test fun creationRetriesAreBounded() {
        fallback.begin(px3Memory, 100)
        var now = 0L
        var tries = 0
        val opened = fallback.open<String>(attempts, software, false, true, { tries++; now += 5_000; null }, { OpenFailure.CREATE },
            { true }, { now * 1_000_000 }, { now += it })
        assertNull(opened)
        assertEquals(2, tries)
        assertTrue(now < 14_000)
    }

    @Test fun aClosedSinkStopsRetrying() {
        fallback.begin(px3Memory, 100)
        var tries = 0
        assertNull(fallback.open<String>(attempts, software, false, true, { tries++; null }, { OpenFailure.CREATE }, { tries < 1 }, { 0L }, {}))
        assertEquals(1, tries)
        assertTrue(fallback.active)
    }

    @Test fun theSettingTriesSoftwareFirstAndKeepsHardwareBehindIt() {
        val tried = mutableListOf<String?>()
        fallback.open<String>(attempts, software, true, true, { tried += it.codecName; null }, { OpenFailure.OTHER }, { true })
        assertEquals(listOf(software) + attempts.dropLast(1).map { it.codecName }, tried)
        assertFalse(fallback.active)
    }

    @Test fun byDefaultTheOrderIsUntouched() {
        val tried = mutableListOf<DecoderAttempt>()
        fallback.open<String>(attempts, software, false, true, { tried += it; null }, { OpenFailure.CREATE }, { true })
        assertEquals(attempts, tried)
    }

    @Test fun aPlainIllegalStateOrDeadObjectIsADeadService() {
        assertTrue(AvcDecoderFallback.serviceDied(null))
        assertTrue(AvcDecoderFallback.serviceDied(-32))
        assertFalse(AvcDecoderFallback.serviceDied(-1010))
    }

    @Test fun androidsSoftwareDecodersByName() {
        assertTrue(AvcDecoderFallback.isSoftware(software))
        assertTrue(AvcDecoderFallback.isSoftware("c2.android.avc.decoder"))
        assertFalse(AvcDecoderFallback.isSoftware("OMX.rk.video_decoder.avc"))
    }
}
