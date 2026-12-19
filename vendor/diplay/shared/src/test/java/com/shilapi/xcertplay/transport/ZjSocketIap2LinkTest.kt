// CarLink: new file (see docs/VENDOR_CHANGES.md).
package com.shilapi.xcertplay.transport

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ZjSocketIap2LinkTest {
    private val marker = Iap2LinkEngine.IAP2_MARKER
    private val daemonSays = PipedOutputStream()
    private val sent = ByteArrayOutputStream()
    private val link = ZjSocketIap2Link(PipedInputStream(daemonSays, 65_536), sent, moduleMac = "008761B0131A")

    private fun sentBytes() = synchronized(sent) { sent.toByteArray() }

    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what()) {
            check(System.currentTimeMillis() < until) { "timed out; sent ${sentBytes().size} bytes" }
            Thread.sleep(10)
        }
    }

    @Test fun waitsForTheIphoneThenHandsTheEngineACleanStream() {
        link.start()
        val pool = Executors.newSingleThreadExecutor()
        val up = pool.submit<Boolean> { link.awaitPhone(10_000) }
        // The link asks with the detect marker; nothing answers yet, so it asks again a second later.
        waitFor { sentBytes().size >= 2 * marker.size }
        assertArrayEquals(marker + marker, sentBytes().copyOf(2 * marker.size))

        // The iPhone's channel comes up and it answers the marker.
        daemonSays.write(marker); daemonSays.flush()
        assertTrue(up.get(5, TimeUnit.SECONDS))
        pool.shutdown()
        assertEquals("00:87:61:B0:13:1A", link.moduleMacWithColons())
        assertNull(link.phoneName)

        // The reply was consumed: the engine reads only what comes next, as raw bytes.
        daemonSays.write(byteArrayOf(0xFF.toByte(), 0x5A, 0x00, 0x1A)); daemonSays.flush()
        val got = ByteArray(4)
        assertEquals(4, link.access.inputStream()!!.read(got))
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0x5A, 0x00, 0x1A), got)

        // The engine's bytes go out unframed.
        val before = sentBytes().size
        link.access.outputStream()!!.write(byteArrayOf(1, 2, 3))
        assertArrayEquals(byteArrayOf(1, 2, 3), sentBytes().copyOfRange(before, before + 3))

        // The daemon drops us: the stream ends.
        daemonSays.close()
        assertEquals(-1, link.access.inputStream()!!.read(got))
    }

    @Test fun keepsBytesThatFollowTheMarkerReply() {
        link.start()
        val pool = Executors.newSingleThreadExecutor()
        val up = pool.submit<Boolean> { link.awaitPhone(10_000) }
        daemonSays.write(marker + byteArrayOf(0xFF.toByte(), 0x5A, 0x07)); daemonSays.flush()
        assertTrue(up.get(5, TimeUnit.SECONDS))
        pool.shutdown()
        val got = ByteArray(8)
        assertEquals(3, link.access.inputStream()!!.read(got))
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0x5A, 0x07), got.copyOf(3))
    }

    @Test fun refusesAnotherPhonesAndroidAutoChannel() {
        link.start()
        val pool = Executors.newSingleThreadExecutor()
        val up = pool.submit<Boolean> { link.awaitPhone(10_000) }
        // Android Auto's Wi-Fi handshake: a 2-byte length, then the message type.
        daemonSays.write(byteArrayOf(0x00, 0x06, 0x00, 0x01)); daemonSays.flush()
        try {
            up.get(5, TimeUnit.SECONDS)
            fail("an Android Auto channel was taken for the iPhone")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is IOException)
            assertTrue(e.cause!!.message!!, "not CarPlay" in e.cause!!.message!!)
        }
        pool.shutdown()
    }

    @Test fun reportsATimeoutAndAClosedSocket() {
        link.start()
        assertFalse(link.awaitPhone(300))
        daemonSays.close()
        try {
            link.awaitPhone(5_000)
            fail("a closed socket was waited on")
        } catch (_: IOException) {
        }
    }

    @Test fun closeStillFreesTheSocketOnceAfterTheDaemonDroppedIt() {
        val freed = AtomicInteger()
        val saysThenDrops = PipedOutputStream()
        val dropped = ZjSocketIap2Link(PipedInputStream(saysThenDrops), sent, onClose = { freed.incrementAndGet() })
        dropped.start()
        saysThenDrops.close()
        try {
            dropped.awaitPhone(5_000)
            fail("a closed socket was waited on")
        } catch (_: IOException) {
        }
        assertEquals(0, freed.get())
        dropped.close()
        dropped.access.close()
        assertEquals(1, freed.get())
    }

    @Test fun classifiesFirstBytesAndStripsMarkers() {
        assertEquals(ZjSocketIap2Link.FirstBytes.TOO_SHORT, ZjSocketIap2Link.classify(byteArrayOf()))
        assertEquals(ZjSocketIap2Link.FirstBytes.TOO_SHORT, ZjSocketIap2Link.classify(byteArrayOf(0xFF.toByte())))
        assertEquals(ZjSocketIap2Link.FirstBytes.IAP2, ZjSocketIap2Link.classify(marker))
        assertEquals(ZjSocketIap2Link.FirstBytes.IAP2, ZjSocketIap2Link.classify(byteArrayOf(0xFF.toByte(), 0x5A)))
        assertEquals(ZjSocketIap2Link.FirstBytes.NOT_IAP2, ZjSocketIap2Link.classify(byteArrayOf(0x00, 0x06)))
        assertEquals(ZjSocketIap2Link.FirstBytes.NOT_IAP2, ZjSocketIap2Link.classify(byteArrayOf(0xFF.toByte(), 0x00)))

        assertArrayEquals(byteArrayOf(), ZjSocketIap2Link.withoutLeadingMarkers(marker + marker))
        assertArrayEquals(byteArrayOf(), ZjSocketIap2Link.withoutLeadingMarkers(marker + marker.copyOf(3)))
        assertArrayEquals(byteArrayOf(0xFF.toByte(), 0x5A), ZjSocketIap2Link.withoutLeadingMarkers(marker + byteArrayOf(0xFF.toByte(), 0x5A)))

        assertEquals("008761B0131A", ZjSocketIap2Link.parseModuleMac(" 008761b0131a "))
        assertEquals("008761B0131A", ZjSocketIap2Link.parseModuleMac("00:87:61:B0:13:1A"))
        assertNull(ZjSocketIap2Link.parseModuleMac(""))
        assertNull(ZjSocketIap2Link.parseModuleMac("not a mac"))
        assertNull(ZjSocketIap2Link.parseModuleMac(null))
    }
}
