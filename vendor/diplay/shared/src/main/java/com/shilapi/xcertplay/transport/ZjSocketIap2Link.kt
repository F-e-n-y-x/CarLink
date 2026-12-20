// CarLink: new file (see docs/VENDOR_CHANGES.md). Wireless CarPlay's iAP2 Bluetooth link through a
// ZJ-type stereo module whose daemon passes the phone's raw RFCOMM stream on the Unix socket
// /dev/socket/zj_bt_socket (issue #97: Topway/Unisoc ums512 unit, module "CQ2161_V5.0" in "zj 5.0" mode).
package com.shilapi.xcertplay.transport

import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * The module's daemon owns the Bluetooth chip and passes whichever phone's serial (RFCOMM) channel is
 * open through the socket as raw bytes, with no framing: DiAuto's ZJ_SOCKET route carries Android
 * Auto this way, and the daemon's own log names the same path "zj50carplay_data". The socket says
 * nothing about the phone, so [awaitPhone] sends the iAP2 detect marker until the phone answers, and
 * checks that what answers is iAP2 (another phone's Android Auto channel uses the same pipe).
 *
 * The iPhone's marker replies seen while waiting are dropped: DiPlay's link engine then runs its own
 * detection from the start, and any late reply it gets after that is skipped like any byte before a
 * frame start.
 */
internal class ZjSocketIap2Link(
    private val input: InputStream,
    private val output: OutputStream,
    private val moduleMac: String? = null,
    private val onClose: () -> Unit = {},
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) : ModuleIap2Link {
    /** The daemon does not name the phone on this socket. */
    override val phoneName: String? = null

    /** No more traffic: the daemon dropped the socket, or [close] ran. */
    @Volatile private var closed = false

    /** [onClose] has run. Apart from [closed], so [close] still frees the socket after the daemon dropped it. */
    private val released = AtomicBoolean(false)
    private val incoming = LinkedBlockingQueue<ByteArray>()
    private val writeLock = Any()
    private val started = CountDownLatch(1)

    /** Bytes received before the engine took over that it still has to see (anything after the markers). */
    @Volatile private var head: ByteArray? = null

    private val reader = Thread({ readLoop() }, "zj-iap2-reader").apply { isDaemon = true }

    fun start() {
        reader.start()
        started.countDown()
    }

    override fun awaitPhone(timeoutMillis: Long, rewakeMillis: Long): Boolean {
        started.await()
        val deadline = clock() + timeoutMillis
        var nextMarker = clock()
        var received = ByteArray(0)
        while (true) {
            if (closed) throw IOException("the module's socket closed before the iPhone answered")
            val now = clock()
            if (now >= deadline) return false
            if (now >= nextMarker) {
                // Bytes written before the iPhone's channel is up are dropped by the daemon; repeating is safe.
                send(Iap2LinkEngine.IAP2_MARKER)
                nextMarker = now + MARKER_RESEND_MILLIS
            }
            val chunk = incoming.poll(minOf(nextMarker, deadline) - now, TimeUnit.MILLISECONDS) ?: continue
            if (chunk === END) {
                closed = true
                throw IOException("the module's socket closed before the iPhone answered")
            }
            received += chunk
            when (classify(received)) {
                FirstBytes.NOT_IAP2 -> throw IOException(
                    "the module's channel carries another phone's data, not CarPlay (first bytes ${hex(received, 8)})",
                )
                FirstBytes.TOO_SHORT -> continue
                FirstBytes.IAP2 -> {
                    head = withoutLeadingMarkers(received).takeIf { it.isNotEmpty() }
                    return true
                }
            }
        }
    }

    override fun moduleMacWithColons(): String? = moduleMac?.let(ZbtIap2Link::withColons)

    override val access: BluetoothRfcommSocketAccess = object : BluetoothRfcommSocketAccess {
        override fun inputStream(): InputStream = stream
        override fun outputStream(): OutputStream = out
        override fun close() = this@ZjSocketIap2Link.close()
    }

    private val stream = object : InputStream() {
        private var chunk: ByteArray = ByteArray(0)
        private var at = 0

        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (at >= chunk.size) {
                val first = head
                if (first != null) {
                    head = null
                    chunk = first
                } else {
                    if (closed && incoming.isEmpty()) return -1
                    val next = incoming.take()
                    if (next === END) {
                        incoming.put(END) // later reads see the end too
                        return -1
                    }
                    chunk = next
                }
                at = 0
            }
            val n = minOf(len, chunk.size - at)
            System.arraycopy(chunk, at, b, off, n)
            at += n
            return n
        }
    }

    private val out = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) = send(b.copyOfRange(off, off + len))
    }

    private fun send(bytes: ByteArray) = synchronized(writeLock) {
        if (closed) throw IOException("the module's socket is closed")
        output.write(bytes)
        output.flush()
    }

    private fun readLoop() {
        val buffer = ByteArray(READ_BUFFER)
        try {
            while (!closed) {
                val n = input.read(buffer)
                if (n < 0) break
                if (n > 0) incoming.put(buffer.copyOf(n))
            }
        } catch (_: IOException) {
            // closed under us, or the daemon dropped the client
        } finally {
            incoming.put(END)
        }
    }

    override fun close() {
        if (!released.compareAndSet(false, true)) return
        closed = true
        incoming.put(END)
        runCatching { onClose() }
    }

    enum class FirstBytes { IAP2, NOT_IAP2, TOO_SHORT }

    companion object {
        const val SOCKET_PATH = "/dev/socket/zj_bt_socket"

        /** Where the daemon's Bluetooth address is published on these units ("008761B0131A"). */
        const val MODULE_MAC_PROPERTY = "persist.zj.BTmac"

        private const val CONNECT_DEADLINE_MILLIS = 2_000L
        private const val MARKER_RESEND_MILLIS = 1_000L
        private const val READ_BUFFER = 4096
        private val END = ByteArray(0)

        /**
         * Whether the phone's first bytes are iAP2: the detect marker (FF 55 02 00 EE 10) or a link
         * packet (FF 5A). Android Auto's Wi-Fi handshake starts with a 2-byte length, never FF.
         */
        fun classify(bytes: ByteArray): FirstBytes {
            if (bytes.isEmpty()) return FirstBytes.TOO_SHORT
            if (bytes[0] != 0xFF.toByte()) return FirstBytes.NOT_IAP2
            if (bytes.size < 2) return FirstBytes.TOO_SHORT
            return when (bytes[1]) {
                0x55.toByte(), 0x5A.toByte() -> FirstBytes.IAP2
                else -> FirstBytes.NOT_IAP2
            }
        }

        /** [bytes] after every whole detect marker at its start; a partial marker at the end is dropped too. */
        fun withoutLeadingMarkers(bytes: ByteArray): ByteArray {
            val marker = Iap2LinkEngine.IAP2_MARKER
            var at = 0
            while (at < bytes.size) {
                val left = bytes.size - at
                val n = minOf(left, marker.size)
                if ((0 until n).all { bytes[at + it] == marker[it] }) at += n else break
            }
            return bytes.copyOfRange(at, bytes.size)
        }

        /** "008761B0131A" when the property holds 12 hex digits, else null. */
        fun parseModuleMac(value: String?): String? =
            value?.trim()?.replace(":", "")?.uppercase()?.takeIf { it.length == 12 && it.all { c -> c in "0123456789ABCDEF" } }

        private fun hex(bytes: ByteArray, max: Int): String =
            bytes.take(max).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }

        private fun systemProperty(key: String): String? = runCatching {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
                .invoke(null, key, "") as String
        }.getOrNull()

        /**
         * Connects to the daemon's socket and starts reading; fails at once when nothing accepts.
         * The connect with a deadline follows DiAuto's `ZjSocketConnector` (ported from open-headunit PR #1168).
         */
        fun open(path: String = SOCKET_PATH): ZjSocketIap2Link {
            val socket = LocalSocket()
            val failure = AtomicReference<Throwable?>(null)
            val done = CountDownLatch(1)
            Thread({
                try {
                    socket.connect(LocalSocketAddress(path, LocalSocketAddress.Namespace.FILESYSTEM))
                } catch (e: Throwable) {
                    failure.set(e)
                } finally {
                    done.countDown()
                }
            }, "zj-iap2-connect").apply { isDaemon = true }.start()
            val finished = done.await(CONNECT_DEADLINE_MILLIS, TimeUnit.MILLISECONDS)
            val error = failure.get()
            if (!finished || error != null) {
                closeQuietly(socket)
                throw IOException(
                    "the stereo's Bluetooth module socket $path " +
                        (if (!finished) "did not answer in ${CONNECT_DEADLINE_MILLIS} ms" else "refused: ${error?.message}"),
                    error,
                )
            }
            return ZjSocketIap2Link(
                input = socket.inputStream,
                output = socket.outputStream,
                moduleMac = parseModuleMac(systemProperty(MODULE_MAC_PROPERTY)),
                onClose = { closeQuietly(socket) },
            ).also { it.start() }
        }

        /** Shutdown first: closing alone need not wake a read blocked in another thread. */
        private fun closeQuietly(socket: LocalSocket) {
            runCatching { socket.shutdownInput() }
            runCatching { socket.shutdownOutput() }
            runCatching { socket.close() }
        }
    }
}
