package com.shilapi.xcertplay.network

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * CarLink #175: on Android 7 closing the tunnel does not wake a thread blocked in its read(), so the old tun
 * stayed referenced and the next wired attempt's tunnel lost the iPhone's SYNs. The reader now waits for
 * readability in short polls and reads only a readable tunnel.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class Ipv6NcmBridgeTunReaderTest {
    private val host = InetAddress.getByName("fe80::2").address
    private val hostMac = byteArrayOf(2, 0, 0, 0, 0, 2)

    @Test fun closeEndsAReaderWhoseTunReadWouldBlockForever() {
        val tun = BlockingTun()
        val diagnostics = CopyOnWriteArrayList<String>()
        val errors = CopyOnWriteArrayList<Throwable>()
        val bridge = Ipv6NcmBridge(QuietTransport(), tun, hostMac, host,
            raisePumpPriority = {}, onDiagnostic = { diagnostics.add(it) }, onError = { errors.add(it) })
        bridge.start()
        assertTrue("reader never polled", tun.polled.await(2, TimeUnit.SECONDS))

        val started = System.nanoTime()
        bridge.close()
        val closeMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

        try {
            assertTrue("close took $closeMillis ms; the reader held it until the join timeout", closeMillis < 1_000)
            tun.reader!!.join(1_000)
            assertFalse("reader thread is still alive after close", tun.reader!!.isAlive)
            assertEquals("a tunnel that never became readable must not be read", 0, tun.reads.get())
            assertTrue("unexpected errors: $errors", errors.isEmpty())
            assertTrue(diagnostics.none { it.contains("still blocked") })
        } finally {
            tun.release.countDown()
        }
    }

    @Test fun aReadableTunnelIsReadAndForwarded() {
        val packet = solicitation()
        val tun = OnePacketTun(packet)
        val transport = QuietTransport()
        val bridge = Ipv6NcmBridge(transport, tun, hostMac, host, raisePumpPriority = {}, onError = {})
        bridge.start()
        try {
            assertTrue("readable packet was not sent", transport.sent.await(2, TimeUnit.SECONDS))
            val frame = transport.frame!!
            assertArrayEquals(packet, frame.copyOfRange(ETHERNET_HEADER_BYTES, frame.size))
        } finally {
            bridge.close()
        }
    }

    @Test fun aHungUpTunnelEndsTheReaderWithOneError() {
        val tun = HungUpTun()
        val errors = CopyOnWriteArrayList<Throwable>()
        val bridge = Ipv6NcmBridge(QuietTransport(), tun, hostMac, host, raisePumpPriority = {}, onError = { errors.add(it) })
        bridge.start()
        try {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (errors.isEmpty() && System.nanoTime() < deadline) Thread.sleep(5)
            Thread.sleep(100)
            assertEquals(1, errors.size)
            assertTrue(errors.single() is IOException)
            assertEquals("a hung-up tunnel must not be polled again", 1, tun.polls.get())
            assertEquals(0, tun.reads.get())
        } finally {
            bridge.close()
        }
    }

    @Test fun aReaderStillBlockedAfterCloseIsReported() {
        val tun = BlockingTun(readable = true)
        val diagnostics = CopyOnWriteArrayList<String>()
        val bridge = Ipv6NcmBridge(QuietTransport(), tun, hostMac, host,
            raisePumpPriority = {}, onDiagnostic = { diagnostics.add(it) }, onError = {})
        bridge.start()
        try {
            assertTrue("reader never read", tun.reading.await(2, TimeUnit.SECONDS))
            bridge.close()
            assertTrue("diagnostics: $diagnostics", diagnostics.any { it.contains("tun reader still blocked after close") })
        } finally {
            tun.release.countDown()
        }
    }

    @Test fun pollResultsMapToReadiness() {
        assertEquals(TunReadiness.TIMEOUT, tunReadiness(0, POLLIN, HANGUP))
        assertEquals(TunReadiness.READABLE, tunReadiness(POLLIN, POLLIN, HANGUP))
        assertEquals(TunReadiness.READABLE, tunReadiness(POLLIN or POLLHUP, POLLIN, HANGUP))
        assertEquals(TunReadiness.CLOSED, tunReadiness(POLLHUP, POLLIN, HANGUP))
        assertEquals(TunReadiness.CLOSED, tunReadiness(POLLERR, POLLIN, HANGUP))
        assertEquals(TunReadiness.CLOSED, tunReadiness(POLLNVAL, POLLIN, HANGUP))
    }

    /** Never readable unless [readable]; its read() blocks until [release], ignoring interrupts, as on Android 7. */
    private class BlockingTun(private val readable: Boolean = false) : Ipv6Tun {
        val polled = CountDownLatch(1)
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        val reads = AtomicInteger()
        @Volatile var reader: Thread? = null
        override fun input(): InputStream = object : InputStream() {
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reader = Thread.currentThread()
                reads.incrementAndGet()
                reading.countDown()
                while (true) {
                    try {
                        if (release.await(10, TimeUnit.SECONDS)) return -1
                    } catch (_: InterruptedException) {
                    }
                }
            }
        }
        override fun output() = ByteArrayOutputStream()
        override fun awaitReadable(timeoutMillis: Int): TunReadiness {
            reader = Thread.currentThread()
            polled.countDown()
            if (readable) return TunReadiness.READABLE
            Thread.sleep(timeoutMillis.toLong())
            return TunReadiness.TIMEOUT
        }
        override fun close() {}
    }

    private class OnePacketTun(private val packet: ByteArray) : Ipv6Tun {
        @Volatile private var delivered = false
        override fun input(): InputStream = object : InputStream() {
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                check(!delivered) { "read without a readable tunnel" }
                delivered = true
                packet.copyInto(b, off)
                return packet.size
            }
        }
        override fun output() = ByteArrayOutputStream()
        override fun awaitReadable(timeoutMillis: Int): TunReadiness {
            if (!delivered) return TunReadiness.READABLE
            Thread.sleep(timeoutMillis.toLong())
            return TunReadiness.TIMEOUT
        }
        override fun close() {}
    }

    private class HungUpTun : Ipv6Tun {
        val polls = AtomicInteger()
        val reads = AtomicInteger()
        override fun input(): InputStream = object : InputStream() {
            override fun read(): Int { reads.incrementAndGet(); return -1 }
            override fun read(b: ByteArray, off: Int, len: Int): Int { reads.incrementAndGet(); return -1 }
        }
        override fun output() = ByteArrayOutputStream()
        override fun awaitReadable(timeoutMillis: Int): TunReadiness {
            polls.incrementAndGet()
            return TunReadiness.CLOSED
        }
        override fun close() {}
    }

    private class QuietTransport : Ipv6NcmTransport {
        val sent = CountDownLatch(1)
        @Volatile var frame: ByteArray? = null
        override fun recv(timeoutMillis: Long): ByteArray? { Thread.sleep(minOf(timeoutMillis, 50)); return null }
        override fun send(frame: ByteArray, timeoutMillis: Int): Boolean { this.frame = frame; sent.countDown(); return true }
        override fun trySendAdvertisement(frame: ByteArray, timeoutMillis: Int) = false
        override fun close() {}
    }

    /** A neighbor solicitation to a multicast address, so the bridge sends it without a learned peer MAC. */
    private fun solicitation(): ByteArray = ByteArray(64).also { packet ->
        packet[0] = 0x60; packet[5] = 24; packet[6] = 58; packet[7] = 255.toByte()
        host.copyInto(packet, 8)
        InetAddress.getByName("ff02::1:ff00:1234").address.copyInto(packet, 24)
        packet[40] = 135.toByte()
    }

    private companion object {
        // Linux values; production passes android.system.OsConstants.
        const val POLLIN = 0x1
        const val POLLERR = 0x8
        const val POLLHUP = 0x10
        const val POLLNVAL = 0x20
        const val HANGUP = POLLERR or POLLHUP or POLLNVAL
        const val ETHERNET_HEADER_BYTES = 14
    }
}
