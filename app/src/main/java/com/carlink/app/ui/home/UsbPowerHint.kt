package com.carlink.app.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkState
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.UsbChargingCurrent

/**
 * #97: wired CarPlay that started and was then lost may be on a port too weak to charge the iPhone;
 * "iPhone charging over USB: Low" cured that. Only for a session that really lost it
 * ([LinkState.wiredDrops]), whatever step it ended on: not for an unanswered prompt or a start without
 * a picture, nor where Low is already set.
 */
internal fun suggestsLessCharging(link: LinkState, chargingLow: Boolean): Boolean =
    link.wiredDrops && !chargingLow && (link.problem == LinkProblem.USB || link.problem == LinkProblem.LINK_TOO_WEAK)

@Composable
internal fun suggestsLessCharging(link: LinkState): Boolean {
    val context = LocalContext.current
    return suggestsLessCharging(link, AirPlayPersistence.loadUsbChargingCurrent(context) == UsbChargingCurrent.LOW)
}
