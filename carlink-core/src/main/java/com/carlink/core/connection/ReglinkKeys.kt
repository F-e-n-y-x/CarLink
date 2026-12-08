package com.carlink.core.connection

import android.view.KeyEvent

/**
 * The steering-wheel and panel keys of a Reglink head unit (`com.reglink.services`, e.g. the
 * MTK6580 CMENZX80-U1). They are **not** Android key events: `KeyService` dispatches these
 * proprietary codes to registered key clients. [ReglinkHeadUnit] turns the projection-relevant
 * ones into the standard keys CarPlay and Android Auto already handle.
 *
 * Codes from `com.reglink.common.KeyCodes`; sound/volume, power, source and the stereo's own app
 * keys are deliberately absent so the head unit keeps them.
 */
internal enum class ReglinkKeyAction {
    PREVIOUS,
    NEXT,
    PLAY_PAUSE,
    PLAY,
    PAUSE,
    VOICE,
    ANSWER,
    HANG_UP,
    MODE,
}

internal object ReglinkKeys {
    const val PREVIOUS = 65
    const val NEXT = 66
    const val PLAY = 69
    const val PAUSE = 70
    const val PLAY_PAUSE = 72
    const val VOICE = 21
    const val PHONE = 22
    const val HANG_UP = 23
    const val MODE = 18

    /** The action for a Reglink code, or null for a key the head unit keeps (volume, power, …). */
    fun action(code: Int): ReglinkKeyAction? = when (code) {
        PREVIOUS -> ReglinkKeyAction.PREVIOUS
        NEXT -> ReglinkKeyAction.NEXT
        PLAY -> ReglinkKeyAction.PLAY
        PAUSE -> ReglinkKeyAction.PAUSE
        PLAY_PAUSE -> ReglinkKeyAction.PLAY_PAUSE
        VOICE -> ReglinkKeyAction.VOICE
        PHONE -> ReglinkKeyAction.ANSWER
        HANG_UP -> ReglinkKeyAction.HANG_UP
        MODE -> ReglinkKeyAction.MODE
        else -> null
    }

    /** The standard Android key for [action], or null for CarLink's own Mode button and voice. */
    fun androidKeyCode(action: ReglinkKeyAction): Int? = when (action) {
        ReglinkKeyAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        ReglinkKeyAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
        ReglinkKeyAction.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
        ReglinkKeyAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
        ReglinkKeyAction.PLAY_PAUSE -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        ReglinkKeyAction.ANSWER -> KeyEvent.KEYCODE_CALL
        ReglinkKeyAction.HANG_UP -> KeyEvent.KEYCODE_ENDCALL
        ReglinkKeyAction.VOICE, ReglinkKeyAction.MODE -> null
    }
}
