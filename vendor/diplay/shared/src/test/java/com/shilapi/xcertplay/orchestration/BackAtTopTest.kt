// CarLink: new file, see docs/VENDOR_CHANGES.md.
package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.airplay.*
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import java.net.Socket
import java.time.Duration
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** Back with nothing left to go back to stays in CarPlay; the car's icon still opens the car's own screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class BackAtTopTest {
    private val back = AirPlayKnobState(back = true)
    private val released = AirPlayKnobState()
    private var now = 0L
    private val rule = BackAtTop { now }

    @Test fun aRequestRightAfterBackIsItsAnswer() {
        assertFalse("nothing was pressed", rule.answered())
        rule.sent(back, momentary = false)
        now = 80
        assertTrue("the iPhone may answer the press", rule.answered())
        rule.sent(released, momentary = false)
        now += 90
        assertTrue(rule.answered())
        now += BackAtTop.ANSWER_MILLIS
        assertFalse("a tap on the car's icon some time later", rule.answered())
    }

    @Test fun aLongPressCountsFromItsRelease() {
        rule.sent(back, momentary = false)
        now = 3_000
        assertFalse(rule.answered())
        rule.sent(released, momentary = false)
        now += 90
        assertTrue(rule.answered())
    }

    @Test fun anotherButtonAfterBackEndsTheWait() {
        rule.sent(back, momentary = true)
        rule.sent(AirPlayKnobState(select = true), momentary = false)
        rule.sent(released, momentary = false)
        assertFalse("the driver selected the car's icon with the knob", rule.answered())
        rule.sent(back, momentary = true)
        rule.sent(AirPlayKnobState(wheel = 1), momentary = true)
        assertFalse(rule.answered())
    }

    @Test fun aTouchAfterBackEndsTheWait() {
        rule.sent(back, momentary = false)
        rule.touched() // also when the release never came
        assertFalse("the driver tapped the car's icon", rule.answered())
        rule.sent(AirPlayKnobState(select = true), momentary = false)
        assertFalse(rule.answered())
    }

    // The controller, with the request arriving as AirPlaySession reports it.

    private var opened = 0
    private val controller = CarPlayController(
        RuntimeEnvironment.getApplication(),
        CarPlayRuntimeConfig(
            mfiTarget = MfiTarget.LOCAL, transport = CarPlayTransport.WIRED,
            identification = Iap2IdentificationConfig(name = "test", modelIdentifier = "test", manufacturer = "test",
                serialNumber = "test", firmwareVersion = "1", hardwareVersion = "1", carPlayUsbInterfaceNumber = 3),
        ),
        AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480)),
        AirPlayIdentity.generate(), PairingStore(), object : AirPlaySessionListener {}, object : AirPlayMediaHandler {}, {},
    )
    private val session = AirPlaySession(
        Socket(), AirPlayConfig("test", "test", "", "1", AirPlayDisplayConfig(800, 480)),
        AirPlayIdentity.generate(), PairingStore(), null, object : AirPlaySessionListener {}, object : AirPlayMediaHandler {},
    )

    private fun field(target: Any, name: String) = target.javaClass.getDeclaredField(name).apply { isAccessible = true }

    @After fun close() {
        CarPlayController.openCarScreen = null
        session.close()
        controller.close()
        controller.awaitClosed(2_000)
    }

    private fun press(state: AirPlayKnobState) {
        assertTrue(controller.sendKnob(state, false))
        assertTrue(controller.sendKnob(released, false))
        (field(controller, "touchExecutor").get(controller) as ExecutorService).submit {}.get(5, TimeUnit.SECONDS)
    }

    @Test fun onlyTheCarsIconOpensTheCarsScreen() {
        CarPlayController.openCarScreen = { opened++ }
        field(session, "mainScreenToken").set(session, Any())
        field(controller, "activeSession").set(controller, session)
        val phone = field(controller, "sessionListener").get(controller) as AirPlaySessionListener

        press(back)
        phone.onHostUiRequested(session)
        assertEquals("Back at the top of CarPlay stays there", 0, opened)

        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        phone.onHostUiRequested(session)
        assertEquals("the car's icon", 1, opened)

        press(AirPlayKnobState(select = true))
        phone.onHostUiRequested(session)
        assertEquals("the car's icon, selected with the knob", 2, opened)

        press(back)
        assertTrue(controller.sendTouch(listOf(AirPlayContact(0, 0.5, 0.5, true))))
        (field(controller, "touchExecutor").get(controller) as ExecutorService).submit {}.get(5, TimeUnit.SECONDS)
        phone.onHostUiRequested(session)
        assertEquals("the car's icon, tapped right after Back", 3, opened)
    }
}
