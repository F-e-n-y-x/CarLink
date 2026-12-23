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
    private val other = "AA:BB:CC:DD:EE:02"

    @Test fun eachEngineKeepsItsLastRoute() {
        assertEquals(null, memory.last(Engine.ANDROID_AUTO))
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.MODULE, null)
        assertEquals(BluetoothRoute.MODULE, memory.last(Engine.ANDROID_AUTO))
        assertEquals(null, memory.last(Engine.CARPLAY))
    }

    @Test fun eachPhoneKeepsItsOwnRoute() {
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.MODULE, phone)
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.OWN, other)
        assertEquals(BluetoothRoute.MODULE, memory.of(phone.lowercase()))
        assertEquals(BluetoothRoute.OWN, memory.of(other))
        assertEquals("a phone not seen yet", null, memory.of("AA:BB:CC:DD:EE:03"))
        assertEquals(null, memory.of(null))
    }

    @Test fun anUnconfirmedPhoneLosesARecordTheSessionContradicts() {
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.OWN, phone)
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.MODULE, null, asked = phone)
        assertEquals(null, memory.of(phone))
        assertEquals(BluetoothRoute.MODULE, memory.last(Engine.ANDROID_AUTO))
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.MODULE, phone)
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.MODULE, null, asked = phone)
        assertEquals("it agrees", BluetoothRoute.MODULE, memory.of(phone))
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
        } finally { BluetoothRouteMemory.written = null }
    }

    @Test fun forgettingAPhoneClearsWhatItTaught() {
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.MODULE, phone)
        memory.forget(other)
        assertEquals(BluetoothRoute.MODULE, memory.last(Engine.ANDROID_AUTO))
        memory.forget(phone.lowercase())
        assertEquals(null, memory.of(phone))
        assertEquals("the engine's route came from it", null, memory.last(Engine.ANDROID_AUTO))
        memory.remember(Engine.CARPLAY, BluetoothRoute.MODULE, null, asked = phone)
        memory.forget(phone)
        assertEquals("asked for, though never confirmed", null, memory.last(Engine.CARPLAY))
    }

    @Test fun clearingStartsTheJudgementAfresh() {
        memory.remember(Engine.ANDROID_AUTO, BluetoothRoute.MODULE, phone)
        memory.clear()
        assertEquals(null, memory.last(Engine.ANDROID_AUTO))
        assertEquals(null, memory.of(phone))
    }
}
