package com.carlink.core.detect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModulePhoneTest {
    @Test fun theCablesProductNameIsUsedUnlessItIsAStandIn() {
        assertEquals("Xiaomi 13T Pro", ModulePhone.productName(" Xiaomi 13T Pro "))
        listOf(null, "", "  ", "Android", "Android Accessory", "SAMSUNG_Android").forEach { assertEquals(null, ModulePhone.productName(it)) }
    }

    @Test fun aPairedPhoneIsRecognisedByItsNameOrItsModel() {
        fun same(bluetooth: String?, model: String? = null, product: String? = null, name: String? = null) =
            ModulePhone.isSame(bluetooth, model, product, name, "Xiaomi 23078PND5G")
        assertTrue("over the cable", same("xiaomi 13t pro", product = "Xiaomi 13T Pro"))
        assertTrue("its own name", same("Sam's phone", name = "Sam's phone"))
        assertTrue("an earlier session's model", same("Sam's phone", model = "XIAOMI 23078PND5G"))
        assertFalse("another phone", same("Pixel 8", model = "Google Pixel 8", product = "Xiaomi 13T Pro", name = "Android"))
        assertFalse("a generic name says nothing", same("Android", name = "Android"))
        assertFalse("nothing known", same(null))
    }
}
