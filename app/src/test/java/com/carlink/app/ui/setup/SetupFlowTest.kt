package com.carlink.app.ui.setup

import com.carlink.core.core.LinkState
import com.carlink.core.core.LinkStage
import com.carlink.core.core.Engine
import com.carlink.core.connection.CarPlayPreflight
import com.carlink.core.core.PhoneKind
import com.carlink.core.detect.Confidence
import com.carlink.core.detect.Fact
import com.carlink.core.detect.FactSource
import com.carlink.core.detect.HostFacts
import com.carlink.core.detect.HostKind
import com.carlink.core.detect.PhoneFacts
import com.carlink.core.settings.CarBrand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupFlowTest {
    private fun host(kind: HostKind, c: Confidence) = HostFacts(kind, c, emptyList())
    private fun phone(kind: PhoneKind, source: FactSource) = PhoneFacts(kind = Fact(kind, source))

    @Test fun eightScreensInFourChapters() {
        assertEquals(listOf("LANGUAGE", "HELLO", "DEVICE", "PHONE", "ALLOW", "PAIR", "CONNECT", "DONE"), SetupStep.entries.map { it.name })
        assertEquals(listOf(null, null, 0, 1, 2, 2, 2, 3), SetupStep.entries.map { SetupFlow.chapterIndex(it) })
        assertEquals(4, Chapter.entries.size)
    }

    @Test fun nextWalksInOrderAndBackStopsAtTheEntry() {
        assertEquals(SetupStep.DEVICE, SetupFlow.next(SetupStep.HELLO))
        assertEquals(SetupStep.DONE, SetupFlow.next(SetupStep.DONE))
        assertEquals(SetupStep.PHONE, SetupFlow.back(SetupStep.ALLOW, SetupStep.HELLO))
        assertNull(SetupFlow.back(SetupStep.HELLO, SetupStep.HELLO))
        // Opened at Pair (Home's "Pair a phone"), or at the finish-up list: Back leaves.
        assertNull(SetupFlow.back(SetupStep.PAIR, SetupStep.PAIR))
        assertNull(SetupFlow.back(SetupStep.DONE, SetupStep.DONE))
    }

    @Test fun theFirstSetupAsksTheLanguageBeforeItsWelcome() {
        assertEquals(SetupStep.LANGUAGE, SetupFlow.firstStep(SetupStep.HELLO, setupDone = false, languages = true))
        // Set up again, an English-only app, Pair a phone and Finish setup open where they did.
        assertEquals(SetupStep.HELLO, SetupFlow.firstStep(SetupStep.HELLO, setupDone = true, languages = true))
        assertEquals(SetupStep.HELLO, SetupFlow.firstStep(SetupStep.HELLO, setupDone = false, languages = false))
        assertEquals(SetupStep.PAIR, SetupFlow.firstStep(SetupStep.PAIR, setupDone = false, languages = true))
        assertEquals(SetupStep.DONE, SetupFlow.firstStep(SetupStep.DONE, setupDone = false, languages = true))
        assertEquals(SetupStep.HELLO, SetupFlow.next(SetupStep.LANGUAGE))
        // Back from the welcome returns to the language only when the run began there.
        assertEquals(SetupStep.LANGUAGE, SetupFlow.back(SetupStep.HELLO, SetupStep.LANGUAGE))
        assertNull(SetupFlow.back(SetupStep.LANGUAGE, SetupStep.LANGUAGE))
    }

    @Test fun pairingHandsOverByItself() {
        assertEquals(SetupStep.CONNECT, SetupFlow.advance(SetupStep.PAIR, phoneOrCable = true, connected = false, pairOnly = false))
        assertEquals(SetupStep.PAIR, SetupFlow.advance(SetupStep.PAIR, false, false, false))
        assertEquals(SetupStep.DONE, SetupFlow.advance(SetupStep.CONNECT, true, true, false))
        // "Use another phone" drops back to pairing.
        assertEquals(SetupStep.PAIR, SetupFlow.advance(SetupStep.CONNECT, false, false, false))
        assertEquals(SetupStep.CONNECT, SetupFlow.advance(SetupStep.CONNECT, true, false, false))
        // Home's "Pair a phone" is one screen.
        assertEquals(SetupStep.PAIR, SetupFlow.advance(SetupStep.PAIR, true, true, pairOnly = true))
        // Nothing else moves by itself.
        for (s in listOf(SetupStep.HELLO, SetupStep.DEVICE, SetupStep.PHONE, SetupStep.ALLOW, SetupStep.DONE)) {
            assertEquals(s, SetupFlow.advance(s, true, true, false))
        }
    }

    @Test fun brandChipsOnlyForCarAndTwoWheeler() {
        val car = SetupFlow.brandsFor(DeviceType.CAR)
        val bike = SetupFlow.brandsFor(DeviceType.TWO_WHEELER)
        assertTrue(car.none { it.motorcycle } && CarBrand.BYD in car && car.last() == CarBrand.OTHER)
        assertTrue(bike.dropLast(1).all { it.motorcycle } && CarBrand.TVS in bike && bike.last() == CarBrand.OTHER)
        assertTrue(SetupFlow.brandsFor(DeviceType.TABLET).isEmpty() && SetupFlow.brandsFor(DeviceType.MOBILE).isEmpty())
        assertEquals(listOf(true, true, false, false), DeviceType.entries.map { it.hasBrand })
    }

    @Test fun deviceIsPreselectedOnlyWhenSure() {
        assertEquals(DeviceType.CAR, SetupFlow.deviceFrom(host(HostKind.HEAD_UNIT, Confidence.HIGH)))
        assertEquals(DeviceType.TABLET, SetupFlow.deviceFrom(host(HostKind.TABLET, Confidence.HIGH)))
        assertEquals(DeviceType.MOBILE, SetupFlow.deviceFrom(host(HostKind.PHONE, Confidence.HIGH)))
        assertNull(SetupFlow.deviceFrom(host(HostKind.HEAD_UNIT, Confidence.MEDIUM)))
        assertNull(SetupFlow.deviceFrom(host(HostKind.TABLET, Confidence.LOW)))
    }

    @Test fun phoneKindIsPreselectedOnlyFromFactsThatAgree() {
        assertNull(SetupFlow.phoneKindFrom(emptyList()))
        assertEquals(PhoneKind.IPHONE, SetupFlow.phoneKindFrom(listOf(phone(PhoneKind.IPHONE, FactSource.SESSION))))
        assertEquals(PhoneKind.ANDROID, SetupFlow.phoneKindFrom(listOf(phone(PhoneKind.ANDROID, FactSource.USB),
            phone(PhoneKind.ANDROID, FactSource.BLUETOOTH_UUID))))
        // A name guess or the driver's own pick is not a fact; two phones of different kinds decide nothing.
        assertNull(SetupFlow.phoneKindFrom(listOf(phone(PhoneKind.IPHONE, FactSource.NAME))))
        assertNull(SetupFlow.phoneKindFrom(listOf(phone(PhoneKind.IPHONE, FactSource.DRIVER))))
        assertNull(SetupFlow.phoneKindFrom(listOf(phone(PhoneKind.IPHONE, FactSource.SESSION), phone(PhoneKind.ANDROID, FactSource.SESSION))))
        assertNull(SetupFlow.phoneKindFrom(listOf(PhoneFacts())))
    }

    private fun perms(sdk: Int, granted: (SetupItem) -> Boolean) =
        SetupPermissions.items(sdk).map { (item, names) -> SetupPermission(item, names, granted(item)) }

    @Test fun finishCardCountsWhatWasDeferredNotWhatBlocks() {
        // Nothing allowed: microphone, notifications, background and the overlay; not the cable link or the find-phone items.
        assertEquals(setOf(SetupItem.MICROPHONE, SetupItem.NOTIFICATIONS, SetupItem.BATTERY, SetupItem.OVERLAY),
            SetupPermissions.deferred(perms(35) { false }).toSet())
        // Find-phone group and overlay allowed, the rest deferred: the "(3)" of the design.
        val skipped = perms(35) { it.group == SetupGroup.FIND || it == SetupItem.OVERLAY }
        assertEquals(listOf(SetupItem.MICROPHONE, SetupItem.NOTIFICATIONS, SetupItem.BATTERY), SetupPermissions.deferred(skipped))
        assertTrue(SetupPermissions.deferred(perms(35) { true }).isEmpty())
        // Notifications do not exist before Android 13.
        assertFalse(SetupItem.NOTIFICATIONS in SetupPermissions.deferred(perms(30) { false }))
    }

    @Test fun findGroupIsExactlyWhatBlocksAWirelessSession() {
        for (sdk in listOf(30, 31, 33, 35, 37)) {
            val blocking = SetupPermissions.connectionPermissions(sdk).toSet()
            val asked = SetupPermissions.items(sdk).filter { it.first.group == SetupGroup.FIND }.flatMap { it.second }.toSet()
            assertEquals("sdk $sdk", blocking, asked)
            assertFalse(android.Manifest.permission.RECORD_AUDIO in blocking)
        }
        assertTrue(CarPlayPreflight.ACCESS_LOCAL_NETWORK in SetupPermissions.connectionPermissions(37))
        assertEquals(setOf(SetupItem.MICROPHONE, SetupItem.NOTIFICATIONS, SetupItem.BATTERY),
            SetupItem.entries.filter { it.group == SetupGroup.LATER }.toSet())
    }

    @Test fun localNetworkWordingFollowsThePhoneKindButTheItemIsAskedForAll() {
        assertTrue(SetupFlow.localNetworkIsForIphone(null))
        assertTrue(SetupFlow.localNetworkIsForIphone(PhoneKind.IPHONE))
        assertFalse(SetupFlow.localNetworkIsForIphone(PhoneKind.ANDROID))
    }

    /** 2026-12-23: a Galaxy paired while setup was for an iPhone was saved as an iPhone the driver chose. */
    @Test fun setupsChoiceIsOnlyAssumedForAPhoneThatShowsNothing() {
        assertEquals(PhoneKind.IPHONE to true, SetupFlow.pairedKind(PhoneKind.UNKNOWN, null, PhoneKind.IPHONE))
        assertEquals("the phone's own evidence wins", PhoneKind.ANDROID to false, SetupFlow.pairedKind(PhoneKind.ANDROID, null, PhoneKind.IPHONE))
        assertEquals("evidence that came later", PhoneKind.ANDROID to false,
            SetupFlow.pairedKind(PhoneKind.ANDROID, PhoneKind.IPHONE, PhoneKind.IPHONE))
        assertEquals("the driver's answer stays", PhoneKind.ANDROID to false, SetupFlow.pairedKind(PhoneKind.UNKNOWN, PhoneKind.ANDROID, PhoneKind.IPHONE))
        assertEquals("nothing known: setup asks", PhoneKind.UNKNOWN to false, SetupFlow.pairedKind(PhoneKind.UNKNOWN, null, PhoneKind.UNKNOWN))
    }

    @Test fun aCorrectedTypeConnectsAgainWithTheRightEngine() {
        val carPlay = LinkState(LinkStage.CONNECTING, Engine.CARPLAY)
        fun starts(kind: PhoneKind, started: Boolean, changed: Boolean, link: LinkState) = SetupFlow.startsConnection(kind, started, changed, link)
        assertTrue(starts(PhoneKind.IPHONE, false, false, LinkState.Idle))
        assertFalse(starts(PhoneKind.UNKNOWN, false, false, LinkState.Idle))
        assertFalse("once per phone", starts(PhoneKind.IPHONE, true, false, carPlay))
        assertTrue(starts(PhoneKind.ANDROID, true, true, carPlay))
        assertFalse("the session switched by itself", starts(PhoneKind.ANDROID, true, true, carPlay.copy(engine = Engine.ANDROID_AUTO)))
        assertFalse("never interrupts a picture", starts(PhoneKind.ANDROID, true, true, carPlay.copy(stage = LinkStage.CONNECTED)))
    }
}
