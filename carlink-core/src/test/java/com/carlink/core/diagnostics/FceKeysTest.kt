package com.carlink.core.diagnostics

import android.app.Application
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Registering with the car's key service: only a listener the service took counts. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class FceKeysTest {
    private val calls = mutableListOf<Int>()

    /** The car's key service; [answer] writes its reply and says whether it knows the call. */
    private inner class Service(private val answer: (Parcel) -> Boolean) : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            calls += code
            return answer(reply!!)
        }
    }

    private fun start(service: IBinder?): Boolean {
        FceKeys.findService = { service }
        return FceKeys.start("test")
    }

    @After fun restore() {
        FceKeys.stop()
        FceKeys.findService = FceKeys::carKeyService
    }

    @Test fun aServiceThatTakesTheListenerCountsAndIsLeftAtTheEnd() {
        assertTrue(start(Service { it.writeNoException(); true }))
        FceKeys.stop()
        assertEquals(listOf(FceKeys.REGISTER, FceKeys.UNREGISTER), calls)
    }

    @Test fun aMissingServiceDoesNotCount() {
        assertFalse(start(null))
    }

    @Test fun aServiceThatRefusesTheListenerDoesNotCount() {
        assertFalse(start(Service { it.writeException(SecurityException("not you")); true }))
        FceKeys.stop()
        assertEquals("nothing to give back", listOf(FceKeys.REGISTER), calls)
    }

    @Test fun aServiceThatDoesNotKnowTheCallDoesNotCount() {
        assertFalse(start(Service { false }))
    }

    @Test fun aServiceThatFailsDoesNotCount() {
        FceKeys.findService = { throw IllegalStateException("gone") }
        assertFalse(FceKeys.start("test"))
    }
}
