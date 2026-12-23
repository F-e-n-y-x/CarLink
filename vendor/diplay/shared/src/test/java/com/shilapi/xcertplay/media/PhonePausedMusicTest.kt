package com.shilapi.xcertplay.media

import android.media.AudioAttributes
import android.media.AudioTrack
import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.AudioFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** CarLink: #97 a pause on the iPhone drops a long music buffer at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, shadows = [PhonePausedMusicTest.FlushTrack::class])
class PhonePausedMusicTest {
    private val reports = mutableListOf<String>()
    private val type = Class.forName("com.shilapi.xcertplay.media.AudioRenderer")

    private fun renderer(bufferMillis: Int, audioType: String = "media"): Any = type.declaredConstructors
        .single { it.parameterCount == 13 }.apply { isAccessible = true }
        .newInstance(
            AudioFormat(AudioCodecKind.LPCM, 48_000, 2, 96, audioType),
            false, false, 0, 0, AudioFocusCoordinator(null, false, false),
            0, bufferMillis, { line: String -> reports.add(line) }, 0L, false, null, false,
        )

    private fun Any.set(name: String, value: Any?) = type.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    private fun Any.get(name: String): Any? = type.getDeclaredField(name).apply { isAccessible = true }.get(this)
    private fun Any.dropMusicOnPause() = type.getDeclaredMethod("dropMusicOnPause").apply { isAccessible = true }.invoke(this)
    private fun Any.heldForPause() = type.getDeclaredMethod("heldForPause").apply { isAccessible = true }.invoke(this) as Boolean

    @org.junit.After fun playAgain() = PhonePausedMusic.playing()

    /** A playing renderer holding [queuedBytes] of music in its track. */
    private fun playing(bufferMillis: Int, queuedBytes: Int, audioType: String = "media"): Pair<Any, AudioTrack> {
        FlushTrack.flushes = 0
        FlushTrack.pauses = 0
        FlushTrack.plays = 0
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().build())
            .setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(48_000)
                .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(614_400)
            .build()
        val renderer = renderer(bufferMillis, audioType)
        renderer.set("track", track)
        renderer.set("mappedChannel", AudioChannel.MEDIA)
        renderer.set("playbackStarted", true)
        renderer.set("bytesPerSecond", 48_000 * 4)
        (renderer.get("bufferProgress") as AudioBufferProgress).written(queuedBytes)
        return renderer to track
    }

    @Test fun aPauseDropsTheVeryHighBufferAtOnce() {
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 48_000 * 4 * 2)
        try {
            renderer.dropMusicOnPause()
            assertEquals("nothing paused yet", 0, FlushTrack.flushes)
            PhonePausedMusic.paused()
            renderer.dropMusicOnPause()
            assertEquals(1, FlushTrack.flushes)
            assertFalse(renderer.get("playbackStarted") as Boolean)
            assertEquals(0L, (renderer.get("bufferProgress") as AudioBufferProgress).queuedBytes(0))
            assertTrue(reports.toString(), reports.any { "Audio: phone paused, music buffer dropped audioType=media droppedMs=2000" in it })
            renderer.dropMusicOnPause()
            assertEquals("one pause, one drop", 1, FlushTrack.flushes)
        } finally {
            track.release()
        }
    }

    @Test fun musicSentAfterThePauseIsHeldBackUntilThePhonePlaysAgain() {
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 48_000 * 4)
        try {
            assertFalse("no pause yet", renderer.heldForPause())
            PhonePausedMusic.paused()
            renderer.dropMusicOnPause()
            repeat(3) { assertTrue("the iPhone's tail after the pause", renderer.heldForPause()) }
            PhonePausedMusic.playing()
            assertFalse("playing again", renderer.heldForPause())
            assertTrue(reports.toString(), reports.any { "Audio: music after the pause held back audioType=media packets=3" in it })
            assertFalse(renderer.heldForPause())
        } finally {
            track.release()
        }
    }

    @Test fun aLostPlayReportHoldsMusicBackForFourSecondsAtMost() {
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 48_000 * 4)
        var now = 1_000_000_000L
        type.getDeclaredField("nanoTime").apply { isAccessible = true }.set(renderer, { now })
        try {
            PhonePausedMusic.paused()
            renderer.dropMusicOnPause()
            now += 3_999_000_000L
            assertTrue(renderer.heldForPause())
            now += 1_000_000L
            assertFalse(renderer.heldForPause())
        } finally {
            track.release()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun Any.listener() = get("onPhonePaused") as () -> Unit

    @Test fun thePauseReportStopsTheTrackAtOnceAndTheWorkerDropsTheRest() {
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 48_000 * 4 * 2)
        PhonePausedMusic.listen(renderer.listener())
        try {
            PhonePausedMusic.paused()
            assertEquals("paused on the reporting thread", 1, FlushTrack.pauses)
            assertTrue(renderer.get("pauseDropPending") as Boolean)
            assertEquals("the worker flushes", 0, FlushTrack.flushes)
            renderer.dropMusicOnPause()
            assertEquals(1, FlushTrack.flushes)
            assertFalse(renderer.get("pauseDropPending") as Boolean)
            assertTrue(reports.toString(), reports.any { "Audio: phone paused, music buffer dropped audioType=media droppedMs=2000" in it })
            renderer.dropMusicOnPause()
            assertEquals("one pause, one drop", 1, FlushTrack.flushes)
        } finally {
            PhonePausedMusic.unlisten(renderer.listener())
            track.release()
        }
    }

    @Test fun aQuickPlayResumesTheStoppedTrackWithItsMusic() { // #180 review
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 48_000 * 4 * 2)
        PhonePausedMusic.listen(renderer.listener())
        try {
            PhonePausedMusic.paused()
            assertEquals("stopped at once", 1, FlushTrack.pauses)
            PhonePausedMusic.playing() // before the worker got to the drop
            renderer.dropMusicOnPause()
            assertEquals("the music on the car is kept", 0, FlushTrack.flushes)
            assertEquals("and plays on", 1, FlushTrack.plays)
            assertTrue(renderer.get("playbackStarted") as Boolean)
            assertFalse(renderer.get("pauseDropPending") as Boolean)
            assertTrue(reports.none { "music buffer dropped" in it })
            assertFalse("playing: nothing held back", renderer.heldForPause())
        } finally {
            PhonePausedMusic.unlisten(renderer.listener())
            track.release()
        }
    }

    @Test fun aPauseTheWorkerAlreadyDroppedIsNotStoppedAgain() {
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 48_000 * 4 * 2)
        try {
            PhonePausedMusic.paused()
            renderer.dropMusicOnPause()
            assertEquals("the worker's own drop", 1, FlushTrack.pauses)
            renderer.listener().invoke() // the report's thread comes second
            assertEquals(1, FlushTrack.pauses)
            assertFalse(renderer.get("pauseDropPending") as Boolean)
            renderer.dropMusicOnPause()
            assertEquals("one pause, one drop", 1, FlushTrack.flushes)
            // The race: the report's thread checked before the drop and stopped the track after it.
            renderer.set("pauseDropPending", true)
            renderer.dropMusicOnPause()
            assertEquals("still one drop", 1, FlushTrack.flushes)
            assertFalse(renderer.get("pauseDropPending") as Boolean)
            assertEquals(1, reports.count { "music buffer dropped" in it })
        } finally {
            track.release()
        }
    }

    @Test fun whatTheDecoderStillHeldAfterThePauseIsNotPlayed() {
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 48_000 * 4)
        try {
            PhonePausedMusic.paused()
            renderer.dropMusicOnPause()
            type.getDeclaredMethod("writePcm", ByteArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(renderer, ByteArray(4096), 0, 4096)
            assertEquals(0, renderer.get("prebufferBytes"))
        } finally {
            track.release()
        }
    }

    @Test fun aDropThatComesAfterPlayLeavesTheMusicPlaying() {
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 48_000 * 4 * 2)
        try {
            PhonePausedMusic.paused()
            PhonePausedMusic.playing()
            renderer.dropMusicOnPause()
            assertEquals(0, FlushTrack.flushes)
            assertTrue(renderer.get("playbackStarted") as Boolean)
            assertTrue(reports.none { "phone paused" in it })
            renderer.dropMusicOnPause()
            assertEquals("that pause is done with", 0, FlushTrack.flushes)
        } finally {
            track.release()
        }
    }

    @Test fun aShortBufferDoesNotStopOnThePauseReport() {
        val (renderer, track) = playing(MediaAudioBuffer.MOST_STABLE_MILLIS, 48_000 * 4 / 2)
        PhonePausedMusic.listen(renderer.listener())
        try {
            PhonePausedMusic.paused()
            assertEquals(0, FlushTrack.pauses)
            assertFalse(renderer.get("pauseDropPending") as Boolean)
        } finally {
            PhonePausedMusic.unlisten(renderer.listener())
            track.release()
        }
    }

    @Test fun aBufferOfOneSecondOrLessIsLeftAsItWas() {
        val (renderer, track) = playing(MediaAudioBuffer.MOST_STABLE_MILLIS, 48_000 * 4 / 2)
        try {
            PhonePausedMusic.paused()
            renderer.dropMusicOnPause()
            assertEquals(0, FlushTrack.flushes)
            assertTrue(renderer.get("playbackStarted") as Boolean)
            assertTrue(reports.none { "phone paused" in it })
            assertFalse("nothing held back either", renderer.heldForPause())
        } finally {
            track.release()
        }
    }

    @Test fun promptsAndCallsAreLeftAsTheyWere() {
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 48_000 * 4 / 2, audioType = "telephony")
        try {
            PhonePausedMusic.paused()
            renderer.dropMusicOnPause()
            assertEquals(0, FlushTrack.flushes)
            assertTrue(renderer.get("playbackStarted") as Boolean)
        } finally {
            track.release()
        }
    }

    @Implements(AudioTrack::class)
    class FlushTrack {
        @Implementation fun getPlaybackHeadPosition() = 0
        @Implementation fun pause() { pauses++ }
        @Implementation fun play() { plays++ }
        @Implementation fun flush() { flushes++ }
        companion object { var flushes = 0; var pauses = 0; var plays = 0 }
    }
}
