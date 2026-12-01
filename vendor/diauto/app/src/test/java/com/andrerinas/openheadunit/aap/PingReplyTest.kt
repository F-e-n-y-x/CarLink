package com.andrerinas.openheadunit.aap

import com.andrerinas.openheadunit.aap.protocol.proto.Control
import org.junit.Assert.assertEquals
import org.junit.Test

class PingReplyTest {
    @Test fun theReplyEchoesThePhonesTimestamp() {
        for (t in listOf(0L, 1L, 123_456_789_012_345L, Long.MAX_VALUE)) {
            val request = Control.PingRequest.newBuilder().setTimestamp(t).setBugReport(1).build()
            assertEquals(t, PingReply.responseFor(request).timestamp)
        }
    }
}
