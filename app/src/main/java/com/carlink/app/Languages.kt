package com.carlink.app

import android.content.Context
import com.carlink.core.settings.AppLanguage
import java.util.Locale

/**
 * The languages this APK has CarLink texts in, English first, as BCP 47 tags. Derived from the
 * translation folders by app/build.gradle.kts; docs/TRANSLATING.md.
 */
object Languages {
    val available: List<String> = BuildConfig.LANGUAGES.split(",")

    /** Settings shows the language choice, and CarLink applies it, only when there is something to choose. */
    val offered: Boolean get() = available.size > 1

    /** The language [context]'s CarLink texts are in: Android's best match, else English. For capitals, which differ by language. */
    fun ofTexts(context: Context): Locale {
        val wanted = context.resources.configuration.locales
        return (0 until wanted.size()).firstNotNullOfOrNull { AppLanguage.match(available, wanted[it].toLanguageTag()) }
            ?.let(Locale::forLanguageTag) ?: Locale.ENGLISH
    }
}
