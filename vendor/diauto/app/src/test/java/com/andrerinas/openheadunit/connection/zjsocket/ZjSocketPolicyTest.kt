// CarLink: ported from open-headunit 754e6c01/390b6931 (PR #1168), zjsocket/ZjSocketPolicyTest.kt;
// the cases for the parts left out (connect cache, probe walk, ZBT-window hooks) are dropped and a
// served attempt's gap is the base delay (no JoinRefusalPolicy here).
package com.andrerinas.openheadunit.connection.zjsocket

import com.andrerinas.openheadunit.connection.zjsocket.ZjSocketPolicy.Action
import com.andrerinas.openheadunit.connection.zjsocket.ZjSocketPolicy.Outcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZjSocketPolicyTest {

    @Test
    fun `only a connect counts as connecting`() {
        assertTrue(ZjSocketPolicy.connects(Outcome.CONNECTS))
        for (outcome in listOf(Outcome.REFUSED, Outcome.DENIED, Outcome.TIMED_OUT, Outcome.MISSING))
            assertFalse(outcome.name, ZjSocketPolicy.connects(outcome))
    }

    @Test
    fun `a permission failure is denied and any other failure is refused`() {
        assertEquals(Outcome.DENIED, ZjSocketPolicy.failureOutcome("Permission denied"))
        assertEquals(Outcome.DENIED, ZjSocketPolicy.failureOutcome("connect failed: EACCES (Permission denied)"))
        assertEquals(Outcome.REFUSED, ZjSocketPolicy.failureOutcome("Connection refused"))
        assertEquals(Outcome.REFUSED, ZjSocketPolicy.failureOutcome(null))
    }

    private fun decide(
        running: Boolean = true,
        sessionUp: Boolean = false,
        handshakeInFlight: Boolean = false,
        settling: Boolean = false,
        mayServe: Boolean = true
    ) = ZjSocketPolicy.decide(running, sessionUp, handshakeInFlight, settling, mayServe)

    @Test
    fun `a running carrier with nothing in the way dials`() {
        assertEquals(Action.DIAL, decide())
    }

    @Test
    fun `each single obstacle makes the carrier wait`() {
        assertEquals(Action.WAIT, decide(sessionUp = true))
        assertEquals(Action.WAIT, decide(handshakeInFlight = true))
        assertEquals(Action.WAIT, decide(settling = true))
        assertEquals(Action.WAIT, decide(mayServe = false))
    }

    @Test
    fun `only a carrier that is no longer running stops`() {
        assertEquals(Action.STOP, decide(running = false))
        assertEquals(Action.STOP, decide(running = false, sessionUp = true, handshakeInFlight = true))
    }

    @Test
    fun `a live session waits and never stops the carrier`() {
        for (settling in listOf(false, true))
            for (inFlight in listOf(false, true))
                for (mayServe in listOf(false, true))
                    assertEquals(Action.WAIT, decide(sessionUp = true, handshakeInFlight = inFlight, settling = settling, mayServe = mayServe))
    }

    @Test
    fun `after a served attempt the next dial waits the base delay`() {
        assertEquals(ZjSocketPolicy.BASE_RETRY_MS, ZjSocketPolicy.retryDelayMs(afterServed = true, count = 0))
        assertEquals(ZjSocketPolicy.BASE_RETRY_MS, ZjSocketPolicy.retryDelayMs(afterServed = true, count = 5))
    }

    @Test
    fun `refused connects double from the base and stop at the cap`() {
        val base = ZjSocketPolicy.BASE_RETRY_MS
        assertEquals(base, ZjSocketPolicy.retryDelayMs(afterServed = false, count = 1))
        assertEquals(base * 2, ZjSocketPolicy.retryDelayMs(afterServed = false, count = 2))
        assertEquals(base * 4, ZjSocketPolicy.retryDelayMs(afterServed = false, count = 3))
        assertEquals(base * 8, ZjSocketPolicy.retryDelayMs(afterServed = false, count = 4))
        assertEquals(ZjSocketPolicy.CONNECT_BACKOFF_CAP_MS, ZjSocketPolicy.retryDelayMs(afterServed = false, count = 5))
        assertEquals(ZjSocketPolicy.CONNECT_BACKOFF_CAP_MS, ZjSocketPolicy.retryDelayMs(afterServed = false, count = 500))
    }

    @Test
    fun `a handshake cancelled by the session-end rearm leaves the carrier running`() {
        assertFalse(ZjSocketPolicy.cancellationEndsCarrier(stopped = false, carrierActive = true))
    }

    @Test
    fun `a cancellation ends the carrier when the carrier was stopped or cancelled`() {
        assertTrue(ZjSocketPolicy.cancellationEndsCarrier(stopped = true, carrierActive = true))
        assertTrue(ZjSocketPolicy.cancellationEndsCarrier(stopped = false, carrierActive = false))
        assertTrue(ZjSocketPolicy.cancellationEndsCarrier(stopped = true, carrierActive = false))
    }

    // CarLink (#154): a repeat of the opener that fails with a broken pipe ends the attempt, and the
    // carrier redials at once instead of waiting out the phone's 15 s.
    @Test
    fun `a broken pipe ends the attempt and anything else does not`() {
        assertTrue(ZjSocketPolicy.writeEndsAttempt("Broken pipe"))
        assertTrue(ZjSocketPolicy.writeEndsAttempt("write failed: EPIPE (Broken pipe)"))
        assertFalse(ZjSocketPolicy.writeEndsAttempt("Try again"))
        assertFalse(ZjSocketPolicy.writeEndsAttempt(null))
    }

    @Test
    fun `a link that carried data and then broke is redialled at once, once per streak`() {
        val fast = ZjSocketPolicy.REDIAL_AFTER_BROKEN_PIPE_MS
        assertTrue(fast < 500)
        assertEquals(fast, ZjSocketPolicy.servedRetryDelayMs(pipeBroke = true, wroteBeforeBreak = true, previousBroke = false))
        // A second break in a row waits the base gap.
        assertEquals(ZjSocketPolicy.BASE_RETRY_MS, ZjSocketPolicy.servedRetryDelayMs(pipeBroke = true, wroteBeforeBreak = true, previousBroke = true))
        // Nothing ever went through: the daemon accepts and closes; no fast redial.
        assertEquals(ZjSocketPolicy.BASE_RETRY_MS, ZjSocketPolicy.servedRetryDelayMs(pipeBroke = true, wroteBeforeBreak = false, previousBroke = false))
        assertEquals(ZjSocketPolicy.BASE_RETRY_MS, ZjSocketPolicy.servedRetryDelayMs(pipeBroke = false, wroteBeforeBreak = true, previousBroke = false))
    }

    @Test
    fun `a daemon that accepts and then closes is not redialled in a tight loop`() {
        // Every link breaks on its first write, or after one write: gaps over a minute of dials.
        for (wrote in listOf(false, true)) {
            var previousBroke = false
            var elapsed = 0L
            var dials = 0
            while (elapsed < 60_000L) {
                elapsed += ZjSocketPolicy.servedRetryDelayMs(pipeBroke = true, wroteBeforeBreak = wrote, previousBroke = previousBroke)
                previousBroke = true
                dials++
            }
            assertTrue("wrote=$wrote dials=$dials", dials <= 21)
        }
    }

    @Test
    fun `a link that never opened its output reads as not broken and does not open it`() {
        // ZjSocketCarrier asks after the socket is closed; LocalSocket.getOutputStream() then throws.
        var opened = 0
        val watch = LazyPipeWatch { opened++; throw java.io.IOException("socket not created") }
        assertFalse(watch.broke)
        assertFalse(watch.wroteBeforeBreak)
        assertEquals(0, opened)
    }

    @Test
    fun `the lazy watch tells a write that went through before the break`() {
        var fail = false
        val watch = LazyPipeWatch {
            object : java.io.OutputStream() {
                override fun write(b: Int) { if (fail) throw java.io.IOException("Broken pipe") }
            }
        }
        watch.output.write(byteArrayOf(1, 2), 0, 2)
        fail = true
        runCatching { watch.output.write(3) }
        assertTrue(watch.broke)
        assertTrue(watch.wroteBeforeBreak)

        val never = LazyPipeWatch { object : java.io.OutputStream() { override fun write(b: Int) = throw java.io.IOException("Broken pipe") } }
        runCatching { never.output.write(1) }
        assertTrue(never.broke)
        assertFalse(never.wroteBeforeBreak)
    }

    @Test
    fun `the pipe watch notes a broken pipe and passes everything else through`() {
        val sink = java.io.ByteArrayOutputStream()
        val ok = PipeWatchOutputStream(sink)
        ok.write(byteArrayOf(1, 2, 3), 0, 3)
        ok.write(4)
        ok.flush()
        assertEquals(listOf<Byte>(1, 2, 3, 4), sink.toByteArray().toList())
        assertFalse(ok.broke)

        val broken = PipeWatchOutputStream(object : java.io.OutputStream() {
            override fun write(b: Int) = throw java.io.IOException("Broken pipe")
        })
        val thrown = runCatching { broken.write(byteArrayOf(1), 0, 1) }.exceptionOrNull()
        assertTrue("the failure still reaches the writer", thrown is java.io.IOException)
        assertTrue(broken.broke)

        val other = PipeWatchOutputStream(object : java.io.OutputStream() {
            override fun write(b: Int) = throw java.io.IOException("Try again")
        })
        runCatching { other.write(1) }
        assertFalse(other.broke)
    }
}
