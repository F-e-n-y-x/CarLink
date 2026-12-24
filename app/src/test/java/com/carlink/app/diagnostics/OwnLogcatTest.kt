package com.carlink.app.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The logcat block at the end of the shared connection log ([OwnLogcat.format]: no device needed). */
class OwnLogcatTest {
    private val processes = listOf("com.carlink.app pid=1838", "com.carlink.app:aa pid=1911")
    private fun body(block: String) = block.lines().dropWhile { it.isNotBlank() }.filter { it.isNotBlank() }

    @Test fun theBlockSaysWhatItHoldsAndWhichProcessesRun() {
        val block = OwnLogcat.format(processes, listOf("12-03 16:59:05.817  1911  1911 I OPENHU  : onDestroy"))
        assertTrue(block.startsWith("System log (logcat): CarLink's own lines only"))
        assertTrue(block.contains("Running now: com.carlink.app pid=1838, com.carlink.app:aa pid=1911"))
        assertEquals(listOf("12-03 16:59:05.817  1911  1911 I OPENHU  : onDestroy"), body(block))
    }

    @Test fun noRunningProcessIsSaidNotLeftBlank() {
        assertTrue(OwnLogcat.format(emptyList(), emptyList()).contains("Running now: unknown"))
    }

    @Test fun anEmptyLogcatSaysEmpty() {
        assertEquals(listOf("(empty)"), body(OwnLogcat.format(processes, emptyList())))
        assertEquals(listOf("(empty)"), body(OwnLogcat.format(processes, listOf("", "   "))))
        assertEquals("only noise", listOf("(empty)"),
            body(OwnLogcat.format(processes, listOf("12-03 16:59:02.774  1911  1911 I OPENHU  : [2] [UI_DEBUG] Normal Scale."))))
    }

    @Test fun aLogcatThatCouldNotBeReadSaysWhy() {
        assertEquals(listOf("(could not read logcat: IOException: Cannot run program \"logcat\")"),
            body(OwnLogcat.format(processes, null, "IOException: Cannot run program \"logcat\"")))
        assertEquals(listOf("(could not read logcat)"), body(OwnLogcat.format(processes, null)))
    }

    @Test fun linesAreMaskedLikeTheRestOfTheLog() {
        val block = OwnLogcat.format(processes, listOf("12-03 07:10:43.161  1838  1838 I CarLink : phone AA:BB:01:23:45:67 connected"))
        assertFalse(block.contains("AA:BB:01:23:45:67"))
        assertTrue(block.contains("phone [address] connected"))
        // Times and pids are left alone.
        assertTrue(block.contains("12-03 07:10:43.161  1838  1838"))
    }

    @Test fun repeatingLinesThatSayNothingAreLeftOut() {
        val kept = "12-03 16:59:05.846  1911  5903 E ACodec  : signalError(omxError 0x80001001, internalError -19)"
        val block = OwnLogcat.format(processes, listOf(
            "12-03 16:59:02.655  1911  5903 I BufferQueueProducer: [SurfaceTexture-0-1911-13] queueBuffer: slot 0 is dropped",
            "12-03 16:59:03.142  1911  5900 I OPENHU  : [76158] BYD nav input event=0 enabled=false status=ACTIVE",
            kept,
        ))
        assertEquals(listOf(kept), body(block))
    }

    @Test fun onlyTheNewestLinesAreKept() {
        val lines = (1..OwnLogcat.MAX_LINES + 5).map { "line $it" }
        val kept = body(OwnLogcat.format(processes, lines))
        assertEquals(OwnLogcat.MAX_LINES, kept.size)
        assertEquals("line 6", kept.first())
        assertEquals("line ${OwnLogcat.MAX_LINES + 5}", kept.last())
    }

    @Test fun whatTheEnginesHideInTheirJournalsIsHiddenHereToo() {
        val block = OwnLogcat.format(processes, listOf(
            "12-03 07:10:41.002  1911  1950 I OPENHU  : NativeAA: Credentials updated. SSID=DIRECT-xy-My Car, IP=192.168.49.1, BSSID=4e:b1:c7:94:48:3f",
            "12-03 07:10:42.118  1911  1950 I OPENHU  : NativeAA: poking Kevin's Pixel 8 (AA:BB:01:23:45:67) with a 3 s timeout",
            "12-03 07:10:43.161  1838  1838 I CarLinkAA: phone says name=Kevin's Pixel 8 brand=Google (stored under its id)",
            "12-03 07:10:43.400  1838  1838 I DiPlay  : peer deviceName=Kevin's iPhone ready",
            "12-03 07:10:44.000  1838  1838 I CarLink : still waiting on Kevin's Pixel 8",
        ), hide = com.carlink.core.diagnostics.LogMasking.Names(listOf("Kevin's Pixel 8")))
        assertEquals(listOf(
            "12-03 07:10:41.002  1911  1950 I OPENHU  : NativeAA: Credentials updated. SSID=[name], IP=[ip], BSSID=[address]",
            "12-03 07:10:42.118  1911  1950 I OPENHU  : NativeAA: poking [name] ([address]) with a 3 s timeout",
            "12-03 07:10:44.000  1838  1838 I CarLink : still waiting on [name]",
        ), body(block))
        assertFalse(block.contains("Kevin"))
    }

    @Test fun theBlockLeavesRoomForTheJournalsInACopiedLog() {
        val lines = (1..OwnLogcat.MAX_LINES).map { "12-03 07:10:43.161  1838  1838 I CarLink : line $it ${"x".repeat(150)}" }
        val kept = body(OwnLogcat.format(processes, lines))
        assertTrue(kept.sumOf { it.length + 1 } <= OwnLogcat.MAX_CHARS)
        assertTrue("most of the budget is used", kept.sumOf { it.length + 1 } > OwnLogcat.MAX_CHARS - 300)
        assertTrue("the newest line is the last", kept.last().contains(" line ${OwnLogcat.MAX_LINES} "))
    }

    @Test fun aLogcatCutOffByTheTimeoutSaysSo() {
        val block = OwnLogcat.format(processes, listOf("12-03 07:10:43.161  1838  1838 I CarLink : up"), partial = true)
        assertTrue(block.contains("logcat did not finish in time"))
        assertFalse(OwnLogcat.format(processes, emptyList()).contains("did not finish"))
    }
}
