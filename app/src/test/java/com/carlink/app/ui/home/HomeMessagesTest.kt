package com.carlink.app.ui.home

import com.carlink.app.entry.HomeLauncher
import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState
import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeMessagesTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @After fun tearDown() { HomeMessages.close(); HomeMessages.homeShowing = false }

    private fun attempt(address: String?, engine: Engine = Engine.ANDROID_AUTO, transport: Transport = Transport.WIRELESS) =
        SessionState.Active(SessionRequest(engine, transport, address, "Phone"), null, 1, SessionState.Phase.Starting)

    private fun hintDuring(state: SessionState) {
        HomeMessages.homeShowing = true
        HomeMessages.postOrToast(app, HomeMessage.PHONE_BLUETOOTH_AGAIN, state)
    }

    @Test fun `a message about the attempt ends with the picture`() {
        HomeMessages.post(HomeMessage.PHONE_BLUETOOTH_AGAIN)
        HomeMessages.onConnected()
        assertNull(HomeMessages.current.value)
    }

    @Test fun `a changed setting stays until the driver closes it`() {
        HomeMessages.post(HomeMessage.DIRECT_VIDEO_ON)
        HomeMessages.onConnected()
        HomeMessages.onDriverRequest()
        HomeMessages.onSession(attempt("AA:02"))
        assertEquals(HomeMessage.DIRECT_VIDEO_ON, HomeMessages.current.value)
        HomeMessages.close()
        assertNull(HomeMessages.current.value)
    }

    @Test fun `CarLink's own retries of the same phone keep it`() {
        hintDuring(attempt("AA:01"))
        HomeMessages.onSession(attempt("aa:01"))
        HomeMessages.onSession(SessionState.Idle)
        HomeMessages.onSession(attempt("AA:01").copy(attempt = 2))
        assertEquals(HomeMessage.PHONE_BLUETOOTH_AGAIN, HomeMessages.current.value)
    }

    @Test fun `another phone's attempt does not show it`() {
        for (other in listOf(attempt("AA:02"), attempt("AA:01", engine = Engine.CARPLAY), attempt(null, transport = Transport.USB))) {
            hintDuring(attempt("AA:01"))
            HomeMessages.onSession(other)
            assertNull("$other", HomeMessages.current.value)
        }
    }

    @Test fun `the driver's next request ends it`() {
        hintDuring(attempt("AA:01"))
        HomeMessages.onDriverRequest()
        assertNull(HomeMessages.current.value)
    }

    @Test fun `Android Auto's hint reaches Home, and a toast says it where Home is not seen`() {
        HomeMessages.homeShowing = true
        HomeLauncher.onEngineHint(app, HomeMessage.HOTSPOT_UNREADABLE.name)
        assertEquals(HomeMessage.HOTSPOT_UNREADABLE, HomeMessages.current.value)
        assertEquals(0, ShadowToast.shownToastCount())
        HomeMessages.homeShowing = false
        HomeLauncher.onEngineHint(app, HomeMessage.PHONE_BLUETOOTH_AGAIN.name)
        assertEquals(HomeMessage.PHONE_BLUETOOTH_AGAIN, HomeMessages.current.value)
        assertEquals(app.getString(HomeMessage.PHONE_BLUETOOTH_AGAIN.text), ShadowToast.getTextOfLatestToast())
        HomeLauncher.onEngineHint(app, "UNKNOWN")
        assertEquals(1, ShadowToast.shownToastCount())
    }

    private fun once(phase: SessionState.Phase) = attempt("AA:01").let { it.copy(request = it.request.copy(directOnce = true), phase = phase) }

    @Test fun `Wi-Fi Direct for once is said when it connects, one time, and ends with another way`() {
        HomeMessages.onSession(once(SessionState.Phase.Starting))
        assertNull(HomeMessages.current.value)
        HomeMessages.onSession(once(SessionState.Phase.Connected))
        assertEquals(HomeMessage.DIRECT_ONCE, HomeMessages.current.value)
        HomeMessages.close()
        HomeMessages.onSession(once(SessionState.Phase.Starting))
        HomeMessages.onSession(once(SessionState.Phase.Connected))
        assertNull("closed stays closed when the link comes back", HomeMessages.current.value)
        HomeMessages.onSession(once(SessionState.Phase.Connected).let { it.copy(request = it.request.copy(phoneName = "Sara's phone")) })
        assertNull("also when CarLink learned the phone's name meanwhile", HomeMessages.current.value)
        HomeMessages.onSession(SessionState.Idle)
        HomeMessages.onSession(once(SessionState.Phase.Connected))
        HomeMessages.onSession(SessionState.Idle)
        assertEquals("the driver sees Home after the drive", HomeMessage.DIRECT_ONCE, HomeMessages.current.value)
        HomeMessages.onSession(attempt("AA:01"))
        assertNull(HomeMessages.current.value)
    }

    /** Switched off again as the message says: it goes, but the next "on again" must still be told. */
    @Test fun onlyTheDriversCloseCountsAsClosed() {
        var closed = 0
        HomeMessages.post(HomeMessage.STEREO_CAR_LINK_BACK) { closed++ }
        HomeMessages.drop(HomeMessage.LIGHT_PICTURE)
        org.junit.Assert.assertEquals(HomeMessage.STEREO_CAR_LINK_BACK, HomeMessages.current.value)
        HomeMessages.drop(HomeMessage.STEREO_CAR_LINK_BACK)
        org.junit.Assert.assertNull(HomeMessages.current.value)
        HomeMessages.close()
        org.junit.Assert.assertEquals(0, closed)
        HomeMessages.post(HomeMessage.STEREO_CAR_LINK_BACK) { closed++ }
        HomeMessages.close(); HomeMessages.close()
        org.junit.Assert.assertEquals(1, closed)
    }
}
