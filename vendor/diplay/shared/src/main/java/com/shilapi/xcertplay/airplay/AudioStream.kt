package com.shilapi.xcertplay.airplay

import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class AudioCodecKind { AAC_LC, OPUS, LPCM }

data class AudioFormat(
    val codec: AudioCodecKind,
    val sampleRate: Int,
    val channels: Int,
    val payloadType: Int,
    val audioType: String = "media",
    /**
     * The rate of the stream's RTP timestamps. Opus is always decoded at 48 kHz, but audioFormat
     * 0x10000000 and 0x20000000 count at 16 and 24 kHz (see [MicrophoneConfig.opusClockRate]).
     */
    val rtpClockRate: Int = sampleRate,
    /** CarLink: #97 the lost packets of this stream the iPhone was asked for again; null when it never is. */
    val resends: AudioResendWait? = null,
)

/**
 * Binds the RTP data and RTCP control UDP ports for one CarPlay audio stream.
 *
 * Wire layout follows LIVI `livi_audio_stream`: one RTP packet per datagram, a 12-byte header,
 * ciphertext, a 16-byte tag, then an 8-byte little-endian nonce. The header's last eight bytes
 * (timestamp + SSRC) are the AEAD associated data.
 */
class AudioStream(
    private val key: ByteArray,
    private val streamType: Int = -1,
    private val onDiagnostic: (String) -> Unit = {},
    /** CarLink: #97 the iPhone's control port for asking again for lost packets ([AudioResendTracker]); 0 never asks. */
    private val resendPort: Int = 0,
) : Closeable {
    interface Listener {
        fun onStarted(firstSample: Int) {}
        fun onRtp(rtp: ByteArray, sample: Int) {}
        fun onPacket(
            wire: ByteArray,
            rtp: ByteArray?,
            sample: Int?,
            error: Throwable?,
        ) {}
    }

    private val closed = AtomicBoolean(false)
    private val receivedPackets = AtomicInteger()
    private val decryptedPackets = AtomicInteger()
    private val authenticationFailures = AtomicInteger()
    private var dataSocket: DatagramSocket? = null
    private var controlSocket: DatagramSocket? = null
    private var dataThread: Thread? = null
    private var controlThread: Thread? = null
    private var started = false
    // CarLink: #97 lost-packet resend; the phone's address comes from its data packets.
    private val resend = if (resendPort > 0) AudioResendTracker() else null
    /** CarLink: #97 which lost packets are still asked for, for [AudioFormat.resends]. */
    val resends: AudioResendWait? get() = resend
    @Volatile private var phoneAddress: InetAddress? = null
    /** CarLink: #97 packets the iPhone sent again, from the control thread; the data thread plays them in. */
    private val resentPackets = java.util.concurrent.ConcurrentLinkedQueue<ByteArray>()

    fun listen(listener: Listener, bindAddress: InetAddress = InetAddress.getByName("::")): Pair<Int, Int> { // CarLink: #93 bindAddress
        val data = bindAnyPort(bindAddress)
        // Keep short Wi-Fi bursts in the kernel while decrypting or scheduling pauses
        // the receive thread. The platform may cap this request; log the actual size.
        val originalBufferBytes = runCatching { data.receiveBufferSize }.getOrDefault(0)
        if (originalBufferBytes < AUDIO_RECEIVE_BUFFER_BYTES) {
            runCatching { data.receiveBufferSize = AUDIO_RECEIVE_BUFFER_BYTES }
        }
        onDiagnostic("Audio UDP receive buffer type=$streamType original=$originalBufferBytes requested=$AUDIO_RECEIVE_BUFFER_BYTES actual=${runCatching { data.receiveBufferSize }.getOrDefault(0)}")
        val control = bindAnyPort(bindAddress)
        dataSocket = data
        controlSocket = control
        dataThread = Thread({ runData(data, listener) }, "airplay-audio-rx").apply {
            isDaemon = true
            start()
        }
        controlThread = Thread({ runControl(control) }, "airplay-rtcp-rx").apply {
            isDaemon = true
            start()
        }
        return data.localPort to control.localPort
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        dataSocket?.close()
        controlSocket?.close()
        dataThread?.interrupt()
        controlThread?.interrupt()
    }

    private fun runData(socket: DatagramSocket, listener: Listener) {
        // When the head unit opens its 360° camera, default-priority audio threads wait behind it (#737).
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO) }
        val stats = StreamReceiveStats("audio type=$streamType", onDiagnostic)
        val buffer = ByteArray(DATAGRAM_BYTES)
        // CarLink: #97 the read wakes now and then to play in packets the iPhone sent again: between its bursts
        // (one every 0.4 s on a Ford/ZLink stereo) they would otherwise wait for the next one, past the player's wait.
        // Only while an answer may still come: a paused stream keeps its read blocked (#172 review).
        var lookMillis = 0
        var stillReading = false // CarLink: #97 a read that woke for nothing goes on, timed from its start
        try {
            while (!closed.get()) {
                val resent = nextResent() // CarLink: #97 a packet sent again goes through like one that just arrived
                val packet = DatagramPacket(buffer, buffer.size)
                val look = if (resend?.expectsAnswers(android.os.SystemClock.elapsedRealtime()) == true) RESENT_LOOK_MILLIS else 0 // CarLink: #97
                if (look != lookMillis) runCatching { socket.soTimeout = look }.onSuccess { lookMillis = look } // CarLink: #97
                if (resent != null) stats.resent() else try { // CarLink: resent
                    if (!stillReading) stats.reading()
                    stillReading = false
                    socket.receive(packet)
                } catch (_: java.net.SocketTimeoutException) { // CarLink: #97
                    stillReading = true
                    continue
                } catch (_: Exception) {
                    if (closed.get()) return else continue
                }
                if (resent == null) stats.received( // CarLink: resent
                    size = packet.length,
                    sequence = if (packet.length >= RTP_HEADER_LEN) {
                        ((buffer[2].toInt() and 0xff) shl 8) or (buffer[3].toInt() and 0xff)
                    } else null,
                    timestamp = if (packet.length >= RTP_HEADER_LEN) readU32Be(buffer, 4) else null,
                )
                val wire = resent ?: packet.data.copyOf(packet.length) // CarLink: resent
                if (resent == null) lookForLost(wire, packet.address) // CarLink: #97
                val packetNumber = if (resent != null) NOT_COUNTED else receivedPackets.incrementAndGet() // CarLink: resent
                if (wire.size < RTP_HEADER_LEN + TAIL_LEN) {
                    if (packetNumber == 1) {
                        android.util.Log.w(
                            TAG,
                            "audio stream type=$streamType short packet bytes=${wire.size}",
                        )
                    }
                    listener.onPacket(
                        wire,
                        null,
                        null,
                        IOException("audio packet shorter than RTP header plus tail"),
                    )
                    stats.processed()
                    continue
                }

                val aad = wire.copyOfRange(4, RTP_HEADER_LEN)
                val sealedEnd = wire.size - NONCE_LEN
                val sealed = wire.copyOfRange(RTP_HEADER_LEN, sealedEnd)
                val shortNonce = wire.copyOfRange(sealedEnd, wire.size)
                val nonce = ByteArray(12).also { shortNonce.copyInto(it, 4) }
                val sample = readU32Be(wire, 4)

                val payload = try {
                    AirPlayCrypto.chachaOpen(key, nonce, sealed, aad)
                } catch (error: Exception) {
                    val failureNumber = authenticationFailures.incrementAndGet()
                    if (failureNumber == 1) {
                        android.util.Log.w(
                            TAG,
                            "audio stream type=$streamType first decrypt failure " +
                                "wire=${wire.toHexString()}",
                            error,
                        )
                    }
                    listener.onPacket(wire, null, sample, error)
                    stats.processed()
                    continue
                }
                val rtp = wire.copyOf(RTP_HEADER_LEN) + payload
                val decryptedNumber = if (resent != null) NOT_COUNTED else decryptedPackets.incrementAndGet() // CarLink: resent
                if (decryptedNumber <= FIRST_PACKET_LOG_COUNT) {
                    android.util.Log.i(
                        TAG,
                        "audio stream type=$streamType packet=$decryptedNumber sample=$sample " +
                            "wireBytes=${wire.size} payloadBytes=${payload.size} " +
                            "payloadHead=${payload.copyOf(minOf(payload.size, 16)).toHexString()}",
                    )
                } else if (decryptedNumber % PACKET_LOG_INTERVAL == 0) {
                    android.util.Log.i(
                        TAG,
                        "audio stream type=$streamType decrypted=$decryptedNumber " +
                            "authFailures=${authenticationFailures.get()}",
                    )
                }
                listener.onPacket(wire, rtp, sample, null)
                if (!started) {
                    started = true
                    listener.onStarted(sample)
                }
                listener.onRtp(rtp, sample)
                stats.processed()
            }
        } finally { stats.flush(ended = true) }
    }

    private var inHand = -1 // CarLink: #97 the packet the data thread is on

    /** CarLink: #97 the next packet the iPhone sent again, or null to read the socket. The packet before it is done now. */
    private fun nextResent(): ByteArray? {
        val tracker = resend ?: return null
        if (inHand >= 0) tracker.delivered(inHand)
        return resentPackets.poll().also { inHand = it?.let(AudioResendTracker::sequenceOf) ?: -1 }
    }

    /** CarLink: #97 asks at once for the packets missing before [wire], which just arrived from [phone]. */
    private fun lookForLost(wire: ByteArray, phone: InetAddress?) {
        val tracker = resend ?: return
        if (wire.size < RTP_HEADER_LEN) return
        phoneAddress = phone
        inHand = AudioResendTracker.sequenceOf(wire)
        tracker.onArrived(wire)
        askForLost(tracker)
    }

    /** CarLink: #97 sends the requests that are due to the phone's control port. */
    private fun askForLost(tracker: AudioResendTracker) {
        val phone = phoneAddress ?: return
        val socket = controlSocket ?: return
        for ((first, count) in tracker.due(android.os.SystemClock.elapsedRealtime())) {
            val request = AudioResendTracker.request(first, count)
            runCatching { socket.send(DatagramPacket(request, request.size, InetSocketAddress(phone, resendPort))) }
        }
    }

    /** CarLink: #97 [runControl] for a stream whose lost packets are asked for again. */
    private fun runResendControl(socket: DatagramSocket, tracker: AudioResendTracker) {
        val buffer = ByteArray(DATAGRAM_BYTES)
        // Wakes often enough to ask again for packets that did not come back.
        runCatching { socket.soTimeout = RESEND_TICK_MILLIS }
        var summaryAt = android.os.SystemClock.elapsedRealtime()
        try {
            while (!closed.get()) {
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                    tracker.takeResent(packet.data.copyOf(packet.length))?.let(resentPackets::add)
                } catch (_: Exception) {
                    if (closed.get()) return
                }
                askForLost(tracker)
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - summaryAt >= RESEND_SUMMARY_MILLIS) {
                    summaryAt = now
                    onDiagnostic("Audio resend type=$streamType ${tracker.summary()}")
                }
            }
        } finally {
            runCatching { onDiagnostic("Audio resend type=$streamType ended ${tracker.summary()}") }
        }
    }

    private fun runControl(socket: DatagramSocket) {
        resend?.let { return runResendControl(socket, it) } // CarLink: #97
        val buffer = ByteArray(DATAGRAM_BYTES)
        while (!closed.get()) {
            try {
                socket.receive(DatagramPacket(buffer, buffer.size))
            } catch (_: Exception) {
                if (closed.get()) return
            }
        }
    }

    private fun bindAnyPort(bindAddress: InetAddress): DatagramSocket {
        val socket = DatagramSocket(null)
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(bindAddress, 0))
        return socket
    }

    private fun readU32Be(source: ByteArray, offset: Int): Int =
        ((source[offset].toInt() and 0xff) shl 24) or
            ((source[offset + 1].toInt() and 0xff) shl 16) or
            ((source[offset + 2].toInt() and 0xff) shl 8) or
            (source[offset + 3].toInt() and 0xff)

    private fun ByteArray.toHexString(): String =
        joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    private companion object {
        const val TAG = "xcertplay-usb"
        const val DATAGRAM_BYTES = 4_096
        const val AUDIO_RECEIVE_BUFFER_BYTES = 512 * 1024
        const val RTP_HEADER_LEN = 12
        const val TAG_LEN = 16
        const val NONCE_LEN = 8
        const val TAIL_LEN = TAG_LEN + NONCE_LEN
        const val FIRST_PACKET_LOG_COUNT = 3
        const val PACKET_LOG_INTERVAL = 100
        // CarLink: #97
        const val RESEND_TICK_MILLIS = 50
        const val RESENT_LOOK_MILLIS = 10
        const val RESEND_SUMMARY_MILLIS = 60_000L
        /** The packet number of a resent packet: not counted, and none of those the log lines look for. */
        const val NOT_COUNTED = Int.MAX_VALUE
    }
}

/** Maps the phone's negotiated audioFormat bits to a decode/render format. */
object AudioStreamCodec {
    fun fromFormatBits(bits: Long, payloadType: Int, audioType: String = "media"): AudioFormat {
        val isAacLc = (bits and (AAC_LC_44K_STEREO or AAC_LC_48K_STEREO)) != 0L
        val isOpus = (bits and OPUS_MONO) != 0L
        val pcm = PCM_FORMAT[bits]
        return when {
            isOpus -> AudioFormat(
                AudioCodecKind.OPUS, 48_000, 1, payloadType, audioType,
                rtpClockRate = MicrophoneConfig.opusClockRate(bits),
            )
            isAacLc -> AudioFormat(
                AudioCodecKind.AAC_LC,
                if ((bits and AAC_LC_48K_STEREO) != 0L) 48_000 else 44_100,
                2,
                payloadType,
                audioType,
            )
            pcm != null -> AudioFormat(AudioCodecKind.LPCM, pcm.first, pcm.second, payloadType, audioType)
            else -> AudioFormat(AudioCodecKind.LPCM, 44_100, 2, payloadType, audioType)
        }
    }

    private const val AAC_LC_44K_STEREO = 0x400000L
    private const val AAC_LC_48K_STEREO = 0x800000L
    private const val OPUS_MONO = 0x10000000L or 0x20000000L or 0x40000000L

    private val PCM_FORMAT = mapOf(
        0x4L to (8_000 to 1),
        0x8L to (8_000 to 2),
        0x10L to (16_000 to 1),
        0x20L to (16_000 to 2),
        0x40L to (24_000 to 1),
        0x80L to (24_000 to 2),
        0x100L to (32_000 to 1),
        0x200L to (32_000 to 2),
        0x400L to (44_100 to 1),
        0x800L to (44_100 to 2),
        0x4000L to (48_000 to 1),
        0x8000L to (48_000 to 2),
    )
}
