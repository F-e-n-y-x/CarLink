package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CarLink: #97 quiet stretches of kept music are shortened, sound never. */
class KeptSilenceTest {
    private val rate = 48_000
    private val frame = 4

    /** Stereo PCM: [parts] of (milliseconds, loud). Loud is a 1 kHz tone at about -10 dBFS. */
    private fun pcm(vararg parts: Pair<Int, Boolean>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var n = 0
        for ((ms, loud) in parts) repeat(rate * ms / 1000) {
            val v = if (loud) (10_000 * kotlin.math.sin(2 * Math.PI * 1000 * n / rate)).toInt() else (n % 7) - 3
            repeat(2) { out.write(v and 0xff); out.write((v shr 8) and 0xff) }
            n++
        }
        return out.toByteArray()
    }

    private fun bytes(ms: Int) = rate * ms / 1000 * frame

    private fun loudMs(pcm: ByteArray): Int {
        var loud = 0
        for (i in 0 until pcm.size / frame) {
            val v = ((pcm[i * frame].toInt() and 0xff) or (pcm[i * frame + 1].toInt() shl 8)).toShort().toInt()
            if (kotlin.math.abs(v) > 300) loud++
        }
        return loud * 1000 / rate
    }

    @Test fun nothingToRemoveChangesNothing() {
        val kept = pcm(500 to true, 800 to false, 500 to true)
        val result = KeptSilence.shorten(kept, rate, frame, 0)
        assertEquals(0, result.removedBytes)
        assertTrue(result.pcm === kept)
    }

    @Test fun aLongPauseIsShortenedByTheExcessOnly() {
        val kept = pcm(500 to true, 800 to false, 500 to true)
        val result = KeptSilence.shorten(kept, rate, frame, bytes(300))
        assertEquals(bytes(300), result.removedBytes)
        assertEquals(kept.size - bytes(300), result.pcm.size)
        assertTrue("no sound is removed", kotlin.math.abs(loudMs(result.pcm) - loudMs(kept)) <= 2)
    }

    @Test fun aPauseIsNeverShortenedBelowAQuarterSecond() {
        val kept = pcm(500 to true, 400 to false, 500 to true, 600 to false, 500 to true)
        val result = KeptSilence.shorten(kept, rate, frame, bytes(2_000))
        // 400 - 250 and 600 - 250, at 10 ms blocks.
        assertTrue("removed ${result.removedBytes / frame * 1000 / rate} ms", result.removedBytes in bytes(470)..bytes(500))
        assertTrue(kotlin.math.abs(loudMs(result.pcm) - loudMs(kept)) <= 2)
    }

    @Test fun musicWithoutPausesIsLeftAlone() {
        val kept = pcm(3_000 to true)
        assertEquals(0, KeptSilence.shorten(kept, rate, frame, bytes(1_000)).removedBytes)
    }

    @Test fun shortPausesBetweenWordsAreLeftAlone() {
        val kept = pcm(300 to true, 200 to false, 300 to true, 240 to false, 300 to true)
        assertEquals(0, KeptSilence.shorten(kept, rate, frame, bytes(1_000)).removedBytes)
    }

    @Test fun theQuietEndGoesButForFiftyMilliseconds() {
        val kept = pcm(1_000 to true, 300 to false)
        val result = KeptSilence.trimEnd(kept, rate, frame)
        assertEquals(bytes(250), result.removedBytes)
        assertEquals(bytes(1_050), result.pcm.size)
        assertEquals("no sound is removed", loudMs(kept), loudMs(result.pcm))
        assertTrue("the rest is untouched", result.pcm.contentEquals(kept.copyOf(bytes(1_050))))
    }

    @Test fun aLongQuietEndLosesAtMostTheCap() {
        val result = KeptSilence.trimEnd(pcm(1_000 to true, 1_100 to false), rate, frame)
        assertEquals(bytes(400), result.removedBytes)
    }

    @Test fun aLoudOrShortQuietEndIsLeftAlone() {
        for (kept in listOf(pcm(1_000 to true), pcm(1_000 to true, 50 to false), pcm(500 to true, 400 to false, 500 to true)))
            assertEquals(0, KeptSilence.trimEnd(kept, rate, frame).removedBytes)
    }

    @Test fun aWhollyQuietPassageIsLeftAlone() {
        assertEquals(0, KeptSilence.trimEnd(pcm(2_000 to false), rate, frame).removedBytes)
        assertEquals(0, KeptSilence.trimEnd(ByteArray(0), rate, frame).removedBytes)
    }

    @Test fun theStartLevelsShowAFadeIn() {
        assertEquals("0,30,30", KeptSilence.startLevels(pcm(100 to false, 200 to true), rate, frame))
        assertEquals("", KeptSilence.startLevels(ByteArray(0), rate, frame))
        assertEquals(bytes(1_500), KeptSilence.startBytes(rate, frame))
    }

    @Test fun theEndLevelsShowAFadeOut() {
        val rate = 1000 // 100 ms = 100 mono frames
        val pcm = ByteArray(3 * 100 * 2)
        listOf(Short.MAX_VALUE.toInt(), 16_384, 0).forEachIndexed { step, level ->
            for (n in 0 until 100) {
                val at = (step * 100 + n) * 2
                pcm[at] = level.toByte()
                pcm[at + 1] = (level shr 8).toByte()
            }
        }
        assertEquals("100,50,0", KeptSilence.endLevels(pcm, rate, 2))
        assertEquals("", KeptSilence.endLevels(ByteArray(0), rate, 2))
    }
}
