package com.carlink.app.gallery

import com.carlink.core.settings.CarBrand
import com.carlink.core.settings.WheelAction
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.Transport
import com.carlink.core.detect.BluetoothAvailability
import com.carlink.app.ui.about.AboutContent
import com.carlink.app.ui.about.AboutSheet
import com.carlink.app.ui.about.previewFacts
import com.carlink.app.ui.diagnostics.DiagnosticsActions
import com.carlink.app.ui.diagnostics.DiagnosticsContent
import com.carlink.app.ui.diagnostics.DiagnosticsUi
import com.carlink.app.ui.diagnostics.previewChecks
import com.carlink.app.ui.diagnostics.previewLink
import com.carlink.app.ui.diagnostics.previewLog
import com.carlink.core.connection.DETAIL_PHONE_NOT_ANSWERING
import com.carlink.app.ui.NetworkPreview
import com.carlink.app.ui.home.HomeContent
import com.carlink.app.ui.home.NetworkSheet
import com.carlink.app.ui.home.PhonesSheet
import com.carlink.core.settings.AdvancedSettings
import com.carlink.core.settings.SettingsCategory
import com.carlink.app.ui.settings.EssentialSheet
import com.carlink.app.ui.settings.SettingsContent
import com.carlink.app.ui.settings.SettingsPreviewActions
import com.carlink.app.ui.settings.SheetKey
import com.carlink.app.ui.settings.settingsPreviewUi

/**
 * One screen state in the gallery. [content] is a stateless screen fed with fake state; the
 * harness wraps it in CarLinkTheme for every [GalleryConfig], so do not add a theme here.
 * The image lands at docs/screenshots/[area]/[area]_[name]_<config>_<theme>.webp (half size).
 *
 * Set [opensWindow] when the state shows a dialog or bottom sheet: those are separate windows
 * that span the whole panel, so the emulated split-screen configs cannot place them and skip
 * the entry.
 */
class GalleryEntry(
    val area: String,
    val name: String,
    val opensWindow: Boolean = false,
    /** Config names to render on; null means every config that is not opt-in. */
    val configs: Set<String>? = null,
    val content: @Composable () -> Unit,
)

/** Learned steering-wheel buttons for the gallery: two media keys, the search key and a vendor code. */
private val previewWheelKeys = mapOf(WheelAction.VOICE to 84, WheelAction.HANG_UP to 600, WheelAction.NEXT to 87,
    WheelAction.PREVIOUS to 88)

/**
 * Every registered screen state. To add a screen, append entries that call its stateless
 * content composable (the one its @Preview functions use) with preview fakes.
 */
val galleryEntries: List<GalleryEntry> = (homeEntries() + settingsEntries() + diagnosticsEntries() + aboutEntries() + switcherEntries() + updateEntries() +
    setupEntries()).also { entries ->
        check(entries.map { it.area to it.name }.toSet().size == entries.size) {
            "Gallery entry names must be unique per area"
        }
    }

private object GalleryDiagnosticsActions : DiagnosticsActions

private fun home(name: String, opensWindow: Boolean = false, content: @Composable () -> Unit) =
    GalleryEntry("home", name, opensWindow, content = content)

private fun homeEntries(): List<GalleryEntry> = with(HomeFakes) { listOf(
    home("permission") { HomeContent(ui(permissionsNeeded = true, phones = emptyList()), actions) },
    home("bluetooth-off") {
        HomeContent(ui(bluetooth = BluetoothAvailability.OFF, phones = emptyList()), actions)
    },
    home("ready-no-phone") { HomeContent(ui(phones = emptyList(), network = null), actions) },
    // The everyday state: a known phone, Connect, the phones and Connect automatically on the right.
    home("ready-phone") {
        HomeContent(ui(phones = listOf(iphone, pixel), network = NetworkPreview(com.carlink.core.settings.WirelessPath.WIFI_DIRECT, ssid = null)),
            actions)
    },
    // After setup: the floating button is on but "Display over other apps" was skipped (ui/home/OverlayAsk).
    home("ready-overlay-ask") {
        HomeContent(ui(phones = listOf(iphone, pixel), network = NetworkPreview(com.carlink.core.settings.WirelessPath.WIFI_DIRECT, ssid = null))
            .copy(overlayAsk = true), actions)
    },
    // Something CarLink changed on the driver's tap, until it is closed (ui/home/HomeMessages).
    home("ready-message") {
        HomeContent(ui(phones = listOf(iphone, pixel), network = NetworkPreview(com.carlink.core.settings.WirelessPath.WIFI_DIRECT, ssid = null))
            .copy(message = com.carlink.app.ui.home.HomeMessage.DIRECT_VIDEO_ON), actions)
    },
    // Live steps with core's timings, on step 3 (joining Wi-Fi).
    home("connecting-steps") {
        HomeContent(ui(link = connecting(3), phones = listOf(iphoneConnected, pixel),
            attemptStartedAt = remember { SystemClock.elapsedRealtime() - 6_000 })
            .copy(usual = com.carlink.app.ui.home.PhoneUsual(5_200, com.carlink.core.settings.WirelessPath.WIFI_DIRECT)), actions)
    },
    home("connecting-carplay-usb") {
        HomeContent(ui(link = LinkState(LinkStage.CONNECTING, Engine.CARPLAY, Transport.USB, iphone.name, 2, 6,
            "Authenticating"), phones = listOf(iphoneConnected)), actions)
    },
    // Android Auto waits for the phone's Bluetooth; the phone is not connected, so Home offers Bluetooth settings.
    home("connecting-android-auto-wireless-waiting") {
        HomeContent(ui(link = LinkState(LinkStage.WAITING, Engine.ANDROID_AUTO, Transport.WIRELESS, pixel.name, 1, 5,
            "Waiting for the phone"), phones = listOf(pixel, iphone)), actions)
    },
    // Wireless, and the iPhone has not answered for 10 s: calm caution, held at the first step.
    home("connecting-not-answering") {
        HomeContent(ui(link = LinkState(LinkStage.WAITING, Engine.CARPLAY, Transport.WIRELESS, iphone.name, 1, 4,
            DETAIL_PHONE_NOT_ANSWERING, notice = com.carlink.core.core.LinkNotice(com.carlink.core.core.LinkNoticeKind.NOT_ANSWERING))),
            actions)
    },
    // Why it waits (SessionState.Active.notice): a fresh Wi-Fi Direct link after a slow join.
    home("connecting-notice-wifi") {
        HomeContent(ui(link = connecting(3, notice = com.carlink.core.core.LinkNotice(com.carlink.core.core.LinkNoticeKind.RECOVERING,
            com.carlink.core.core.LinkRecovery.FRESH_WIFI_DIRECT)), attemptStartedAt = remember { SystemClock.elapsedRealtime() - 14_000 }),
            actions)
    },
    // A path-related failure moved the attempt to the car hotspot.
    home("connecting-notice-next-path") {
        HomeContent(ui(link = LinkState(LinkStage.CONNECTING, Engine.CARPLAY, Transport.WIRELESS, iphone.name, 2, 4,
            notice = com.carlink.core.core.LinkNotice(com.carlink.core.core.LinkNoticeKind.RECOVERING,
                com.carlink.core.core.LinkRecovery.TRY_CAR_HOTSPOT)), network = hotspot), actions)
    },
    // Android Auto retrying after the phone did not answer over Bluetooth.
    home("connecting-notice-retrying") {
        HomeContent(ui(link = LinkState(LinkStage.CONNECTING, Engine.ANDROID_AUTO, Transport.WIRELESS, pixel.name, 2, 4,
            notice = com.carlink.core.core.LinkNotice(com.carlink.core.core.LinkNoticeKind.RETRYING,
                reason = LinkProblem.BLUETOOTH)), phones = listOf(pixel.copy(connected = true))), actions)
    },
    // #97: wired CarPlay lost its USB link twice in ten minutes; charging more slowly may help.
    home("connecting-notice-usb-dropping") {
        HomeContent(ui(link = LinkState(LinkStage.CONNECTING, Engine.CARPLAY, Transport.USB, iphone.name, 2, 4,
            notice = com.carlink.core.core.LinkNotice(com.carlink.core.core.LinkNoticeKind.USB_DROPPING)), phones = listOf(iphoneConnected)), actions)
    },
    home("failed-usb-dropped") {
        HomeContent(ui(link = failed(LinkProblem.USB, transport = Transport.USB).copy(step = 2, stepCount = 4, wiredDrops = true)), actions)
    },
    // iOS 27: the iPhone plays sound but sends no picture; one tap turns on Direct video output and reconnects.
    home("connecting-notice-no-picture") {
        HomeContent(ui(link = LinkState(LinkStage.CONNECTING, Engine.CARPLAY, Transport.WIRELESS, iphone.name, 4, 4,
            notice = com.carlink.core.core.LinkNotice(com.carlink.core.core.LinkNoticeKind.NO_PICTURE)),
            phones = listOf(iphoneConnected)), actions)
    },
    // A USB phone that has not answered for 10 s (locked, or waiting for its prompt).
    home("connecting-not-answering-usb") {
        HomeContent(ui(link = LinkState(LinkStage.WAITING, Engine.ANDROID_AUTO, Transport.USB, pixel.name, 1, 4,
            DETAIL_PHONE_NOT_ANSWERING, notice = com.carlink.core.core.LinkNotice(com.carlink.core.core.LinkNoticeKind.NOT_ANSWERING)),
            phones = listOf(pixel)), actions)
    },
    home("connected-carplay") {
        val since = remember { SystemClock.elapsedRealtime() - 754_000 }
        HomeContent(ui(link = LinkState(LinkStage.CONNECTED, Engine.CARPLAY, Transport.WIRELESS, iphone.name, 4, 4,
            path = com.carlink.core.settings.WirelessPath.WIFI_DIRECT), phones = listOf(iphoneConnected, pixel), network = sameWifi,
            connectedSince = since), actions)
    },
    home("failed-carplay-auth-missing") {
        HomeContent(ui(link = failed(LinkProblem.CARPLAY_AUTH_MISSING, transport = Transport.USB)), actions)
    },
    home("failed-car-hotspot-off") { HomeContent(ui(link = failed(LinkProblem.CAR_HOTSPOT_OFF)), actions) },
    // Connection v2 problems with one-tap fixes: a radio switch, and a path switch with a second action.
    home("failed-wifi-off") { HomeContent(ui(link = failed(LinkProblem.WIFI_OFF)), actions) },
    // Same Wi-Fi chosen in Settings, its password missing: the card completes it (Home never advertises Same Wi-Fi).
    home("failed-same-wifi-password") {
        HomeContent(ui(link = failed(LinkProblem.SAME_WIFI_DETAILS_MISSING), phones = listOf(iphone, pixel),
            network = sameWifiNoPassword), actions)
    },
    // "Add password" on the state above: the password asked right on Home (masked, with Show), then it connects again.
    home("dialog-wifi-password", opensWindow = true) {
        HomeContent(ui(link = failed(LinkProblem.SAME_WIFI_DETAILS_MISSING), network = sameWifiNoPassword), actions)
        com.carlink.app.ui.home.WifiPasswordDialog(hotspot = false, knownSsid = "Home Wi-Fi", onSave = { _, _ -> }, onDismiss = {})
    },
    // Same Wi-Fi chosen, but this screen is on another network (or none): join it, or use Wi-Fi Direct.
    home("failed-same-wifi-not-joined") {
        HomeContent(ui(link = failed(LinkProblem.SAME_WIFI_NOT_JOINED), network = sameWifi), actions)
    },
    // Saved network "Home", but the screen is on another one whose name Android gives: use it, or Wi-Fi Direct.
    home("failed-same-wifi-other-network") {
        HomeContent(ui(link = failed(LinkProblem.SAME_WIFI_NOT_JOINED),
            network = NetworkPreview(com.carlink.core.settings.WirelessPath.SAME_WIFI, "WPA2-Net", "WPA2-Net", "Home")), actions)
    },
    // This screen is on the iPhone's own hotspot, which that iPhone cannot join: Wi-Fi Direct in one tap.
    home("failed-own-hotspot") {
        HomeContent(ui(link = failed(LinkProblem.SAME_WIFI_PHONE_HOTSPOT).copy(path = com.carlink.core.settings.WirelessPath.SAME_WIFI), network = sameWifi), actions)
    },
    // The phone never joined, and the network may be its own hotspot: said in doubt, with the same way out.
    home("failed-maybe-own-hotspot") {
        HomeContent(ui(link = failed(LinkProblem.PHONE_REFUSED_WIFI, engine = Engine.ANDROID_AUTO).copy(
            path = com.carlink.core.settings.WirelessPath.SAME_WIFI, ownHotspot = "Weekend Trip 5G"), phones = listOf(pixel), network = sameWifi), actions)
    },
    // The iPhone never answered over Bluetooth: the timeline stops at Bluetooth, and Forget and re-pair is offered.
    home("failed-no-answer") { HomeContent(ui(link = failed(LinkProblem.PHONE_DID_NOT_ANSWER)), actions) },
    // The same over the stereo's module: this screen's own Bluetooth is one tap away.
    home("failed-no-answer-module") {
        HomeContent(ui(link = failed(LinkProblem.PHONE_DID_NOT_ANSWER), stereo = com.carlink.core.detect.StereoBluetooth.ZLINK_DAEMON)
            .let { it.copy(connection = it.connection.copy(wirelessOnExternalBluetooth = true)) }, actions)
    },
    // A Galaxy the driver marked as an iPhone: CarPlay stops at once and the right engine is one tap away.
    home("failed-wrong-type") {
        HomeContent(ui(link = failed(LinkProblem.WRONG_PHONE_TYPE).copy(phoneName = "Galaxy S25", phoneAddress = iphone.address,
            likelyKind = com.carlink.core.core.PhoneKind.ANDROID), phones = listOf(iphone.copy(name = "Galaxy S25"), pixel)), actions)
    },
    // Only a hint that it is the other kind: Try again leads, Use Android Auto is next to it.
    home("failed-bluetooth-likely-android") {
        HomeContent(ui(link = failed(LinkProblem.BLUETOOTH).copy(phoneName = "Galaxy S25", phoneAddress = iphone.address,
            likelyKind = com.carlink.core.core.PhoneKind.ANDROID, bluetoothFailures = 1), phones = listOf(iphone.copy(name = "Galaxy S25"), pixel)), actions)
    },
    // The second miss in a row: the panel asks "Wrong phone type?".
    home("failed-bluetooth-repeated") {
        HomeContent(ui(link = failed(LinkProblem.BLUETOOTH).copy(phoneAddress = iphone.address, bluetoothFailures = 2)), actions)
    },
    home("connecting-type-corrected") {
        HomeContent(ui(link = LinkState(LinkStage.CONNECTING, Engine.ANDROID_AUTO, Transport.WIRELESS, "Galaxy S25", 2, 4,
            notice = com.carlink.core.core.LinkNotice(com.carlink.core.core.LinkNoticeKind.TYPE_CORRECTED)),
            phones = listOf(pixel.copy(name = "Galaxy S25", connected = true))), actions)
    },
    home("dialog-phone-type", opensWindow = true) {
        HomeContent(ui(), actions)
        com.carlink.app.ui.home.PhoneTypeDialog(iphone, onPick = {}, onDismiss = {})
    },
    // Forget and re-pair asks first and says what goes.
    home("dialog-forget-repair", opensWindow = true) {
        HomeContent(ui(link = failed(LinkProblem.PHONE_DID_NOT_ANSWER)), actions)
        com.carlink.app.ui.home.ForgetRepairDialog(listOf(iphone), iphone, onConfirm = {}, onDismiss = {})
    },
    // The stereo's system restarted under a Wi-Fi Direct session (WifiDirectCrashGuard): the car hotspot, once.
    home("dialog-wifi-direct-restarted", opensWindow = true) {
        HomeContent(ui(phones = listOf(pixel)), actions)
        com.carlink.app.ui.home.WifiDirectRestartedDialog(onUseHotspot = {}, onLater = {})
    },
    home("failed-pairing-lost") { HomeContent(ui(link = failed(LinkProblem.PAIRING_LOST)), actions) },
    home("failed-iphone-unreached") {
        HomeContent(ui(link = failed(LinkProblem.PHONE_NEVER_REACHED_CAR), network = sameWifi), actions)
    },
    // The iPhone took the Wi-Fi details but never joined: no claim that its Wi-Fi was off.
    home("failed-iphone-not-joined") { HomeContent(ui(link = failed(LinkProblem.PHONE_DID_NOT_JOIN)), actions) },
    home("failed-direct-taken") { HomeContent(ui(link = failed(LinkProblem.WIFI_DIRECT_TAKEN)), actions) },
    home("failed-car-wifi-setup") { HomeContent(ui(link = failed(LinkProblem.CAR_WIFI_SETUP_FAILED)), actions) },
    home("failed-carplay-auth-failed") { HomeContent(ui(link = failed(LinkProblem.CARPLAY_AUTH_FAILED)), actions) },
    home("failed-no-answer-usb") {
        HomeContent(ui(link = failed(LinkProblem.PHONE_DID_NOT_ANSWER, engine = Engine.ANDROID_AUTO, transport = Transport.USB), phones = listOf(pixel)), actions)
    },
    home("connected-carplay-usb") {
        val since = remember { SystemClock.elapsedRealtime() - 1_394_000 }
        HomeContent(ui(link = LinkState(LinkStage.CONNECTED, Engine.CARPLAY, Transport.USB, "iPhone", 6, 6),
            phones = emptyList(), connectedSince = since), actions)
    },
    home("sheet-phones-usb", opensWindow = true) {
        val ui = ui(link = LinkState(LinkStage.CONNECTED, Engine.CARPLAY, Transport.USB, iphone.name, 6, 6),
            phones = listOf(iphone, pixel, unknown), connectedSince = remember { SystemClock.elapsedRealtime() - 60_000 })
            .let { it.copy(home = it.home.copy(usbKinds = setOf(com.carlink.core.core.PhoneKind.IPHONE))) }
        HomeContent(ui, actions)
        PhonesSheet(ui, actions, onDismiss = {})
    },
    home("connected-android-auto-usb") {
        val since = remember { SystemClock.elapsedRealtime() - 3_725_000 }
        HomeContent(ui(link = LinkState(LinkStage.CONNECTED, Engine.ANDROID_AUTO, Transport.USB, pixel.name, 6, 6),
            phones = listOf(pixel.copy(connected = true), iphone), connectedSince = since), actions)
    },
    // The stereo's Bluetooth is an external module apps cannot use (ExternalBluetoothProbe): cable advice, no Try again.
    home("failed-external-bluetooth") {
        HomeContent(ui(link = failed(LinkProblem.EXTERNAL_BLUETOOTH, engine = Engine.ANDROID_AUTO), phones = listOf(pixel)), actions)
    },
    // A ZJ socket stereo (#129): Android Auto goes through the module, so only CarPlay is named.
    home("failed-external-bluetooth-carplay") {
        HomeContent(ui(link = failed(LinkProblem.EXTERNAL_BLUETOOTH), stereo = com.carlink.core.detect.StereoBluetooth.ZJ_SOCKET)
            .let { it.copy(connection = it.connection.copy(wirelessOnExternalBluetooth = true)) }, actions)
    },
    // Idle on such a stereo (issue #6, FYT/ZJ unit): the cable, before the driver taps a Connect that can only fail.
    home("cable-only-iphone") {
        HomeContent(ui(stereo = com.carlink.core.detect.StereoBluetooth.EXTERNAL_UNKNOWN, network = NetworkPreview(com.carlink.core.settings.WirelessPath.WIFI_DIRECT, null)), actions)
    },
    // Wireless through the stereo's Bluetooth module (experimental) could not reach the module.
    home("failed-external-module") {
        HomeContent(ui(link = failed(LinkProblem.EXTERNAL_MODULE, engine = Engine.ANDROID_AUTO), phones = listOf(pixel)), actions)
    },
    // Android Auto's head unit server took the connection and went silent: restart it (#84).
    home("failed-head-unit-server-stuck") {
        HomeContent(ui(link = failed(LinkProblem.HEAD_UNIT_SERVER_STUCK, engine = Engine.ANDROID_AUTO), phones = listOf(pixel)), actions)
    },
    home("dialog-server-stuck", opensWindow = true) {
        com.carlink.app.ui.home.ServerStepsDialog(stuck = true, onAppInfo = {}) {}
    },
    home("failed-engine") {
        HomeContent(ui(link = failed(LinkProblem.ENGINE, engine = Engine.ANDROID_AUTO), phones = listOf(pixel, iphone)), actions)
    },
    home("sheet-phones", opensWindow = true) {
        val ui = ui(phones = listOf(iphone, pixel, unknown))
        HomeContent(ui, actions)
        PhonesSheet(ui, actions, onDismiss = {})
    },
    home("sheet-network", opensWindow = true) {
        val ui = ui(phones = listOf(iphone, pixel))
        HomeContent(ui, actions)
        NetworkSheet(ui, actions, onDismiss = {})
    },
) }

private fun diagnosticsEntries(): List<GalleryEntry> = listOf(
    GalleryEntry("diagnostics", "idle") {
        DiagnosticsContent(DiagnosticsUi(LinkState.Idle, null, null, previewChecks, previewLog()), GalleryDiagnosticsActions)
    },
    // The stereo's system restarted twice under Wi-Fi Direct (WifiDirectCrashGuard): skipped since a date, with Try Wi-Fi Direct again.
    GalleryEntry("diagnostics", "wifi-direct-skipped") {
        DiagnosticsContent(DiagnosticsUi(LinkState.Idle, null, null,
            listOf(com.carlink.app.diagnostics.Checks.wifiDirect(hasFeature = true, skippedSince = 1_796_212_800_000L)), previewLog()),
            GalleryDiagnosticsActions)
    },
    // An FYT-type stereo whose Bluetooth is a ZLink-type module: the warning keeps the summary from "Everything looks ready".
    GalleryEntry("diagnostics", "stereo-bluetooth-external") {
        DiagnosticsContent(DiagnosticsUi(LinkState.Idle, null, null, com.carlink.app.ui.diagnostics.previewStereoChecks(),
            previewLog()), GalleryDiagnosticsActions)
    },
    GalleryEntry("diagnostics", "stereo-bluetooth-maybe") {
        DiagnosticsContent(DiagnosticsUi(LinkState.Idle, null, null, com.carlink.app.ui.diagnostics.previewStereoChecks(likely = false),
            previewLog()), GalleryDiagnosticsActions)
    },
    GalleryEntry("diagnostics", "connecting") {
        val started = remember { SystemClock.elapsedRealtime() - 12_000 }
        DiagnosticsContent(DiagnosticsUi(previewLink, null, started, previewChecks, previewLog()), GalleryDiagnosticsActions)
    },
    // Diagnostics › Phones: two phones' records (SessionManager.health) and a live notice in the session card.
    GalleryEntry("diagnostics", "phones-health") {
        val started = remember { SystemClock.elapsedRealtime() - 31_000 }
        val link = LinkState(LinkStage.CONNECTING, Engine.CARPLAY, Transport.WIRELESS, "Sara’s iPhone", 3, 4,
            notice = com.carlink.core.core.LinkNotice(com.carlink.core.core.LinkNoticeKind.RECOVERING,
                com.carlink.core.core.LinkRecovery.FRESH_WIFI_DIRECT))
        DiagnosticsContent(DiagnosticsUi(link, null, started, previewChecks, previewLog(),
            com.carlink.app.ui.diagnostics.previewHealth()), GalleryDiagnosticsActions)
    },
    // The Phones card alone (in the full screen it sits below the fold on most windows).
    GalleryEntry("diagnostics", "phones-card") {
        com.carlink.app.ui.premium.PremiumScreen("Diagnostics", onBack = {}) { margin ->
            androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(horizontal = margin)
                .widthIn(max = 900.dp)) {
                com.carlink.app.ui.diagnostics.PhonesHealthCard(com.carlink.app.ui.diagnostics.previewHealth())
            }
        }
    },
    // Report on GitHub: the confirmation sheet, and the QR code when the stereo has no browser.
    GalleryEntry("diagnostics", "report-confirm", opensWindow = true, configs = setOf("tablet", "car-landscape", "phone-portrait")) {
        DiagnosticsContent(DiagnosticsUi(LinkState.Idle, null, null, previewChecks, previewLog()), GalleryDiagnosticsActions)
        com.carlink.app.ui.diagnostics.IssueConfirmSheet(com.carlink.app.ui.diagnostics.previewIssueReport(), onOpen = {}, onCopyLog = {}, onCancel = {})
    },
    // The same sheet on an old version, for a report already sent an hour ago: update first, send again.
    GalleryEntry("diagnostics", "report-confirm-resend", opensWindow = true, configs = setOf("tablet", "car-landscape", "phone-portrait")) {
        DiagnosticsContent(DiagnosticsUi(LinkState.Idle, null, null, previewChecks, previewLog()), GalleryDiagnosticsActions)
        com.carlink.app.ui.diagnostics.IssueConfirmSheet(com.carlink.app.ui.diagnostics.previewIssueReport(), onOpen = {}, onCopyLog = {},
            onCancel = {}, sentAtMillis = System.currentTimeMillis() - 3_600_000, newerVersion = "1.0.16", installedVersion = "1.0.13")
    },
    GalleryEntry("diagnostics", "report-qr", opensWindow = true, configs = setOf("tablet", "car-landscape", "phone-portrait")) {
        DiagnosticsContent(DiagnosticsUi(LinkState.Idle, null, null, previewChecks, previewLog()), GalleryDiagnosticsActions)
        com.carlink.app.ui.diagnostics.IssueQrSheet(com.carlink.app.ui.diagnostics.previewIssueReport(), onShareLog = {}, onCopyLog = {}, onDone = {})
    },
    GalleryEntry("diagnostics", "phones-empty") {
        DiagnosticsContent(DiagnosticsUi(LinkState.Idle, null, null, previewChecks, previewLog(), emptyList()), GalleryDiagnosticsActions)
    },
)

private fun aboutEntries(): List<GalleryEntry> = listOf(
    GalleryEntry("about", "main") { AboutContent(previewFacts, onBack = {}) },
    GalleryEntry("about", "sheet-licenses", opensWindow = true) {
        AboutContent(previewFacts, onBack = {}, initialSheet = AboutSheet.LICENSES)
    },
)

private fun settingsEntries(): List<GalleryEntry> = listOf(
    // Concept E: icon rail, flat rows; Connection is the first page.
    GalleryEntry("settings", "root") {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {})
    },
    GalleryEntry("settings", "from-car-live") {
        SettingsContent(settingsPreviewUi().copy(liveEngine = com.carlink.core.core.Engine.ANDROID_AUTO), SettingsPreviewActions, onBack = {})
    },
    GalleryEntry("settings", "connection-paused") {
        SettingsContent(settingsPreviewUi(paused = true), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.CONNECTION)
    },
    // An FYT unit with the stereo's zLink (its pause switch), the zLink stand-in and another vendor app (its app info).
    GalleryEntry("settings", "connection-other-app") {
        val ui = settingsPreviewUi()
        SettingsContent(ui.copy(otherProjectionApps = listOf("Autokit"),
            connection = ui.connection.copy(zLinkInstalled = true, pauseZLink = true, zLinkBridgeOffered = true, stereoCarLinkOff = true)),
            SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.CONNECTION)
    },
    // Neither adb nor root: the steps by hand for the stereo's Car Link 2.0.
    GalleryEntry("settings", "stereo-car-link-by-hand", opensWindow = true) {
        com.carlink.app.ui.settings.StereoCarLinkDialog(com.carlink.core.connection.StereoCarLink.Result.NO_ACCESS, off = false, onDismiss = {}, onOpenApp = {})
    },
    GalleryEntry("settings", "connection-advanced") {
        SettingsContent(settingsPreviewUi().copy(rootAvailable = true), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.CONNECTION, initialAdvanced = Engine.CARPLAY)
    },
    // "Switch the car hotspot on" is on, but Android's permission for it was never given.
    GalleryEntry("settings", "connection-hotspot-not-allowed") {
        val ui = settingsPreviewUi()
        SettingsContent(ui.copy(systemSettingsAllowed = false, connection = ui.connection.copy(autoCarHotspot = true),
            unified = ui.unified.copy(connectionMethod = com.carlink.core.settings.ConnectionMethod.CAR_HOTSPOT)), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.CONNECTION, initialAdvanced = Engine.CARPLAY)
    },
    GalleryEntry("settings", "connection-external-module") {
        SettingsContent(settingsPreviewUi().copy(stereoBluetoothExternal = true, stereoBluetoothFyt = true,
            connection = settingsPreviewUi().connection.copy(wirelessOnExternalBluetooth = true)), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.CONNECTION, initialAdvanced = Engine.CARPLAY)
    },
    GalleryEntry("settings", "connection-same-wifi-wired") {
        val ui = settingsPreviewUi()
        SettingsContent(ui.copy(unified = ui.unified.copy(connectionMethod = com.carlink.core.settings.ConnectionMethod.SAME_WIFI,
            homeWifi = com.carlink.core.settings.WifiDetails("HomeNet", "homepassword"), sameWifiWired = true)),
            SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.CONNECTION, initialAdvanced = Engine.CARPLAY)
    },
    GalleryEntry("settings", "display") {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.DISPLAY)
    },
    GalleryEntry("settings", "display-schedule") {
        SettingsContent(settingsPreviewUi(schedule = true), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.DISPLAY)
    },
    // A phone is connected: the rows read at the start of a session say so.
    GalleryEntry("settings", "display-live") {
        SettingsContent(settingsPreviewUi().copy(liveEngine = com.carlink.core.core.Engine.CARPLAY), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.DISPLAY)
    },
    // Display › Resolution, frame rate and video: the picture settings power users change.
    GalleryEntry("settings", "display-advanced") {
        SettingsContent(settingsPreviewUi(customPicture = true), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.DISPLAY, initialAdvanced = Engine.CARPLAY)
    },
    GalleryEntry("settings", "display-advanced-android-auto") {
        SettingsContent(settingsPreviewUi(lab = true), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.DISPLAY, initialAdvanced = Engine.ANDROID_AUTO)
    },
    GalleryEntry("settings", "sound") {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.SOUND)
    },
    GalleryEntry("settings", "sound-advanced-carplay") {
        SettingsContent(settingsPreviewUi(lab = true), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.SOUND, initialAdvanced = Engine.CARPLAY)
    },
    // Sound › Advanced › Android Auto: the audio buffer and queue (#86) and the microphone.
    GalleryEntry("settings", "sound-advanced-android-auto") {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.SOUND, initialAdvanced = Engine.ANDROID_AUTO)
    },
    GalleryEntry("settings", "sheet-levels", opensWindow = true) {
        SettingsContent(settingsPreviewUi().let { it.copy(unified = it.unified.copy(navigationLevelDb = 9)) }, SettingsPreviewActions,
            onBack = {}, startCategory = SettingsCategory.SOUND, initialSheet = SheetKey.of(EssentialSheet.LEVELS))
    },
    GalleryEntry("settings", "sheet-aa-audio-buffer", opensWindow = true) {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.SOUND, initialAdvanced = Engine.ANDROID_AUTO,
            initialSheet = SheetKey.of(AdvancedSettings.all.first { it.id == "aa_audio_buffer" }))
    },
    GalleryEntry("settings", "general") {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.GENERAL)
    },
    // Lab unlocked; on low-end head units Automatic picks lite.
    GalleryEntry("settings", "general-lab") {
        val ui = settingsPreviewUi(lab = true).let { it.copy(display = it.display.copy(autoLite = true)) }
        SettingsContent(ui, SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.GENERAL)
    },
    // Opt-in for the gallery: the language row exists only with a second language. The long-text test renders it.
    GalleryEntry("settings", "sheet-language", opensWindow = true, configs = emptySet()) {
        SettingsContent(settingsPreviewUi().copy(languages = listOf("en", "fr", "pt-BR"), language = "fr"), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.GENERAL, initialSheet = SheetKey.of(EssentialSheet.LANGUAGE))
    },
    GalleryEntry("settings", "sheet-backup", opensWindow = true) {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.GENERAL,
            initialSheet = SheetKey.of(EssentialSheet.BACKUP))
    },
    // Settings › Car with the car brand row (Hyundai chosen on a generic screen); Navigation's rows are here too.
    GalleryEntry("settings", "car-brand") {
        SettingsContent(settingsPreviewUi(byd = false, carBrand = CarBrand.HYUNDAI), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.CAR)
    },
    GalleryEntry("settings", "car-advanced") {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.CAR, initialAdvanced = Engine.ANDROID_AUTO)
    },
    // Connection › Forget and re-pair with two phones: pick one, then confirm.
    GalleryEntry("settings", "dialog-forget-repair", opensWindow = true) {
        SettingsContent(settingsPreviewUi().copy(phones = listOf(HomeFakes.iphone, HomeFakes.pixel)), SettingsPreviewActions,
            onBack = {}, startCategory = SettingsCategory.CONNECTION)
        com.carlink.app.ui.home.ForgetRepairDialog(listOf(HomeFakes.iphone, HomeFakes.pixel), null, onConfirm = {}, onDismiss = {})
    },
    // General › Back up and restore › Back up: Wi-Fi passwords stay out unless included.
    GalleryEntry("settings", "dialog-backup-passwords", opensWindow = true) {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.GENERAL)
        com.carlink.app.ui.settings.BackupPasswordsDialog(onChoose = {}, onDismiss = {})
    },
    // General › Back up and restore › Restore: a checked backup without passwords, asked before anything changes.
    GalleryEntry("settings", "dialog-restore", opensWindow = true) {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.GENERAL)
        com.carlink.app.ui.settings.RestoreConfirmDialog(com.carlink.app.ui.settings.SettingsBackup.parse(
            """{"format":"carlink-settings","version":1,"created":1762950000000,"passwords":false,"carBrand":"HYUNDAI",
            "settings":{"carlink_unified":{"interface_size":"LARGE","day_night":"NIGHT"},"carlink":{"theme_mode":"DARK"}}}"""),
            onConfirm = {}, onDismiss = {})
    },
    GalleryEntry("settings", "sheet-car-brand", opensWindow = true) {
        SettingsContent(settingsPreviewUi(byd = false, carBrand = CarBrand.HYUNDAI), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.CAR, initialSheet = SheetKey.of(EssentialSheet.CAR_BRAND))
    },
    // The brand sheet with BYD chosen: the DiLink extras explained.
    GalleryEntry("settings", "sheet-car-brand-byd", opensWindow = true) {
        SettingsContent(settingsPreviewUi(byd = true), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.CAR, initialSheet = SheetKey.of(EssentialSheet.CAR_BRAND))
    },
    // Settings › Car › Steering-wheel buttons: four learned (one a vendor code with no Android name).
    GalleryEntry("settings", "sheet-wheel-keys", opensWindow = true) {
        SettingsContent(settingsPreviewUi(byd = false, wheelKeys = previewWheelKeys), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.CAR, initialSheet = SheetKey.of(EssentialSheet.WHEEL_KEYS))
    },
    // Learn pressed: waiting for the button, with the countdown and Cancel.
    GalleryEntry("settings", "sheet-wheel-keys-learning", opensWindow = true) {
        SettingsContent(settingsPreviewUi(byd = false, wheelKeys = previewWheelKeys), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.CAR)
        com.carlink.app.ui.settings.WheelKeysSheet(previewWheelKeys, onChange = {}, onDismiss = {},
            initialLearning = WheelAction.ANSWER)
    },
    // The old Navigation deep link opens Car, where its rows now sit.
    GalleryEntry("settings", "navigation") {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.NAVIGATION)
    },
    // #115: Share battery on, with its car model and plugs (BYD only), scrolled to the Battery group.
    GalleryEntry("settings", "navigation-battery") {
        SettingsContent(settingsPreviewUi(shareBattery = true), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.NAVIGATION,
            initialItem = 3)
    },
    GalleryEntry("settings", "sheet-ev-model", opensWindow = true) {
        SettingsContent(settingsPreviewUi(shareBattery = true), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.NAVIGATION,
            initialSheet = SheetKey.of(EssentialSheet.EV_MODEL))
    },
    GalleryEntry("settings", "sheet-connection-method", opensWindow = true) {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.CONNECTION,
            initialSheet = SheetKey.of(EssentialSheet.CONNECTION_METHOD))
    },
    GalleryEntry("settings", "sheet-hotspot", opensWindow = true) {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.CONNECTION,
            initialSheet = SheetKey.of(EssentialSheet.SAME_WIFI))
    },
    // The car hotspot, filled from the stereo, with "Read from the car".
    GalleryEntry("settings", "sheet-car-hotspot", opensWindow = true) {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.CONNECTION,
            initialSheet = SheetKey.of(EssentialSheet.CAR_HOTSPOT))
    },
    GalleryEntry("settings", "sheet-picture-custom", opensWindow = true) {
        SettingsContent(settingsPreviewUi(customPicture = true), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.DISPLAY, initialSheet = SheetKey.of(EssentialSheet.PICTURE))
    },
    GalleryEntry("settings", "sheet-interface-size", opensWindow = true) {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {}, startCategory = SettingsCategory.DISPLAY,
            initialSheet = SheetKey.of(EssentialSheet.INTERFACE_SIZE))
    },
    GalleryEntry("settings", "sheet-advanced-choice", opensWindow = true) {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.DISPLAY, initialAdvanced = Engine.ANDROID_AUTO,
            initialSheet = SheetKey.of(AdvancedSettings.all.first { it.id == "aa_resolution" }))
    },
    // #83: 10 mm steps between the CarPlay size presets.
    GalleryEntry("settings", "sheet-carplay-width", opensWindow = true) {
        SettingsContent(settingsPreviewUi(), SettingsPreviewActions, onBack = {},
            startCategory = SettingsCategory.DISPLAY, initialAdvanced = Engine.CARPLAY,
            initialSheet = SheetKey.of(AdvancedSettings.all.first { it.id == "cp_width" }))
    },
)

