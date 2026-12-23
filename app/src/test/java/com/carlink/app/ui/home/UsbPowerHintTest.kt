package com.carlink.app.ui.home

import com.carlink.core.core.Engine
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.Transport
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #97: a wired iPhone that drops off USB is told about the charging setting, and only that one. */
class UsbPowerHintTest {
    private fun failed(problem: LinkProblem = LinkProblem.USB, step: Int = 4, engine: Engine = Engine.CARPLAY, transport: Transport = Transport.USB) =
        LinkState(LinkStage.FAILED, engine, transport, "iPhone", step, 4, problem = problem)

    @Test fun aWiredCarPlayLossSuggestsLessCharging() {
        assertTrue(suggestsLessCharging(failed(), chargingLow = false, droppedRepeatedly = false))
        assertTrue(suggestsLessCharging(failed(LinkProblem.LINK_TOO_WEAK), chargingLow = false, droppedRepeatedly = false))
        assertTrue("it kept dropping, then never came back", suggestsLessCharging(failed(step = 1), chargingLow = false, droppedRepeatedly = true))
    }

    @Test fun otherFailuresDoNot() {
        assertFalse("no USB permission: it never started", suggestsLessCharging(failed(step = 1), chargingLow = false, droppedRepeatedly = false))
        assertFalse("Trust still unanswered, or refused", suggestsLessCharging(failed(step = 2), chargingLow = false, droppedRepeatedly = false))
        assertFalse("already Low", suggestsLessCharging(failed(), chargingLow = true, droppedRepeatedly = true))
        assertFalse("the setting is CarPlay's", suggestsLessCharging(failed(engine = Engine.ANDROID_AUTO), chargingLow = false, droppedRepeatedly = true))
        assertFalse("wireless", suggestsLessCharging(failed(LinkProblem.LINK_TOO_WEAK, transport = Transport.WIRELESS), chargingLow = false, droppedRepeatedly = true))
        assertFalse(suggestsLessCharging(failed(LinkProblem.VPN_CONSENT), chargingLow = false, droppedRepeatedly = true))
    }
}
