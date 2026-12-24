package com.carlink.app.ui.home

import android.content.Context
import androidx.annotation.StringRes
import com.carlink.app.R
import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Something the driver should know, with nothing to answer: Home shows it in its notice box until
 * it is closed. [untilConnected]: it is about the attempt, so a picture, another phone's attempt
 * and the driver's next request end it too; CarLink's own retries of the same phone do not.
 */
enum class HomeMessage(@StringRes val text: Int, val untilConnected: Boolean) {
    /** A setting CarLink changed on the driver's tap, and where to change it back. */
    DIRECT_VIDEO_ON(R.string.carlink_message_direct_video, false),
    /** Android Auto stayed silent on a phone that is already on this screen's Bluetooth. */
    PHONE_BLUETOOTH_AGAIN(R.string.carlink_message_bluetooth_again, true),
    /** Android Auto could not read the stereo's own hotspot name. */
    HOTSPOT_UNREADABLE(R.string.carlink_message_hotspot_unreadable, true),
}

/** The one message waiting on Home; a newer one takes its place. Main process, kept only in memory. */
object HomeMessages {
    private val _current = MutableStateFlow<HomeMessage?>(null)
    val current: StateFlow<HomeMessage?> = _current.asStateFlow()

    /** The attempt the message came from. */
    private var about: SessionRequest? = null
    /** Home itself is on screen (HomeScreen): not another CarLink screen, which does not show the message. */
    var homeShowing = false

    fun post(message: HomeMessage, about: SessionRequest? = null) { this.about = about; _current.value = message }
    fun close() { about = null; _current.value = null }
    fun onConnected() = closeAttempts()
    /** The driver connects, switches or tries again: what the last attempt said is over. */
    fun onDriverRequest() = closeAttempts()
    /** An attempt of another phone (or over another transport) does not show the last one's message. */
    fun onSession(state: SessionState) { state.request?.let { if (!sameAttempt(about, it)) closeAttempts() } }

    private fun closeAttempts() { if (_current.value?.untilConnected == true) close() }

    /** The phone's address may only become known during the attempt. */
    private fun sameAttempt(a: SessionRequest?, b: SessionRequest): Boolean = a != null && a.engine == b.engine && a.transport == b.transport &&
        (a.phoneAddress == null || b.phoneAddress == null || a.phoneAddress.equals(b.phoneAddress, ignoreCase = true))

    /** Posts [message]; where Home is not seen, Android's own short message says it too. */
    fun postOrToast(context: Context, message: HomeMessage, state: SessionState = SessionState.Idle) {
        post(message, state.request)
        if (!homeShowing)
            android.widget.Toast.makeText(context, message.text, android.widget.Toast.LENGTH_LONG).show()
    }
}

private val SessionState.request: SessionRequest? get() = when (this) {
    is SessionState.Active -> request
    is SessionState.Blocked -> request
    is SessionState.Failed -> request
    SessionState.Idle -> null
}
