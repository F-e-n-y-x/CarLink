package com.carlink.app.ui.home

import com.carlink.core.core.Engine
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.Transport
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #97: a wired iPhone whose CarPlay started and was lost is told about the charging setting, and only that one. */
class UsbPowerHintTest {
    private fun failed(problem: LinkProblem = LinkProblem.USB, step: Int = 2, drops: Boolean = true) =
        LinkState(LinkStage.FAILED, Engine.CARPLAY, Transport.USB, "iPhone", step, 4, problem = problem, wiredDrops = drops)

    @Test fun aLostWiredCarPlaySuggestsLessChargingWhateverStepItEndsOn() {
        for (step in 1..4) assertTrue("step $step", suggestsLessCharging(failed(step = step), chargingLow = false))
        assertTrue(suggestsLessCharging(failed(LinkProblem.LINK_TOO_WEAK), chargingLow = false))
    }

    @Test fun otherFailuresDoNot() {
        assertFalse("Trust still unanswered, or refused", suggestsLessCharging(failed(drops = false), chargingLow = false))
        assertFalse("started, but no picture came", suggestsLessCharging(failed(step = 4, drops = false), chargingLow = false))
        assertFalse("already Low", suggestsLessCharging(failed(), chargingLow = true))
        assertFalse(suggestsLessCharging(failed(LinkProblem.VPN_CONSENT), chargingLow = false))
    }
}
