package com.shilapi.xcertplay.network

import org.junit.Assert.*
import org.junit.Test

class ScreenSocketTuningTest {
    @Test fun smallBuffersAreRaisedLargeOnesLeftToTheKernel() {
        assertEquals(176 * 1024, ScreenSocketTuning.wantedReceiveBuffer(87_380))
        assertEquals(176 * 1024, ScreenSocketTuning.wantedReceiveBuffer(-1))
        assertNull(ScreenSocketTuning.wantedReceiveBuffer(176 * 1024))
        assertNull(ScreenSocketTuning.wantedReceiveBuffer(425_984))
    }

    @Test fun lineSaysWhatWasAskedAndWhatWasGranted() {
        assertEquals("PERF cp-screen-socket accepted rcvbuf-before=87380 rcvbuf=360448 requested=180224 nodelay=true tos=128",
            ScreenSocketTuning.format("accepted", 87_380, 360_448, true, 128))
        assertEquals("PERF cp-screen-socket listen rcvbuf-before=425984 rcvbuf=425984 requested=0 nodelay=false tos=0",
            ScreenSocketTuning.format("listen", 425_984, 425_984, false, 0))
    }

    @Test fun nothingHappensWhileTheExperimentIsOff() {
        assertFalse(ScreenSocketTuning.enabled())
        val server = java.net.ServerSocket()
        val before = server.receiveBufferSize
        ScreenSocketTuning.tune(server)
        assertEquals(before, server.receiveBufferSize)
        server.close()
    }
}
