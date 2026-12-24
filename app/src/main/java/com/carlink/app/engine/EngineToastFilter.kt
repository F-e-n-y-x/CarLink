package com.carlink.app.engine

import android.content.Context
import com.carlink.app.Languages
import com.carlink.app.R
import com.carlink.app.ui.home.HomeMessage
import com.carlink.core.settings.AppLanguage

/**
 * Which Android Auto engine toasts reach the driver. CarLink's Home shows the connection status,
 * so a toast is dropped unless the engine forces it (a dead end with no other explanation). The
 * engine's "disconnected: if using wireless AA, disable Switch between networks" hint is never
 * shown, even forced: it is about phone Wi-Fi settings, which is wrong advice on a USB session and
 * is covered by Home's own wireless help. A forced toast CarLink has its own words for goes to
 * Home's notice box instead ([message]): the engine's words name DiAuto's settings.
 */
internal object EngineToastFilter {
    /** Home's message for the engine's [text], or null when it has none. [string]: the engine's texts by resource id. */
    fun message(text: String, string: (Int) -> String): HomeMessage? = when (text) {
        string(com.andrerinas.openheadunit.R.string.native_aa_wake_stood_down) -> HomeMessage.PHONE_BLUETOOTH_AGAIN
        string(com.andrerinas.openheadunit.R.string.hotspot_config_unreadable_toast) -> HomeMessage.HOTSPOT_UNREADABLE
        else -> null
    }

    /**
     * [text], an engine text in the language of [context], in English for the log; as it is when it is none of
     * the APK's plain texts (one with a value filled in). Resource ids of one type are consecutive, so no
     * list of names is needed. Runs only for a toast in another language.
     */
    fun english(context: Context, text: String): String {
        if (Languages.ofTexts(context).language == "en") return text
        var id = R.string.app_name and 0xFFFF.inv()
        return runCatching {
            while (true) { // ends with NotFoundException after the last text
                if (context.resources.getText(id).toString() == text) return AppLanguage.english(context).getString(id)
                id++
            }
            @Suppress("UNREACHABLE_CODE") text
        }.getOrDefault(text)
    }

    fun shows(forced: Boolean, isWirelessDisconnectHint: Boolean): Boolean = forced && !isWirelessDisconnectHint
}
