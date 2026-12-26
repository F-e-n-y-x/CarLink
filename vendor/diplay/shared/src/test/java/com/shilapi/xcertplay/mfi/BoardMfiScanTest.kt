package com.shilapi.xcertplay.mfi

import com.shilapi.xcertplay.transport.I2cTransport
import com.shilapi.xcertplay.transport.I2cTransportException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** CarLink (#39): which device on an I2C bus is Apple's chip. */
class BoardMfiScanTest {
    /** Registers per address; an address without any answers with a NACK, as an empty one does. */
    private class Bus(private val devices: Map<Int, Map<Int, ByteArray>>, private var nacks: Int = 0) : I2cTransport {
        private var selected = 0
        override fun transaction(address7Bit: Int, writeData: ByteArray, readLength: Int): ByteArray {
            val registers = devices[address7Bit] ?: throw I2cTransportException.Nack("empty")
            if (nacks-- > 0) throw I2cTransportException.Nack("asleep")
            if (writeData.isNotEmpty()) selected = writeData[0].toInt() and 0xff
            return (registers[selected] ?: ByteArray(readLength)).copyOf(readLength)
        }
    }

    private fun device(version: Int, protocol: Int, certificate: Int) = mapOf(
        0x00 to byteArrayOf(version.toByte()),
        0x02 to byteArrayOf(protocol.toByte()),
        0x30 to byteArrayOf((certificate shr 8).toByte(), certificate.toByte()),
    )

    private val chip = device(version = 0x05, protocol = 2, certificate = 908)
    private fun find(vararg devices: Pair<Int, Map<Int, ByteArray>>) = BoardMfiScan.find(Bus(mapOf(*devices)), 200)?.address7Bit

    @Test fun theChipIsFoundAtEitherAddress() {
        assertEquals(0x10, find(0x10 to chip))
        assertEquals(0x11, find(0x11 to chip))
        assertEquals(0x11, find(0x11 to device(version = 0x07, protocol = 3, certificate = 607)))
    }

    /** The engine's own scan stops at the first address that answers at all. */
    @Test fun anotherDeviceAtTheFirstAddressDoesNotHideTheChip() {
        assertEquals(0x11, find(0x10 to device(version = 0x33, protocol = 0x41, certificate = 0), 0x11 to chip))
    }

    @Test fun aDeviceThatOnlyLooksLikeTheChipIsNotTaken() {
        assertNull("protocol", find(0x10 to device(version = 0x05, protocol = 9, certificate = 908)))
        assertNull("no certificate", find(0x10 to device(version = 0x05, protocol = 2, certificate = 0)))
        assertNull("impossible certificate", find(0x10 to device(version = 0x05, protocol = 2, certificate = 0xffff)))
    }

    @Test fun aSleepingChipIsAskedAgain() {
        assertEquals(0x10, BoardMfiScan.find(Bus(mapOf(0x10 to chip), nacks = 3), 1_000)?.address7Bit)
    }

    @Test fun anEmptyBusEndsInTime() {
        val started = System.nanoTime()
        assertNull(find())
        assertTrue((System.nanoTime() - started) / 1_000_000 < 2_000)
    }
}
