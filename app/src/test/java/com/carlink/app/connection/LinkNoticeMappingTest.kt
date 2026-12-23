package com.carlink.app.connection

import com.carlink.app.ui.home.PhoneUsual
import com.carlink.app.ui.home.usualFor
import com.carlink.app.ui.setup.Need
import com.carlink.app.ui.setup.SetupItem
import com.carlink.app.ui.setup.SetupPermissions
import com.carlink.core.connection.CarPlayPreflight
import com.carlink.core.connection.ConnectionProfiles
import com.carlink.core.connection.DETAIL_PHONE_NOT_ANSWERING
import com.carlink.core.connection.FailureReason
import com.carlink.core.connection.Notice
import com.carlink.core.connection.PathHealth
import com.carlink.core.connection.PhoneHealth
import com.carlink.core.connection.ProgressStage
import com.carlink.core.connection.RecoveryAction
import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState
import com.carlink.core.connection.WiredDrops
import com.carlink.core.connection.toLinkState
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkNotice
import com.carlink.core.core.LinkNoticeKind
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkRecovery
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.PairedPhone
import com.carlink.core.settings.WirelessPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [SessionState.Active.notice] reaches the screens as [LinkNotice]; the setup and Home helpers built on the session layer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LinkNoticeMappingTest {
    private val request = SessionRequest(Engine.CARPLAY, Transport.WIRELESS, "AA:BB:CC:00:00:01", "Sara’s iPhone")

    private fun active(phase: SessionState.Phase, notice: Notice? = null, path: WirelessPath? = WirelessPath.WIFI_DIRECT, attempt: Int = 1) =
        SessionState.Active(request, path, attempt, phase, notice)

    private val linking = SessionState.Phase.Progress(3, 4, ProgressStage.JOINING_WIFI)

    @Test fun theRunningSessionsPathStepTimesAndPictureTimeAreShown() {
        val state = SessionState.Active(request, WirelessPath.CAR_HOTSPOT, 1, linking,
            stageMillis = mapOf(ProgressStage.WAITING_FOR_PHONE to 800L, ProgressStage.HANDSHAKE to 1_400L), connectedAt = 5L)
        assertEquals(WirelessPath.CAR_HOTSPOT, state.toLinkState().path)
        assertEquals(mapOf(1 to 800L, 2 to 1_400L), state.toLinkState().stepMillis)
        assertNull("only a connected session has a connected time", state.toLinkState().connectedAt)
        assertEquals(5L, state.copy(phase = SessionState.Phase.Connected).toLinkState().connectedAt)
        assertEquals(WirelessPath.SAME_WIFI,
            SessionState.Failed(request, WirelessPath.SAME_WIFI, FailureReason.PHONE_REFUSED_WIFI, null).toLinkState().path)
    }

    @Test fun onTimeHasNoNotice() {
        assertNull(active(linking).toLinkState().notice)
        assertNull(active(SessionState.Phase.Connected).toLinkState().notice)
    }

    @Test fun slowAndRecoveringBecomeTheirKinds() {
        assertEquals(LinkNotice(LinkNoticeKind.SLOW),
            active(linking, Notice(Notice.Kind.SLOW, ProgressStage.JOINING_WIFI, "Linking is taking longer")).toLinkState().notice)
        assertEquals(LinkNotice(LinkNoticeKind.RECOVERING, LinkRecovery.FRESH_WIFI_DIRECT),
            active(linking, Notice(Notice.Kind.RECOVERING, ProgressStage.JOINING_WIFI, "x", RecoveryAction.RESET_WIFI_DIRECT))
                .toLinkState().notice)
    }

    @Test fun nextPathNamesThePathNowTried() {
        val retry = SessionState.Phase.Retrying(2, FailureReason.PHONE_NEVER_REACHED_CAR, ProgressStage.JOINING_WIFI, "x")
        val state = active(retry, Notice(Notice.Kind.RECOVERING, ProgressStage.JOINING_WIFI, "x", RecoveryAction.NEXT_PATH),
            path = WirelessPath.CAR_HOTSPOT, attempt = 2)
        assertEquals(LinkRecovery.TRY_CAR_HOTSPOT, state.toLinkState().notice?.recovery)
        // A path-related failure that moved on without a stall notice reads the same way.
        assertEquals(LinkRecovery.TRY_CAR_HOTSPOT, active(retry, path = WirelessPath.CAR_HOTSPOT, attempt = 2).toLinkState().notice?.recovery)
    }

    @Test fun anEngineRetryCarriesItsReason() {
        val retry = SessionState.Phase.Retrying(1, FailureReason.BLUETOOTH, ProgressStage.HANDSHAKE, "x")
        assertEquals(LinkNotice(LinkNoticeKind.RETRYING, reason = LinkProblem.BLUETOOTH), active(retry).toLinkState().notice)
    }

    @Test fun aLateCarPlayPictureOffersDirectVideoOutputWhileItIsOff() {
        val picture = SessionState.Phase.Progress(4, 4, ProgressStage.STARTING_PROJECTION)
        val slow = active(picture, Notice(Notice.Kind.SLOW, ProgressStage.STARTING_PROJECTION, "x"))
        assertEquals(LinkNotice(LinkNoticeKind.NO_PICTURE), slow.toLinkState(directVideoOutput = false).notice)
        // Already on: the usual notice, nothing to offer.
        assertEquals(LinkNotice(LinkNoticeKind.SLOW), slow.toLinkState(directVideoOutput = true).notice)
        // The stall retry in the picture step keeps the offer.
        val retry = active(SessionState.Phase.Retrying(1, FailureReason.LINK_TOO_WEAK, ProgressStage.STARTING_PROJECTION, "x"),
            Notice(Notice.Kind.RECOVERING, ProgressStage.STARTING_PROJECTION, "x", RecoveryAction.RETRY_STEP))
        assertEquals(LinkNoticeKind.NO_PICTURE, retry.toLinkState(directVideoOutput = false).notice?.kind)
        // Other steps and Android Auto never see it.
        assertEquals(LinkNoticeKind.SLOW, active(linking, Notice(Notice.Kind.SLOW, ProgressStage.JOINING_WIFI, "x"))
            .toLinkState(directVideoOutput = false).notice?.kind)
        assertEquals(LinkNoticeKind.SLOW, slow.copy(request = request.copy(engine = Engine.ANDROID_AUTO))
            .toLinkState(directVideoOutput = false).notice?.kind)
    }

    @Test fun aWiredIphoneThatKeepsDroppingSuggestsSlowerCharging() { // #97
        val wired = request.copy(transport = Transport.USB, phoneAddress = null)
        val connecting = SessionState.Active(wired, null, 1, SessionState.Phase.Progress(2, 3, ProgressStage.HANDSHAKE))
        val retry = connecting.copy(phase = SessionState.Phase.Retrying(1, FailureReason.USB, ProgressStage.STARTING_PROJECTION))
        WiredDrops.clear()
        assertNull(connecting.toLinkState().notice)
        try {
            repeat(2) { WiredDrops.note() }
            assertEquals(LinkNoticeKind.USB_DROPPING, connecting.toLinkState().notice?.kind)
            assertEquals(LinkNoticeKind.USB_DROPPING, retry.toLinkState().notice?.kind)
            assertNull("the picture is back", connecting.copy(phase = SessionState.Phase.Connected).toLinkState().notice)
            assertNull("the setting is CarPlay's", connecting.copy(request = wired.copy(engine = Engine.ANDROID_AUTO)).toLinkState().notice)
            assertNull("no cable", active(linking).toLinkState().notice)
            // A phone that does not answer, or a recovery that asks for something, says more.
            val replug = Notice(Notice.Kind.RECOVERING, ProgressStage.HANDSHAKE, "x", RecoveryAction.ASK_REPLUG)
            assertEquals(LinkNoticeKind.RECOVERING, connecting.copy(notice = replug).toLinkState().notice?.kind)
        } finally {
            WiredDrops.clear()
        }
    }

    @Test fun aSilentPhoneIsNotAnswering() {
        val state = active(SessionState.Phase.Progress(1, 4, ProgressStage.PHONE_NOT_ANSWERING),
            Notice(Notice.Kind.PHONE_NOT_ANSWERING, ProgressStage.WAITING_FOR_PHONE, "x"))
        val link = state.toLinkState()
        assertEquals(LinkNoticeKind.NOT_ANSWERING, link.notice?.kind)
        assertEquals(DETAIL_PHONE_NOT_ANSWERING, link.detail)
    }

    @Test fun usualNeedsTwoSuccessesOnTheBestPath() {
        val phone = PairedPhone("aa:bb:cc:00:00:01", "Sara’s iPhone", PhoneKind.IPHONE, connected = false)
        fun health(successes: Int) = listOf(PhoneHealth(ConnectionProfiles.keyOf(request), Engine.CARPLAY, phone.name, successes,
            successes, 1f, 5_000, WirelessPath.WIFI_DIRECT.name,
            listOf(PathHealth(WirelessPath.WIFI_DIRECT.name, successes, successes, 5_000, true)), emptyList()))
        assertNull(usualFor(phone, health(1)))
        assertEquals(PhoneUsual(5_000, WirelessPath.WIFI_DIRECT), usualFor(phone, health(3)))
        assertNull(usualFor(phone.copy(kind = PhoneKind.UNKNOWN), health(3)))
    }

    @Test fun setupAsksForEverySessionPermission() {
        val runtime = SetupPermissions.runtimePermissions(37)
        val grouped = SetupPermissions.items(37, runtime).flatMap { it.second }
        assertTrue(runtime.all { it in grouped })
        assertTrue(CarPlayPreflight.ACCESS_LOCAL_NETWORK in runtime)
        val items = SetupPermissions.items(37, runtime).map { it.first }
        assertTrue(items.containsAll(listOf(SetupItem.OVERLAY, SetupItem.BATTERY, SetupItem.VPN)))
        assertEquals(listOf(Need.RECOMMENDED, Need.RECOMMENDED, Need.OPTIONAL),
            listOf(SetupItem.OVERLAY, SetupItem.VPN, SetupItem.BATTERY).map { it.need })
        // Microphone and notifications are asked, but never part of what blocks a session.
        assertTrue(com.carlink.core.connection.DevicePreflight.laterPermissions(37)
            .all { it in runtime && it !in SetupPermissions.connectionPermissions(37) })
    }
}
