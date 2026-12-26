package com.carlink.app.i18n

import android.app.LocaleManager
import android.content.Context
import android.os.Bundle
import android.os.LocaleList
import com.carlink.app.Languages
import com.carlink.app.ui.about.timeAgo
import com.carlink.core.settings.AppLanguage
import com.shilapi.xcertplay.AppLocale
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Locale

/**
 * The language choice on both sides of Android 13. Android's own texts (android.R.string.cancel) stand in for
 * a translation: they exist in every language, whatever CarLink is translated into.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class AppLanguageTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private fun cancel(context: Context) = context.getString(android.R.string.cancel)

    @Before fun languages() { AppLanguage.available = listOf("en", "de", "fr", "sr-Latn", "zh-Hant") }
    @After fun reset() { AppLanguage.onChanged = null; AppLocale.hostLanguage = null; AppLanguage.available = emptyList() }

    /** An update took the language away, or it was the only other one: everything is the system's again, not half of it. */
    @Test fun aRemovedLanguageIsNoLongerUsed() {
        AppLanguage.choose(app, "fr")
        AppLocale.hostLanguage = AppLanguage::current
        for (left in listOf(listOf("en", "de"), listOf("en"), emptyList())) {
            AppLanguage.available = left
            assertEquals(AppLanguage.SYSTEM, AppLanguage.current(app))
            assertSame(app, AppLanguage.wrap(app))
            assertNull(AppLanguage.resources(app))
            assertNull(AppLanguage.overlay(app))
            assertEquals(Locale.getDefault(), AppLanguage.formatLocale(app))
            assertEquals(AppLocale.SYSTEM, AppLocale.preference(app))
            assertEquals("", Bundle().also { AppLanguage.forAndroidAuto(app, it) }.getString(AppLanguage.ANDROID_AUTO_KEY))
        }
        AppLanguage.available = listOf("en", "fr") // the choice was kept
        assertEquals("fr", AppLanguage.current(app))
    }

    @Test fun theAndroidAutoSideReadsALanguageWithAScript() {
        for (tag in listOf("sr-Latn", "zh-Hant", "pt-BR", "fr")) {
            assertEquals(tag, com.andrerinas.openheadunit.utils.LocaleHelper.stringToLocale(tag)!!.toLanguageTag())
        }
        assertEquals("zh-TW", com.andrerinas.openheadunit.utils.LocaleHelper.stringToLocale("zh-rTW")!!.toLanguageTag())
        assertNull(com.andrerinas.openheadunit.utils.LocaleHelper.stringToLocale(""))
    }

    @Test fun theSystemsLanguageUntilTheDriverChooses() {
        assertEquals(AppLanguage.SYSTEM, AppLanguage.current(app))
        assertSame(app, AppLanguage.wrap(app))
        assertNull(AppLanguage.resources(app))
        assertNull(AppLanguage.overlay(app))
    }

    @Test fun aChoiceReachesScreensToastsAndOverlaysAndCanBeTakenBack() {
        var told = 0
        AppLanguage.onChanged = { told++ }
        AppLanguage.choose(app, "fr")
        assertEquals("fr", AppLanguage.current(app))
        assertEquals("Annuler", cancel(AppLanguage.wrap(app)))
        assertEquals("Annuler", AppLanguage.resources(app)!!.getString(android.R.string.cancel))
        val window = android.view.ContextThemeWrapper(app, android.R.style.Theme_DeviceDefault).apply { AppLanguage.overlay(app)?.let(::applyOverrideConfiguration) }
        assertEquals("Annuler", cancel(window))

        AppLanguage.choose(app, "de")
        assertEquals("Abbrechen", AppLanguage.resources(app)!!.getString(android.R.string.cancel))
        AppLanguage.choose(app, AppLanguage.SYSTEM)
        assertNull(AppLanguage.resources(app))
        assertTrue("$told", told >= 3) // and once more where the ":aa" side stores it
    }

    /** Only the language is overridden: rotation, day/night and the font size keep following the screen. */
    @Test fun theRestOfTheConfigurationStaysTheScreens() {
        RuntimeEnvironment.setQualifiers("w1024dp-h600dp-land-night-mdpi")
        RuntimeEnvironment.setFontScale(1.3f)
        AppLanguage.choose(app, "fr")
        val config = AppLanguage.resources(app)!!.configuration
        val own = app.resources.configuration
        assertEquals(own.screenWidthDp, config.screenWidthDp)
        assertEquals(own.uiMode, config.uiMode)
        assertEquals(1.3f, config.fontScale)
        RuntimeEnvironment.setQualifiers("+notnight")
        assertEquals(app.resources.configuration.uiMode, AppLanguage.resources(app)!!.configuration.uiMode)
    }

    @Test fun bothEnginesHearOfIt() {
        AppLanguage.choose(app, "de") // not one of DiPlay's own languages
        val values = Bundle().also { AppLanguage.forAndroidAuto(app, it) }
        assertEquals("de", values.getString(AppLanguage.ANDROID_AUTO_KEY))
        assertEquals(AppLocale.SYSTEM, AppLocale.preference(app))
        AppLocale.hostLanguage = AppLanguage::current
        assertEquals("de", AppLocale.preference(app))
        assertEquals("Abbrechen", cancel(AppLocale.wrap(app)))
        AppLanguage.choose(app, AppLanguage.SYSTEM)
        assertEquals(AppLocale.SYSTEM, AppLocale.preference(app))
    }

    @Config(sdk = [35])
    @Test fun android13KeepsTheChoiceItself() {
        val manager = app.getSystemService(LocaleManager::class.java)
        AppLanguage.choose(app, "fr")
        assertEquals("fr", manager.applicationLocales.toLanguageTags())
        assertEquals("fr", AppLanguage.current(app))
        assertSame(app, AppLanguage.wrap(app))
        assertNull(AppLanguage.resources(app))
        assertTrue(Bundle().also { AppLanguage.forAndroidAuto(app, it) }.isEmpty)
        manager.applicationLocales = LocaleList.getEmptyLocaleList() // changed in Android's own settings
        assertEquals(AppLanguage.SYSTEM, AppLanguage.current(app))
    }

    @Config(sdk = [35])
    @Test fun aChoiceFromBeforeAndroid13MovesOnce() {
        app.getSharedPreferences("carlink", Context.MODE_PRIVATE).edit().putString("app_language", "fr").commit()
        assertEquals("fr", AppLanguage.current(app))
        app.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.getEmptyLocaleList()
        assertEquals(AppLanguage.SYSTEM, AppLanguage.current(app))
    }

    @Config(sdk = [35], qualifiers = "fr")
    @Test fun developersReadEnglish() {
        assertEquals("Annuler", cancel(app))
        assertEquals("Cancel", cancel(AppLanguage.english(app)))
    }

    /** The first setup's language screen is written in the language being picked before anything is stored. */
    @Test fun aLanguageCanBePreviewedWithoutBeingChosen() {
        assertEquals("Annuler", AppLanguage.preview(app, "fr").getString(android.R.string.cancel))
        assertEquals("Cancel", AppLanguage.preview(app, "en").getString(android.R.string.cancel))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.current(app))
    }

    @Test fun aTagFindsTheClosestLanguage() {
        val languages = listOf("en", "fr", "pt-BR")
        assertEquals("fr", AppLanguage.match(languages, "fr-CA"))
        assertEquals("pt-BR", AppLanguage.match(languages, "pt-PT"))
        assertNull(AppLanguage.match(languages, "de"))
        assertNull(AppLanguage.match(languages, AppLanguage.SYSTEM))
        assertEquals("Français", AppLanguage.nameOf("fr"))
        assertEquals("Português (Brasil)", AppLanguage.nameOf("pt-BR"))
        assertEquals("English", AppLanguage.nameOf("en"))
    }

    @Test fun capitalsFollowTheTextsAndTimesTheChoice() {
        RuntimeEnvironment.setQualifiers("tr") // no Turkish texts: they are English, so i becomes I
        assertEquals("en", Languages.ofTexts(app).language)
        assertEquals("il y a 5 minutes", timeAgo(0, 5 * 60_000L, Locale.FRENCH))
        assertEquals("il y a 3 jours", timeAgo(0, 3 * 86_400_000L, Locale.FRENCH))
    }
}
