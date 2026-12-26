package com.shilapi.xcertplay.transport

import java.io.IOException
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

// CarLink: upstream PR #1478
class Iap2LinkChannelCloseTest {
    @Test fun closeFailureDoesNotCreateASuppressedExceptionCycle() {
        val transport = object : BlockingDuplexByteStream {
            override fun send(data: ByteArray) = Unit
            override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray =
                throw IOException("RFCOMM read failure")
            override fun close() {
                throw IOException("RFCOMM socket close failed")
            }
        }
        val link = Iap2LinkChannel.openWireless(transport)
        runCatching { link.awaitReady(2_000L) }
        val closeFailure = assertThrows(IOException::class.java) { link.close() }
        assertAcyclic(closeFailure)
    }

    // CarLink: the order that made the cycle every time: the worker's own failure lands while close() is closing.
    @Test fun aWorkerFailureDuringAFailingCloseKeepsBothErrorsWithoutACycle() {
        val closing = CountDownLatch(1)
        lateinit var worker: Thread
        val transport = object : BlockingDuplexByteStream {
            override fun send(data: ByteArray) = Unit
            override fun recv(maxBytes: Int, timeoutMillis: Long): ByteArray {
                worker = Thread.currentThread()
                // The expected end of this test's worker; keep it out of the output.
                worker.setUncaughtExceptionHandler { _, _ -> }
                reading.countDown()
                closing.await()
                throw AssertionError("worker failure")
            }
            val reading = CountDownLatch(1)
            override fun close() {
                closing.countDown()
                worker.join(5_000)
                throw IOException("close failure")
            }
        }
        val link = Iap2LinkChannel.openWireless(transport)
        transport.reading.await()
        val failure = assertThrows(Throwable::class.java) { link.close() }
        assertAcyclic(failure)
        assertEquals("worker failure", failure.message)
        assertEquals(listOf("close failure"), failure.suppressed.map { it.message })
    }

    private fun assertAcyclic(error: Throwable, path: Set<Throwable> = emptySet()) {
        assertTrue("Cycle detected in failure chain at $error", error !in path)
        error.cause?.let { assertAcyclic(it, path + error) }
        error.suppressed.forEach { assertAcyclic(it, path + error) }
    }
}
