package com.carlink.core.detect

import com.carlink.core.core.Engine
import com.carlink.core.core.PhoneKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class KindEvidenceTest {
    private val handsFree = UUID.fromString("0000111f-0000-1000-8000-00805f9b34fb")
    private val iap2 = setOf(handsFree, PhoneClassifier.IAP2_BLUETOOTH_UUID)
    private val aa = setOf(handsFree, PhoneClassifier.ANDROID_AUTO_BLUETOOTH_UUID)
    private val neither = setOf(handsFree)
    private val s25 = "Ayush's S25 Ultra"

    private fun decide(kind: PhoneKind?, source: FactSource = FactSource.ASSUMED, name: String? = null, uuids: Set<UUID> = emptySet()) =
        KindEvidence.decide(kind?.let { Fact(it, source) }, name, uuids)

    @Test fun theStrongestSourceDecides() {
        // Each row's evidence says ANDROID one step above the IPHONE evidence.
        assertEquals("name over setup", PhoneKind.ANDROID, decide(PhoneKind.IPHONE, FactSource.ASSUMED, s25).kind)
        assertEquals("services over name", PhoneKind.ANDROID, decide(null, name = "Sam's iPhone", uuids = aa).kind)
        assertEquals("session over services", PhoneKind.ANDROID, decide(PhoneKind.ANDROID, FactSource.SESSION, "Sam's iPhone", iap2).kind)
        assertEquals("driver over everything", PhoneKind.ANDROID, decide(PhoneKind.ANDROID, FactSource.DRIVER, "Sam's iPhone", iap2).kind)
        assertEquals(PhoneKind.UNKNOWN, decide(null, name = "Work phone", uuids = neither).kind)
    }

    /** The exact case: setup for an iPhone, the Galaxy pairs, its services are not read yet, then they are. */
    @Test fun aGalaxyPairedInAnIphoneSetupIsAndroid() {
        val before = decide(PhoneKind.IPHONE, FactSource.ASSUMED, s25)
        assertEquals(PhoneKind.ANDROID, before.kind)
        assertTrue("worth reading its services", before.weak && before.contradicted)
        assertEquals(PhoneKind.ANDROID, decide(PhoneKind.IPHONE, FactSource.ASSUMED, "Work phone", aa).kind)
        assertEquals("nothing contradicts setup's choice", PhoneKind.IPHONE, decide(PhoneKind.IPHONE, FactSource.ASSUMED, "Work phone", neither).kind)
    }

    @Test fun namesTellTheMakerOrNothing() {
        listOf(s25, "Galaxy S24", "SM-S938B", "Pixel 9 Pro", "OnePlus 12", "Redmi Note 13", "Xiaomi 14", "Z Fold6", "A55", "Moto G84", "moto g")
            .forEach { assertEquals(it, PhoneKind.ANDROID, KindEvidence.fromName(it)) }
        listOf("Sara’s iPhone 15 Pro", "IPHONE", "Kids iPad").forEach { assertEquals(it, PhoneKind.IPHONE, KindEvidence.fromName(it)) }
        listOf(null, "", "Sam", "Work phone", "Mum's 12", "James's 25", "iPhone (was Galaxy)", "Honora", "Class of 2025")
            .forEach { assertNull("$it", KindEvidence.fromName(it)) }
    }

    @Test fun theLogLineNamesEveryPieceOfEvidence() {
        assertEquals("ANDROID from Bluetooth services (stored IPHONE: setup choice; services ANDROID; name ANDROID; contradicted)",
            decide(PhoneKind.IPHONE, FactSource.ASSUMED, s25, aa).describe())
        assertEquals("UNKNOWN from nothing (stored none; services not read; name neutral)", decide(null).describe())
    }

    private fun wrong(engine: Engine, kind: PhoneKind?, source: FactSource, name: String?, uuids: Set<UUID>) =
        KindEvidence.wrongType(engine, kind?.let { Fact(it, source) }, name, uuids)

    @Test fun strongEvidenceSwitchesOnlyATypeNobodyChose() {
        for ((name, uuids) in listOf("Work phone" to aa, s25 to neither, s25 to aa)) {
            val guessed = wrong(Engine.CARPLAY, PhoneKind.IPHONE, FactSource.ASSUMED, name, uuids)!!
            assertEquals(PhoneKind.ANDROID, guessed.likely)
            assertTrue("$name", guessed.autoSwitch)
            val chosen = wrong(Engine.CARPLAY, PhoneKind.IPHONE, FactSource.DRIVER, name, uuids)!!
            assertTrue("$name", chosen.strong && chosen.explicit)
            assertFalse("only offered", chosen.autoSwitch)
        }
        val iphone = wrong(Engine.ANDROID_AUTO, PhoneKind.ANDROID, FactSource.ASSUMED, "Work phone", iap2)!!
        assertEquals(PhoneKind.IPHONE, iphone.likely)
        assertTrue(iphone.autoSwitch)
    }

    @Test fun oneWeakSignalIsOnlyOffered() {
        assertFalse("a name alone", wrong(Engine.CARPLAY, PhoneKind.IPHONE, FactSource.ASSUMED, s25, emptySet())!!.strong)
        // An Android app can publish iAP2's UUID: next to an Android name it is no proof of an iPhone.
        assertFalse(wrong(Engine.ANDROID_AUTO, PhoneKind.ANDROID, FactSource.DRIVER, s25, iap2)!!.strong)
        // The phone had iAP2 before: a record without it now does not outweigh that.
        assertFalse(wrong(Engine.CARPLAY, PhoneKind.IPHONE, FactSource.BLUETOOTH_UUID, s25, neither)!!.strong)
    }

    @Test fun aPhoneOfTheRightKindIsNeverQuestioned() {
        assertNull("CarPlay ran on it", wrong(Engine.CARPLAY, PhoneKind.IPHONE, FactSource.SESSION, s25, neither))
        assertNull("it has iAP2", wrong(Engine.CARPLAY, PhoneKind.IPHONE, FactSource.ASSUMED, "Work phone", iap2))
        assertNull("an iPhone that sent no iAP2 record (#89)", wrong(Engine.CARPLAY, PhoneKind.IPHONE, FactSource.NAME, "Sam's iPhone", neither))
        assertNull("a renamed iPhone without the record", wrong(Engine.CARPLAY, PhoneKind.IPHONE, FactSource.ASSUMED, "Work phone", neither))
        assertNull("nothing known", wrong(Engine.CARPLAY, PhoneKind.IPHONE, FactSource.ASSUMED, "Work phone", emptySet()))
        assertNull(wrong(Engine.ANDROID_AUTO, PhoneKind.ANDROID, FactSource.SESSION, "Work phone", iap2))
    }

    private val oddIphoneNames = listOf("Honor", "Vivo", "Vivo V6", "Pixel", "Galaxy", "Android", "BMW F30", "Audi A45", "Volvo S60", "S25", "Note 12",
        "Nokia 3310", "Lenovo", "Not a Samsung", "S60 Plus", "Ford Galaxy")

    /** iPhones carry any name, and a renamed one may send no iAP2 record (#89, #90): only the driver sends it to Android Auto. */
    @Test fun aBrandWordOrModelCodeInAnIphonesNameIsOnlyOffered() {
        for (name in oddIphoneNames) {
            for (uuids in listOf(emptySet(), neither)) {
                assertEquals("setup's choice stays: $name", PhoneKind.IPHONE, decide(PhoneKind.IPHONE, FactSource.ASSUMED, name, uuids).kind)
                assertEquals("nothing known, so Home asks: $name", PhoneKind.UNKNOWN, decide(null, name = name, uuids = uuids).kind)
                assertNull("not stored as a type: $name", PhoneFacts.fromBluetooth(name, uuids).kind)
                val wrong = wrong(Engine.CARPLAY, PhoneKind.IPHONE, FactSource.ASSUMED, name, uuids)
                assertFalse("$name", wrong?.strong == true)
            }
            assertEquals("offered: $name", PhoneKind.ANDROID, wrong(Engine.CARPLAY, PhoneKind.IPHONE, FactSource.ASSUMED, name, neither)?.likely)
        }
        assertTrue("a hint against the stored type is worth reading its services", decide(PhoneKind.IPHONE, FactSource.ASSUMED, "Honor").contradicted)
    }

    @Test fun anUnambiguousModelNameMaySwitchByItself() {
        for (name in listOf(s25, "Galaxy S25", "Samsung Galaxy A55 5G", "Galaxy Z Fold6", "Galaxy Note 20", "SM-S938B", "Pixel 9 Pro", "S24 FE")) {
            assertEquals(name, PhoneKind.ANDROID, decide(PhoneKind.IPHONE, FactSource.ASSUMED, name).kind)
            assertTrue(name, wrong(Engine.CARPLAY, PhoneKind.IPHONE, FactSource.ASSUMED, name, neither)!!.autoSwitch)
        }
    }

    @Test fun looksLikeNeedsServicesOrAClearNameThatDoNotDisagree() {
        val iap2 = setOf(PhoneClassifier.IAP2_BLUETOOTH_UUID)
        val auto = setOf(PhoneClassifier.ANDROID_AUTO_BLUETOOTH_UUID)
        assertEquals(PhoneKind.IPHONE, KindEvidence.looksLike("Sara", iap2))
        assertEquals(PhoneKind.IPHONE, KindEvidence.looksLike("iPhone 12 mini", emptySet()))
        assertEquals(PhoneKind.ANDROID, KindEvidence.looksLike("Sara", auto + iap2))
        assertEquals(null, KindEvidence.looksLike("Galaxy S25", iap2))
        assertEquals(null, KindEvidence.looksLike("Honor", emptySet()))
        assertEquals(null, KindEvidence.looksLike(null, emptySet()))
    }
}
