package com.shilapi.xcertplay.media

/**
 * CarLink: #97 the last [capacity] bytes of PCM written to a track, so a pause can keep the part that was not
 * heard yet ([PhonePausedMusic.keep]). Worker thread only.
 */
internal class PcmTail(private val capacity: Int) {
    private val ring = ByteArray(capacity.coerceAtLeast(0))
    private var end = 0 // where the next byte goes
    var size = 0
        private set

    fun append(data: ByteArray, offset: Int, length: Int) {
        if (capacity <= 0 || length <= 0) return
        var from = offset
        var left = length
        if (left > capacity) { from += left - capacity; left = capacity } // only the newest fits
        while (left > 0) {
            val n = minOf(left, capacity - end)
            System.arraycopy(data, from, ring, end, n)
            end = (end + n) % capacity
            from += n
            left -= n
        }
        size = minOf(capacity, size + length)
    }

    /** The newest [bytes], or all that is held when that is less. */
    fun last(bytes: Int): ByteArray {
        val n = bytes.coerceIn(0, size)
        val out = ByteArray(n)
        val start = ((end - n) % capacity + capacity) % capacity
        val first = minOf(n, capacity - start)
        System.arraycopy(ring, start, out, 0, first)
        if (n > first) System.arraycopy(ring, 0, out, first, n - first)
        return out
    }

    /** Forgets the newest [bytes]. */
    fun dropLast(bytes: Int) {
        val n = bytes.coerceIn(0, size)
        if (capacity > 0) end = ((end - n) % capacity + capacity) % capacity
        size -= n
    }

    fun clear() {
        end = 0
        size = 0
    }

    companion object {
        /** Any 16-bit sample louder than this is sound; a paused iPhone sends digital silence. */
        const val SILENT_PEAK = 8

        /** How many bytes from [offset], whole frames and at most [limit], are no louder than [loudest] (by default: digital silence). */
        fun silentLead(data: ByteArray, offset: Int, length: Int, frameBytes: Int, limit: Int, loudest: Int = SILENT_PEAK): Int {
            val end = offset + minOf(length, limit) / frameBytes * frameBytes
            var i = offset
            while (i < end) {
                if (peak(data, i, frameBytes) > loudest) break
                i += frameBytes
            }
            return i - offset
        }

        fun audible(data: ByteArray, offset: Int, length: Int): Boolean = peak(data, offset, length) > SILENT_PEAK

        /** The loudest 16-bit sample, as a magnitude. */
        fun peak(data: ByteArray, offset: Int, length: Int): Int {
            var i = offset
            val stop = offset + length - 1
            var peak = 0
            while (i < stop) {
                val sample = (data[i].toInt() and 0xff) or (data[i + 1].toInt() shl 8)
                peak = maxOf(peak, kotlin.math.abs(sample))
                i += 2
            }
            return peak
        }
    }
}
