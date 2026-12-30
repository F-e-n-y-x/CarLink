package com.carlink.core.settings

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class CarBrandTest {
    private val prefs get() = RuntimeEnvironment.getApplication().getSharedPreferences(CarBrandStore.PREFS, Context.MODE_PRIVATE)
    private var detected = VehicleProfile.GENERIC
    private fun store() = CarBrandStore(prefs) { detected }

    @Before fun clear() { prefs.edit().clear().commit() }

    @Test fun onlyBydImpliesTheBydProfile() {
        assertEquals(listOf(CarBrand.BYD), CarBrand.entries.filter { it.profile == VehicleProfile.BYD_DILINK })
        CarBrand.entries.filter { it != CarBrand.BYD }.forEach { assertEquals(it.name, VehicleProfile.GENERIC, it.profile) }
    }

    @Test fun mazdaIsAChooseableGenericCarBrand() {
        assertEquals("Mazda", CarBrand.MAZDA.displayName)
        assertEquals(VehicleProfile.GENERIC, CarBrand.MAZDA.profile)
        assertFalse(CarBrand.MAZDA.luxury)
        assertFalse(CarBrand.MAZDA.motorcycle)
    }

    @Test fun dsIsAChooseableGenericCarBrand() {
        assertEquals("DS", CarBrand.DS.displayName)
        assertEquals(VehicleProfile.GENERIC, CarBrand.DS.profile)
        assertTrue(CarBrand.DS.luxury)
        assertFalse(CarBrand.DS.motorcycle)
    }

    @Test fun popularBrandsComeFirstThenLuxuryThenOther() {
        val all = CarBrand.entries
        assertEquals(CarBrand.MARUTI_SUZUKI, all.first())
        assertEquals(CarBrand.OTHER, all.last())
        val firstLuxury = all.indexOfFirst { it.luxury }
        val firstMotorcycle = all.indexOfFirst { it.motorcycle }
        assertTrue(all.subList(firstLuxury, firstMotorcycle).all { it.luxury })
        assertTrue(all.drop(firstMotorcycle).dropLast(1).all { it.motorcycle })
        assertTrue(all.indexOf(CarBrand.BYD) < firstLuxury)
    }

    @Test fun nothingChosenFallsBackToDetection() {
        assertNull(store().chosen())
        assertEquals(VehicleProfile.GENERIC, store().profile())
        detected = VehicleProfile.BYD_DILINK
        assertNull(store().chosen())
        assertEquals(VehicleProfile.BYD_DILINK, store().profile())
        assertEquals(CarBrand.BYD, CarBrand.detected(VehicleProfile.BYD_DILINK))
        assertNull(CarBrand.detected(VehicleProfile.GENERIC))
    }

    @Test fun legacyBydProfileMigratesToBydBrand() {
        prefs.edit().putString(CarBrandStore.KEY_LEGACY_PROFILE, "BYD_DILINK").commit()
        assertEquals(CarBrand.BYD, store().chosen())
        assertEquals(VehicleProfile.BYD_DILINK, store().profile())
        assertEquals("BYD", prefs.getString(CarBrandStore.KEY_BRAND, null))
        assertFalse(prefs.contains(CarBrandStore.KEY_LEGACY_PROFILE))
    }

    @Test fun legacyGenericProfileMigratesToOtherEvenOnADetectedByd() {
        detected = VehicleProfile.BYD_DILINK
        prefs.edit().putString(CarBrandStore.KEY_LEGACY_PROFILE, "GENERIC").commit()
        assertEquals(CarBrand.OTHER, store().chosen())
        assertEquals(VehicleProfile.GENERIC, store().profile())
    }

    @Test fun unreadableValuesCountAsNotChosen() {
        prefs.edit().putString(CarBrandStore.KEY_LEGACY_PROFILE, "FYT").commit()
        assertNull(store().chosen())
        prefs.edit().putString(CarBrandStore.KEY_BRAND, "DELOREAN").commit()
        assertNull(store().chosen())
    }

    @Test fun aStoredBrandWinsOverALegacyProfile() {
        prefs.edit().putString(CarBrandStore.KEY_BRAND, "HYUNDAI").putString(CarBrandStore.KEY_LEGACY_PROFILE, "BYD_DILINK").commit()
        assertEquals(CarBrand.HYUNDAI, store().chosen())
    }

    @Test fun setReportsAChangeOnlyWhenTheProfileChanges() {
        assertFalse("generic to Hyundai keeps the generic profile", store().set(CarBrand.HYUNDAI))
        assertEquals(CarBrand.HYUNDAI, store().chosen())
        assertFalse(store().set(CarBrand.TATA))
        assertTrue("Tata to BYD turns on the BYD profile", store().set(CarBrand.BYD))
        assertFalse(store().set(CarBrand.BYD))
        assertTrue(store().set(CarBrand.OTHER))
        assertEquals(VehicleProfile.GENERIC, store().profile())
    }

    @Test fun choosingBydOnADetectedBydIsNoChange() {
        detected = VehicleProfile.BYD_DILINK
        assertFalse(store().set(CarBrand.BYD))
        assertTrue(store().set(CarBrand.KIA))
    }
}
