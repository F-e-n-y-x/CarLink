package com.shilapi.xcertplay.airplay

/** CarLink: #97 tells the player which holes in the music are worth waiting for. */
interface AudioResendWait {
    /** Whether a packet between [after] and [before] (both excluded) was asked for and may still come. */
    fun awaits(after: Int, before: Int): Boolean
}

/**
 * CarLink: asks the iPhone again for music packets Wi-Fi lost (#97).
 *
 * Wireless CarPlay sends music (stream 102, AAC, about 47 packets a second) over UDP. When the head unit's
 * radio leaves the channel for a moment, a run of packets is lost; the picture, on TCP, catches up, but the
 * music skips: a Ford/ZLink stereo lost 18-54 packets at a time, 26-51 s of audio per 40-minute drive.
 * The iPhone keeps recent packets and sends one again when asked on its control port (the `controlPort` of
 * the stream's SETUP): a request `80 D5 00 01 <first seq> <count>` is answered with `80 D6 <seq> <packet>`,
 * the packet encrypted as sent, its first two RTP header bytes zeroed. LIVI does the same since 2026-12-09
 * (f-io/LIVI#467, commit acb0de174c), where one 100 s sample lost 326 packets and got all 326 back.
 *
 * With the 1 s music buffer the answer arrives well before the gap would be played; DiPlay's reorder queue
 * puts it back in its place. A run is asked for at once, then again every [RETRY_MILLIS] up to [TRIES]
 * times (the player still waits for an answer after that); only the newest [MAX_RUN] packets of a longer run are asked for, and an answer more than
 * [MAX_BEHIND] packets behind the newest arrival is not used (the queue would take it for a restart).
 * One lock guards it; the data and control threads both use it.
 */
internal class AudioResendTracker : AudioResendWait {
    /**
     * [here]: it arrived and is on its way to the player; the player still waits for it, nobody asks for it.
     * After the last try it is not asked for again, but an answer may still be on its way: the player keeps
     * waiting at its hole (for its own limited time) until it falls [MAX_BEHIND] behind.
     * [answered]: it came as an answer and waits for the data thread, which calls [delivered] (#181 review).
     */
    private class Pending(var tries: Int = 0, var askedAtMillis: Long = 0L, var here: Boolean = false, var answered: Boolean = false)

    private val pending = java.util.TreeMap<Int, Pending>(::sequenceOrder)
    private var newest = -1
    private var lateInARow = 0
    private var header0: Byte = 0x80.toByte()
    private var header1: Byte = 0
    private var headerKnown = false

    var lost = 0L; private set
    var asked = 0L; private set
    var recovered = 0L; private set
    var requests = 0L; private set
    var unused = 0L; private set

    /** A packet from the data port. Opens a gap for the packets between the newest one and this one. */
    @Synchronized
    fun onArrived(wire: ByteArray) {
        if (wire.size < 4) return
        val sequence = sequenceOf(wire)
        header0 = wire[0]
        header1 = wire[1]
        headerKnown = true
        pending[sequence]?.here = true
        val previous = newest
        if (previous < 0) {
            newest = sequence
            return
        }
        val step = (sequence - previous) and 0xffff
        if (step == 0) return // a repeat
        if (step >= 0x8000) {
            // A late packet, or the sequence restarted: as RtpSequenceGap, a run of packets far behind is followed.
            if (0x10000 - step <= MAX_BEHIND || ++lateInARow < RESTART_AFTER_LATE) return
            lateInARow = 0
            newest = sequence
            pending.clear()
            return
        }
        lateInARow = 0
        newest = sequence
        if (step > MAX_GAP) { // a restarted sequence, not a loss
            pending.clear()
            return
        }
        val missing = step - 1
        lost += missing
        val ask = minOf(missing, MAX_RUN)
        for (offset in ask downTo 1) pending.putIfAbsent((sequence - offset) and 0xffff, Pending())
        pending.keys.removeAll { behind(it) > MAX_BEHIND }
    }

    /**
     * A resent packet from the control port, with its stream header restored, or null when it is not one
     * still wanted (already arrived, never asked, or too far behind to be put back).
     */
    @Synchronized
    fun takeResent(reply: ByteArray): ByteArray? {
        if (reply.size < REPLY_HEADER || (reply[1].toInt() and 0x7f) != (RESEND_REPLY and 0x7f)) return null
        val packet = reply.copyOfRange(REPLY_HEADER, reply.size)
        if (packet.size < 4 || !headerKnown) return null
        val sequence = sequenceOf(packet)
        val state = pending[sequence]
        if (state == null || state.here || behind(sequence) > MAX_BEHIND) {
            unused++
            return null
        }
        state.here = true
        state.answered = true // CarLink: #97
        recovered++
        packet[0] = header0
        packet[1] = header1
        return packet
    }

    /** The packet [sequence] went to the player, or turned out unusable: nothing waits for it any more. */
    @Synchronized
    fun delivered(sequence: Int) {
        pending.remove(sequence)
    }

    @Synchronized
    override fun awaits(after: Int, before: Int): Boolean {
        val span = (before - after) and 0xffff
        return pending.keys.any { ((it - after) and 0xffff) in 1 until span }
    }

    /** The requests due at [nowMillis], one per run of consecutive packets: (first sequence, count). */
    @Synchronized
    fun due(nowMillis: Long): List<Pair<Int, Int>> {
        val runs = ArrayList<Pair<Int, Int>>()
        val iterator = pending.entries.iterator()
        while (iterator.hasNext()) {
            val (sequence, state) = iterator.next()
            if (behind(sequence) > MAX_BEHIND) { iterator.remove(); continue }
            if (state.here) continue
            if (state.tries > 0 && nowMillis - state.askedAtMillis < RETRY_MILLIS) continue
            if (state.tries >= TRIES) continue // asked often enough; its answer may still come
            if (state.tries == 0) asked++
            state.tries++
            state.askedAtMillis = nowMillis
            val last = runs.lastOrNull()
            if (last != null && ((last.first + last.second) and 0xffff) == sequence && last.second < MAX_RUN) {
                runs[runs.size - 1] = last.first to last.second + 1
            } else {
                runs.add(sequence to 1)
            }
        }
        requests += runs.size
        return runs
    }

    /**
     * Whether an answer may still come at [nowMillis]: a packet not asked for yet, or asked for less than
     * [ANSWER_MILLIS] ago. A stream that stops keeps its last holes, so time ends this, not arrivals.
     * An answer taken but not [delivered] yet counts too: the control thread may have taken it after the read
     * loop looked for one, so the read must not block until the next data packet (#181 review). A late first
     * copy is not counted: the data thread already has it, and nothing would clear it during a pause.
     */
    @Synchronized
    fun expectsAnswers(nowMillis: Long): Boolean =
        pending.values.any { it.answered || (!it.here && (it.tries == 0 || nowMillis - it.askedAtMillis < ANSWER_MILLIS)) }

    @Synchronized
    fun summary(): String = "lost=$lost asked=$asked recovered=$recovered requests=$requests unused=$unused"

    private fun behind(sequence: Int): Int = if (newest < 0) 0 else (newest - sequence) and 0xffff

    /** Orders sequence numbers as they were sent, across the 16-bit wrap. */
    private fun sequenceOrder(a: Int, b: Int): Int = ((a - b) shl 16) shr 16

    internal companion object {
        const val RESEND_REQUEST = 0xD5
        const val RESEND_REPLY = 0xD6
        const val REPLY_HEADER = 4
        const val TRIES = 3
        const val RETRY_MILLIS = 100L
        const val MAX_RUN = 64
        /** More missing at once is a restarted sequence. */
        const val MAX_GAP = 1_000
        /** RtpReorderQueue.MAX_REORDER_PACKETS minus a margin. */
        const val MAX_BEHIND = 120
        /** How long after its last request an answer is still looked for: the iPhone answered within 0.5 s. */
        const val ANSWER_MILLIS = 3_000L
        const val RESTART_AFTER_LATE = com.shilapi.xcertplay.media.RtpSequenceGap.RESTART_AFTER_LATE

        fun request(first: Int, count: Int): ByteArray = byteArrayOf(
            0x80.toByte(), RESEND_REQUEST.toByte(), 0, 1,
            (first shr 8).toByte(), first.toByte(), (count shr 8).toByte(), count.toByte(),
        )

        fun sequenceOf(rtp: ByteArray): Int = ((rtp[2].toInt() and 0xff) shl 8) or (rtp[3].toInt() and 0xff)
    }
}
