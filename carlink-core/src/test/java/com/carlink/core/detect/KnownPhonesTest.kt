package com.carlink.core.detect

import android.app.Application
import com.carlink.core.core.PhoneKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class KnownPhonesTest {
    private val phones get() = KnownPhones(RuntimeEnvironment.getApplication())

    @Test fun guessedAndroidTypesAreDroppedOnceAndProvenOnesKept() { // module stereo, 2026-11-08
        phones.remember("AA:AA:AA:AA:AA:01", PhoneKind.ANDROID) // an iPhone guessed Android, never connected
        phones.remember("AA:AA:AA:AA:AA:02", PhoneKind.ANDROID) // Android Auto connected wirelessly
        phones.remember("AA:AA:AA:AA:AA:03", PhoneKind.IPHONE)

        val dropped = phones.dropUnprovenAndroid { it == "AA:AA:AA:AA:AA:02" }

        assertEquals(listOf("AA:AA:AA:AA:AA:01"), dropped)
        assertNull(phones.kindOf("AA:AA:AA:AA:AA:01"))
        assertEquals(PhoneKind.ANDROID, phones.kindOf("AA:AA:AA:AA:AA:02"))
        assertEquals(PhoneKind.IPHONE, phones.kindOf("AA:AA:AA:AA:AA:03"))

        // Once only: a type the driver sets afterwards stays.
        phones.remember("AA:AA:AA:AA:AA:01", PhoneKind.ANDROID)
        assertEquals(emptyList<String>(), phones.dropUnprovenAndroid { false })
        assertEquals(PhoneKind.ANDROID, phones.kindOf("AA:AA:AA:AA:AA:01"))
    }

    @Test fun androidAutosAutoStartListIsNotProofOfAnAndroidPhone() { // CarLink writes every attempt there
        val app = RuntimeEnvironment.getApplication()
        com.andrerinas.openheadunit.utils.Settings.syncAutoStartBtMacsToDeviceStorage(app, setOf("AA:AA:AA:AA:AA:09"))
        assertEquals(setOf("AA:AA:AA:AA:AA:09"), com.andrerinas.openheadunit.utils.Settings.getAutoStartBtMacs(app))
        assertNull(phones.kindOf("AA:AA:AA:AA:AA:09"))
        assertEquals(null, phones.all()["AA:AA:AA:AA:AA:09"])
    }

    private val s25 = "AA:AA:AA:AA:AA:25"
    private val androidAuto = setOf(PhoneClassifier.ANDROID_AUTO_BLUETOOTH_UUID)

    /** 2026-12-23: a phone paired in an iPhone setup kept "iPhone" for good and only ever started CarPlay. */
    @Test fun setupsChoiceGivesWayToWhatThePhoneShows() {
        phones.remember(s25, PhoneKind.IPHONE, FactSource.ASSUMED)
        assertEquals(PhoneKind.IPHONE, phones.kindOf(s25))
        phones.learn(s25, PhoneFacts.fromBluetooth("Work phone", androidAuto))
        assertEquals(PhoneKind.ANDROID, phones.kindOf(s25))
        assertEquals("the phone list follows", PhoneKind.ANDROID, phones.all()[s25])
    }

    @Test fun aSessionCorrectsSetupsChoice() {
        phones.remember(s25, PhoneKind.IPHONE, FactSource.ASSUMED)
        phones.remember(s25, PhoneKind.ANDROID)
        assertEquals(Fact(PhoneKind.ANDROID, FactSource.SESSION), phones.kindFactOf(s25))
    }

    @Test fun theDriversChoiceForThisPhoneStays() {
        phones.remember(s25, PhoneKind.IPHONE, FactSource.DRIVER)
        phones.learn(s25, PhoneFacts.fromBluetooth("Galaxy", androidAuto))
        phones.remember(s25, PhoneKind.ANDROID)
        assertEquals(PhoneKind.IPHONE, phones.kindOf(s25))
        phones.remember(s25, PhoneKind.ANDROID, FactSource.DRIVER)
        assertEquals(PhoneKind.ANDROID, phones.kindOf(s25))
    }

    /** CarLink selects every phone it starts CarPlay for in DiPlay, the wrong ones too. */
    @Test fun diplaysSelectedPhoneIsOnlyAnAssumption() {
        RuntimeEnvironment.getApplication().getSharedPreferences("diplay", 0).edit().putString("phone_address", s25).commit()
        assertEquals(Fact(PhoneKind.IPHONE, FactSource.ASSUMED), phones.kindFactOf(s25))
        phones.learn(s25, PhoneFacts.fromBluetooth(null, androidAuto))
        assertEquals(PhoneKind.ANDROID, phones.kindOf(s25))
    }

    /** Test builds stored any brand word as a name guess: it counts no more than the name does now. */
    @Test fun aStoredGuessFromAnAmbiguousNameNoLongerCounts() {
        val facts = RuntimeEnvironment.getApplication().getSharedPreferences("carlink_known_phone_facts", 0)
        facts.edit().putString(s25, "NAME:ANDROID\t\t\t\tNAME:Honor").commit()
        assertNull(phones.kindFactOf(s25))
        facts.edit().putString(s25, "NAME:ANDROID\t\t\t\tNAME:Galaxy S25").commit()
        assertEquals(Fact(PhoneKind.ANDROID, FactSource.NAME), phones.kindFactOf(s25))
    }
}
