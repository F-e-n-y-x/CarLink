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
class PhoneFactsTest {
    private val iap2 = setOf(PhoneClassifier.IAP2_BLUETOOTH_UUID)
    private val aa = setOf(PhoneClassifier.ANDROID_AUTO_BLUETOOTH_UUID)
    private val session = PhonePeer("Ayush's iPhone", "iPhone13,1", "26.5.2")

    @Test fun aFactBeatsANameGuess() {
        val guess = PhoneFacts.fromBluetooth("My iPhone", emptySet())
        assertEquals(FactSource.NAME, guess.kind!!.source)
        val fact = guess.merge(PhoneFacts.fromBluetooth("My iPhone", iap2))
        assertEquals(Fact(PhoneKind.IPHONE, FactSource.BLUETOOTH_UUID), fact.kind)
        assertEquals("Apple", fact.maker!!.value)
    }

    @Test fun aWeakerSourceNeverOverwritesAStrongerOne() {
        val strong = PhoneFacts().merge(PhoneFacts.fromCarPlay(session))
        val merged = strong.merge(PhoneFacts.fromBluetooth("iPhone", iap2)).merge(PhoneFacts(kind = Fact(PhoneKind.ANDROID, FactSource.ASSUMED)))
        assertEquals(Fact(PhoneKind.IPHONE, FactSource.SESSION), merged.kind)
        assertEquals("iPhone 12 mini", merged.modelLabel())
    }

    @Test fun aStrongerSourceOverwritesAWeakerOne() {
        val driver = PhoneFacts(kind = Fact(PhoneKind.ANDROID, FactSource.DRIVER))
        assertEquals("the driver's own choice stays", PhoneKind.ANDROID, driver.merge(PhoneFacts.fromBluetooth(null, iap2)).kind!!.value)
        assertEquals("they can change it", PhoneKind.IPHONE, driver.merge(PhoneFacts(kind = Fact(PhoneKind.IPHONE, FactSource.DRIVER))).kind!!.value)
        val assumed = PhoneFacts(kind = Fact(PhoneKind.IPHONE, FactSource.ASSUMED))
        assertEquals(PhoneKind.ANDROID, assumed.merge(PhoneFacts.fromBluetooth("Pixel 9", emptySet())).kind!!.value)
        assertEquals(PhoneKind.ANDROID, PhoneFacts.fromBluetooth("iPhone", emptySet()).merge(driver).kind!!.value)
    }

    @Test fun aGenericValueNeverReplacesARealOne() {
        val real = PhoneFacts.fromCarPlay(session)
        val merged = real.merge(PhoneFacts(name = Fact("iPhone (2)", FactSource.SESSION), model = Fact("iPhone", FactSource.SESSION)))
            .merge(PhoneFacts.fromAndroidAuto("Android", "not_reported").copy(kind = null))
        assertEquals("Ayush's iPhone", merged.name!!.value)
        assertEquals("iPhone13,1", merged.model!!.value)
    }

    @Test fun unknownKindIsNeverStored() {
        assertNull(PhoneFacts().merge(PhoneFacts(kind = Fact(PhoneKind.UNKNOWN, FactSource.SESSION))).kind)
        assertNull(PhoneFacts.fromBluetooth("Work phone", emptySet()).kind)
    }

    @Test fun androidAutoGivesTheKindAndWhateverTheModelSays() {
        val f = PhoneFacts.fromBluetooth("Pixel", aa).merge(PhoneFacts.fromAndroidAuto("Ayush's S25 Ultra", "Galaxy S25 Ultra"))
        assertEquals(Fact(PhoneKind.ANDROID, FactSource.SESSION), f.kind)
        assertEquals("Galaxy S25 Ultra", f.modelLabel())
        assertEquals("Galaxy S25 Ultra", f.detail())
    }

    @Test fun usbIdsGiveMakerAndKindButAccessoryModeNamesNoMaker() {
        val iphone = PhoneFacts.fromUsb(PhoneClassifier.UsbDeviceInfo(0x05AC, 0x12A8, emptyList(), "iPhone"), "Apple Inc.")
        assertEquals(Fact(PhoneKind.IPHONE, FactSource.USB), iphone.kind)
        assertNull(iphone.model)
        val samsung = PhoneFacts.fromUsb(PhoneClassifier.UsbDeviceInfo(0x04E8, 0x6860,
            listOf(PhoneClassifier.UsbInterfaceInfo(0xFF, 0x42, 0x01)), "SM-S938B"), null)
        assertEquals("Samsung", samsung.maker!!.value)
        assertEquals("SM-S938B", samsung.model!!.value)
        val aoa = PhoneFacts.fromUsb(PhoneClassifier.UsbDeviceInfo(0x18D1, 0x2D01, emptyList(), "Android Accessory"), null)
        assertEquals(PhoneKind.ANDROID, aoa.kind!!.value)
        assertNull(aoa.maker) // Google's id is every phone's id in accessory mode
        assertNull(aoa.model)
    }

    @Test fun encodeDecodeRoundTrips() {
        val f = PhoneFacts.fromCarPlay(session)
        assertEquals(f, PhoneFacts.decode(f.encode()))
    }

    @Test fun knownPhonesKeepsTheStrongestFacts() {
        val phones = KnownPhones(RuntimeEnvironment.getApplication())
        val a = "AA:BB:CC:DD:EE:01"
        phones.rememberName(a, "iPhone")
        phones.learn(a, PhoneFacts.fromBluetooth("iPhone", iap2))
        phones.rememberPeer(a, session)
        phones.rememberName(a, "iPhone (2)")
        phones.remember(a, PhoneKind.ANDROID, FactSource.ASSUMED) // setup's default does not beat the phone's own word
        val facts = phones.factsOf(a)
        assertEquals("Ayush's iPhone", facts.name!!.value)
        assertEquals("iPhone 12 mini · iOS 26.5.2", facts.detail())
        assertEquals(PhoneKind.IPHONE, phones.kindOf(a))
        phones.remember(a, PhoneKind.ANDROID, FactSource.DRIVER)
        assertEquals("a type the driver chose for this phone wins", PhoneKind.ANDROID, phones.kindOf(a))
    }

    @Test fun olderIPhonesHaveNames() {
        assertEquals("iPhone 8 Plus", PhoneIdentity.modelName("iPhone10,2"))
        assertEquals("iPhone 8", PhoneIdentity.modelName("iPhone10,4"))
        assertEquals("iPhone X", PhoneIdentity.modelName("iPhone10,6"))
        assertEquals("iPhone XR", PhoneIdentity.modelName("iPhone11,8"))
        assertEquals("iPhone SE (2nd gen)", PhoneIdentity.modelName("iPhone12,8"))
        assertEquals("iPhone SE (3rd gen)", PhoneIdentity.modelName("iPhone14,6"))
    }

    @Test fun aWiredPhoneIsKnownByItsBluetoothIdWithoutBluetooth() { // iPhone 12 mini over USB, tablet Bluetooth off
        val phones = KnownPhones(RuntimeEnvironment.getApplication())
        phones.rememberPeer("a8:4a:28:1e:fa:43", PhonePeer("iPhone (2)", "iPhone13,1", "26.5.2"))
        val facts = phones.factsOf("A8:4A:28:1E:FA:43")
        assertEquals(PhoneKind.IPHONE, facts.kind!!.value)
        assertEquals("iPhone 12 mini · iOS 26.5.2", facts.detail())
        assertEquals("iPhone 12 mini", phones.nameOf("A8:4A:28:1E:FA:43"))
        assertEquals(setOf("A8:4A:28:1E:FA:43"), phones.allFacts().keys)
    }

    @Test fun thatAPhoneRanASessionIsKeptWhenTheDriverChoosesItsType() {
        val phones = KnownPhones(RuntimeEnvironment.getApplication())
        val a = "AA:BB:CC:DD:EE:02"
        phones.rememberPeer(a, session)
        assertEquals(PhoneKind.IPHONE, phones.factsOf(a).session)
        phones.remember(a, PhoneKind.ANDROID, FactSource.DRIVER)
        phones.learn(a, PhoneFacts.fromBluetooth("iPhone", iap2))
        assertEquals(Fact(PhoneKind.ANDROID, FactSource.DRIVER), phones.factsOf(a).kind)
        assertEquals("what ran is not who chose", PhoneKind.IPHONE, phones.factsOf(a).session)
        phones.remember(a, PhoneKind.ANDROID)
        assertEquals("the latest session", PhoneKind.ANDROID, phones.factsOf(a).session)
        assertNull(PhoneFacts.fromBluetooth("iPhone", iap2).session)
    }

    /** Entries saved before the session was kept by itself. */
    @Test fun olderEntriesStillTellThatASessionRan() {
        assertEquals(PhoneKind.IPHONE, PhoneFacts.decode("SESSION:IPHONE\tSESSION:Apple\t\t\t").session)
        assertEquals("a session that named the phone", PhoneKind.ANDROID, PhoneFacts.decode("SESSION:ANDROID\t\t\t\tSESSION:Sam's phone").session)
        assertEquals("a session, then the driver's choice", PhoneKind.IPHONE,
            PhoneFacts.decode("DRIVER:ANDROID\tSESSION:Apple\tSESSION:iPhone13,1\tSESSION:iOS 26.5.2\tSESSION:Sam's iPhone").session)
        assertEquals(PhoneKind.ANDROID, PhoneFacts.decode("DRIVER:ANDROID\t\tSESSION:Galaxy S25 Ultra\t\t").session)
        assertNull(PhoneFacts.decode("DRIVER:ANDROID\tUSB:Samsung\tUSB:SM-S938B\t\tNAME:S25").session)
    }

    /** Test builds since 2026-12-04 saved what a phone showed when it paired as if a session had run. */
    @Test fun anOldPairingRecordIsBluetoothEvidenceNotASession() {
        val old = PhoneFacts.decode("SESSION:ANDROID\t\t\t\tNAME:Work phone")
        assertEquals(Fact(PhoneKind.ANDROID, FactSource.BLUETOOTH_UUID), old.kind)
        assertNull(old.session)
        val phones = KnownPhones(RuntimeEnvironment.getApplication())
        val stored = RuntimeEnvironment.getApplication().getSharedPreferences("carlink_known_phone_facts", 0)
        val a = "AA:BB:CC:DD:EE:03"
        stored.edit().putString(a, "SESSION:ANDROID\t\t\t\t").commit()
        assertNull(phones.factsOf(a).session)
        assertNull(phones.allFacts().getValue(a).session)
        // A wireless connection left its path behind: this one did run.
        com.carlink.core.connection.PathMemory(RuntimeEnvironment.getApplication())
            .remember(com.carlink.core.core.Engine.ANDROID_AUTO, a, com.carlink.core.settings.WirelessPath.WIFI_DIRECT)
        assertEquals(PhoneKind.ANDROID, phones.factsOf(a).session)
        assertEquals(FactSource.SESSION, phones.allFacts().getValue(a).kind!!.source)
        phones.remember("AA:BB:CC:DD:EE:04", PhoneKind.ANDROID)
        assertEquals("what is saved now stays a session", PhoneKind.ANDROID, phones.factsOf("AA:BB:CC:DD:EE:04").session)
    }

    /** CarPlay reports the phone on its network thread while the phone list learns from Bluetooth. */
    @Test fun factsLearnedAtTheSameTimeAreAllKept() {
        val app = RuntimeEnvironment.getApplication()
        fun fact(value: String) = Fact(value, FactSource.SESSION)
        val parts = listOf(PhoneFacts(kind = Fact(PhoneKind.IPHONE, FactSource.SESSION)), PhoneFacts(maker = fact("Apple")),
            PhoneFacts(model = fact("iPhone13,1")), PhoneFacts(osVersion = fact("iOS 26.5.2")))
        val pool = java.util.concurrent.Executors.newFixedThreadPool(parts.size)
        try {
            repeat(500) { round ->
                val ready = java.util.concurrent.atomic.AtomicInteger()
                parts.map { part ->
                    pool.submit {
                        val phones = KnownPhones(app)
                        ready.incrementAndGet()
                        while (ready.get() < parts.size) Thread.onSpinWait() // a barrier wakes them one after the other
                        phones.learn("ROUND:$round", part)
                    }
                }.forEach { it.get() }
                assertEquals("round $round", parts.reduce(PhoneFacts::merge), KnownPhones(app).factsOf("ROUND:$round"))
            }
        } finally { pool.shutdown() }
    }
}
