package com.andrerinas.openheadunit.aap

/**
 * CarLink (experiment `aa-ack-after-decode`, docs/perf/OFFICIAL_AA_RECEIVER.md): the video
 * acknowledgements owed to the phone, counted so that every one is paid exactly once.
 *
 * Upstream acks each video message when it arrives. BYD's receiver acks each frame when the decoder
 * releases it, so the phone's window measures what the car can show instead of what its socket
 * can take. That only works if no message ever stays unpaid: a message that will not produce a
 * decoded frame (codec configuration, a frame dropped before or at the decoder, a frame lost to a
 * restart, a lost surface or the end of the session) leaks one slot of the phone's window, and with
 * 16 slots the picture freezes after 16 of them.
 *
 * The books: [onMessage] opens a credit when a media message starts (first fragment). Each credit is
 * closed by exactly one of
 * - [onOutput]: the decoder released a frame (one credit per released frame, oldest first);
 * - [onNeverOutput]: the message is known to produce none (the decoder, the assembler and the
 *   transport say so on every path that loses a message);
 * - [drain]: everything in flight is moot (decoder stop, flush, surface loss, restart);
 * - [expire], the safety valve: a credit older than [timeoutMs] is closed because something we did
 *   not foresee swallowed it. BYD gives up on an input after about 1.1 s. A valve ack is a symptom
 *   and is counted and logged as one.
 *
 * Closing a credit sends one ack through [send]. Credits are anonymous (the phone only counts), so
 * a close with nothing open is ignored and an output can never ack more than was received; the
 * worst a mismatch costs is an ack a little early.
 *
 * Identity of what the codec swallows. A frame fed to the codec that never comes out (P-frames fed
 * before the first IDR after a rebuild, a corrupt frame the codec drops, a unit with no picture in
 * it) raises no event. Paying "the oldest credit" per output would leave the newest credit of the
 * burst open for good, and while video flows the oldest credit is always young, so the valve never
 * sees it: one leak per 60 frames at 60 fps shrinks the window to nothing. So every frame
 * handed to the codec is registered with the presentation time the decoder gave it ([onFed], in feed
 * order, no B-frames in Android Auto) and an output with time P ([onOutput]) pays every registered
 * frame with time <= P: the frame itself and whatever the codec skipped before it. Where a codec
 * does not carry the time through (output time below everything registered) the output pays one
 * credit as before, and the valve below is the only backstop, so a leak there is only bounded by it.
 * The valve covers the case where video stops flowing, not a leak under flow.
 *
 * Thread-safe: the read thread opens credits, the feed and output threads and the decoder's stop
 * close them, a timer runs the valve. One short monitor per event, no allocation; [send] runs
 * outside it.
 */
internal class VideoAckLedger(
    private val send: () -> Unit,
    /** Where `flow …` lines go (the engine's journal, as `PERF flow …`). */
    private val log: (String) -> Unit = {},
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    capacity: Int = DEFAULT_CAPACITY,
) {
    private val lock = Any()
    private val opened = LongArray(capacity) // arrival times, a ring
    private var head = 0
    private var size = 0
    private var closed = false
    private var lastOutputMs = -1L

    // Frames handed to the codec and not yet seen coming out: presentation time and feed time, a ring.
    private val fedPts = LongArray(capacity)
    private val fedAt = LongArray(capacity)
    private var fedHead = 0
    private var fedSize = 0

    private var serviceEwmaMs = -1.0 // the decoder's service time per frame, averaged (logged, not acted on)
    private var lastPaidPts = Long.MIN_VALUE
    private val ages = IntArray(AGE_SAMPLES) // age of the credit paid at each output, this window
    private var ageCount = 0
    private var repeatedPts = 0

    // Counters since the last summary line.
    private var credits = 0
    private var released = 0
    private var fromOutput = 0
    private var fromNever = 0
    private var fromValve = 0
    private var extraOutputs = 0
    private var wouldDrop = 0
    private var leaked = 0
    private var unmatched = 0
    private var maxOutstanding = 0
    private var windowStartMs = -1L

    /** Credits open right now. */
    val outstanding: Int get() = synchronized(lock) { size }

    /** A media message started (its first fragment arrived) at [nowMs]. */
    fun onMessage(nowMs: Long) {
        var overflow = false
        synchronized(lock) {
            if (closed) return
            if (windowStartMs < 0) windowStartMs = nowMs
            if (size == opened.size) {
                // The phone sent past the window it was given; do not lose count, pay the oldest.
                pop()
                fromNever++
                overflow = true
            }
            opened[(head + size) % opened.size] = nowMs
            size++
            credits++
            if (size > maxOutstanding) maxOutstanding = size
        }
        if (overflow) send()
    }

    /** A frame with presentation time [ptsUs] is about to be queued into the codec, at [nowMs]. */
    fun onFed(ptsUs: Long, nowMs: Long) {
        synchronized(lock) {
            if (closed) return
            if (fedSize == fedPts.size) { fedHead = (fedHead + 1) % fedPts.size; fedSize-- }
            val i = (fedHead + fedSize) % fedPts.size
            fedPts[i] = ptsUs
            fedAt[i] = nowMs
            fedSize++
        }
    }

    /** The queue call for the frame registered with [ptsUs] failed: it never reached the codec. */
    fun onFedFailed(ptsUs: Long) {
        synchronized(lock) {
            if (fedSize > 0 && fedPts[(fedHead + fedSize - 1) % fedPts.size] == ptsUs) fedSize--
        }
    }

    /**
     * The decoder released the frame with presentation time [ptsUs] at [nowMs]: pays it and every
     * earlier frame the codec swallowed (see the class comment).
     */
    fun onOutput(nowMs: Long, ptsUs: Long) {
        var pay = 0
        synchronized(lock) {
            if (closed) return
            released++
            val previousOutputMs = lastOutputMs
            lastOutputMs = nowMs
            var matched = 0
            var lastFedAt = 0L
            if (ptsUs > lastPaidPts) {
                while (fedSize > 0 && fedPts[fedHead] <= ptsUs) {
                    lastFedAt = fedAt[fedHead]
                    fedHead = (fedHead + 1) % fedPts.size; fedSize--; matched++
                }
            } else {
                repeatedPts++ // a time already paid (repeated or reordered): it owes nothing
            }
            val owed = when {
                matched > 0 -> { lastPaidPts = ptsUs; matched }
                ptsUs > lastPaidPts && fedSize > 0 -> { unmatched++; 1 } // the codec did not carry the time through
                else -> 0
            }
            // What this frame cost the decoder: from the later of its feed and the previous release,
            // so a phone that sends slowly or a Wi-Fi stall is not mistaken for a slow decoder.
            if (matched > 0) noteService(nowMs - maxOf(lastFedAt, previousOutputMs))
            var age = 0L
            while (pay < owed && size > 0) { age = nowMs - opened[head]; pop(); pay++ }
            if (pay == 0) extraOutputs++ else {
                fromOutput++
                if (pay > 1) { fromNever += pay - 1; leaked += pay - 1 }
                noteAge(age)
            }
        }
        repeat(pay) { send() }
    }

    /**
     * The decoder released one decoded frame (shown or not) at [nowMs], paying the oldest credit.
     * Without frame identity; kept for the tests of the books.
     */
    fun onOutput(nowMs: Long) {
        var pay = false
        synchronized(lock) {
            if (closed) return
            released++
            lastOutputMs = nowMs
            if (size > 0) { pop(); fromOutput++; pay = true } else extraOutputs++
        }
        if (pay) send()
    }

    /** One message will never produce a decoded frame (config buffer, dropped, no decoder or surface). */
    fun onNeverOutput() {
        var pay = false
        synchronized(lock) {
            if (closed) return
            if (size > 0) { pop(); fromNever++; pay = true }
        }
        if (pay) send()
    }

    /** Everything in flight is moot: the decoder stopped, restarted or lost its surface. */
    fun drain() {
        var n: Int
        synchronized(lock) {
            if (closed) return
            n = size
            fromNever += size
            head = 0
            size = 0
            fedHead = 0
            fedSize = 0
            lastPaidPts = Long.MIN_VALUE // a restarted codec counts its times from zero again
        }
        repeat(n) { send() }
    }

    /** The output path would have discarded a decoded frame here; the experiment shows it instead. */
    fun onWouldDrop() {
        synchronized(lock) { wouldDrop++ }
    }

    /**
     * The safety valve: pays every credit older than [timeoutMs]. Returns how many. Call a few times
     * a second from any thread that does not depend on the decoder (a decoder that died is exactly
     * when nothing else would).
     */
    fun expire(nowMs: Long): Int {
        var n = 0
        var oldestAge = 0L
        var left = 0
        var sinceOutput = 0L
        synchronized(lock) {
            if (closed) return 0
            // Registered frames this old are not coming out (or their time is not usable): forget them
            // so they cannot hold back the identity match; their credits expire with the same age below.
            while (fedSize > 0 && nowMs - fedAt[fedHead] >= timeoutMs) { fedHead = (fedHead + 1) % fedPts.size; fedSize-- }
            while (size > 0 && nowMs - opened[head] >= timeoutMs) {
                if (n == 0) oldestAge = nowMs - opened[head]
                pop(); n++
            }
            if (n == 0) return 0
            fromValve += n
            left = size
            sinceOutput = if (lastOutputMs < 0) -1L else nowMs - lastOutputMs
        }
        if (n > 0) log("flow valve acked=$n oldest=${oldestAge}ms still-open=$left since-last-release=${sinceOutput}ms")
        repeat(n) { send() }
        return n
    }

    /**
     * The rolling summary, at most every [WINDOW_MS], and only when something happened:
     * `flow window 5.0s outstanding-max=9 credits=150 released=148 acks output=146 never=4 valve=0
     * extra-out=0 would-drop=7 leak=0 unmatched=0 dup-pts=0 service-ms=21.0 age-p50=40
     * age-p95=90 age-max=120`. The counters restart with each line. `leak` is credits paid for frames
     * the codec swallowed (also counted in `never`), `unmatched` outputs whose time matched nothing
     * registered, `dup-pts` outputs repeating or reordering a time already paid, `service-ms` the
     * decoder's average time per frame, `age-*` the age in ms of the credit paid at each output (receipt to
     * release), the phone-to-screen share the car controls.
     */
    fun summary(nowMs: Long, force: Boolean = false): String? {
        val line: String
        synchronized(lock) {
            if (closed || windowStartMs < 0 || (!force && nowMs - windowStartMs < WINDOW_MS)) return null
            val span = (nowMs - windowStartMs) / 1000.0
            val any = credits or released or fromNever or fromValve or extraOutputs or wouldDrop or leaked or unmatched or repeatedPts
            java.util.Arrays.sort(ages, 0, ageCount)
            fun age(p: Int) = if (ageCount == 0) 0 else ages[((ageCount - 1) * p / 100.0).toInt()]
            line = if (any == 0) "" else String.format(java.util.Locale.ROOT,
                "flow window %.1fs outstanding-max=%d credits=%d released=%d acks output=%d never=%d valve=%d extra-out=%d would-drop=%d leak=%d unmatched=%d dup-pts=%d " +
                    "service-ms=%.1f age-p50=%d age-p95=%d age-max=%d",
                span, maxOutstanding, credits, released, fromOutput, fromNever, fromValve, extraOutputs, wouldDrop, leaked, unmatched, repeatedPts,
                maxOf(serviceEwmaMs, 0.0),
                age(50), age(95), age(100))
            windowStartMs = nowMs
            credits = 0; released = 0; fromOutput = 0; fromNever = 0; fromValve = 0
            extraOutputs = 0; wouldDrop = 0; leaked = 0; unmatched = 0; repeatedPts = 0; ageCount = 0; maxOutstanding = size
        }
        return line.ifEmpty { null }
    }

    /** The session ended: no more acks (the link is gone), no more counting. */
    fun close() {
        synchronized(lock) { closed = true; size = 0; head = 0; fedSize = 0; fedHead = 0 }
    }

    /**
     * One frame's service time of [ms] (feed or previous release to its release), averaged for the
     * summary: follows a slowdown at once and a speed-up slowly. Times past [IDLE_GAP_MS] are a stall
     * of something else.
     */
    private fun noteService(ms: Long) {
        if (ms < 0 || ms > IDLE_GAP_MS) return
        val sample = ms.toDouble()
        serviceEwmaMs = when {
            serviceEwmaMs < 0 -> sample
            sample > serviceEwmaMs -> serviceEwmaMs + SLOWER_WEIGHT * (sample - serviceEwmaMs)
            else -> serviceEwmaMs + FASTER_WEIGHT * (sample - serviceEwmaMs)
        }
    }

    private fun noteAge(ms: Long) {
        if (ageCount < ages.size) ages[ageCount++] = ms.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
    }

    private fun pop() {
        head = (head + 1) % opened.size
        size--
    }

    companion object {
        /** Nothing released for this long with credits open: pay them (BYD gives up on an input at about 1.1 s). */
        const val DEFAULT_TIMEOUT_MS = 1000L
        const val DEFAULT_CAPACITY = 64

        private const val AGE_SAMPLES = 512

        private const val IDLE_GAP_MS = 500L
        private const val SLOWER_WEIGHT = 0.5
        private const val FASTER_WEIGHT = 0.05
        const val WINDOW_MS = 5000L
    }
}
