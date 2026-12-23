package com.carlink.core.detect

import android.app.Application
import android.bluetooth.BluetoothManager
import com.carlink.core.core.PhoneKind
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Choosing a phone's type never takes it off the Phones list. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class PhonesListTest {
    private val app = RuntimeEnvironment.getApplication()
    private val adapter = app.getSystemService(BluetoothManager::class.java).adapter
    private val phones = PhonesRepository(app, viaModule = { _, _ -> false })
    private val iphone = "AA:AA:AA:AA:AA:43"

    @Before fun aWiredIphoneThatNeverPaired() {
        KnownPhones(app).rememberPeer(iphone, PhonePeer("Sam's iPhone", "iPhone13,1", "26.5.2"))
    }

    private fun listed() = phones.apply { refresh() }.phones.value.map { it.name to it.kind }

    @Test fun anUnpairedWiredIphoneStaysListedWhateverTypeIsChosen() {
        for (bluetooth in listOf(true, false)) {
            shadowOf(adapter).setEnabled(bluetooth)
            assertEquals(listOf("Sam's iPhone" to PhoneKind.IPHONE), listed())
            phones.setKind(iphone, PhoneKind.ANDROID)
            assertEquals("Bluetooth on: $bluetooth", listOf("Sam's iPhone" to PhoneKind.ANDROID), listed())
            phones.setKind(iphone, PhoneKind.IPHONE)
            assertEquals(listOf("Sam's iPhone" to PhoneKind.IPHONE), listed())
        }
    }

    @Test fun aPhoneThatNeverRanHereIsNotListedWithoutItsPairing() {
        phones.setKind("AA:AA:AA:AA:AA:44", PhoneKind.IPHONE)
        assertEquals(1, listed().size)
        phones.forget(iphone)
        assertEquals(0, listed().size)
    }
}
