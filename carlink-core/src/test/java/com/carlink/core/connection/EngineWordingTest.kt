package com.carlink.core.connection

import com.carlink.core.core.LinkProblem
import com.carlink.core.core.Transport
import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.orchestration.CarPlayStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EngineWordingTest {
    @Test fun anInstructionToUseTheEngineAppBecomesCarLinkAdvice() {
        assertEquals("The selected iPhone is no longer paired. Pair it again with this screen.",
            EngineWording.clean("The selected iPhone is no longer paired. Choose it again in DiPlay."))
    }

    @Test fun engineNamesNeverReachTheDriver() {
        assertEquals("CarLink could not start", EngineWording.clean("DiAuto could not start"))
        assertEquals("CarLink stopped", EngineWording.clean("OpenHeadunit stopped"))
        assertNull(EngineWording.clean(null))
    }

    @Test fun unusableBluetoothIsNotARePairingProblem() {
        val failure = CarPlayStatus.Failed("Android Bluetooth is unusable", startupFailure = WirelessStartupFailure.BLUETOOTH_UNUSABLE)
        assertEquals(FailureReason.BLUETOOTH_UNUSABLE,
            CarPlayEventMapping.classify(failure, null, Transport.WIRELESS, externalBluetooth = false).reason)
        assertEquals(FailureReason.EXTERNAL_BLUETOOTH,
            CarPlayEventMapping.classify(failure, null, Transport.WIRELESS, externalBluetooth = true).reason)
        assertEquals(LinkProblem.BLUETOOTH_UNUSABLE, FailureReason.BLUETOOTH_UNUSABLE.toLinkProblem())
    }
}
