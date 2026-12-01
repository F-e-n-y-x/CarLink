package com.shilapi.xcertplay.transport

import android.app.PendingIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UsbPermissionBroadcastTest {
    @Test
    fun resultPendingIntentIsMutableSoTheSystemCanAddTheDeviceAndGrant() {
        val flags = UsbPermissionBroadcast.pendingIntentFlags(36)
        assertTrue(flags and PendingIntent.FLAG_MUTABLE != 0)
        assertEquals(0, flags and PendingIntent.FLAG_IMMUTABLE)
    }
}
