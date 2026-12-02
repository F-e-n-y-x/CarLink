package com.carlink.core.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneIdentityTest {
    @Test fun genericNames() {
        listOf("iPhone", "iphone", " iPhone (2) ", "", null).forEach { assertTrue("$it", PhoneIdentity.isGeneric(it)) }
        listOf("Sara's iPhone", "Ayush", "iPhone of Sam").forEach { assertFalse(it, PhoneIdentity.isGeneric(it)) }
    }

    @Test fun modelNames() {
        assertEquals("iPhone 12 mini", PhoneIdentity.modelName("iPhone13,1"))
        assertEquals("iPhone 17 Pro", PhoneIdentity.modelName("iPhone18,1"))
        assertNull(PhoneIdentity.modelName("iPhone99,9"))
    }

    @Test fun friendlyName() {
        assertEquals("iPhone 12 mini", PhoneIdentity.iPhoneName("iPhone (2)", "iPhone13,1"))
        assertEquals("Sara's iPhone", PhoneIdentity.iPhoneName("Sara's iPhone", "iPhone13,1"))
        assertEquals("iPhone", PhoneIdentity.iPhoneName("iPhone", "iPhone99,9"))
    }

    @Test fun labelRoutesGenericNamesThroughThePeer() {
        val peer = PhonePeer("iPhone (2)", "iPhone13,1", "26.5.2")
        assertEquals("iPhone 12 mini", PhoneIdentity.label("iPhone (2)", peer))
        assertEquals("iPhone 12 mini", PhoneIdentity.label(null, peer))
        assertEquals("Sara's iPhone", PhoneIdentity.label("Sara's iPhone", peer))
        assertEquals("iPhone (2)", PhoneIdentity.label("iPhone (2)", null))
        assertEquals("Pixel 8", PhoneIdentity.label("Pixel 8", peer))
    }

    @Test fun detail() {
        assertEquals("iPhone 12 mini · iOS 26.5.2", PhonePeer("iPhone", "iPhone13,1", "26.5.2").detail())
        assertEquals("iPhone 12 mini", PhonePeer("iPhone", "iPhone13,1", "").detail())
        assertNull(PhonePeer("iPhone", "", "").detail())
    }
}
