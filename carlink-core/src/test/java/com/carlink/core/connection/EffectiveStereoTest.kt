package com.carlink.core.connection

import com.carlink.core.core.Engine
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

    // #183: the phone connected over the module, was also paired with Android, and the next start used Android's radio.
    @Test fun aModuleThatLastReachedThePhoneIsKeptDespiteTheBond() {
        assertEquals(StereoBluetooth.ZLINK_DAEMON, DeviceEnvironment.effective(false, false, report(true), BluetoothRoute.MODULE))
        assertEquals("Home's choice wins", StereoBluetooth.NONE, DeviceEnvironment.effective(true, false, report(true), BluetoothRoute.MODULE))
    }

    @Test fun aModuleThatIsGoneForGoodGivesWayToTheBond() {
        val markersOnly = report(true).copy(signals = listOf(StereoBluetoothSignal.MODULE_SETTING), daemonPort = PortState.CLOSED)
        assertEquals("still starting", StereoBluetooth.EXTERNAL_UNKNOWN,
            DeviceEnvironment.effective(false, false, markersOnly, BluetoothRoute.MODULE, settled = false))
        assertEquals(StereoBluetooth.LIKELY_FALSE_POSITIVE,
            DeviceEnvironment.effective(false, false, markersOnly, BluetoothRoute.MODULE, settled = true))
    }

    @Test fun thisScreensBluetoothThatLastReachedThePhoneIsKept() {
        assertEquals(StereoBluetooth.LIKELY_FALSE_POSITIVE, DeviceEnvironment.effective(false, false, report(true), BluetoothRoute.OWN))
        // Bluetooth still off after a boot: no bond is readable, and the probe says "module".
        val booting = report(false).copy(adapter = AdapterFacts(true, false, true))
        assertEquals(StereoBluetooth.LIKELY_FALSE_POSITIVE, DeviceEnvironment.effective(false, false, booting, BluetoothRoute.OWN))
        assertEquals("the driver chose the stereo's", StereoBluetooth.ZLINK_DAEMON,
            DeviceEnvironment.effective(false, true, report(true), BluetoothRoute.OWN))
        assertEquals("no phone is paired with this screen any more", StereoBluetooth.ZLINK_DAEMON,
            DeviceEnvironment.effective(false, false, report(false), BluetoothRoute.OWN))
        val ordinary = report(true).copy(classification = StereoBluetooth.NONE, signals = emptyList())
        assertEquals(StereoBluetooth.NONE, DeviceEnvironment.effective(false, false, ordinary, BluetoothRoute.OWN))
    }

    @Test fun theOtherBluetoothIsTriedOnlyWhereTheTwoCompete() {
        fun other(report: StereoBluetoothReport = report(true), engine: Engine = Engine.ANDROID_AUTO, android: Boolean = false,
                  stereo: Boolean = false, moduleOn: Boolean = true, overModule: Boolean = false, before: BluetoothRoute? = null, paired: Boolean? = true) =
            DeviceEnvironment.routeWorthTrying(engine, android, stereo, moduleOn, report, overModule, before, paired)
        assertEquals(BluetoothRoute.MODULE, other())
        assertEquals(BluetoothRoute.MODULE, other(engine = Engine.CARPLAY))
        assertEquals("CarPlay needs the module switch", null, other(engine = Engine.CARPLAY, moduleOn = false))
        assertEquals("this screen reached it, and is still paired", null, other(before = BluetoothRoute.OWN))
        assertEquals("not paired here any more", BluetoothRoute.MODULE, other(before = BluetoothRoute.OWN, paired = false))
        assertEquals(BluetoothRoute.OWN, other(overModule = true))
        assertEquals("pairings not readable", BluetoothRoute.OWN, other(overModule = true, paired = null))
        assertEquals("own Bluetooth cannot reach it", null, other(overModule = true, paired = false))
        for (over in listOf(true, false)) {
            assertEquals("the driver chose this screen's", null, other(android = true, overModule = over))
            assertEquals("the driver chose the stereo's", null, other(stereo = true, overModule = over))
            assertEquals("no known phone is paired with Android", null, other(report(false), overModule = over))
        }
        val markersOnly = report(true).copy(signals = listOf(StereoBluetoothSignal.MODULE_SETTING), daemonPort = PortState.CLOSED)
        assertEquals("no daemon answers", null, other(markersOnly))
    }

    /** Any app can listen on the port and would be handed the Wi-Fi password; a system property or device node it cannot fake. */
    @Test fun anOpenPortAloneNeverGetsTheAutomaticTry() {
        fun worth(vararg signals: StereoBluetoothSignal, stereo: Boolean = false) = report(true).copy(signals = signals.toList()).let {
            assertEquals(StereoBluetooth.ZLINK_DAEMON, it.moduleOnly)
            DeviceEnvironment.routeWorthTrying(Engine.ANDROID_AUTO, false, stereo, true, it, false, null, true) != null
        }
        val answers = StereoBluetoothSignal.MODULE_SERVICE_ANSWERS
        assertEquals(false, worth(answers))
        assertEquals("rw.zlink.bt.type=extra", true, worth(answers, StereoBluetoothSignal.MODULE_SETTING))
        assertEquals("/dev/rf_serial", true, worth(answers, StereoBluetoothSignal.MODULE_SERIAL_PORT))
        assertEquals("signs of another module, FYT's", false,
            worth(answers, StereoBluetoothSignal.FYT_SETTING, StereoBluetoothSignal.FYT_SERIAL_PORT))
        // The driver's own choice of the module needs no second sign.
        assertEquals(StereoBluetooth.ZLINK_DAEMON, DeviceEnvironment.effective(false, true, report(true).copy(signals = listOf(answers))))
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

    @Test fun theLastSessionsBluetoothIsNamedAsTheReason() {
        assertHas(DeviceEnvironment.bluetoothChoice(false, false, true, fyt(phoneBondedToAndroid = true), { BluetoothRoute.MODULE }),
            "probe LIKELY_FALSE_POSITIVE -> FYT_MODULE", "route=BLINK (a phone last connected over the module)", "CarPlay=module FYT_RF_SERIAL")
        assertHas(DeviceEnvironment.bluetoothChoice(false, false, true, fyt(phoneBondedToAndroid = true), { BluetoothRoute.OWN }),
            "route=NORMAL (a phone last connected over this screen's Bluetooth)")
        assertHas(DeviceEnvironment.bluetoothChoice(false, false, true, fyt(phoneBondedToAndroid = true),
            { if (it == Engine.CARPLAY) BluetoothRoute.MODULE else null }),
            "route=NORMAL (a known phone is bonded to this screen's Bluetooth)", "CarPlay=module FYT_RF_SERIAL")
    }

    @Test fun noModuleIsSaidPlainly() {
        val none = StereoBluetoothReport(StereoBluetooth.NONE, emptyList(), null, emptyMap(), emptyMap(), PortState.CLOSED,
            emptyList(), AdapterFacts(true, true, true), 0, emptyList())
        assertHas(DeviceEnvironment.bluetoothChoice(false, false, true, none), "route=NORMAL (no module found), CarPlay=this screen's Bluetooth")
    }
}
