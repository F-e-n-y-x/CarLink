package com.shilapi.xcertplay.media

import kotlin.math.abs

/**
 * CarLink: #97 shortens the quiet stretches of music kept at a pause, so that each pause does not add to the
 * delay. The stream's music queues behind the kept music while it waits for the play report; the next pause
 * kept that again, and the delay grew about 0.45 s per pause (ADB tablet test, Spotify). Only stretches quieter
 * than [QUIET_PEAK] and longer than [MIN_SILENCE_MS] are shortened, never below [MIN_SILENCE_MS]: no sound is
 * removed. 16-bit PCM, interleaved.
 */
internal object KeptSilence {
    const val QUIET_PEAK = 300 // about -40 dBFS: the pauses between words in a podcast
    const val MIN_SILENCE_MS = 250
    const val BLOCK_MS = 10
    const val FADE_MS = 5

    class Result(val pcm: ByteArray, val removedBytes: Int)

    /** [pcm] with up to [excessBytes] of quiet removed. */
    fun shorten(pcm: ByteArray, sampleRate: Int, frameBytes: Int, excessBytes: Int): Result {
        if (excessBytes <= 0 || sampleRate <= 0 || frameBytes <= 0) return Result(pcm, 0)
        val block = (sampleRate * BLOCK_MS / 1000).coerceAtLeast(1) * frameBytes
        val blocks = pcm.size / block
        val minBlocks = MIN_SILENCE_MS / BLOCK_MS
        val fade = (sampleRate * FADE_MS / 1000).coerceAtLeast(1) * frameBytes
        // The cuts: from the middle of each long quiet run, keeping minBlocks of it, until the excess is gone.
        val cuts = ArrayList<IntRange>() // byte ranges to remove, in order
        var left = excessBytes
        var start = -1
        for (i in 0..blocks) {
            val quiet = i < blocks && peak(pcm, i * block, block) < QUIET_PEAK
            if (quiet) {
                if (start < 0) start = i
                continue
            }
            if (start >= 0) {
                val spare = i - start - minBlocks
                if (spare > 0 && left > 0) {
                    val take = minOf(spare, (left + block - 1) / block)
                    val from = (start + (i - start - take) / 2) * block
                    cuts.add(from until from + take * block)
                    left -= take * block
                }
                start = -1
            }
        }
        if (cuts.isEmpty()) return Result(pcm, 0)
        val out = java.io.ByteArrayOutputStream(pcm.size)
        var at = 0
        for (cut in cuts) {
            val f = minOf(fade, cut.first - at, (cut.last + 1 - cut.first)).coerceAtLeast(0) / frameBytes * frameBytes
            out.write(pcm, at, cut.first - f - at)
            crossfade(pcm, cut.first - f, cut.last + 1 - f, f, out)
            at = cut.last + 1
        }
        out.write(pcm, at, pcm.size - at)
        return Result(out.toByteArray(), pcm.size - out.size())
    }

    /**
     * [pcm] without the quiet at its very end, which was heard as a gap before the stream's own music (#97, car test
     * 2026-12-26: 0.1-0.4 s). [KEEP_END_MS] of it stays, and at most [MAX_END_CUT_MS] goes, so a quiet passage or the
     * pause between two sentences is never removed whole. Only what is quieter than [QUIET_PEAK].
     */
    fun trimEnd(pcm: ByteArray, sampleRate: Int, frameBytes: Int): Result {
        if (sampleRate <= 0 || frameBytes <= 0) return Result(pcm, 0)
        val block = (sampleRate * BLOCK_MS / 1000).coerceAtLeast(1) * frameBytes
        val whole = pcm.size / frameBytes * frameBytes
        var quiet = 0
        while (quiet + block <= whole && peak(pcm, whole - quiet - block, block) < QUIET_PEAK) quiet += block
        if (quiet + block > whole) return Result(pcm, 0) // all of it is quiet: a passage, not an ending
        val cut = (quiet - KEEP_END_MS / BLOCK_MS * block).coerceIn(0, MAX_END_CUT_MS / BLOCK_MS * block)
        return if (cut == 0) Result(pcm, 0) else Result(pcm.copyOf(whole - cut), pcm.size - (whole - cut))
    }

    const val KEEP_END_MS = 50
    const val MAX_END_CUT_MS = 400

    /** The level at the start of [pcm], for the log: as [endLevels], its first steps. Shows an app that fades in. */
    fun startLevels(pcm: ByteArray, sampleRate: Int, frameBytes: Int): String {
        val step = sampleRate * END_STEP_MS / 1000 * frameBytes
        if (step <= 0) return ""
        return (0 until minOf(END_STEPS, pcm.size / step)).joinToString(",") { "${peak(pcm, it * step, step) * 100 / Short.MAX_VALUE}" }
    }

    /** How much of the stream [startLevels] needs. */
    fun startBytes(sampleRate: Int, frameBytes: Int): Int = sampleRate * END_STEP_MS / 1000 * frameBytes * END_STEPS

    /**
     * The level at the end of [pcm], for the log: the peak of each of its last [END_STEPS] steps of [END_STEP_MS] ms in
     * percent of full scale, oldest first. A fall to 0 shows an app that fades out when paused.
     */
    fun endLevels(pcm: ByteArray, sampleRate: Int, frameBytes: Int): String {
        val step = sampleRate * END_STEP_MS / 1000 * frameBytes
        if (step <= 0) return ""
        val steps = minOf(END_STEPS, pcm.size / step)
        return (steps downTo 1).joinToString(",") { "${peak(pcm, pcm.size - it * step, step) * 100 / Short.MAX_VALUE}" }
    }

    private const val END_STEPS = 15
    private const val END_STEP_MS = 100

    private fun peak(pcm: ByteArray, offset: Int, length: Int): Int {
        var peak = 0
        var i = offset
        while (i + 1 < offset + length) {
            peak = maxOf(peak, abs(((pcm[i].toInt() and 0xff) or (pcm[i + 1].toInt() shl 8)).toShort().toInt()))
            i += 2
        }
        return peak
    }

    /** [length] bytes from [a] fading out into [length] bytes from [b] fading in (the cut's last bytes). */
    private fun crossfade(pcm: ByteArray, a: Int, b: Int, length: Int, out: java.io.ByteArrayOutputStream) {
        val samples = length / 2
        for (n in 0 until samples) {
            val x = ((pcm[a + 2 * n].toInt() and 0xff) or (pcm[a + 2 * n + 1].toInt() shl 8)).toShort().toInt()
            val y = ((pcm[b + 2 * n].toInt() and 0xff) or (pcm[b + 2 * n + 1].toInt() shl 8)).toShort().toInt()
            val v = (x.toLong() * (samples - n) + y.toLong() * n) / samples
            out.write(v.toInt() and 0xff)
            out.write((v.toInt() shr 8) and 0xff)
        }
    }
}
