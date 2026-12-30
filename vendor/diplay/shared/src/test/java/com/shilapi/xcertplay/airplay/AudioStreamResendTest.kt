package com.shilapi.xcertplay.airplay

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** CarLink: #97 [AudioStream] over real sockets against a phone that sends lost packets again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AudioStreamResendTest {
    private val key = ByteArray(32) { (it + 1).toByte() }
    private val here = InetAddress.getLoopbackAddress()
    private val played = CopyOnWriteArrayList<Int>()
    private val log = CopyOnWriteArrayList<String>()
    private val listener = object : AudioStream.Listener {
        override fun onRtp(rtp: ByteArray, sample: Int) { played += AudioResendTracker.sequenceOf(rtp) }
    }

    private fun wire(sequence: Int): ByteArray {
        val header = ByteArray(12).also {
            it[0] = 0x80.toByte(); it[1] = 0x60; it[3] = sequence.toByte(); it[7] = sequence.toByte()
        }
        val nonce = ByteArray(12).also { it[4] = sequence.toByte() }
        return header + AirPlayCrypto.chachaSeal(key, nonce, ByteArray(20), header.copyOfRange(4, 12)) + nonce.copyOfRange(4, 12)
    }

    private fun reply(sequence: Int): ByteArray =
        byteArrayOf(0x80.toByte(), 0xD6.toByte(), 0, sequence.toByte()) + wire(sequence).also { it[0] = 0; it[1] = 0 }

    private fun DatagramSocket.sendTo(port: Int, bytes: ByteArray) = send(DatagramPacket(bytes, bytes.size, here, port))

    private fun waitFor(what: String, condition: () -> Boolean) {
        val until = System.nanoTime() + 5_000_000_000L
        while (!condition()) {
            assertTrue("$what: played=$played log=$log", System.nanoTime() < until)
            Thread.sleep(5)
        }
    }

    @Test fun aPacketTheIphoneSendsAgainIsPlayedAndTheTotalsAreLoggedAtTheEnd() {
        DatagramSocket(0, here).use { phone ->
            phone.soTimeout = 5_000
            val stream = AudioStream(key, 102, { log += it }, resendPort = phone.localPort)
            val (data, control) = stream.listen(listener, here)
            stream.use {
                phone.sendTo(data, wire(1))
                phone.sendTo(data, wire(4))
                val request = DatagramPacket(ByteArray(64), 64).also(phone::receive)
                assertArrayEquals(AudioResendTracker.request(2, 2), request.data.copyOf(request.length))
                assertEquals("asked from the stream's control port", control, request.port)
                waitFor("the packets around the hole") { played.size == 2 }
                assertTrue(stream.resends!!.awaits(1, 4))
                phone.sendTo(control, reply(2))
                phone.sendTo(control, reply(3))
                var next = 5
                waitFor("the packets sent again") {
                    if (next < 100) phone.sendTo(data, wire(next++)) // music goes on
                    played.containsAll(listOf(2, 3))
                }
                waitFor("the end of the wait") { !stream.resends!!.awaits(1, 4) }
            }
            waitFor("the totals") { log.any { "ended lost=2 asked=2 recovered=2" in it } }
        }
        assertEquals("each packet once", played.size, played.toSet().size)
    }

    @Test fun aPacketSentAgainIsPlayedAtOnceEvenWhileNoMusicArrives() {
        DatagramSocket(0, here).use { phone ->
            phone.soTimeout = 5_000
            val stream = AudioStream(key, 102, { log += it }, resendPort = phone.localPort)
            val (data, control) = stream.listen(listener, here)
            stream.use {
                phone.sendTo(data, wire(1))
                phone.sendTo(data, wire(4))
                phone.receive(DatagramPacket(ByteArray(64), 64))
                waitFor("the packets around the hole") { played.size == 2 }
                val sent = System.nanoTime()
                phone.sendTo(control, reply(2))
                phone.sendTo(control, reply(3))
                // The iPhone sends music in bursts 0.4 s apart: the answer must not wait for the next one.
                waitFor("the packets sent again, with no music after them") { played.containsAll(listOf(2, 3)) }
                val millis = (System.nanoTime() - sent) / 1_000_000
                // Without the wake-up it is never played; within the hole wait, or waiting gains nothing (#181 review).
                assertTrue("played after $millis ms", millis < com.shilapi.xcertplay.media.RtpReorderQueue.RESEND_HOLE_WAIT_MILLIS)
            }
        }
    }

    @Test fun withoutAControlPortNothingIsAskedOrWaitedFor() {
        DatagramSocket(0, here).use { phone ->
            AudioStream(key, 102, { log += it }).use { stream ->
                val (data, _) = stream.listen(listener, here)
                listOf(1, 4).forEach { phone.sendTo(data, wire(it)) }
                waitFor("the packets") { played.size == 2 }
                assertEquals(null, stream.resends)
            }
        }
        assertFalse(log.any { "resend" in it })
    }
}
