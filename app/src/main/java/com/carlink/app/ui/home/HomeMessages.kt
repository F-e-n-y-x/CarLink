package com.carlink.app.ui.home

import android.content.Context
import androidx.annotation.StringRes
import com.carlink.app.R
import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState
import com.carlink.core.connection.request
import com.carlink.core.connection.toLinkState
import com.carlink.core.core.LinkStage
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
    /** Connected over Wi-Fi Direct for once; its text names the saved connection type, and it offers "Keep using it". */
    DIRECT_ONCE(R.string.carlink_message_direct_once, false),
    /** The driver kept it. */
    DIRECT_KEPT(R.string.carlink_message_direct_kept, false),
    /** "Use Light picture" after a failure changed the Picture setting. */
    LIGHT_PICTURE(R.string.carlink_message_light_picture, false),
    /** The driver switched the stereo's own Car Link 2.0 off and something switched it on again (StereoCarLink.cameBack). */
    STEREO_CAR_LINK_BACK(R.string.carlink_message_stereo_car_link, false),
}

/** The one message waiting on Home; a newer one takes its place. Main process, kept only in memory. */
object HomeMessages {
    private val _current = MutableStateFlow<HomeMessage?>(null)
    val current: StateFlow<HomeMessage?> = _current.asStateFlow()

    /** The attempt the message came from. */
    private var about: SessionRequest? = null
    /** The one-time Wi-Fi Direct connection [HomeMessage.DIRECT_ONCE] was said for: once, however often it reconnects. */
    private var saidOnceFor: SessionRequest? = null
    /** Home itself is on screen (HomeScreen): not another CarLink screen, which does not show the message. */
    var homeShowing = false

    /** What to do when the driver closes the current message; a message that only gives way to another was not closed. */
    private var onClose: (() -> Unit)? = null

    fun post(message: HomeMessage, about: SessionRequest? = null, onClose: (() -> Unit)? = null) {
        this.about = about; this.onClose = onClose; _current.value = message
    }
    /** [message] no longer applies: it goes without counting as closed by the driver. */
    fun drop(message: HomeMessage) {
        if (_current.value == message) { about = null; onClose = null; _current.value = null }
    }
    fun close() { about = null; _current.value = null; onClose.also { onClose = null }?.invoke() }
    fun onConnected() = closeAttempts()
    /** The driver connects, switches or tries again: what the last attempt said is over. */
    fun onDriverRequest() = closeAttempts()
    /** An attempt of another phone (or over another transport) does not show the last one's message. */
    fun onSession(state: SessionState) {
        val request = state.request
        if (request != null && !sameAttempt(about, request)) closeAttempts()
        when {
            // Kept after the drive: that is when the driver sees Home again.
            request == null -> saidOnceFor = null
            !request.directOnce -> { saidOnceFor = null; closeDirectOnce() }
            !sameAttempt(saidOnceFor, request) && state.toLinkState().stage == LinkStage.CONNECTED -> { saidOnceFor = request; post(HomeMessage.DIRECT_ONCE) }
        }
    }
    /** A new connection type is saved, or another way was taken: the offer to keep Wi-Fi Direct is over. */
    fun closeDirectOnce() { if (_current.value == HomeMessage.DIRECT_ONCE) close() }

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
