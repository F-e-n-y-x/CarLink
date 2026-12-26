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

    private fun renderer(bufferMillis: Int, audioType: String = "media", payloadType: Int = 96): Any = type.declaredConstructors
        .single { it.parameterCount == 13 }.apply { isAccessible = true }
        .newInstance(
            AudioFormat(AudioCodecKind.LPCM, 48_000, 2, payloadType, audioType),
            false, false, 0, 0, AudioFocusCoordinator(null, false, false),
            0, bufferMillis, { line: String -> reports.add(line) }, 0L, false, null, false,
        )

    private fun Any.set(name: String, value: Any?) = type.getDeclaredField(name).apply { isAccessible = true }.set(this, value)
    private fun Any.get(name: String): Any? = type.getDeclaredField(name).apply { isAccessible = true }.get(this)
    private fun Any.dropMusicOnPause() = type.getDeclaredMethod("dropMusicOnPause").apply { isAccessible = true }.invoke(this)
    private fun Any.heldForPause() = type.getDeclaredMethod("heldForPause").apply { isAccessible = true }.invoke(this) as Boolean

    @org.junit.After fun playAgain() {
        PhonePausedMusic.playing()
        PhonePausedMusic.forgetKept()
    }

    /** A playing renderer holding [queuedBytes] of music in its track. */
    private fun playing(bufferMillis: Int, queuedBytes: Int, audioType: String = "media", payloadType: Int = 96): Pair<Any, AudioTrack> {
        FlushTrack.flushes = 0
        FlushTrack.head = 0
        FlushTrack.pauses = 0
        FlushTrack.plays = 0
        FlushTrack.written.reset()
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().build())
            .setAudioFormat(android.media.AudioFormat.Builder().setSampleRate(48_000)
                .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(614_400)
            .build()
        val renderer = renderer(bufferMillis, audioType, payloadType)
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
        @Implementation fun getPlaybackHeadPosition(): Int { headReads++; return head }
        @Implementation fun pause() { pauses++ }
        @Implementation fun play() { plays++ }
        @Implementation fun flush() { flushes++ }
        @Implementation fun write(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, writeMode: Int): Int {
            written.write(audioData, offsetInBytes, sizeInBytes)
            return sizeInBytes
        }
        companion object {
            var flushes = 0; var pauses = 0; var plays = 0; var head = 0; var headReads = 0
            val written = java.io.ByteArrayOutputStream()
        }
    }

    // --- CarLink: #97 the music a pause drops is kept and played when the iPhone plays on from there ---

    private fun Any.call(name: String) = type.getDeclaredMethod(name).apply { isAccessible = true }.invoke(this)
    private fun Any.write(pcm: ByteArray) = type.getDeclaredMethod("writePcm", ByteArray::class.java,
        Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).apply { isAccessible = true }.invoke(this, pcm, 0, pcm.size)

    /** [millis] of music that is not silence, a different byte pattern from [seed]. */
    private fun music(millis: Int, seed: Int = 0) = ByteArray(48_000 * 4 * millis / 1000) { (20 + (it * 7 + seed) % 90).toByte() }

    /** A Very high renderer that wrote [heard] and then [unheard] music; the track has played [heard]. */
    private fun playedSome(unheard: ByteArray): Pair<Any, AudioTrack> {
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 0)
        renderer.write(unheard)
        FlushTrack.written.reset()
        return renderer to track
    }

    @Test fun theQuietEndOfKeptMusicIsCutAndTheStreamsStartIsLogged() {
        val unheard = music(1000) + ByteArray(48_000 * 4 * 300 / 1000)
        val (renderer, track) = playedSome(unheard)
        try {
            PhonePausedMusic.paused("Book", 60_000)
            renderer.dropMusicOnPause()
            PhonePausedMusic.playing("Book", 60_000)
            renderer.call("playKeptMusic")
            assertEquals("50 ms of the quiet stays", 48_000 * 4 * 1050 / 1000, FlushTrack.written.size())
            assertTrue(reports.toString(), reports.any { "keptMs=1300 silenceCutMs=0 endCutMs=250 " in it })
            // The stream goes on: 200 ms of silence, then music. The worker looks for a pause between packets.
            renderer.write(ByteArray(48_000 * 4 * 200 / 1000))
            renderer.dropMusicOnPause()
            renderer.write(music(1_400))
            assertTrue(reports.toString(), reports.any { "stream after the kept music audioType=media startLevels=0,0,8" in it })
            assertEquals("once", 1, reports.count { "startLevels=" in it })
        } finally {
            track.release()
        }
    }

    @Test fun aPauseKeepsTheMusicNotHeardYetAndPlaysItWhenThePhonePlaysOn() {
        val unheard = music(1000)
        val (renderer, track) = playedSome(unheard)
        try {
            PhonePausedMusic.paused("Book", 60_000)
            renderer.dropMusicOnPause()
            assertTrue(reports.toString(), reports.any { "droppedMs=1000 droppedPackets=0 keptMs=1000" in it })
            renderer.call("playKeptMusic")
            assertEquals("nothing while paused", 0, FlushTrack.written.size())
            PhonePausedMusic.playing("Book", 58_000) // the app stepped back 2 s
            renderer.call("playKeptMusic")
            val played = FlushTrack.written.toByteArray()
            assertEquals(unheard.size, played.size)
            // The first few ms fade in; the rest is the music as it was.
            assertTrue(unheard.copyOfRange(9_600, unheard.size).contentEquals(played.copyOfRange(9_600, played.size)))
            assertTrue(reports.toString(), reports.any { "music kept at the pause played audioType=media keptMs=1000 silenceCutMs=0 endCutMs=0 limitCutMs=0 pauseMs=60000 playMs=58000" in it })
            renderer.call("playKeptMusic")
            assertEquals("played once", unheard.size, FlushTrack.written.size())
        } finally {
            track.release()
        }
    }

    @Test fun aSkipOrAnotherTitleWhilePausedForgetsTheKeptMusic() {
        for (play in listOf("Book" to 48_000L, "Next chapter" to 60_000L)) {
            reports.clear()
            val (renderer, track) = playedSome(music(500))
            try {
                PhonePausedMusic.paused("Book", 60_000)
                renderer.dropMusicOnPause()
                PhonePausedMusic.playing(play.first, play.second)
                renderer.call("playKeptMusic")
                assertEquals(0, FlushTrack.written.size())
                assertTrue(reports.toString(), reports.any { "music kept at the pause not played audioType=media reason=moved" in it })
            } finally {
                track.release()
            }
        }
    }

    @Test fun aNewStreamWaitsForThePlayReportAndPlaysWhatThePauseKept() {
        val unheard = music(800)
        val (old, oldTrack) = playedSome(unheard)
        PhonePausedMusic.paused("Book", 60_000)
        old.dropMusicOnPause()
        oldTrack.release() // the iPhone closed the stream during the pause
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 0)
        renderer.set("playbackStarted", false)
        FlushTrack.written.reset()
        try {
            renderer.call("awaitKeptMusic")
            assertTrue("packets wait for the play report", renderer.call("waitsForPlay") as Boolean)
            PhonePausedMusic.playing("Book", 60_000)
            assertFalse(renderer.call("waitsForPlay") as Boolean)
            renderer.call("playKeptMusic")
            assertEquals(unheard.size, FlushTrack.written.size())
        } finally {
            track.release()
        }
    }

    @Test fun aQuickPlayStillPlaysWhatTheStopCutOff() {
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 48_000 * 4)
        renderer.set("fadeApplied", true) // playing for a while
        PhonePausedMusic.listen(renderer.listener())
        try {
            PhonePausedMusic.paused()
            val cut = music(100, seed = 3)
            renderer.write(cut) // decoded while the worker had not dropped yet
            assertEquals(0, FlushTrack.written.size())
            PhonePausedMusic.playing()
            renderer.dropMusicOnPause()
            assertEquals(0, FlushTrack.flushes)
            assertTrue("then it plays", cut.contentEquals(FlushTrack.written.toByteArray()))
        } finally {
            PhonePausedMusic.unlisten(renderer.listener())
            track.release()
        }
    }

    @Test fun whatComesWhileTheKeptMusicWaitsIsNotWrittenUntilThePlayReport() {
        val unheard = music(500)
        val (renderer, track) = playedSome(unheard)
        var now = 1_000_000_000L
        type.getDeclaredField("nanoTime").apply { isAccessible = true }.set(renderer, { now })
        try {
            PhonePausedMusic.paused("Book", 60_000)
            renderer.dropMusicOnPause()
            renderer.set("pauseHoldSinceNs", 0L) // the hold ran out, the iPhone still paused
            renderer.write(ByteArray(4096))
            now += 1_000_000_000L
            val early = music(50, seed = 5)
            renderer.write(early) // the play report comes after the music (tablet test)
            assertEquals("nothing plays before the kept music", 0, FlushTrack.written.size())
            PhonePausedMusic.playing("Book", 60_000)
            renderer.call("playKeptMusic")
            val played = FlushTrack.written.toByteArray()
            assertEquals("the kept music, then what came early (#190 review)", unheard.size + early.size, played.size)
            assertTrue(early.contentEquals(played.copyOfRange(unheard.size, played.size)))
            assertTrue(reports.toString(), reports.any { "kept at the pause played" in it && "waitedSoundMs=50" in it })
        } finally {
            track.release()
        }
    }

    private fun Any.clock(start: Long = 1_000_000_000L): LongArray {
        val now = longArrayOf(start)
        type.getDeclaredField("nanoTime").apply { isAccessible = true }.set(this, { now[0] })
        return now
    }

    @Test fun theMusicLevelIsAppliedOnceToTheKeptMusic() { // #190 review
        HostAudio.playbackPcm = { _, data, offset, length ->
            var i = offset
            while (i < offset + length - 1) { // half the level, 16-bit little-endian
                val v = ((data[i].toInt() and 0xff) or (data[i + 1].toInt() shl 8)) / 2
                data[i] = v.toByte(); data[i + 1] = (v shr 8).toByte(); i += 2
            }
        }
        try {
            val unheard = music(500)
            val (renderer, track) = playedSome(unheard.copyOf())
            try {
                PhonePausedMusic.paused("Book", 60_000)
                renderer.dropMusicOnPause()
                PhonePausedMusic.playing("Book", 60_000)
                renderer.call("playKeptMusic")
                val played = FlushTrack.written.toByteArray()
                val once = unheard.copyOf().also { HostAudio.playbackPcm!!("MEDIA", it, 0, it.size) }
                assertEquals(unheard.size, played.size)
                assertTrue("half, not a quarter", once.copyOfRange(9_600, once.size).contentEquals(played.copyOfRange(9_600, played.size)))
            } finally {
                track.release()
            }
        } finally {
            HostAudio.playbackPcm = null
        }
    }

    @Test fun aPlayReportWithoutAPositionWaitsForTheUpdateThatCarriesIt() { // #190 review
        val unheard = music(500)
        val (renderer, track) = playedSome(unheard)
        val now = renderer.clock()
        try {
            PhonePausedMusic.paused("Book", 60_000)
            renderer.dropMusicOnPause()
            PhonePausedMusic.playing("Book", null)
            renderer.call("playKeptMusic")
            now[0] += 900_000_000L
            renderer.call("playKeptMusic")
            assertEquals("not decided yet", 0, FlushTrack.written.size())
            PhonePausedMusic.position("Book", 60_100)
            renderer.call("playKeptMusic")
            assertEquals(unheard.size, FlushTrack.written.size())
        } finally {
            track.release()
        }
    }

    @Test fun noPositionWithinASecondPlaysWhatCameWithoutTheKeptMusic() {
        val (renderer, track) = playedSome(music(500))
        val now = renderer.clock()
        try {
            PhonePausedMusic.paused("Book", 60_000)
            renderer.dropMusicOnPause()
            renderer.set("pauseHoldSinceNs", 0L)
            PhonePausedMusic.playing("Book", null)
            val came = music(100, seed = 9)
            renderer.write(came)
            renderer.call("playKeptMusic")
            now[0] += 1_000_000_000L
            renderer.call("playKeptMusic")
            val played = FlushTrack.written.toByteArray()
            assertEquals(came.size, played.size)
            // After the flush the first few ms fade in.
            assertTrue(came.copyOfRange(9_600, came.size).contentEquals(played.copyOfRange(9_600, played.size)))
            assertTrue(reports.toString(), reports.any { "not played audioType=media reason=no-position" in it })
        } finally {
            track.release()
        }
    }

    @Test fun aNewStreamWithoutAPlayReportPlaysAfterItsWait() { // #190 review: an app with no NowPlaying
        val (old, oldTrack) = playedSome(music(500))
        PhonePausedMusic.paused("Book", 60_000)
        old.dropMusicOnPause()
        oldTrack.release()
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 0)
        val now = renderer.clock(System.nanoTime()) // after the old stream kept its music
        try {
            renderer.call("awaitKeptMusic")
            assertTrue(renderer.call("waitsForPlay") as Boolean)
            now[0] += 2_000_000_000L
            assertFalse(renderer.call("waitsForPlay") as Boolean)
            assertFalse("its music is written as it comes", renderer.get("keptWaiting") as Boolean)
            assertTrue(reports.toString(), reports.any { "reason=no-play-report" in it })
        } finally {
            track.release()
        }
    }

    @Test fun theSessionEndClearsThePauseAndTheKeptMusic() { // #190 review
        val (renderer, track) = playedSome(music(500))
        try {
            PhonePausedMusic.paused("Book", 60_000)
            renderer.dropMusicOnPause()
            PhonePausedMusic.sessionEnded()
            assertFalse(PhonePausedMusic.isPaused)
            assertEquals(null, PhonePausedMusic.takeKept(48_000, 4, System.nanoTime()))
            assertFalse(PhonePausedMusic.resumeKnown)
        } finally {
            track.release()
        }
    }

    @Test fun whereAPlayWentOnIsDecidedOnlyByPositionsReportedWithOrAfterIt() {
        PhonePausedMusic.paused("Book", null) // incremental: the pause carried no position
        PhonePausedMusic.position("Book", 60_000)
        PhonePausedMusic.position("Book", 50_000) // a skip while paused
        assertEquals(60_000L, PhonePausedMusic.pausedAtMillis)
        PhonePausedMusic.playing("Book", 50_000)
        assertTrue(PhonePausedMusic.resumeKnown)
        assertFalse("moved", PhonePausedMusic.resumesInPlace)

        PhonePausedMusic.paused("Radio", null) // live radio: no position at all
        PhonePausedMusic.playing("Radio", 12)
        assertTrue(PhonePausedMusic.resumeKnown)
        assertFalse("a missing pause position counts as moved", PhonePausedMusic.resumesInPlace)

        PhonePausedMusic.paused("Book", 70_000)
        PhonePausedMusic.playing("Book", null)
        assertFalse(PhonePausedMusic.resumeKnown)
        PhonePausedMusic.position("Book", 70_200)
        assertTrue(PhonePausedMusic.resumesInPlace)
    }

    @Test fun aStreamThatClosesJustBeforeThePauseReportKeepsItsMusic() { // Spotify, Siri (final21 tablet test)
        val unheard = music(800)
        val (old, oldTrack) = playedSome(unheard)
        old.set("headAtClose", old.call("playedAtClose")) // Spotify closes the stream first
        old.call("keepMusicOfClosedStream")
        oldTrack.release()
        assertTrue(reports.toString(), reports.any { "Audio: music stream closed while playing, kept audioType=media keptMs=800" in it })
        PhonePausedMusic.paused("Podcast", 34_576) // 0.6 s later
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 0)
        renderer.set("playbackStarted", false)
        FlushTrack.written.reset()
        try {
            renderer.call("awaitKeptMusic")
            val guard = renderer.get("mediaLagGuard") as MediaPacketLagGuard
            assertTrue("the queue may lag while it waits (ADB tablet test)", guard.allowanceNs >= 3_800_000_000L)
            PhonePausedMusic.playing("Podcast", 35_523) // Spotify goes on about 1 s later
            assertFalse(renderer.call("waitsForPlay") as Boolean)
            renderer.call("playKeptMusic")
            assertEquals(unheard.size, FlushTrack.written.size())
            assertTrue("then the kept music's length and the wait", guard.allowanceNs in 800_000_000L..1_800_000_000L)
        } finally {
            track.release()
        }
    }

    @Test fun musicOfAClosedStreamIsOnlyForAPauseReportedRightAfter() {
        val pcm = ByteArray(4_800)
        PhonePausedMusic.keepBeforePause(pcm, 48_000, 4, 1_000_000_000L)
        assertEquals("no pause yet: the next track's stream, say", null, PhonePausedMusic.keptFor(48_000, 4, 1_000_000_000L))
        PhonePausedMusic.paused("Song", 1_000, nowNanos = 2_500_000_000L)
        assertTrue(PhonePausedMusic.keptFor(48_000, 4, 2_500_000_000L) != null)
        PhonePausedMusic.playing("Song", 1_000)

        PhonePausedMusic.keepBeforePause(pcm, 48_000, 4, 1_000_000_000L)
        PhonePausedMusic.paused("Song", 1_000, nowNanos = 2_600_000_000L) // more than 1.5 s later: another reason
        assertEquals(null, PhonePausedMusic.keptFor(48_000, 4, 2_600_000_000L))
    }

    @Test fun aPauseReportedWhileTheStreamClosesGetsItsMusic() { // ADB tablet test: the report 17 ms after the close
        val pcm = ByteArray(4_800)
        PhonePausedMusic.paused("Song", 1_000, nowNanos = 1_000_000_000L)
        assertTrue(PhonePausedMusic.keepBeforePause(pcm, 48_000, 4, 1_050_000_000L))
        assertTrue(PhonePausedMusic.keptFor(48_000, 4, 1_100_000_000L) != null)
        assertFalse("the pause's own drop came first", PhonePausedMusic.keepBeforePause(ByteArray(8), 48_000, 4, 1_060_000_000L))
        assertEquals(4_800, PhonePausedMusic.keptFor(48_000, 4, 1_100_000_000L)?.pcm?.size)
        PhonePausedMusic.playing("Song", 1_000)

        PhonePausedMusic.forgetKept()
        PhonePausedMusic.paused("Song", 1_000, nowNanos = 10_000_000_000L)
        assertFalse("a stream closed long after the pause", PhonePausedMusic.keepBeforePause(pcm, 48_000, 4, 12_000_000_000L))
    }

    // --- #190 second review ---

    @Test fun aSkipWhilePausedWithoutAPositionIsMoved() {
        PhonePausedMusic.paused("Old song", null) // the pause report carried no position
        PhonePausedMusic.keep(PhonePausedMusic.Kept(ByteArray(4_800), 48_000, 4, PhonePausedMusic.pauses, System.nanoTime()))
        PhonePausedMusic.position("New song", 0) // a skip while paused
        PhonePausedMusic.playing("New song", 0)
        assertTrue(PhonePausedMusic.resumeKnown)
        assertFalse("the old song's last seconds must not play", PhonePausedMusic.resumesInPlace)
        assertEquals("Old song", PhonePausedMusic.keptFor(48_000, 4, System.nanoTime())?.title)
    }

    @Test fun aStreamClosedForASkipIsNotClaimedByThePauseOfTheNextTitle() {
        PhonePausedMusic.nowPlaying("Old song")
        PhonePausedMusic.keepBeforePause(ByteArray(4_800), 48_000, 4, 1_000_000_000L)
        PhonePausedMusic.paused("New song", 0, nowNanos = 1_500_000_000L)
        assertEquals(null, PhonePausedMusic.keptFor(48_000, 4, 1_500_000_000L))

        PhonePausedMusic.playing("Podcast", 0)
        PhonePausedMusic.nowPlaying("Podcast")
        PhonePausedMusic.keepBeforePause(ByteArray(4_800), 48_000, 4, 2_000_000_000L)
        PhonePausedMusic.paused("Podcast", 34_000, nowNanos = 2_500_000_000L)
        assertEquals("Podcast", PhonePausedMusic.keptFor(48_000, 4, 2_500_000_000L)?.title)
    }

    @Test fun playedAndPausedAgainBeforeTheKeptMusicPlayedKeepsIt() {
        PhonePausedMusic.paused("Song", 10_000)
        PhonePausedMusic.keep(PhonePausedMusic.Kept(ByteArray(4_800) { 1 }, 48_000, 4, PhonePausedMusic.pauses, System.nanoTime()))
        PhonePausedMusic.playing("Song", 10_900)
        PhonePausedMusic.paused("Song", 11_000) // before a stream played it
        val kept = PhonePausedMusic.keptFor(48_000, 4, System.nanoTime())
        assertEquals(4_800, kept?.pcm?.size)
        // The new stream's own unheard music follows it.
        PhonePausedMusic.keep(PhonePausedMusic.Kept(ByteArray(960) { 2 }, 48_000, 4, PhonePausedMusic.pauses, System.nanoTime()))
        val both = PhonePausedMusic.keptFor(48_000, 4, System.nanoTime())!!
        assertEquals(5_760, both.pcm.size)
        assertEquals(1.toByte(), both.pcm[0]); assertEquals(2.toByte(), both.pcm[5_000])
        assertEquals("Song", both.title)
    }

    @Test fun afterACloseTheWorkerNoLongerReadsTheFlushedHead() {
        val (renderer, track) = playedSome(music(2_000))
        try {
            renderer.set("headAtClose", 24_000)
            FlushTrack.headReads = 0
            renderer.call("maintainPlaybackBuffer")
            type.getDeclaredMethod("trimClock", AudioTrack::class.java).apply { isAccessible = true }.invoke(renderer, track)
            assertEquals("a head of 0 after the flush reads as a wrap and loses the kept music", 0, FlushTrack.headReads)
        } finally {
            track.release()
        }
    }

    @Test fun keptMusicAndWaitStayWithinTheLimit() { // music without quiet stretches (#190 review)
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 0)
        try {
            renderer.set("startThresholdBytes", 48_000 * 4 * 3)
            PhonePausedMusic.paused("Song", 60_000)
            PhonePausedMusic.keep(PhonePausedMusic.Kept(music(7_000), 48_000, 4, PhonePausedMusic.pauses, System.nanoTime()))
            renderer.call("startKeptWait")
            renderer.set("keptWaiting", true)
            FlushTrack.written.reset()
            PhonePausedMusic.playing("Song", 61_000)
            renderer.call("playKeptMusic")
            assertEquals("3 s start level and 3 s more", 48_000 * 4 * 6, FlushTrack.written.size())
            assertTrue(reports.toString(), reports.any { "limitCutMs=1000" in it })
        } finally {
            track.release()
        }
    }

    @Test fun digitalSilenceRightAfterTheKeptMusicIsSkipped() { // after a call (ADB tablet test)
        val unheard = music(500)
        val (renderer, track) = playedSome(unheard)
        try {
            PhonePausedMusic.paused("Song", 60_000)
            renderer.dropMusicOnPause()
            PhonePausedMusic.playing("Song", 60_000)
            renderer.call("playKeptMusic")
            FlushTrack.written.reset()
            renderer.write(ByteArray(48_000 * 4 / 2)) // 0.5 s of digital silence
            val music = music(100)
            renderer.write(music)
            assertEquals("the silence skipped, the music kept", music.size, FlushTrack.written.size())
            assertTrue(reports.toString(), reports.any { "Audio: silence after the kept music skipped audioType=media skippedMs=500 quietMs=0" in it })
            renderer.write(ByteArray(4_800))
            assertEquals("only at the start", music.size + 4_800, FlushTrack.written.size())
        } finally {
            track.release()
        }
    }

    /** [millis] of music too quiet to hear, but not digital silence. */
    private fun quiet(millis: Int) = ByteArray(48_000 * 4 * millis / 1000) { if (it % 2 == 0) 40 else 0 }

    @Test fun aQuietFadeInAfterTheKeptMusicIsSkipped() { // Spotify (tablet test 2026-12-26)
        val (renderer, track) = playedSome(music(500))
        try {
            PhonePausedMusic.paused("Song", 60_000)
            renderer.dropMusicOnPause()
            PhonePausedMusic.playing("Song", 60_000)
            renderer.call("playKeptMusic")
            FlushTrack.written.reset()
            renderer.write(ByteArray(48_000 * 4 / 10)) // digital silence, then quiet in two chunks, then music in the second
            renderer.write(quiet(100))
            assertEquals(0, FlushTrack.written.size())
            val music = music(100)
            renderer.write(quiet(50) + music)
            assertEquals("the music from its first loud frame", music.size, FlushTrack.written.size())
            assertTrue(reports.toString(), reports.any { "skippedMs=100 quietMs=150" in it })
        } finally {
            track.release()
        }
    }

    @Test fun aNewPauseEndsTheSkipping() { // else the next kept music would lose its own quiet start
        val (renderer, track) = playedSome(music(500))
        try {
            PhonePausedMusic.paused("Song", 60_000)
            renderer.dropMusicOnPause()
            PhonePausedMusic.playing("Song", 60_000)
            renderer.call("playKeptMusic")
            renderer.write(ByteArray(4_800)) // still silent when the driver pauses again
            PhonePausedMusic.paused("Song", 61_000)
            renderer.dropMusicOnPause()
            assertEquals(0, renderer.get("leadSilenceLeftBytes"))
            assertEquals(0, renderer.get("leadQuietLeftBytes"))
        } finally {
            track.release()
        }
    }

    @Test fun aQuietPassageAfterTheKeptMusicLosesAtMostTheCap() { // the pause between two sentences stays
        val (renderer, track) = playedSome(music(500))
        try {
            PhonePausedMusic.paused("Song", 60_000)
            renderer.dropMusicOnPause()
            PhonePausedMusic.playing("Song", 60_000)
            renderer.call("playKeptMusic")
            FlushTrack.written.reset()
            repeat(10) { renderer.write(quiet(100)) }
            assertEquals("200 ms of 1 s", quiet(800).size, FlushTrack.written.size())
            renderer.write(ByteArray(4_800))
            assertEquals("silence later on is played", quiet(800).size + 4_800, FlushTrack.written.size())
        } finally {
            track.release()
        }
    }

    // --- #190 third review ---

    @Test fun bufferedMusicIsNotKeptItSendsTheUnheardFramesAgainItself() {
        val (renderer, track) = playing(MediaAudioBuffer.VERY_HIGH_MILLIS, 0,
            payloadType = com.shilapi.xcertplay.airplay.BufferedAudioStream.STREAM_TYPE)
        try {
            renderer.write(music(1_000))
            PhonePausedMusic.paused("Song", 60_000)
            renderer.dropMusicOnPause()
            assertEquals("still dropped at once", 1, FlushTrack.flushes)
            assertEquals("but not kept: it would play twice", null, PhonePausedMusic.keptFor(48_000, 4, System.nanoTime()))
            assertEquals(null, renderer.call("playedAtClose"))
        } finally {
            track.release()
        }
    }

    @Test fun aSkipNearAPausedTracksStartIsMovedBeforeTheNewTitleCame() {
        // Paused 2.7 s into a song, then skipped: "playing 0.5 s" came a second before the next title.
        PhonePausedMusic.paused("Sveta Noc", 2_672)
        PhonePausedMusic.keep(PhonePausedMusic.Kept(ByteArray(4_800), 48_000, 4, PhonePausedMusic.pauses, System.nanoTime()))
        PhonePausedMusic.playing("Sveta Noc", 531)
        assertTrue(PhonePausedMusic.resumeKnown)
        assertFalse(PhonePausedMusic.resumesInPlace)
        // A resume in place at a track's start still is one.
        PhonePausedMusic.paused("Song", 1_200)
        PhonePausedMusic.playing("Song", 1_250)
        assertTrue(PhonePausedMusic.resumesInPlace)
        PhonePausedMusic.paused("Song", 9_000)
        PhonePausedMusic.playing("Song", 7_500) // an app stepping back a little, away from the start
        assertTrue(PhonePausedMusic.resumesInPlace)
    }

    @Test fun aClosedStreamKeepsTheTitleItHadAtTheClose() {
        // The skip's title came between the close and the keep: the old music keeps the old title.
        PhonePausedMusic.nowPlaying("New song")
        PhonePausedMusic.keepBeforePause(ByteArray(4_800), 48_000, 4, 1_000_000_000L, "Old song")
        PhonePausedMusic.paused("New song", 0, nowNanos = 1_200_000_000L)
        assertEquals(null, PhonePausedMusic.keptFor(48_000, 4, 1_200_000_000L))
        PhonePausedMusic.playing("New song", 0)
        // The pause came first, then the keep, still with the old title.
        PhonePausedMusic.paused("New song", 0, nowNanos = 2_000_000_000L)
        assertFalse(PhonePausedMusic.keepBeforePause(ByteArray(4_800), 48_000, 4, 2_050_000_000L, "Old song"))
        assertTrue(PhonePausedMusic.keepBeforePause(ByteArray(4_800), 48_000, 4, 2_060_000_000L, "New song"))
    }

    @Test fun keptMusicDoesNotMoveToTheNextPauseAfterAMovedPlay() {
        PhonePausedMusic.paused("Song", 10_000)
        PhonePausedMusic.keep(PhonePausedMusic.Kept(ByteArray(4_800), 48_000, 4, PhonePausedMusic.pauses, System.nanoTime()))
        PhonePausedMusic.playing("Song", 70_000) // a seek while paused
        PhonePausedMusic.paused("Song", 70_500)
        assertEquals(null, PhonePausedMusic.keptFor(48_000, 4, System.nanoTime()))
    }

    @Test fun aPauseRightAfterACloseLeavesTheMusicToTheClosedStream() {
        val (renderer, track) = playedSome(music(2_000))
        try {
            renderer.set("headAtClose", 0)
            PhonePausedMusic.paused("Song", 60_000)
            renderer.dropMusicOnPause()
            assertEquals("no drop, no keep with the flushed head", 0, FlushTrack.flushes)
        } finally {
            track.release()
        }
    }

    @Test fun theTailHoldsAllTheMusicThatCanBeUnheard() {
        val unheard = music(6_500) // the start level and the extra delay
        val (renderer, track) = playedSome(unheard)
        try {
            PhonePausedMusic.paused("Song", 60_000)
            renderer.dropMusicOnPause()
            assertEquals(unheard.size, PhonePausedMusic.keptFor(48_000, 4, System.nanoTime())?.pcm?.size)
        } finally {
            track.release()
        }
    }

    @Test fun nothingPlaysBeforeTheKeptMusicOnceThePlayReportCame() {
        val (renderer, track) = playedSome(music(500))
        try {
            PhonePausedMusic.paused("Song", 60_000)
            renderer.dropMusicOnPause()
            PhonePausedMusic.playing("Song", 60_000)
            FlushTrack.written.reset()
            renderer.write(music(20, seed = 3)) // decoded before playKeptMusic ran
            assertEquals("held", 0, FlushTrack.written.size())
            renderer.call("playKeptMusic")
            assertEquals(music(500).size + music(20).size, FlushTrack.written.size())
        } finally {
            track.release()
        }
    }

    /** An LPCM RTP packet: 12 header bytes, then [payload] big-endian, as the iPhone sends it. */
    private fun rtp(sequence: Int, payload: ByteArray) = ByteArray(12 + payload.size).also {
        it[0] = 0x80.toByte(); it[1] = 96
        it[2] = (sequence shr 8).toByte(); it[3] = sequence.toByte()
        val timestamp = sequence * (payload.size / 4)
        for (i in 0..3) it[4 + i] = (timestamp shr (24 - 8 * i)).toByte()
        for (i in payload.indices step 2) { it[12 + i] = payload[i + 1]; it[13 + i] = payload[i] }
    }

    @Test fun musicStillQueuedAtThePauseIsKeptToo() { // #190: about 1 s with Spotify
        val unheard = music(500)
        val (renderer, track) = playedSome(unheard)
        renderer.set("started", true)
        val queued = (1..3).map { music(10, seed = it) }
        queued.forEachIndexed { i, pcm ->
            type.getDeclaredMethod("submit", ByteArray::class.java, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.invoke(renderer, rtp(100 + i, pcm), (100 + i) * 480)
        }
        try {
            PhonePausedMusic.paused("Book", 60_000)
            renderer.dropMusicOnPause()
            PhonePausedMusic.playing("Book", 60_000)
            renderer.call("playKeptMusic")
            val played = FlushTrack.written.toByteArray()
            val expected = unheard + queued.reduce { a, b -> a + b }
            assertEquals("what the track held, then what was queued", expected.size, played.size)
            assertTrue(expected.copyOfRange(9_600, expected.size).contentEquals(played.copyOfRange(9_600, played.size)))
        } finally {
            track.release()
        }
    }

    @Test fun soundForThreeSecondsWithoutAPlayReportEndsTheWait() {
        val (renderer, track) = playedSome(music(500))
        var now = 1_000_000_000L
        type.getDeclaredField("nanoTime").apply { isAccessible = true }.set(renderer, { now })
        try {
            PhonePausedMusic.paused("Book", 60_000)
            renderer.dropMusicOnPause()
            renderer.set("pauseHoldSinceNs", 0L)
            renderer.write(music(50))
            now += 1_000_000_000L
            renderer.write(ByteArray(9_600)) // a silent gap does not start the wait again (#190 review)
            now += 1_999_000_000L
            renderer.write(music(50))
            assertEquals(0, FlushTrack.written.size())
            now += 1_000_000L
            renderer.write(music(50))
            assertEquals("the play report was lost: all of it plays, gap too", 3 * 9_600 + 9_600, FlushTrack.written.size())
            assertTrue(reports.toString(), reports.any { "not played audioType=media reason=sound-without-play" in it })
        } finally {
            track.release()
        }
    }
}
