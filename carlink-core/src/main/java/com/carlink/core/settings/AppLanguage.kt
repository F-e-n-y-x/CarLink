package com.carlink.core.settings

import android.app.LocaleManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import com.andrerinas.openheadunit.utils.LocaleHelper
import com.carlink.core.connection.CarLinkCore
import com.carlink.core.connection.EngineWrites
import com.carlink.core.engine.AndroidAutoSettings
import java.util.Locale

/**
 * The language CarLink speaks: the system's ([SYSTEM]) or the one the driver chose, as a BCP 47 tag.
 *
 * Android 13+ keeps the choice itself (per-app languages) and gives it to every context of both
 * processes. Before that the main process keeps it in CarLink's preferences and the ":aa" process in
 * DiAuto's own language setting, where the engine's screens and service read it; the texts come from
 * [resources], [wrap] and [overlay]. Nothing here touches a running session: the projection screens
 * keep the texts they show and use the new language for the next ones.
 */
object AppLanguage {
    const val SYSTEM = ""
    private const val PREFS = "carlink"
    private const val KEY = "app_language"
    /** DiAuto's own language key ([LocaleHelper]); any BCP 47 tag. */
    const val ANDROID_AUTO_KEY = "app-language"

    /** Texts read once at process start (channel names, menu labels) are read again. Any thread, in the process that changed. */
    @Volatile var onChanged: (() -> Unit)? = null

    /**
     * The languages the APK has, as BCP 47 tags, English first; the app sets them before any text is read. A stored
     * choice counts only while its language is among them ([current]), so a removed one is the system's again. The
     * choice itself is kept: it applies again if the language returns.
     */
    @Volatile var available: List<String> = emptyList()

    @Volatile private var engineProcess: Boolean? = null
    private fun inEngineProcess(context: Context): Boolean =
        engineProcess ?: CarLinkCore.isAndroidAutoProcess(context).also { engineProcess = it }

    private fun preferences(context: Context): SharedPreferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The choice now, one of [available]; [SYSTEM] too while the preferences are locked (before the first unlock). */
    fun current(context: Context): String = if (available.size < 2) SYSTEM else match(available, stored(context)) ?: SYSTEM

    private fun stored(context: Context): String = runCatching {
        when {
            Build.VERSION.SDK_INT >= 33 -> platform(context)
            inEngineProcess(context) -> LocaleHelper.preference(context)
            else -> preferences(context).getString(KEY, SYSTEM) ?: SYSTEM
        }
    }.getOrDefault(SYSTEM)

    private fun platform(context: Context): String {
        if (Build.VERSION.SDK_INT < 33) return SYSTEM
        val manager = context.getSystemService(LocaleManager::class.java)
        // A choice made before the stereo's update to Android 13 moves to Android, once.
        if (!inEngineProcess(context)) preferences(context).getString(KEY, null)?.let { earlier ->
            preferences(context).edit().remove(KEY).apply()
            if (manager.applicationLocales.isEmpty && earlier.isNotEmpty()) manager.applicationLocales = LocaleList.forLanguageTags(earlier)
        }
        return manager.applicationLocales.let { if (it.isEmpty) SYSTEM else it[0].toLanguageTag() }
    }

    /** Stores the driver's choice (main process). Before Android 13 the caller recreates its own screen. */
    fun choose(context: Context, tag: String) {
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT >= 33) {
            app.getSystemService(LocaleManager::class.java).applicationLocales =
                if (tag == SYSTEM) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
            return
        }
        preferences(app).edit().putString(KEY, tag).apply()
        onChanged?.invoke()
        // Every session start writes it again (AaSessionSettings.apply), so a failed write costs nothing.
        EngineWrites.submit { AndroidAutoSettings.write(app, Bundle().also { forAndroidAuto(app, it) }) }
    }

    /** Adds the choice to [values] for the ":aa" process; Android 13+ tells it itself. */
    fun forAndroidAuto(context: Context, values: Bundle) {
        if (Build.VERSION.SDK_INT < 33) values.putString(ANDROID_AUTO_KEY, current(context))
    }

    /** Only the language, laid over whatever the context has: day/night, size and rotation keep following the screen. */
    private fun only(locale: Locale) = Configuration().apply {
        fontScale = 0f // "not set"; a new Configuration says 1
        setLocale(locale)
        setLayoutDirection(locale)
    }

    /** What a themed overlay context needs on top (before Android 13), or null: nothing to change. */
    fun overlay(context: Context): Configuration? {
        if (Build.VERSION.SDK_INT >= 33) return null
        return current(context).takeIf { it != SYSTEM }?.let { only(Locale.forLanguageTag(it)) }
    }

    /** For attachBaseContext: [base] in the driver's language. */
    fun wrap(base: Context): Context = overlay(base)?.let(base::createConfigurationContext) ?: base

    @Volatile private var chosen: Pair<String, Resources>? = null

    /** The Application's texts (toasts, notifications, overlays) in the driver's language, or null: its own are right. */
    fun resources(base: Context): Resources? {
        if (Build.VERSION.SDK_INT >= 33) return null
        val tag = current(base)
        if (tag == SYSTEM) return null
        chosen?.let { (cached, resources) -> if (cached == tag) return resources }
        return base.createConfigurationContext(only(Locale.forLanguageTag(tag))).resources.also { chosen = tag to it }
    }

    /** CarLink's texts in [tag] while it is only being picked: nothing is stored and no screen restarts. */
    fun preview(context: Context, tag: String): Resources = context.createConfigurationContext(only(Locale.forLanguageTag(tag))).resources

    /**
     * [context] with English texts, whatever language CarLink runs in: for logs, the log summary and
     * issue reports, which the developers read.
     */
    fun english(context: Context): Context = context.createConfigurationContext(only(Locale.ENGLISH))

    /** For dates and times in the driver's texts: the chosen language, else the system's. */
    fun formatLocale(context: Context): Locale =
        if (Build.VERSION.SDK_INT >= 33) Locale.getDefault() // Android sets it to the app's language
        else current(context).takeIf { it != SYSTEM }?.let(Locale::forLanguageTag) ?: Locale.getDefault()

    /** The one of [available] that [tag] means ("fr-CA" is "fr"), or null: the system's. */
    fun match(available: List<String>, tag: String): String? {
        if (tag == SYSTEM) return null
        available.firstOrNull { it.equals(tag, ignoreCase = true) }?.let { return it }
        val wanted = Locale.forLanguageTag(tag)
        return available.firstOrNull { it.equals(wanted.language, ignoreCase = true) }
            ?: available.firstOrNull { Locale.forLanguageTag(it).language == wanted.language }
    }

    /** A language's name in itself, for the picker: "Français", "Português (Brasil)". */
    fun nameOf(tag: String): String = Locale.forLanguageTag(tag).let { locale ->
        locale.getDisplayName(locale).replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
    }
}
