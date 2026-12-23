package com.shilapi.xcertplay.mfi

import kotlin.concurrent.thread

/**
 * CarLink: keeps the certificate of an MFi chip soldered to the board. It never changes, but the Tbox Ambient's I2C
 * bus needs 1.4 to 2 s for its 908 bytes and one connection asks three times: iAP2's authentication, AirPlay's
 * `/auth-setup` and the iAP2 inside AirPlay's tunnel. Signatures still come from the chip every time.
 *
 * An attempt that fails drops the kept copy, so a misread certificate is never sent twice.
 */
class CachedCertificateAuthenticator(
    private val chip: MfiAuthenticator,
    /** Which chip it is, such as its bus: each has its own certificate. */
    private val chipName: String,
) : MfiAuthenticator by chip {
    override fun readCertificate(maximumOutputLength: Int): ByteArray {
        val certificate = synchronized(LOCK) {
            kept[chipName] ?: chip.readCertificate(maximumOutputLength).copyOf().also { kept = kept + (chipName to it) }
        }
        if (certificate.size > maximumOutputLength) {
            throw MfiInvalidDataException("Certificate length ${certificate.size} is outside 1..$maximumOutputLength")
        }
        return certificate.copyOf()
    }

    override fun authenticationFailed() = synchronized(LOCK) { kept = kept - chipName }

    /** Reads it in the background while Bluetooth still connects. A failure is only logged: the real request reads again. */
    fun readEarly(log: (String) -> Unit): Thread = thread(name = "mfi-certificate", isDaemon = true) {
        try {
            readCertificate(MfiAuthenticationClient.DEFAULT_MAXIMUM_CERTIFICATE_OUTPUT_LENGTH)
        } catch (error: Exception) {
            log("mfi early certificate read failed: ${error.javaClass.simpleName}: ${error.message}")
        }
    }

    companion object {
        private val LOCK = Any()
        private var kept = emptyMap<String, ByteArray>()

        internal fun forgetAll() = synchronized(LOCK) { kept = emptyMap() }
    }
}
