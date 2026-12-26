package com.carlink.app.gallery

import com.carlink.app.Languages
import com.carlink.app.ui.setup.DeviceType
import com.carlink.app.ui.setup.SetupActions
import com.carlink.app.ui.setup.SetupContent
import com.carlink.app.ui.setup.SetupItem
import com.carlink.app.ui.setup.SetupPermission
import com.carlink.app.ui.setup.SetupPermissions
import com.carlink.app.ui.setup.SetupStep
import com.carlink.app.ui.setup.SetupUi
import com.carlink.core.connection.PairingSession
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkNotice
import com.carlink.core.core.LinkNoticeKind
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.PairedPhone
import com.carlink.core.settings.CarBrand

private object GallerySetupActions : SetupActions

/** The first-time setup, one entry per screen (and the pairing and connecting screens' live states). */
internal fun setupEntries(): List<GalleryEntry> = with(HomeFakes) {
    val carName = "CarLink-4F2A"
    val all = SetupPermissions.items(35).map { (item, names) -> SetupPermission(item, names, granted = false) }
    // The find-your-phone group allowed; the overlay and everything later still open.
    val found = all.map { it.copy(granted = it.item.group == com.carlink.app.ui.setup.SetupGroup.FIND) }
    val granted = all.map { it.copy(granted = it.item != SetupItem.VPN) }
    fun ui(step: SetupStep, pairing: PairingSession.State = PairingSession.State.Waiting(carName), link: LinkState = LinkState.Idle,
           phone: PairedPhone? = null, cable: Boolean = false, perms: List<SetupPermission> = found, brand: CarBrand? = null,
           detected: CarBrand? = null, device: DeviceType = DeviceType.CAR, kind: PhoneKind? = null) =
        SetupUi(step, perms, brand, detected, pairing, carName, visible = true, link = link, phone = phone, cable = cable,
            deviceType = device, phoneKind = kind)
    fun entry(name: String, content: () -> SetupUi) = GalleryEntry("setup", name) { SetupContent(content(), GallerySetupActions) }
    val connecting = LinkState(LinkStage.CONNECTING, Engine.CARPLAY, Transport.WIRELESS, iphone.name, 3, 4, notice = LinkNotice(LinkNoticeKind.SLOW))
    val pairedIphone = PairingSession.State.Paired(iphone.address, iphone.name, PhoneKind.IPHONE)
    listOf(
        entry("language") { ui(SetupStep.LANGUAGE).copy(languages = Languages.available) },
        entry("hello") { ui(SetupStep.HELLO).copy(languages = listOf("en", "sl")) },
        entry("device-car") { ui(SetupStep.DEVICE, brand = CarBrand.HYUNDAI) },
        entry("device-byd-detected") { ui(SetupStep.DEVICE, detected = CarBrand.BYD) },
        entry("device-two-wheeler") { ui(SetupStep.DEVICE, device = DeviceType.TWO_WHEELER, brand = CarBrand.TVS) },
        entry("device-tablet") { ui(SetupStep.DEVICE, device = DeviceType.TABLET) },
        entry("phone") { ui(SetupStep.PHONE, kind = PhoneKind.IPHONE) },
        entry("phone-mobile") { ui(SetupStep.PHONE, device = DeviceType.MOBILE) },
        entry("allow") { ui(SetupStep.ALLOW, perms = all, kind = PhoneKind.IPHONE) },
        entry("allow-refused") {
            ui(SetupStep.ALLOW, perms = all, kind = PhoneKind.ANDROID).let { it.copy(refused = setOf(SetupItem.BLUETOOTH)) }
        },
        entry("allow-blocked") {
            ui(SetupStep.ALLOW, perms = all).copy(refused = setOf(SetupItem.BLUETOOTH, SetupItem.NEARBY_WIFI), blocked = true)
        },
        entry("pair-iphone") { ui(SetupStep.PAIR, kind = PhoneKind.IPHONE) },
        entry("pair-none-yet") { ui(SetupStep.PAIR, kind = PhoneKind.IPHONE).copy(noPhoneYet = true) },
        entry("pair-zlink") { ui(SetupStep.PAIR, kind = PhoneKind.IPHONE).copy(otherApps = listOf("ZLink"), otherAppPausesZLink = true) },
        entry("pair-bluetooth-off") { ui(SetupStep.PAIR, PairingSession.State.BluetoothOff) },
        entry("pair-external-bluetooth") { ui(SetupStep.PAIR, cable = true).copy(wirelessUnavailable = true) },
        entry("pair-cable") { ui(SetupStep.PAIR, cable = true) },
        entry("connect-iphone") { ui(SetupStep.CONNECT, pairedIphone, connecting, iphone, perms = all.map { it.copy(granted = it.item != SetupItem.OVERLAY && it.item != SetupItem.MICROPHONE) }) },
        entry("connect-wired-iphone") {
            ui(SetupStep.CONNECT, link = LinkState(LinkStage.CONNECTING, Engine.CARPLAY, Transport.USB, "iPhone", 2, 4), cable = true,
                perms = found, kind = PhoneKind.IPHONE)
        },
        entry("connect-failed-location") {
            ui(SetupStep.CONNECT, pairedIphone, failed(com.carlink.core.core.LinkProblem.LOCATION_OFF), iphone, perms = granted)
        },
        entry("connect-failed-direct-taken") {
            ui(SetupStep.CONNECT, pairedIphone, failed(com.carlink.core.core.LinkProblem.WIFI_DIRECT_TAKEN), iphone, perms = granted)
        },
        entry("connect-failed-wrong-type") {
            ui(SetupStep.CONNECT, pairedIphone, failed(com.carlink.core.core.LinkProblem.WRONG_PHONE_TYPE)
                .copy(phoneAddress = iphone.address, likelyKind = PhoneKind.ANDROID), iphone.copy(name = "Galaxy S25"), perms = granted)
        },
        entry("connect-failed-wifi-password") {
            ui(SetupStep.CONNECT, pairedIphone, failed(com.carlink.core.core.LinkProblem.CAR_HOTSPOT_DETAILS_MISSING), iphone, perms = granted)
        },
        entry("done") {
            ui(SetupStep.DONE, pairedIphone, LinkState(LinkStage.CONNECTED, Engine.CARPLAY, Transport.WIRELESS, iphone.name, 4, 4), iphone,
                perms = found)
        },
        entry("finish") { ui(SetupStep.DONE, perms = found).copy(finishOnly = true) },
    )
}
