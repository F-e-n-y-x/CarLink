package com.carlink.core.connection

import android.app.Application
import com.carlink.core.core.Engine
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class BluetoothRouteMemoryTest {
    private val memory get() = BluetoothRouteMemory(RuntimeEnvironment.getApplication())
    private val phone = "AA:BB:CC:DD:EE:01"

    @Test fun eachEngineKeepsItsLastRoute() {
        assertEquals(null, memory.last(Engine.ANDROID_AUTO))
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.MODULE, null)
        assertEquals(BluetoothRoute.MODULE, memory.last(Engine.ANDROID_AUTO))
        assertEquals(null, memory.last(Engine.CARPLAY))
    }

    @Test fun aPhoneCountsAsTheModulesUntilItConnectsOverThisScreen() {
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.MODULE, phone)
        assertEquals(true, memory.viaModule(phone.lowercase()))
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.OWN, phone)
        assertEquals(false, memory.viaModule(phone))
    }

    @Test fun theRouteWrittenIntoTheEngineIsTheOneRemembered() {
        val env = DeviceEnvironment(RuntimeEnvironment.getApplication())
        try {
            BluetoothRouteMemory.written = null
            env.onReachedOverBluetooth(Engine.ANDROID_AUTO, phone)
            assertEquals("no attempt was written", null, memory.last(Engine.ANDROID_AUTO))
            BluetoothRouteMemory.written = BluetoothRoute.MODULE
            env.onReachedOverBluetooth(Engine.ANDROID_AUTO, null)
            assertEquals(BluetoothRoute.MODULE, memory.last(Engine.ANDROID_AUTO))
            assertEquals("the phone's address is not known", false, memory.viaModule(phone))
            env.onReachedOverBluetooth(Engine.ANDROID_AUTO, phone)
            assertEquals(true, memory.viaModule(phone))
        } finally { BluetoothRouteMemory.written = null }
    }

    @Test fun forgettingAPhoneKeepsWhatTheStereoProved() {
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.MODULE, phone)
        memory.forget(phone)
        assertEquals(false, memory.viaModule(phone))
        assertEquals(BluetoothRoute.MODULE, memory.last(Engine.ANDROID_AUTO))
    }
}
