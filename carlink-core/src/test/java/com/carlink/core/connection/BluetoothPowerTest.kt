package com.carlink.core.connection

import android.app.Application
import android.bluetooth.BluetoothAdapter
import com.carlink.core.settings.CarLinkPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** "Turn on Bluetooth" (#255): only when the driver asked for it, and only where Android allows it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class BluetoothPowerTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @Suppress("DEPRECATION")
    private val adapter get() = BluetoothAdapter.getDefaultAdapter()

    private fun after(wanted: Boolean): Boolean {
        shadowOf(adapter).setEnabled(false)
        CarLinkPreferences(app).turnBluetoothOn = wanted
        BluetoothPower.turnOnIfWanted(app, "a test")
        return adapter.isEnabled
    }

    @Test fun offByDefault() = assertFalse(CarLinkPreferences(app).turnBluetoothOn)
    @Test fun turnsBluetoothOnOnlyWhenAsked() { assertFalse(after(false)); assertTrue(after(true)) }
    @Test @Config(sdk = [31]) fun withoutThePermissionNothingHappens() = assertFalse(after(true))
    @Test @Config(sdk = [33]) fun android13RefusesItSoNothingIsTried() = assertFalse(after(true))
    @Test fun offeredUpToAndroid12() = assertEquals(listOf(true, true, false), listOf(29, 32, 33).map(BluetoothPower::possible))
}
