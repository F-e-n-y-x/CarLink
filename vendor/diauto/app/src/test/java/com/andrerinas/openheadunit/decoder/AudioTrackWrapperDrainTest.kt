package com.andrerinas.openheadunit.decoder

import android.app.Application
import android.media.AudioManager
import android.media.AudioTrack
import com.andrerinas.openheadunit.aap.protocol.Channel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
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

    private fun stopDuringTheFirstOfFive(channel: Int, writeMs: Long = 0): Int {
        BusyTrack.reset()
        BusyTrack.release = CountDownLatch(1)
        BusyTrack.writeMs = writeMs
        val wrapper = AudioTrackWrapper(AudioManager.STREAM_MUSIC, 16000, 16, 1, gain = 1f, channelId = channel)
        repeat(5) { wrapper.write(ByteArray(SPEECH_BYTES), 0, SPEECH_BYTES) }
        assertTrue("the write began", BusyTrack.writing.await(5, TimeUnit.SECONDS))
        wrapper.stopPlayback()
        BusyTrack.release!!.countDown()
        wrapper.join(10_000)
        assertFalse(wrapper.isAlive)
        return BusyTrack.writes.get()
    }

    @Test fun queuedDirectionsAndAssistantSpeechArePlayedAfterAStop() {
        assertEquals(5, stopDuringTheFirstOfFive(Channel.ID_AU2))
        assertEquals(5, stopDuringTheFirstOfFive(Channel.ID_AU1))
    }

    @Test fun queuedMusicIsStillDropped() = assertEquals(1, stopDuringTheFirstOfFive(Channel.ID_AUD))

    @Test fun aLongQueueOfSpeechStopsAtTheTimeLimit() {
        val written = stopDuringTheFirstOfFive(Channel.ID_AU2, writeMs = 900)
        assertTrue("wrote $written of 5", written in 2..4)
    }

    /** Like the real one, its blocking write ignores an interrupt and leaves it set. */
    @Implements(AudioTrack::class)
    class BusyTrack : ShadowAudioTrack() {
        @Implementation
        override fun native_write_byte(data: ByteArray, offset: Int, size: Int, format: Int, blocking: Boolean): Int {
            writes.incrementAndGet()
            writing.countDown()
            release?.let {
                // Uninterruptible, like native code.
                while (it.count > 0) Thread.yield()
                val until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(writeMs)
                while (System.nanoTime() < until) Thread.yield()
                return size
            }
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
            /** Set: a write ends when this opens, plus [writeMs]. Null: it ends at the interrupt. */
            @Volatile var release: CountDownLatch? = null
            @Volatile var writeMs = 0L
            val writes = AtomicInteger()
            fun reset() {
                release = null
                writeMs = 0
                writes.set(0)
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
