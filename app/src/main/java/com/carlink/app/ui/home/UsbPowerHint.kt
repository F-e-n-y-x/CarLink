package com.carlink.app.ui.home

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.carlink.core.connection.WiredDrops
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkState
import com.carlink.core.core.Transport
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.UsbChargingCurrent

/** The picture step: wired, reached only once CarPlay was started (ProgressStage.STARTING_PROJECTION), so after the Trust prompt. */
private const val STEP_STARTED = 4

/**
 * #97: an iPhone that had started CarPlay over the cable and then dropped off USB may be on a port too
 * weak to charge it; "iPhone charging over USB: Low" cured that. Not for one that never got going (an
 * unanswered or refused prompt, a bad cable), nor where Low is already set.
 */
internal fun suggestsLessCharging(link: LinkState, chargingLow: Boolean, droppedRepeatedly: Boolean): Boolean =
    link.engine == Engine.CARPLAY && link.transport == Transport.USB && !chargingLow &&
        (link.problem == LinkProblem.USB || link.problem == LinkProblem.LINK_TOO_WEAK) && (link.step >= STEP_STARTED || droppedRepeatedly)

@Composable
internal fun suggestsLessCharging(link: LinkState): Boolean {
    val context = LocalContext.current
    return suggestsLessCharging(link, AirPlayPersistence.loadUsbChargingCurrent(context) == UsbChargingCurrent.LOW, WiredDrops.repeated())
}
