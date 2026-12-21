package com.carlink.core.connection

import com.carlink.core.detect.AdapterFacts
import com.carlink.core.detect.ExternalBluetoothProbe
import com.carlink.core.detect.KnownPhoneBond
import com.carlink.core.detect.PortState
import com.carlink.core.detect.StereoBluetooth
import com.carlink.core.detect.StereoBluetoothReport
import com.carlink.core.detect.StereoBluetoothSignal
import org.junit.Assert.assertEquals
import org.junit.Test

/** Home's Bluetooth chooser wins over the probe, in both directions. */
class EffectiveStereoTest {
    private fun report(phoneBondedToAndroid: Boolean): StereoBluetoothReport {
        val signals = listOf(StereoBluetoothSignal.MODULE_SERVICE_ANSWERS, StereoBluetoothSignal.MODULE_SETTING)
        val adapter = AdapterFacts(true, true, true)
        val phones = listOf(KnownPhoneBond(com.carlink.core.core.PhoneKind.IPHONE, phoneBondedToAndroid))
        return StereoBluetoothReport(ExternalBluetoothProbe.classify(signals, adapter, phones), signals, null, emptyMap(),
            emptyMap(), PortState.OPEN, emptyList(), adapter, 1, phones)
    }

    @Test fun androidBluetoothIgnoresTheModule() {
        assertEquals(StereoBluetooth.NONE, DeviceEnvironment.effective(true, false, report(false)))
        assertEquals(StereoBluetooth.ZLINK_DAEMON, DeviceEnvironment.effective(false, false, report(false)))
    }

    @Test fun theStereosModuleIsUsedWhenChosenEvenWithTheIphoneBondedToAndroid() {
        assertEquals(StereoBluetooth.LIKELY_FALSE_POSITIVE, report(true).classification)
        assertEquals(StereoBluetooth.LIKELY_FALSE_POSITIVE, DeviceEnvironment.effective(false, false, report(true)))
        assertEquals(StereoBluetooth.ZLINK_DAEMON, DeviceEnvironment.effective(false, true, report(true)))
        assertEquals(StereoBluetooth.NONE, DeviceEnvironment.effective(true, false, report(true)))
    }

    @Test fun anAndroidPhoneIsKeptByItsModelOnlyWhereTheModuleCarriesIt() { // #97
        val phone = "MODULE:XIAOMI 1" to "Xiaomi 13T Pro"
        assertEquals(phone, DeviceEnvironment.androidModulePhone(StereoBluetooth.ZJ_SOCKET, true, phone))
        assertEquals("module switch off", null, DeviceEnvironment.androidModulePhone(StereoBluetooth.ZJ_SOCKET, false, phone))
        assertEquals("no module", null, DeviceEnvironment.androidModulePhone(StereoBluetooth.NONE, true, phone))
        val thisScreen = DeviceEnvironment.effective(true, false, report(false))
        assertEquals("Home: this screen's Bluetooth", null, DeviceEnvironment.androidModulePhone(thisScreen, true, phone))
    }
}

/** The shared log's Bluetooth line names the choice and the route the next session takes, with why (#109). */
class BluetoothChoiceTest {
    private fun fyt(phoneBondedToAndroid: Boolean = false): StereoBluetoothReport {
        val signals = listOf(StereoBluetoothSignal.FYT_SETTING)
        val adapter = AdapterFacts(true, true, true)
        val phones = listOf(KnownPhoneBond(com.carlink.core.core.PhoneKind.ANDROID, phoneBondedToAndroid))
        return StereoBluetoothReport(ExternalBluetoothProbe.classify(signals, adapter, phones), signals, null, emptyMap(),
            emptyMap(), PortState.CLOSED, emptyList(), adapter, 1, phones)
    }

    private fun assertHas(line: String, vararg parts: String) = parts.forEach { org.junit.Assert.assertTrue("missing '$it' in\n$line", it in line) }

    @Test fun fytWithTheModuleSwitchOnTakesBlink() = assertHas(DeviceEnvironment.bluetoothChoice(false, false, true, fyt()),
        "Home choice=not chosen", "Always use the stereo's Bluetooth=off", "Wireless through the stereo's module=on",
        "probe FYT_MODULE -> FYT_MODULE", "Android Auto route=BLINK (module switch on)", "CarPlay=module FYT_RF_SERIAL")

    @Test fun homesAndroidBluetoothChoiceIsTheReasonForNormal() = assertHas(DeviceEnvironment.bluetoothChoice(true, false, true, fyt()),
        "Home choice=this screen's", "Wireless through the stereo's module=on (overridden by Home: this screen's Bluetooth)",
        "probe FYT_MODULE -> NONE", "route=NORMAL (Home: this screen's Bluetooth), CarPlay=this screen's Bluetooth")

    @Test fun theModuleSwitchOffBlocksWireless() = assertHas(DeviceEnvironment.bluetoothChoice(false, false, false, fyt()),
        "route=NORMAL (module switch off), wireless blocked", "CarPlay=this screen's Bluetooth, wireless blocked")

    @Test fun theStereosChoiceUsesTheModuleDespiteABondedPhone() {
        assertHas(DeviceEnvironment.bluetoothChoice(false, false, true, fyt(phoneBondedToAndroid = true)),
            "probe LIKELY_FALSE_POSITIVE -> LIKELY_FALSE_POSITIVE", "route=NORMAL (a known phone is bonded to this screen's Bluetooth)")
        assertHas(DeviceEnvironment.bluetoothChoice(false, true, true, fyt(phoneBondedToAndroid = true)),
            "Home choice=the stereo's", "-> FYT_MODULE", "route=BLINK (module switch on)")
    }

    @Test fun noModuleIsSaidPlainly() {
        val none = StereoBluetoothReport(StereoBluetooth.NONE, emptyList(), null, emptyMap(), emptyMap(), PortState.CLOSED,
            emptyList(), AdapterFacts(true, true, true), 0, emptyList())
        assertHas(DeviceEnvironment.bluetoothChoice(false, false, true, none), "route=NORMAL (no module found), CarPlay=this screen's Bluetooth")
    }
}
