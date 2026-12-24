package com.carlink.core.detect

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import com.carlink.core.R
import com.carlink.core.core.PhoneKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A stand-in for an unknown phone's name is one English word in requests, storage and reports, and translated on screen only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class PhoneStandInTest {
    private val french = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
        @Suppress("DEPRECATION")
        private val texts = object : Resources(baseContext.assets, baseContext.resources.displayMetrics, baseContext.resources.configuration) {
            override fun getText(id: Int): CharSequence = when (id) {
                R.string.carlink_core_phone_android -> "Téléphone Android"
                R.string.carlink_core_phone_of_maker -> "Téléphone %1\$s"
                else -> super.getText(id)
            }
        }
        override fun getResources(): Resources = texts
        override fun getApplicationContext(): Context = this
    }

    @Test fun theDataStaysEnglish() {
        assertEquals("Android phone", UsbPhoneNames.fallback(PhoneKind.ANDROID, null))
        assertEquals("Samsung phone", UsbPhoneNames.fallback(PhoneKind.ANDROID, "SAMSUNG")) // the key of today's stored profiles
        assertEquals("iPhone", UsbPhoneNames.fallback(PhoneKind.IPHONE, "Apple Inc."))
        assertTrue(PhoneIdentity.isGeneric(UsbPhoneNames.fallback(PhoneKind.ANDROID, null)))
    }

    @Test fun theScreenShowsItInTheDriversLanguage() {
        assertEquals("Téléphone Android", PhoneIdentity.shown(french, "Android phone"))
        assertEquals("Téléphone Android · …FA:43", PhoneIdentity.shown(french, "Android phone · …FA:43"))
        assertEquals("Téléphone Samsung", PhoneIdentity.shown(french, "Samsung phone"))
        assertEquals("iPhone", PhoneIdentity.shown(french, "iPhone"))
        for (own in listOf("Mia's phone", "My phone", "Galaxy S25", "Work Android phone", "")) assertEquals(own, PhoneIdentity.shown(french, own))
        assertEquals("Samsung phone", PhoneIdentity.shown(RuntimeEnvironment.getApplication(), "Samsung phone"))
    }
}
