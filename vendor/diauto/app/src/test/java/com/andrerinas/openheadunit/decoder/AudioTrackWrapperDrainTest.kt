package com.andrerinas.openheadunit.decoder

import android.app.Application
import android.media.AudioManager
import android.media.AudioTrack
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAudioTrack

/** CarLink: upstream PR #60, the audio part: a stop during a blocking write still plays out the track's buffer. */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [32], manifest = Config.NONE,
    shadows = [AudioTrackWrapperDrainTest.BusyTrack::class])
class AudioTrackWrapperDrainTest {

    @Test fun aStopDuringABlockingWritePlaysOutTheBuffer() {
        BusyTrack.reset()
        val wrapper = AudioTrackWrapper(AudioManager.STREAM_MUSIC, 16000, 16, 1, gain = 1f)
        wrapper.write(ByteArray(SPEECH_BYTES), 0, SPEECH_BYTES)
        assertTrue("the write began", BusyTrack.writing.await(5, TimeUnit.SECONDS))

        wrapper.stopPlayback()
        wrapper.join(10_000)

        assertFalse(wrapper.isAlive)
        assertTrue("the interrupt landed in the write", BusyTrack.interruptedInWrite)
        assertTrue("released before the buffer had played", BusyTrack.playedOut)
    }

    /** Like the real one, its blocking write ignores an interrupt and leaves it set. */
    @Implements(AudioTrack::class)
    class BusyTrack : ShadowAudioTrack() {
        @Implementation
        override fun native_write_byte(data: ByteArray, offset: Int, size: Int, format: Int, blocking: Boolean): Int {
            writing.countDown()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!Thread.currentThread().isInterrupted && System.nanoTime() < deadline) Thread.yield()
            interruptedInWrite = Thread.currentThread().isInterrupted
            return size
        }

        @Implementation
        override fun getPlaybackHeadPosition(): Int {
            if (++positionReads < 3) return positionReads
            playedOut = true
            return SPEECH_BYTES / 2
        }

        companion object {
            @Volatile var writing = CountDownLatch(1)
            @Volatile var interruptedInWrite = false
            @Volatile var playedOut = false
            @Volatile var positionReads = 0
            fun reset() {
                writing = CountDownLatch(1)
                interruptedInWrite = false
                playedOut = false
                positionReads = 0
            }
        }
    }

    private companion object {
        const val SPEECH_BYTES = 3200
    }
}
