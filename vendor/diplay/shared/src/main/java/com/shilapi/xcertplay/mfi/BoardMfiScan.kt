package com.shilapi.xcertplay.mfi

import com.shilapi.xcertplay.transport.I2cTransport
import com.shilapi.xcertplay.transport.I2cTransportException

/**
 * CarLink (#39): finds Apple's chip on a board's own I2C bus, for the search and for each connection alike.
 *
 * [MfiDeviceScanner] takes the first address that answers at all. A board's bus has other devices too, so each address
 * is asked on its own here, and what answers must speak Apple's protocol and have a certificate of a possible length.
 */
object BoardMfiScan {
    /** The chip, or null when none answered within [timeoutMillis]. Blocking; a sleeping chip may miss the first tries. */
    fun find(transport: I2cTransport, timeoutMillis: Long): MfiAuthenticationClient? {
        val deadline = System.nanoTime() + timeoutMillis * NANOS_PER_MILLISECOND
        do {
            for (address in MfiDeviceScanner.DEFAULT_CANDIDATE_ADDRESSES) {
                // A running session may be using the chip: its register reads must not be cut in two.
                val answer = synchronized(MfiAuthenticationClient.COPROCESSOR_LOCK) {
                    MfiDeviceScanner(transport, listOf(address), ADDRESS_MILLIS).scan()
                }
                if (answer.interrupted) return null
                if (answer.chip == null) continue
                MfiAuthenticationClient(transport, address).takeIf(::isApples)?.let { return it }
            }
        } while (System.nanoTime() < deadline)
        return null
    }

    private fun isApples(client: MfiAuthenticationClient): Boolean = try {
        client.protocolMajor() in PROTOCOLS &&
            client.certificateLength() in CERTIFICATE_BYTES
    } catch (_: I2cTransportException) {
        false
    }

    private val PROTOCOLS = 2..3

    /** As CarPlayController's hasAccessoryCertificate. */
    private val CERTIFICATE_BYTES = 1..1280
    private const val ADDRESS_MILLIS = 60L
    private const val NANOS_PER_MILLISECOND = 1_000_000L
}
