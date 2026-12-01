package com.andrerinas.openheadunit.aap

import com.andrerinas.openheadunit.aap.protocol.proto.Control

/**
 * CarLink: the reply to the phone's ping. The phone matches a response to its request by the
 * timestamp it sent, so the reply must echo it (BYD's own receiver does, docs/perf/OFFICIAL_AA_RECEIVER.md
 * #5). Answering with the head unit's own `System.nanoTime()` left the phone unable to pair the two.
 */
internal object PingReply {
    fun responseFor(request: Control.PingRequest): Control.PingResponse =
        Control.PingResponse.newBuilder().setTimestamp(request.timestamp).build()
}
