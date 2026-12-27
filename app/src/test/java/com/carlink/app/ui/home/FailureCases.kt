package com.carlink.app.ui.home

import com.carlink.app.gallery.HomeFakes
import com.carlink.app.ui.NetworkPreview
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.StereoBluetooth
import com.carlink.core.settings.ConnectionMethod
import com.carlink.core.settings.WirelessPath

/** Every failure as a driver meets it: the docs' table, the layout check and the pictures all go through this list. */
internal object FailureCases {
    class Case(val name: String, val problem: LinkProblem?, val ui: HomeUi)

    private val same = NetworkPreview(WirelessPath.SAME_WIFI, "Home Wi-Fi", joinedSsid = "Home Wi-Fi", savedSameWifi = "Home Wi-Fi", method = ConnectionMethod.SAME_WIFI)
    private val hotspot = NetworkPreview(WirelessPath.CAR_HOTSPOT, null, savedHotspot = "MyCar", method = ConnectionMethod.CAR_HOTSPOT)
    private val direct = NetworkPreview(WirelessPath.WIFI_DIRECT, null, method = ConnectionMethod.AUTOMATIC)

    private fun case(name: String, problem: LinkProblem?, network: NetworkPreview = same, engine: Engine = Engine.CARPLAY,
                     transport: Transport = Transport.WIRELESS, link: com.carlink.core.core.LinkState.() -> com.carlink.core.core.LinkState = { this },
                     ui: HomeUi.() -> HomeUi = { this }): Case {
        val phone = if (engine == Engine.CARPLAY) HomeFakes.iphone else HomeFakes.pixel
        val failed = HomeFakes.failed(problem ?: LinkProblem.ENGINE, engine, transport).copy(problem = problem, phoneAddress = phone.address, step = 1,
            path = network.path.takeIf { transport == Transport.WIRELESS }).link()
        return Case(name, problem, HomeFakes.ui(link = failed, phones = listOf(phone), network = network, stereo = StereoBluetooth.NONE).ui())
    }

    val all: List<Case> = listOf(
        case("iPhone, wireless", LinkProblem.PHONE_DID_NOT_ANSWER, direct),
        case("Android phone, twice in a row", LinkProblem.PHONE_DID_NOT_ANSWER, direct, Engine.ANDROID_AUTO, link = { copy(bluetoothFailures = 2) }),
        case("over the stereo's Bluetooth module", LinkProblem.PHONE_DID_NOT_ANSWER, direct,
            ui = { copy(stereo = StereoBluetooth.ZLINK_DAEMON, stereoCarPlay = StereoBluetooth.ZLINK_DAEMON, connection = connection.copy(wirelessOnExternalBluetooth = true)) }),
        case("on the cable", LinkProblem.PHONE_DID_NOT_ANSWER, same, transport = Transport.USB),
        case("", LinkProblem.BLUETOOTH, direct),
        case("its signals say Android phone", LinkProblem.BLUETOOTH, direct, link = { copy(likelyKind = PhoneKind.ANDROID) }),
        case("an Android phone set as iPhone", LinkProblem.WRONG_PHONE_TYPE, direct, link = { copy(likelyKind = PhoneKind.ANDROID) }),
        case("", LinkProblem.BLUETOOTH_OFF),
        case("", LinkProblem.BLUETOOTH_UNUSABLE),
        case("", LinkProblem.NO_IPHONE_SELECTED),
        case("", LinkProblem.PHONE_NOT_PAIRED, engine = Engine.ANDROID_AUTO),
        case("", LinkProblem.PAIRING_LOST),
        case("", LinkProblem.SAME_WIFI_DETAILS_MISSING),
        case("no name known", LinkProblem.SAME_WIFI_DETAILS_MISSING, same.copy(ssid = null, joinedSsid = null, savedSameWifi = "")),
        case("", LinkProblem.CAR_HOTSPOT_DETAILS_MISSING, hotspot.copy(savedHotspot = "")),
        case("", LinkProblem.CAR_HOTSPOT_OFF, hotspot),
        case("on no network", LinkProblem.SAME_WIFI_NOT_JOINED, same.copy(joinedSsid = null)),
        case("on another network", LinkProblem.SAME_WIFI_NOT_JOINED, same.copy(joinedSsid = "Garage")),
        case("", LinkProblem.SAME_WIFI_PHONE_HOTSPOT),
        case("perhaps the phone's own hotspot", LinkProblem.PHONE_REFUSED_WIFI, link = { copy(ownHotspot = "Home Wi-Fi") }),
        case("Same Wi-Fi", LinkProblem.PHONE_REFUSED_WIFI),
        case("Wi-Fi Direct", LinkProblem.PHONE_REFUSED_WIFI, direct),
        case("after Use Wi-Fi Direct once", LinkProblem.PHONE_REFUSED_WIFI, same, link = { copy(path = WirelessPath.WIFI_DIRECT, directOnce = true) }),
        case("Same Wi-Fi", LinkProblem.PHONE_NEVER_REACHED_CAR),
        case("Same Wi-Fi saved without a password", LinkProblem.PHONE_NEVER_REACHED_CAR, same.copy(passwordUnsure = true, passwordMissing = true)),
        case("car hotspot", LinkProblem.PHONE_DID_NOT_JOIN, hotspot),
        case("Wi-Fi Direct", LinkProblem.CAR_WIFI_SETUP_FAILED, direct),
        case("car hotspot", LinkProblem.CAR_WIFI_SETUP_FAILED, hotspot),
        case("", LinkProblem.WIFI_DIRECT_TAKEN, direct),
        case("", LinkProblem.WIFI_OFF),
        case("", LinkProblem.LOCATION_OFF),
        case("", LinkProblem.PERMISSIONS),
        case("", LinkProblem.OVERLAY),
        case("", LinkProblem.VPN_CONSENT, transport = Transport.USB),
        case("", LinkProblem.MIC_PRIVACY, transport = Transport.USB),
        case("", LinkProblem.CAMERA_PRIVACY, transport = Transport.USB, engine = Engine.ANDROID_AUTO),
        case("CarPlay started and dropped", LinkProblem.USB, transport = Transport.USB, link = { copy(wiredDrops = true) }),
        case("", LinkProblem.USB, transport = Transport.USB, engine = Engine.ANDROID_AUTO),
        case("wireless", LinkProblem.LINK_TOO_WEAK),
        case("on the cable", LinkProblem.LINK_TOO_WEAK, transport = Transport.USB, engine = Engine.ANDROID_AUTO),
        case("", LinkProblem.PICTURE_DECODER),
        case("Picture is Light already", LinkProblem.PICTURE_DECODER, ui = { copy(lightPicture = true) }),
        case("", LinkProblem.CARPLAY_AUTH_MISSING),
        case("", LinkProblem.CARPLAY_AUTH_FAILED),
        case("", LinkProblem.MFI_CHIP_SILENT),
        case("", LinkProblem.EXTERNAL_BLUETOOTH, ui = { copy(stereo = StereoBluetooth.FYT_MODULE, stereoCarPlay = StereoBluetooth.FYT_MODULE) }),
        case("FYT stereo with its Car Link app", LinkProblem.EXTERNAL_MODULE, ui = { copy(carLinkApp = true) }),
        case("other stereos", LinkProblem.EXTERNAL_MODULE),
        case("", LinkProblem.HEAD_UNIT_SERVER_OFF, NetworkPreview(WirelessPath.HEADUNIT_SERVER, null, method = ConnectionMethod.HEADUNIT_SERVER), Engine.ANDROID_AUTO),
        case("", LinkProblem.HEAD_UNIT_SERVER_STUCK, NetworkPreview(WirelessPath.HEADUNIT_SERVER, null, method = ConnectionMethod.HEADUNIT_SERVER), Engine.ANDROID_AUTO),
        case("", LinkProblem.ENGINE, direct),
        case("Android Auto on this screen", null, direct, Engine.ANDROID_AUTO, link = { copy(transport = null, path = null, phoneAddress = null) }),
        case("car hotspot, after Wi-Fi Direct failed too", LinkProblem.PHONE_REFUSED_WIFI, hotspot.copy(method = ConnectionMethod.AUTOMATIC),
            link = { copy(tried = listOf(WirelessPath.WIFI_DIRECT, WirelessPath.CAR_HOTSPOT)) }),
        case("car hotspot, after Wi-Fi Direct failed too", LinkProblem.PHONE_NEVER_REACHED_CAR, hotspot.copy(method = ConnectionMethod.AUTOMATIC),
            link = { copy(tried = listOf(WirelessPath.WIFI_DIRECT, WirelessPath.CAR_HOTSPOT)) }),
    )
}
