package com.shilapi.xcertplay.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CarLink: new file (#126). */
class HostVideoTest {
    @Test
    fun oneCandidateRefusedAtConfigureIsNotAFailure() {
        assertFalse(HostVideo.isDecoderFailure("decoder failed api=29 stage=configure phase=configure phaseMs=3 elapsedMs=4 codec=c2.x error=IllegalArgumentException"))
    }

    @Test
    fun aWholeConfigureRoundFailingIsAFailure() {
        assertTrue(HostVideo.isDecoderFailure("decoder configuration failed mime=video/hevc size=1990x1152"))
    }

    @Test
    fun anOpenedDecoderFailingOnItsWorkIsAFailure() {
        assertTrue(HostVideo.isDecoderFailure("decoder failed api=29 stage=Config error=IllegalStateException causes=IllegalStateException"))
        assertTrue(HostVideo.isDecoderFailure("decoder failed api=29 stage=Frame error=IllegalStateException"))
        assertTrue(HostVideo.isDecoderFailure("decoder failed api=29 stage=drain error=IllegalStateException"))
    }

    @Test
    fun otherLinesAreNotFailures() {
        assertFalse(HostVideo.isDecoderFailure("decoder=OMX.sprd.hevc.decoder mime=video/hevc size=1494x864"))
    }
}
