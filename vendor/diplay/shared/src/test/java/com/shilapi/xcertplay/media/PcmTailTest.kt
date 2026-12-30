package com.shilapi.xcertplay.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CarLink: #97 the written music a pause keeps. */
class PcmTailTest {
    private fun bytes(range: IntRange) = ByteArray(range.count()) { (range.first + it).toByte() }

    @Test fun theNewestBytesAreKeptAcrossTheWrap() {
        val tail = PcmTail(8)
        tail.append(bytes(0..5), 0, 6)
        tail.append(bytes(6..11), 0, 6)
        assertEquals(8, tail.size)
        assertArrayEquals(bytes(4..11), tail.last(8))
        assertArrayEquals(bytes(9..11), tail.last(3))
        assertArrayEquals("no more than it holds", bytes(4..11), tail.last(100))
    }

    @Test fun aWriteLongerThanTheTailKeepsItsEnd() {
        val tail = PcmTail(4)
        tail.append(bytes(0..9), 0, 10)
        assertArrayEquals(bytes(6..9), tail.last(4))
    }

    @Test fun theNewestBytesCanBeTakenBack() {
        val tail = PcmTail(8)
        tail.append(bytes(0..9), 0, 10)
        tail.dropLast(3)
        assertArrayEquals(bytes(2..6), tail.last(8))
        tail.append(bytes(20..21), 0, 2)
        assertArrayEquals(bytes(5..6) + bytes(20..21), tail.last(4))
        tail.clear()
        assertEquals(0, tail.last(8).size)
    }

    @Test fun digitalSilenceIsNotAudible() {
        assertFalse(PcmTail.audible(ByteArray(64), 0, 64))
        val quiet = ByteArray(64).also { it[10] = 8; it[20] = (-8).toByte(); it[21] = (-1).toByte() }
        assertFalse(PcmTail.audible(quiet, 0, 64))
        val sound = ByteArray(64).also { it[30] = 9 }
        assertTrue(PcmTail.audible(sound, 0, 64))
        assertFalse("only the given part", PcmTail.audible(sound, 32, 32))
    }
}
