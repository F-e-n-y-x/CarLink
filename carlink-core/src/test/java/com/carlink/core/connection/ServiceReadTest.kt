package com.carlink.core.connection

import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.ParcelUuid
import com.carlink.core.core.Engine
import com.carlink.core.core.PhoneKind
import com.carlink.core.detect.FactSource
import com.carlink.core.detect.KnownPhones
import com.carlink.core.entry.SystemEventReceiver
import com.carlink.core.settings.WirelessPath
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * After a Bluetooth failure CarLink reads the phone's services again ([DeviceEnvironment.refreshServices]).
 * The query brings the phone's link up, and Android reports that link to [SystemEventReceiver] like a
 * phone that came back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class ServiceReadTest {
    private val app = RuntimeEnvironment.getApplication()
    private val adapter = app.getSystemService(BluetoothManager::class.java).adapter
    private val phone = device("AA:AA:AA:AA:AA:25", "Work phone")
    private val other = device("AA:AA:AA:AA:AA:26", "Sam's iPhone")
    private val known = KnownPhones(app)
    private val environment = DeviceEnvironment(app)
    private var answers = 0
    private val opened = mutableListOf<Pair<String?, PhoneKind?>>()

    private var starts = 0
    private var report: ((AdapterEvent) -> Unit)? = null
    private fun engine(kind: Engine) = object : EngineAdapter {
        override val engine = kind
        private var session = false
        override fun start(plan: SessionPlan, listener: (AdapterEvent) -> Unit) { starts++; session = true; report = listener }
        override fun stop(onStopped: () -> Unit) { session = false; onStopped() }
        override fun hasSession() = session
    }
    private val manager = SessionManager(Engine.values().associateWith(::engine), object : SessionManager.Environment by environment {
        override fun preflight(request: SessionRequest, path: WirelessPath?) = emptyList<Problem>()
        override fun wirelessPaths(request: SessionRequest) = listOf(WirelessPath.WIFI_DIRECT)
    }, applySettings = {}, worker = { it.run() })

    private fun device(address: String, name: String): BluetoothDevice = adapter.getRemoteDevice(address).also {
        shadowOf(it).setName(name)
        shadowOf(it).setBondState(BluetoothDevice.BOND_BONDED)
        shadowOf(it).setFetchUuidsWithSdpResult(true)
    }

    private fun set(owner: Any, field: String, value: Any?) = owner.javaClass.getDeclaredField(field).run { isAccessible = true; set(owner, value) }

    @Before fun fakeEngines() = set(Connection, "instance", manager)

    @Before fun homeIsRecorded() = set(CarLinkCore, "installed", CarLinkConfig("Test", object : CarLinkHost {
        override fun openHome(context: Context, reason: CarLinkHost.OpenReason, address: String?, kind: PhoneKind?, name: String?) { opened += address to kind }
    }))

    @After fun forgetSingletons() { set(CarLinkCore, "installed", null); set(Connection, "instance", null) }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun advance(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
    private fun queries(of: BluetoothDevice = phone) = shadowOf(of).fetchUuidsWithSdpCount
    private fun waiting() = shadowOf(app).registeredReceivers.count { 
        // Robolectric delivers to manifest receivers as Android 7 does, so the receiver is registered too.
        it.broadcastReceiver !is SystemEventReceiver && it.intentFilter.hasAction(BluetoothDevice.ACTION_UUID) }
    private fun event(action: String, from: BluetoothDevice) = Intent(action).putExtra(BluetoothDevice.EXTRA_DEVICE, from)
    private fun answer(from: BluetoothDevice) { app.sendBroadcast(event(BluetoothDevice.ACTION_UUID, from)); idle() }
    private fun read() = environment.refreshServices(phone.address) { answers++ }

    @Test fun theAnswerOfThatPhoneCountsOnce() {
        assertTrue(read())
        assertEquals(1, queries())
        answer(other)
        assertEquals("another phone's services", 0, answers)
        answer(phone)
        answer(phone)
        assertEquals(1, answers)
        assertEquals("no receiver is left behind", 0, waiting())
    }

    @Test fun noAnswerIsGivenUpQuietly() {
        assertTrue(read())
        assertEquals(1, waiting())
        advance(SessionManager.SERVICES_WAIT_MILLIS)
        assertEquals(0, waiting())
        answer(phone)
        assertEquals(0, answers)
    }

    @Test fun aRefusedQueryLeavesNothingBehind() {
        shadowOf(phone).setFetchUuidsWithSdpResult(false)
        assertFalse(read())
        assertEquals(0, waiting())
    }

    @Test fun unpairedAndProvenPhonesAreNotAsked() {
        shadowOf(phone).setBondState(BluetoothDevice.BOND_NONE)
        assertFalse(read())
        shadowOf(phone).setBondState(BluetoothDevice.BOND_BONDED)
        known.remember(phone.address, PhoneKind.IPHONE) // a session ran
        assertFalse(read())
        known.remember(phone.address, PhoneKind.IPHONE, FactSource.DRIVER)
        assertFalse("the driver's choice agrees with the session", read())
        assertEquals(0, queries())
        known.remember(phone.address, PhoneKind.ANDROID, FactSource.DRIVER)
        assertTrue("the driver's choice does not: its services can tell", read())
    }

    /** A chosen type outranked the session, so a phone that had worked was told it looks like the other kind. */
    @Test fun aPhoneThatRanThisEngineIsNotQuestionedAfterItsTypeWasChosen() {
        shadowOf(phone).setName("Galaxy S25")
        shadowOf(phone).setUuids(arrayOf(ParcelUuid.fromString("0000111f-0000-1000-8000-00805f9b34fb")))
        known.remember(phone.address, PhoneKind.IPHONE, FactSource.DRIVER)
        assertNotNull(environment.wrongType(phone.address, Engine.CARPLAY))
        known.remember(phone.address, PhoneKind.IPHONE)
        assertNull("CarPlay ran on it", environment.wrongType(phone.address, Engine.CARPLAY))
    }

    // --- The query's own link and answer at the receiver ------------------------------------------

    private fun failedCarPlay() {
        known.remember(phone.address, PhoneKind.IPHONE, FactSource.ASSUMED)
        manager.connect(phone.address, PhoneKind.IPHONE, "Work phone"); idle()
        report!!(AdapterEvent.Failed(FailureReason.BLUETOOTH, "RFCOMM failed")); idle()
        assertTrue("${manager.state.value}", manager.state.value is SessionState.Failed)
        assertEquals(1, queries())
    }

    private fun link(from: BluetoothDevice = phone, action: String = BluetoothDevice.ACTION_ACL_CONNECTED) {
        SystemEventReceiver().onReceive(app, event(action, from)); idle()
    }

    @Test fun theQuerysOwnLinkDoesNotBringHomeForward() {
        failedCarPlay()
        link()
        link(action = BluetoothDevice.ACTION_UUID) // Android 7 sends the answer to the manifest receiver too
        manager.dismissFailure(); idle()
        link()
        answer(phone)
        link(action = BluetoothDevice.ACTION_UUID)
        assertEquals(emptyList<Pair<String?, PhoneKind?>>(), opened)
        assertEquals("nor is the phone asked again", 1, queries())
        assertEquals(1, starts)
        assertEquals(SessionState.Idle, manager.state.value)
        link(other)
        assertEquals("another phone still does", listOf<Pair<String?, PhoneKind?>>(other.address to PhoneKind.IPHONE), opened)
        advance(SessionManager.SERVICES_GRACE_MILLIS)
        link()
        assertEquals("and this one when it comes back later", phone.address to PhoneKind.IPHONE, opened.last())
    }

    @Test fun aGuessedTypeIsReadAgainWhenThePhoneConnects() {
        known.remember(phone.address, PhoneKind.IPHONE, FactSource.ASSUMED)
        link()
        assertEquals("a setup-wide guess", 1, queries())
        assertEquals(phone.address to PhoneKind.IPHONE, opened.single())
        known.remember(other.address, PhoneKind.IPHONE)
        link(other)
        assertEquals("a session proved it", 0, queries(other))
    }

    @Test fun aPhoneTurnedOnDuringTheReadConnectsOnceAfterIt() {
        failedCarPlay()
        link()
        shadowOf(phone).setConnected(true)
        answer(phone)
        assertEquals(1, starts)
        advance(SessionManager.SERVICES_GRACE_MILLIS)
        assertEquals(2, starts)
        assertTrue(manager.state.value.isActive)
        report!!(AdapterEvent.Failed(FailureReason.BLUETOOTH, "RFCOMM failed")); idle()
        link()
        answer(phone)
        advance(SessionManager.SERVICES_WAIT_MILLIS)
        assertEquals("only once", 2, starts)
    }

    /** Android 7 sends the query's answer to the manifest receiver too: that is no link of the phone's own. */
    @Test fun theQuerysAnswerAloneStartsNothing() {
        failedCarPlay()
        shadowOf(phone).setConnected(true)
        answer(phone)
        advance(SessionManager.SERVICES_WAIT_MILLIS)
        assertEquals(1, starts)
    }
}
