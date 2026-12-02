package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class HandsFreeRestorePolicyTest {

    @Test fun restoreScheduleRemainsAtTwoSixAndFifteenSeconds() {
        assertEquals(listOf(2_000L, 6_000L, 15_000L), HandsFreeRestorePolicy.ATTEMPT_DELAYS_MS)
    }

    @Test fun unreadableAndConnectingStatesUseTheExpectedActions() {
        assertEquals(HandsFreeRestorePolicy.ClientLink.UNREADABLE, HandsFreeRestorePolicy.ClientLink.of(null))
        assertEquals(HandsFreeRestorePolicy.ClientLink.CONNECTING, HandsFreeRestorePolicy.ClientLink.of(1))
        assertEquals(HandsFreeRestorePolicy.Action.CONNECT,
            HandsFreeRestorePolicy.next(0, HandsFreeRestorePolicy.ClientLink.UNREADABLE, busy = false, callActive = false))
        assertEquals(HandsFreeRestorePolicy.Action.CONNECT,
            HandsFreeRestorePolicy.next(1, HandsFreeRestorePolicy.ClientLink.UNREADABLE, busy = false, callActive = false))
        assertEquals(HandsFreeRestorePolicy.Action.WAIT,
            HandsFreeRestorePolicy.next(2, HandsFreeRestorePolicy.ClientLink.CONNECTING, busy = false, callActive = false))
        assertEquals(HandsFreeRestorePolicy.Action.CONNECT,
            HandsFreeRestorePolicy.next(2, HandsFreeRestorePolicy.ClientLink.UNREADABLE, busy = false, callActive = false))
    }

    @Test fun shouldRestoreAfterASuccessfulHandsFreeWake() {
        val uuid = BluetoothWakePolicy.HFP_AG_UUID
        assertTrue(HandsFreeRestorePolicy.shouldRestore(true, uuid, false, false))
        assertTrue(HandsFreeRestorePolicy.shouldRestore(true, BluetoothWakePolicy.HSP_AG_UUID, false, false))
        assertFalse(HandsFreeRestorePolicy.shouldRestore(false, uuid, false, false))
        assertFalse(HandsFreeRestorePolicy.shouldRestore(true, uuid, true, false))
        assertFalse(HandsFreeRestorePolicy.shouldRestore(true, uuid, false, true))
        assertFalse(HandsFreeRestorePolicy.shouldRestore(
            true, UUID.fromString("00000000-0000-0000-0000-000000000001"), false, false,
        ))
    }

    @Test fun successfulWakeWithNoCallsLinkCanConnectOnTheFirstAttempt() {
        assertTrue(HandsFreeRestorePolicy.shouldRestore(true, BluetoothWakePolicy.HFP_AG_UUID, false, false))
        assertEquals(HandsFreeRestorePolicy.Action.CONNECT,
            HandsFreeRestorePolicy.next(0, HandsFreeRestorePolicy.ClientLink.DISCONNECTED, false, false))
    }

    @Test fun doneDeferredAndSpentAttemptsKeepTheirOriginalActions() {
        assertEquals(HandsFreeRestorePolicy.Action.DONE,
            HandsFreeRestorePolicy.next(0, HandsFreeRestorePolicy.ClientLink.CONNECTED, false, false))
        assertEquals(HandsFreeRestorePolicy.Action.DEFER,
            HandsFreeRestorePolicy.next(0, HandsFreeRestorePolicy.ClientLink.DISCONNECTED, true, false))
        assertEquals(HandsFreeRestorePolicy.Action.DEFER,
            HandsFreeRestorePolicy.next(0, HandsFreeRestorePolicy.ClientLink.DISCONNECTED, false, true))
        assertEquals(HandsFreeRestorePolicy.Action.GIVE_UP,
            HandsFreeRestorePolicy.next(HandsFreeRestorePolicy.ATTEMPT_DELAYS_MS.size,
                HandsFreeRestorePolicy.ClientLink.DISCONNECTED, false, false))
    }
}
