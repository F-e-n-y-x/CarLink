package com.andrerinas.openheadunit.aap

// CarLink: tests for the port of open-headunit ae83901e (no mocking library here: a hand-written engine).

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLEngineResult.HandshakeStatus.*
import javax.net.ssl.SSLEngineResult.Status.OK
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSession

class TlsApplicationPumpTest {
    /** Each byte passes through as is, except 99 on the way in (the engine then owes the peer a record) and its answer 42. */
    private class FakeEngine : SSLEngine() {
        var status = NOT_HANDSHAKING
        var stuckWrap = false
        override fun getHandshakeStatus() = status
        override fun getSession(): SSLSession = java.lang.reflect.Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(SSLSession::class.java)) { _, _, _ -> 32 } as SSLSession
        override fun wrap(src: Array<ByteBuffer>, off: Int, len: Int, dst: ByteBuffer): SSLEngineResult {
            if (stuckWrap) return SSLEngineResult(OK, status, 0, 0)
            if (status == NEED_WRAP) { // a record of its own first: the message stays untouched
                dst.put(42)
                status = NOT_HANDSHAKING
                return SSLEngineResult(OK, status, 0, 1)
            }
            val s = src[off]
            return if (!s.hasRemaining()) SSLEngineResult(OK, status, 0, 0)
            else { dst.put(s.get()); SSLEngineResult(OK, status, 1, 1) }
        }
        override fun unwrap(src: ByteBuffer, dst: Array<ByteBuffer>, off: Int, len: Int): SSLEngineResult {
            val v = src.get()
            if (v == 99.toByte()) { status = NEED_WRAP; return SSLEngineResult(OK, status, 1, 0) }
            dst[off].put(v)
            return SSLEngineResult(OK, status, 1, 1)
        }
        override fun getDelegatedTask(): Runnable? = null
        override fun closeInbound() {}
        override fun isInboundDone() = false
        override fun closeOutbound() {}
        override fun isOutboundDone() = false
        override fun getSupportedCipherSuites() = emptyArray<String>()
        override fun getEnabledCipherSuites() = emptyArray<String>()
        override fun setEnabledCipherSuites(s: Array<String>?) {}
        override fun getSupportedProtocols() = emptyArray<String>()
        override fun getEnabledProtocols() = emptyArray<String>()
        override fun setEnabledProtocols(p: Array<String>?) {}
        override fun beginHandshake() {}
        override fun setUseClientMode(m: Boolean) {}
        override fun getUseClientMode() = true
        override fun setNeedClientAuth(n: Boolean) {}
        override fun getNeedClientAuth() = false
        override fun setWantClientAuth(w: Boolean) {}
        override fun getWantClientAuth() = false
        override fun setEnableSessionCreation(f: Boolean) {}
        override fun getEnableSessionCreation() = true
    }

    @Test fun `a write keeps its message when the engine first has a record of its own`() {
        val engine = FakeEngine().apply { status = NEED_WRAP }
        assertArrayEquals(byteArrayOf(42, 10, 20), TlsApplicationPump(engine).wrap(ByteBuffer.wrap(byteArrayOf(10, 20))))
    }

    @Test fun `an incoming control record is answered before the next application record`() {
        val engine = FakeEngine()
        val out = ByteBuffer.allocate(4)
        val controls = mutableListOf<ByteArray>()
        TlsApplicationPump(engine).unwrap(ByteBuffer.wrap(byteArrayOf(99, 7, 8)), out) { controls.add(it) }
        assertEquals(1, controls.size)
        assertArrayEquals(byteArrayOf(42), controls.single())
        assertEquals(2, out.position())
        assertArrayEquals(byteArrayOf(7, 8, 0, 0), out.array())
    }

    @Test(expected = SSLException::class) fun `a wrap that makes no progress fails instead of dropping the message`() {
        TlsApplicationPump(FakeEngine().apply { stuckWrap = true }).wrap(ByteBuffer.wrap(byteArrayOf(1)))
    }

    @Test(expected = SSLException::class) fun `an application write that needs peer input fails`() {
        TlsApplicationPump(FakeEngine().apply { status = NEED_UNWRAP }).wrap(ByteBuffer.wrap(byteArrayOf(1)))
    }

    @Test fun `the writer sends control records in order before the message and stops after a failed write`() {
        val sent = mutableListOf<Int>()
        var fail = false
        var queued = mutableListOf(byteArrayOf(20))
        val ssl = object : AapSsl {
            override fun decrypt(start: Int, length: Int, buffer: ByteArray): ByteArrayWithLimit? = null
            override fun encrypt(offset: Int, length: Int, buffer: ByteArray) = ByteArrayWithLimit(buffer.copyOf(), buffer.size)
            override fun postHandshakeReset() {}
            override fun performHandshake(connection: com.andrerinas.openheadunit.connection.AccessoryConnection) = true
            override fun release() {}
            override fun drainControlRecords(): List<ByteArray> = queued.also { queued = mutableListOf() }
        }
        val writer = AapTlsWriter(ssl) { data, length -> sent.add(data[4].toInt()); if (fail) -1 else length }
        assertTrue(writer.send(byteArrayOf(1, 11, 0, 1, 10), 5))
        assertEquals(listOf(20, 10), sent) // the control record first
        fail = true
        assertFalse(writer.send(byteArrayOf(1, 11, 0, 1, 30), 5))
        fail = false
        assertFalse(writer.send(byteArrayOf(1, 11, 0, 1, 40), 5)) // latched: nothing follows a gap
        assertEquals(listOf(20, 10, 30), sent)
    }
}
