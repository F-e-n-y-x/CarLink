package com.andrerinas.openheadunit.aap

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HandsFreeRestorePolicyTest {

    @Test fun restoreScheduleRemainsAtTwoSixAndFifteenSeconds() {
        assertEquals(listOf(2_000L, 6_000L, 15_000L), HandsFreeRestorePolicy.ATTEMPT_DELAYS_MS)
    }

    @Test fun unreadableRestoreStateNeverCountsAsConfirmedFailure() {
        val next = HandsFreeRestorePolicy.nextConfirmedFailures(
            current = 2, linkBack = null, protectionUntilMs = 0L, nowMs = 10L,
        )
        assertEquals(2, next)
        assertEquals(HandsFreeRestorePolicy.ClientLink.UNREADABLE, HandsFreeRestorePolicy.ClientLink.of(null))
    }

    @Test fun threeConfirmedFailuresAreRequiredAndProtectionIsOptIn() {
        var failures = 0
        repeat(3) { failures = HandsFreeRestorePolicy.nextConfirmedFailures(failures, false, 0L, 100L + it) }
        val until = HandsFreeRestorePolicy.nextProtectionUntil(0L, failures, false, 200L)
        assertEquals(3, failures)
        assertFalse(HandsFreeRestorePolicy.protectionActive(false, failures, until, 201L))
        assertFalse(HandsFreeRestorePolicy.protectionActive(true, 2, until, 201L))
        assertTrue(HandsFreeRestorePolicy.protectionActive(true, failures, until, 201L))
        assertEquals(200L + HandsFreeRestorePolicy.PROTECTION_TTL_MS, until)
    }

    @Test fun successClearsFailureStreakAndProtectionExpiry() {
        assertEquals(0, HandsFreeRestorePolicy.nextConfirmedFailures(3, true, 50_000L, 10L))
        assertEquals(0L, HandsFreeRestorePolicy.nextProtectionUntil(50_000L, 0, true, 10L))
    }

    @Test fun protectionExpiresAndTheNextRunStartsAnewEvaluationWindow() {
        val expiry = 50_000L
        val atExpiry = HandsFreeRestorePolicy.nextConfirmedFailures(3, false, expiry, expiry)
        val newUntil = HandsFreeRestorePolicy.nextProtectionUntil(expiry, atExpiry, false, expiry)
        assertEquals(1, atExpiry)
        assertEquals(0L, newUntil)
        assertFalse(HandsFreeRestorePolicy.protectionActive(true, atExpiry, expiry, expiry))
    }

    @Test fun manualConnectAndStandInUnitsAreNeverStoppedByOptionalProtection() {
        val target = BluetoothWakePolicy.TargetLink.CONNECTED
        val link = BluetoothWakePolicy.HandsFreeLink.CONNECTED
        fun mayPoke(userAsked: Boolean, standIn: Boolean = false) = HandsFreeRestorePolicy.mayTakeSlot(
            standingInForHfp = standIn,
            protectionEnabled = true,
            confirmedFailures = 3,
            protectionUntilMs = 100_000L,
            nowMs = 1L,
            targetLink = target,
            handsFreeLink = link,
            userAsked = userAsked,
        )
        assertTrue(mayPoke(userAsked = true))
        assertTrue(mayPoke(userAsked = false, standIn = true))
        assertFalse(mayPoke(userAsked = false))
    }

    @Test fun skippedReconnectsAreNotConfirmedFailures() {
        assertEquals(null, HandsFreeRestorePolicy.confirmedOutcome(HandsFreeRestorePolicy.ClientLink.DISCONNECTED, false))
        assertEquals(null, HandsFreeRestorePolicy.confirmedOutcome(HandsFreeRestorePolicy.ClientLink.UNREADABLE, true))
        assertEquals(false, HandsFreeRestorePolicy.confirmedOutcome(HandsFreeRestorePolicy.ClientLink.DISCONNECTED, true))
        assertEquals(true, HandsFreeRestorePolicy.confirmedOutcome(HandsFreeRestorePolicy.ClientLink.CONNECTED, false))
    }

    @Test fun unreadableAndConnectingStatesDoNotCreateConfirmedFailures() {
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
 
    @Test fun shouldRestoreOnlyWhenThePokeTookAnExistingClientHfpLink() {
        val uuid = BluetoothWakePolicy.HFP_AG_UUID
        assertTrue(HandsFreeRestorePolicy.shouldRestore(true, uuid, true, false, false))
        assertFalse(HandsFreeRestorePolicy.shouldRestore(false, uuid, true, false, false))
        assertFalse(HandsFreeRestorePolicy.shouldRestore(true, uuid, false, false, false))
        assertFalse(HandsFreeRestorePolicy.shouldRestore(true, uuid, true, true, false))
        assertFalse(HandsFreeRestorePolicy.shouldRestore(true, uuid, true, false, true))
        assertFalse(HandsFreeRestorePolicy.shouldRestore(true,
            java.util.UUID.fromString("00000000-0000-0000-0000-000000000001"), true, false, false))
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

    @Test fun protectionAllowsPokingAPhoneWithNoConnectionToWake() {
        assertTrue(HandsFreeRestorePolicy.mayTakeSlot(
            standingInForHfp = false,
            protectionEnabled = true,
            confirmedFailures = 3,
            protectionUntilMs = 100_000L,
            nowMs = 1L,
            targetLink = BluetoothWakePolicy.TargetLink.ABSENT,
            handsFreeLink = BluetoothWakePolicy.HandsFreeLink.ABSENT,
            userAsked = false,
        ))
    }
}
