package com.shilapi.xcertplay.mfi

import com.shilapi.xcertplay.transport.Iap2ControlClientTestHarness
import com.shilapi.xcertplay.transport.I2cTransportException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** CarLink: the board's MFi chip needs about 1.5 s for its certificate, up to three times per connection. */
class CachedCertificateAuthenticatorTest {
    private class Chip(private val certificate: ByteArray, private val onRead: () -> Unit = {}) : MfiAuthenticator {
        val reads = AtomicInteger()
        override fun protocolMajor(): Int = 2
        override fun readCertificate(maximumOutputLength: Int): ByteArray {
            reads.incrementAndGet()
            onRead()
            return certificate.copyOf()
        }
        override fun signChallenge(challenge: ByteArray): ByteArray = challenge.reversedArray()
    }

    private val certificate = ByteArray(908) { it.toByte() }

    @Before fun nothingIsKept() = CachedCertificateAuthenticator.forgetAll()

    @Test fun oneConnectionReadsTheChipOnce() {
        val chip = Chip(certificate)
        val mfi = CachedCertificateAuthenticator(chip, "/dev/i2c-0")
        repeat(3) { assertArrayEquals(certificate, mfi.readCertificate()) }
        assertEquals(1, chip.reads.get())
    }

    @Test fun theNextConnectionReusesIt() {
        CachedCertificateAuthenticator(Chip(certificate), "/dev/i2c-0").readCertificate()
        val next = Chip(certificate)
        assertArrayEquals(certificate, CachedCertificateAuthenticator(next, "/dev/i2c-0").readCertificate())
        assertEquals(0, next.reads.get())
    }

    @Test fun anotherChipIsReadItself() {
        CachedCertificateAuthenticator(Chip(certificate), "/dev/i2c-0").readCertificate()
        val other = Chip(byteArrayOf(7, 7))
        assertArrayEquals(byteArrayOf(7, 7), CachedCertificateAuthenticator(other, "/dev/i2c-3").readCertificate())
    }

    @Test fun aCertificateTheIphoneRejectedIsReadAgain() {
        val chip = Chip(certificate)
        val mfi = CachedCertificateAuthenticator(chip, "/dev/i2c-0")
        assertThrows(Iap2MfiAuthenticationException::class.java) {
            Iap2MfiAuthenticationClient(mfi).run(Iap2ControlClientTestHarness.sessionOf(0xaa00, 0xaa04))
        }
        mfi.readCertificate()
        assertEquals(2, chip.reads.get())
    }

    /** It may have left because of the certificate, so the next attempt reads it again as well. */
    @Test fun anIphoneThatLeavesDuringTheCheckCostsTheKeptCopy() {
        val chip = Chip(certificate)
        val mfi = CachedCertificateAuthenticator(chip, "/dev/i2c-0")
        assertThrows(Iap2MfiAuthenticationException::class.java) {
            Iap2MfiAuthenticationClient(mfi).run(Iap2ControlClientTestHarness.sessionOf(0xaa00), timeoutMillis = 50)
        }
        mfi.readCertificate()
        assertEquals(2, chip.reads.get())
    }

    @Test fun anAcceptedCertificateIsKept() {
        val chip = Chip(certificate)
        val mfi = CachedCertificateAuthenticator(chip, "/dev/i2c-0")
        Iap2MfiAuthenticationClient(mfi).run(Iap2ControlClientTestHarness.sessionOf(0xaa00, 0xaa05))
        mfi.readCertificate()
        assertEquals(1, chip.reads.get())
    }

    @Test fun aFailedReadIsNotKept() {
        var broken = true
        val chip = Chip(certificate) { if (broken) throw I2cTransportException.Nack("asleep") }
        val mfi = CachedCertificateAuthenticator(chip, "/dev/i2c-0")
        assertThrows(I2cTransportException::class.java) { mfi.readCertificate() }
        broken = false
        assertArrayEquals(certificate, mfi.readCertificate())
    }

    @Test fun aCallerCannotChangeTheKeptCertificate() {
        val mfi = CachedCertificateAuthenticator(Chip(certificate), "/dev/i2c-0")
        mfi.readCertificate().fill(0)
        assertArrayEquals(certificate, mfi.readCertificate())
    }

    @Test fun aKeptCertificateStillRespectsTheCallersLimit() {
        val mfi = CachedCertificateAuthenticator(Chip(certificate), "/dev/i2c-0")
        mfi.readCertificate()
        assertThrows(MfiInvalidDataException::class.java) { mfi.readCertificate(907) }
    }

    @Test fun aRequestDuringTheEarlyReadWaitsForItInsteadOfReadingTwice() {
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val chip = Chip(certificate) { started.countDown(); finish.await(5, TimeUnit.SECONDS) }
        val mfi = CachedCertificateAuthenticator(chip, "/dev/i2c-0")
        val early = mfi.readEarly {}
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val answer = arrayOfNulls<ByteArray>(1)
        val request = Thread { answer[0] = mfi.readCertificate() }.apply { start() }
        finish.countDown()
        early.join(5_000)
        request.join(5_000)
        assertArrayEquals(certificate, answer[0])
        assertEquals(1, chip.reads.get())
    }

    @Test fun anEarlyReadThatFailsOnlyLogs() {
        val log = mutableListOf<String>()
        val chip = Chip(certificate) { throw I2cTransportException.Nack("asleep") }
        CachedCertificateAuthenticator(chip, "/dev/i2c-0").readEarly(log::add).join(5_000)
        assertTrue(log.single().contains("asleep"))
    }

    @Test fun signaturesAlwaysComeFromTheChip() {
        val mfi = CachedCertificateAuthenticator(Chip(certificate), "/dev/i2c-0")
        assertArrayEquals(byteArrayOf(3, 2, 1), mfi.signChallenge(byteArrayOf(1, 2, 3)))
        assertEquals(2, mfi.protocolMajor())
    }
}
