package com.carlink.app.ui.home

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.carlink.app.R
import com.carlink.app.ui.components.isolate
import com.carlink.app.ui.components.phoneTitle
import com.carlink.app.ui.components.phoneIcon
import com.carlink.app.ui.theme.CarLinkTokens
import com.carlink.app.ui.theme.UiProfile
import com.carlink.core.core.Transport
import com.carlink.core.detect.BluetoothAvailability
import com.carlink.core.settings.WirelessPath

/** One status of Home's dock: Bluetooth, the wireless path, the phone. */
internal class StatusItem(val label: String, val value: String, @DrawableRes val icon: Int, val status: Color?,
                          val onClick: (() -> Unit)? = null)

/** What tapping each status opens: Bluetooth settings, the connection-type picker, the phone list. */
internal class StatusTaps(val onBluetooth: () -> Unit, val onNetwork: () -> Unit, val onPhones: () -> Unit)

@Composable
internal fun statusItems(mode: HomeMode, ui: HomeUi, taps: StatusTaps): List<StatusItem> {
    val colors = CarLinkTokens.colors
    val bt = ui.home.bluetooth
    val link = ui.home.link
    // A session in progress or running: its own transport and phone, not the idle defaults.
    val inSession = mode == HomeMode.CONNECTING || mode == HomeMode.NOT_ANSWERING || mode == HomeMode.CONNECTED
    // The running session's own path (a fallback changes it), else the one the next start takes.
    val path = if ((inSession && link.transport == Transport.USB) || mode == HomeMode.CABLE_ONLY) null
        else link.path.takeIf { inSession } ?: ui.network?.path ?: WirelessPath.WIFI_DIRECT
    val phones = ui.home.phones
    val phone = ui.home.usualPhone
    // USB sessions have no Bluetooth address, so the paired list may not hold the phone; its name still does.
    val sessionPhone = link.phoneName?.takeIf { inSession }
    val sessionKind = when (link.engine) {
        com.carlink.core.core.Engine.CARPLAY -> com.carlink.core.core.PhoneKind.IPHONE
        com.carlink.core.core.Engine.ANDROID_AUTO -> com.carlink.core.core.PhoneKind.ANDROID
        null -> com.carlink.core.core.PhoneKind.UNKNOWN
    }
    return listOf(
        // On a stereo whose module carries Bluetooth, Android's own switch says nothing about wireless.
        if (ui.bluetoothViaModule) StatusItem(stringResource(R.string.carlink_home_chip_bluetooth),
            stringResource(R.string.carlink_home_bt_chip_module), R.drawable.carlink_ic_bluetooth, colors.success, taps.onBluetooth)
        else StatusItem(stringResource(R.string.carlink_home_chip_bluetooth), stringResource(when (bt) {
            BluetoothAvailability.READY -> R.string.carlink_home_bt_chip_on
            BluetoothAvailability.OFF -> R.string.carlink_home_bt_chip_off
            BluetoothAvailability.NO_PERMISSION -> R.string.carlink_home_bt_no_permission
            BluetoothAvailability.UNSUPPORTED -> R.string.carlink_home_bt_chip_unsupported
        }), if (bt == BluetoothAvailability.READY) R.drawable.carlink_ic_bluetooth else R.drawable.carlink_ic_bluetooth_disabled,
            if (bt == BluetoothAvailability.READY) colors.success else colors.warning, taps.onBluetooth),
        StatusItem(stringResource(R.string.carlink_home_chip_network), when (path) {
            WirelessPath.SAME_WIFI -> ui.network?.ssid?.let { stringResource(R.string.carlink_home_net_same_wifi_named, isolate(it)) }
                ?: stringResource(R.string.carlink_home_net_same_wifi)
            WirelessPath.CAR_HOTSPOT -> stringResource(R.string.carlink_home_net_hotspot)
            WirelessPath.WIFI_DIRECT -> stringResource(R.string.carlink_home_net_direct)
            WirelessPath.HEADUNIT_SERVER -> stringResource(R.string.carlink_home_net_server)
            null -> stringResource(R.string.carlink_transport_usb_cable)
        }, when (path) {
            WirelessPath.SAME_WIFI -> R.drawable.carlink_ic_wifi
            WirelessPath.CAR_HOTSPOT -> R.drawable.carlink_ic_wifi_tethering
            WirelessPath.WIFI_DIRECT -> R.drawable.carlink_ic_p2p
            WirelessPath.HEADUNIT_SERVER -> R.drawable.carlink_ic_phone_android
            null -> R.drawable.carlink_ic_usb
        }, if (path == WirelessPath.SAME_WIFI) colors.success else null, taps.onNetwork),
        if (sessionPhone != null) {
            StatusItem(stringResource(R.string.carlink_home_chip_phone), isolate(phoneTitle(sessionPhone)), phoneIcon(sessionKind),
                if (mode == HomeMode.CONNECTED) colors.success else null, taps.onPhones)
        } else {
            StatusItem(stringResource(R.string.carlink_home_chip_phone),
                phone?.name?.let { isolate(phoneTitle(it)) }
                    ?: if (phones.isEmpty()) stringResource(R.string.carlink_home_no_phones)
                    else pluralStringResource(R.plurals.carlink_home_phone_count, phones.size, phones.size),
                phone?.let { phoneIcon(it.kind) } ?: R.drawable.carlink_ic_smartphone,
                if (phone?.connected == true) colors.success else null, taps.onPhones)
        },
    )
}

private val car: Boolean @Composable get() = CarLinkTokens.profile == UiProfile.CAR

/** Panel corner radius: a large automotive radius that still reads as a bar, not a pill. */
@Composable
internal fun statusPanelShape() = RoundedCornerShape(if (car) 32.dp else 24.dp)
