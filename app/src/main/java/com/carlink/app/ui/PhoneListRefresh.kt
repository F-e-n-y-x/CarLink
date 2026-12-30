package com.carlink.app.ui

import com.carlink.core.connection.SessionState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChangedBy

/**
 * The session states after which the phone list can read differently: a session starts, shows its
 * picture (the phone's facts are saved by then) or ends, or its phone is another one or has said its
 * name. Reading the list asks Bluetooth about every paired phone on the main thread, so the progress,
 * retry and notice steps of a start leave it alone.
 */
internal fun Flow<SessionState>.phoneListChanges(): Flow<SessionState> = distinctUntilChangedBy { state ->
    val request = when (state) {
        SessionState.Idle -> null
        is SessionState.Blocked -> state.request
        is SessionState.Active -> state.request
        is SessionState.Failed -> state.request
    }
    listOf(state::class, state is SessionState.Active && state.phase == SessionState.Phase.Connected,
        request?.engine, request?.phoneAddress, request?.phoneName)
}
