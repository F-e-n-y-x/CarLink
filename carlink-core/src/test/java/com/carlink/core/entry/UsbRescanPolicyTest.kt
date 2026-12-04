package com.carlink.core.entry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** [UsbWatcher]'s rescans after start-up, a wake or Home are bounded and stop at the first phone or session. */
class UsbRescanPolicyTest {
    @Test fun rescansAtHalfASecondUpToThirtySecondsThenStop() {
        val delays = generateSequence(0) { it + 1 }
            .map { UsbRescanPolicy.nextDelay(it, phoneListed = false, sessionActive = false) }
            .takeWhile { it != null }.map { it!! }.toList()
        assertEquals(listOf(500L, 1_500L, 3_000L, 5_000L, 10_000L, 20_000L, 30_000L), delays.runningReduce(Long::plus))
        assertNull(UsbRescanPolicy.nextDelay(delays.size, phoneListed = false, sessionActive = false))
    }

    @Test fun aListedPhoneOrARunningSessionEndsTheRescans() {
        assertNull(UsbRescanPolicy.nextDelay(0, phoneListed = true, sessionActive = false))
        assertNull(UsbRescanPolicy.nextDelay(3, phoneListed = false, sessionActive = true))
    }
}
