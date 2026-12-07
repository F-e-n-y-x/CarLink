package com.carlink.core.detect

import com.carlink.core.core.Engine
import com.carlink.core.core.PhoneKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNamesTest {
    @Test fun phonesWithTheSameNameGetTheirAddressEnding() {
        val list = PhonesRepository.distinguishSameNames(listOf(
            PairedPhone("A8:4A:28:1E:FA:43", "iPhone", PhoneKind.IPHONE, false),
            PairedPhone("28:FF:3C:14:84:19", "iPhone", PhoneKind.IPHONE, false),
            PairedPhone("5C:51:36:59:85:86", "Ayush's S25 Ultra", PhoneKind.ANDROID, false),
        ))
        assertEquals(listOf("iPhone · …FA:43", "iPhone · …84:19", "Ayush's S25 Ultra"), list.map { it.name })
        assertEquals(listOf("iPhone", "iPhone", "Ayush's S25 Ultra"), list.map(PhonesRepository::baseName))
    }

    private val list = PhonesRepository.distinguishSameNames(listOf(
        PairedPhone("A8:4A:28:1E:FA:43", "iPhone", PhoneKind.IPHONE, false),
        PairedPhone("28:FF:3C:14:84:19", "iPhone", PhoneKind.IPHONE, false),
        PairedPhone("5C:51:36:59:85:86", "Pixel 8", PhoneKind.ANDROID, false),
        PairedPhone("5C:51:36:59:85:87", "Sara's iPhone", PhoneKind.IPHONE, false),
    ))

    private fun running(address: String?, name: String?, engine: Engine?) =
        list.filter { PhonesRepository.isSessionPhone(it, address, name, engine) }.map { it.address }

    /** A wireless session names its phone by address: only that one of two same-named iPhones is the running one. */
    @Test fun aWirelessSessionIsMatchedByAddressNotByTheListedName() {
        assertEquals(listOf("A8:4A:28:1E:FA:43"), running("a8:4a:28:1e:fa:43", "iPhone", Engine.CARPLAY))
        assertEquals(listOf("5C:51:36:59:85:87"), running("5C:51:36:59:85:87", "Sara's iPhone", Engine.CARPLAY))
    }

    /**
     * A cable session has no address and the session's name has no address ending: the phone it
     * runs is still found, so Home returns to the projection instead of switching to it wirelessly.
     */
    @Test fun aCableSessionIsMatchedByTheNameBeforeTheAddressEnding() {
        assertEquals(listOf("A8:4A:28:1E:FA:43", "28:FF:3C:14:84:19"), running(null, "iPhone", Engine.CARPLAY))
        assertEquals(listOf("5C:51:36:59:85:87"), running(null, "Sara's iPhone", Engine.CARPLAY))
        assertEquals(listOf("5C:51:36:59:85:86"), running(null, "Pixel 8", Engine.ANDROID_AUTO))
        // Only a phone of the session's kind.
        assertEquals(emptyList<String>(), running(null, "Pixel 8", Engine.CARPLAY))
        // No session, or one with no name: no phone.
        assertEquals(emptyList<String>(), running(null, null, null))
    }

    private fun certain(address: String?, name: String?, engine: Engine?) =
        list.filter { PhonesRepository.isCertainlySessionPhone(it, list, address, name, engine) }.map { it.address }

    /** Forget & re-pair ends the session only for a phone that is certainly the running one. */
    @Test fun onlyACertainMatchCountsBeforeEndingTheSession() {
        // An address names exactly one phone.
        assertEquals(listOf("A8:4A:28:1E:FA:43"), certain("A8:4A:28:1E:FA:43", "iPhone", Engine.CARPLAY))
        // A cable session whose name fits two listed phones: neither is certain.
        assertEquals(emptyList<String>(), certain(null, "iPhone", Engine.CARPLAY))
        // A cable session whose name fits one listed phone: that one.
        assertEquals(listOf("5C:51:36:59:85:87"), certain(null, "Sara's iPhone", Engine.CARPLAY))
        assertEquals(listOf("5C:51:36:59:85:86"), certain(null, "Pixel 8", Engine.ANDROID_AUTO))
        assertEquals(emptyList<String>(), certain(null, null, null))
    }

    @Test fun aNameThatOnlyLooksSuffixedIsNotShortened() {
        val phone = PairedPhone("11:22:33:44:55:66", "iPhone · …FA:43", PhoneKind.IPHONE, false)
        assertEquals("iPhone · …FA:43", PhonesRepository.baseName(phone))
        assertFalse(PhonesRepository.isSessionPhone(phone, null, "iPhone", Engine.CARPLAY))
        assertTrue(PhonesRepository.isSessionPhone(phone, null, "iPhone · …FA:43", Engine.CARPLAY))
    }
}
