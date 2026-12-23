package com.carlink.app.ui.home

import android.content.Context
import androidx.annotation.StringRes
import com.carlink.app.R
import com.carlink.app.switcher.ProjectionVisibility
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Something the driver should know, with nothing to answer: Home shows it in its notice box until
 * it is closed. [untilConnected]: it is about the attempt, so a picture ends it too.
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

    fun post(message: HomeMessage) { _current.value = message }
    fun close() { _current.value = null }
    fun onConnected() { if (_current.value?.untilConnected == true) close() }

    /** Posts [message]; over another app, where Home is not seen, Android's own short message says it too. */
    fun postOrToast(context: Context, message: HomeMessage) {
        post(message)
        if (!ProjectionVisibility.front.value.carLinkScreenInFront)
            android.widget.Toast.makeText(context, message.text, android.widget.Toast.LENGTH_LONG).show()
    }
}
