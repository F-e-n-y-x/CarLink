package com.carlink.app.ui.diagnostics

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.carlink.app.R
import com.carlink.app.diagnostics.CarPlayAuthSource
import com.carlink.app.diagnostics.CheckFix
import com.carlink.app.diagnostics.CheckId
import com.carlink.app.diagnostics.CheckResult
import com.carlink.app.diagnostics.CheckStatus
import com.carlink.app.diagnostics.DecoderInfo
import com.carlink.app.ui.components.ltr
import com.carlink.core.detect.StereoBluetooth
import com.carlink.core.detect.StereoBluetoothSignal
import com.carlink.core.settings.AppLanguage
import com.shilapi.xcertplay.orchestration.MfiTarget

/** What a check row says: title, supporting line, an optional note, and the Fix label. */
data class CheckText(val title: String, val supporting: String? = null, val note: String? = null, val fixLabel: String? = null)

/** The driver-facing words for a [CheckResult]. Kept apart from [com.carlink.app.diagnostics.Checks] so that stays string-free. */
@Composable
fun checkText(result: CheckResult): CheckText {
    val ok = result.status == CheckStatus.PASS
    val fixLabel = when (result.fix) {
        null -> null
        CheckFix.ResumeAutoConnect -> stringResource(R.string.carlink_diag_resume)
        CheckFix.TryWifiDirectAgain -> stringResource(R.string.carlink_diag_p2p_try_again)
        CheckFix.PauseZLink -> stringResource(R.string.carlink_diag_pause_zlink)
        else -> stringResource(R.string.carlink_diag_fix)
    }
    @Composable fun s(id: Int) = stringResource(id)
    val text = when (result.id) {
        CheckId.CARPLAY_AUTHENTICATION -> when (result.authSource) {
            CarPlayAuthSource.BUNDLED -> CheckText(s(R.string.carlink_diag_auth_ok), s(R.string.carlink_diag_auth_bundled))
            CarPlayAuthSource.INSTALLED -> CheckText(s(R.string.carlink_diag_auth_ok), s(R.string.carlink_diag_auth_installed))
            CarPlayAuthSource.EXTERNAL -> CheckText(s(R.string.carlink_diag_auth_external),
                stringResource(R.string.carlink_diag_auth_external_body, s(when (result.mfiTarget) {
                    MfiTarget.I2C -> R.string.carlink_diag_auth_target_i2c
                    MfiTarget.REMOTE -> R.string.carlink_diag_auth_target_remote
                    else -> R.string.carlink_diag_auth_target_ch341
                })))
            CarPlayAuthSource.MISSING, null -> CheckText(s(R.string.carlink_diag_auth_missing),
                note = s(R.string.carlink_diag_auth_missing_note))
        }
        CheckId.BLUETOOTH -> when (result.status) {
            CheckStatus.PASS -> CheckText(s(R.string.carlink_diag_bt_on))
            CheckStatus.INFO -> CheckText(s(R.string.carlink_diag_bt_absent), s(R.string.carlink_diag_bt_absent_body))
            else -> CheckText(s(R.string.carlink_diag_bt_off), s(R.string.carlink_diag_bt_off_body))
        }
        CheckId.STEREO_BLUETOOTH -> stereoText(result)
        CheckId.BLUETOOTH_PERMISSION -> if (ok) CheckText(s(R.string.carlink_diag_bt_perm_ok))
            else CheckText(s(R.string.carlink_diag_bt_perm_missing), s(R.string.carlink_diag_bt_perm_body))
        CheckId.PAIRED_PHONES -> {
            val count = result.count ?: 0
            if (count == 0) CheckText(s(R.string.carlink_diag_phones_none), s(R.string.carlink_diag_phones_none_body))
            else CheckText(
                pluralStringResource(R.plurals.carlink_diag_phones_count, count, count),
                if (result.unknownCount > 0) {
                    pluralStringResource(R.plurals.carlink_diag_phones_unknown, result.unknownCount, result.unknownCount)
                } else s(R.string.carlink_diag_phones_body),
            )
        }
        CheckId.AUTO_CONNECT -> when (result.status) {
            CheckStatus.PASS -> CheckText(s(R.string.carlink_diag_auto_on))
            CheckStatus.INFO -> CheckText(s(R.string.carlink_diag_auto_off), s(R.string.carlink_diag_auto_off_body))
            else -> CheckText(s(R.string.carlink_diag_auto_paused), s(R.string.carlink_diag_auto_paused_body))
        }
        CheckId.LOCATION_PERMISSION -> if (ok) CheckText(s(R.string.carlink_diag_location_ok))
            else CheckText(s(R.string.carlink_diag_location_missing), s(R.string.carlink_diag_location_body))
        CheckId.NEARBY_WIFI_PERMISSION -> if (ok) CheckText(s(R.string.carlink_diag_nearby_ok))
            else CheckText(s(R.string.carlink_diag_nearby_missing), s(R.string.carlink_diag_nearby_body))
        CheckId.MICROPHONE_PERMISSION -> if (ok) CheckText(s(R.string.carlink_diag_mic_ok))
            else CheckText(s(R.string.carlink_diag_mic_missing), s(R.string.carlink_diag_mic_body))
        CheckId.NOTIFICATIONS_PERMISSION -> if (ok) CheckText(s(R.string.carlink_diag_notif_ok))
            else CheckText(s(R.string.carlink_diag_notif_missing), s(R.string.carlink_diag_notif_body))
        CheckId.SENSOR_PRIVACY -> if (ok) CheckText(s(R.string.carlink_diag_privacy_ok))
            else CheckText(s(R.string.carlink_diag_privacy_off), s(R.string.carlink_diag_privacy_body))
        CheckId.OVERLAY -> if (ok) CheckText(s(R.string.carlink_diag_overlay_ok))
            else CheckText(s(R.string.carlink_diag_overlay_missing), s(R.string.carlink_diag_overlay_body))
        CheckId.BATTERY_OPTIMIZATION -> if (ok) CheckText(s(R.string.carlink_diag_battery_ok))
            else CheckText(s(R.string.carlink_diag_battery_on), s(R.string.carlink_diag_battery_body))
        CheckId.USB_HOST -> if (ok) CheckText(s(R.string.carlink_diag_usb_ok), s(R.string.carlink_diag_usb_ok_body))
            else CheckText(s(R.string.carlink_diag_usb_missing), s(R.string.carlink_diag_usb_missing_body))
        CheckId.WIFI_DIRECT -> if (ok) CheckText(s(R.string.carlink_diag_p2p_ok))
            else if (result.skippedSince != null) CheckText(s(R.string.carlink_diag_p2p_skipped),
                stringResource(R.string.carlink_diag_p2p_skipped_body,
                    java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, AppLanguage.formatLocale(LocalContext.current)).format(java.util.Date(result.skippedSince))))
            else CheckText(s(R.string.carlink_diag_p2p_missing), s(R.string.carlink_diag_p2p_missing_body))
        CheckId.H264_DECODER -> if (ok) CheckText(s(R.string.carlink_diag_avc_ok), decoderDetail(result.decoder))
            else CheckText(s(R.string.carlink_diag_avc_missing), s(R.string.carlink_diag_avc_missing_body))
        CheckId.PHONE_HOTSPOT -> if (ok) CheckText(s(R.string.carlink_diag_hotspot_ok))
            else CheckText(s(R.string.carlink_diag_hotspot_on_phone),
                stringResource(R.string.carlink_diag_hotspot_body, result.apps.firstOrNull() ?: ""))
        CheckId.UNISOC_USB -> CheckText(s(R.string.carlink_diag_unisoc_usb), s(R.string.carlink_diag_unisoc_usb_body))
        CheckId.CLOCK -> if (ok) CheckText(s(R.string.carlink_diag_clock_ok))
            else CheckText(s(R.string.carlink_diag_clock_wrong), s(R.string.carlink_diag_clock_body))
        CheckId.STORAGE -> if (ok) CheckText(s(R.string.carlink_diag_storage_ok))
            else CheckText(s(R.string.carlink_diag_storage_low), s(R.string.carlink_diag_storage_body))
        CheckId.OTHER_VPN -> if (ok) CheckText(s(R.string.carlink_diag_vpn_ok))
            else CheckText(s(R.string.carlink_diag_vpn_other), s(R.string.carlink_diag_vpn_body))
        CheckId.COMPETING_APPS -> if (ok) CheckText(s(R.string.carlink_diag_competing_ok))
            else CheckText(s(R.string.carlink_diag_competing_found),
                stringResource(if (result.fix == CheckFix.PauseZLink) R.string.carlink_diag_competing_zlink_body
                    else R.string.carlink_diag_competing_body, result.apps.joinToString(", ")))
        CheckId.HEVC_DECODER -> if (ok) CheckText(s(R.string.carlink_diag_hevc_ok), decoderDetail(result.decoder))
            else CheckText(s(R.string.carlink_diag_hevc_missing), s(R.string.carlink_diag_hevc_missing_body))
    }
    return text.copy(fixLabel = fixLabel)
}

/** The car stereo's Bluetooth: built in, an external module (with the evidence in plain words), or maybe one. */
@Composable
private fun stereoText(result: CheckResult): CheckText {
    val report = result.stereo
    val classification = report?.classification ?: StereoBluetooth.NONE
    if (classification == StereoBluetooth.NONE) {
        return CheckText(stringResource(R.string.carlink_diag_stereo_bt_ok), stringResource(stereoBodyRes(classification, false)))
    }
    result.provenBluetooth?.let {
        return CheckText(stringResource(R.string.carlink_diag_stereo_bt_ok), stringResource(provenBodyRes(it)))
    }
    val evidence = report!!.signals.map { stringResource(signalText(it)) }
        .joinToString(stringResource(R.string.carlink_diag_stereo_signal_separator))
    val note = if (result.overridden) stringResource(R.string.carlink_diag_stereo_bt_override_note) else null
    val body = stringResource(stereoBodyRes(classification, report.socketDenied), evidence)
    return if (classification == StereoBluetooth.LIKELY_FALSE_POSITIVE) {
        CheckText(stringResource(R.string.carlink_diag_stereo_bt_maybe), body, note)
    } else {
        CheckText(stringResource(R.string.carlink_diag_stereo_bt_external), body, note)
    }
}

/** Sessions connected over this Bluetooth, so CarLink stays with it. */
internal fun provenBodyRes(route: com.carlink.core.connection.BluetoothRoute): Int = when (route) {
    com.carlink.core.connection.BluetoothRoute.MODULE -> R.string.carlink_diag_stereo_bt_proven_module
    com.carlink.core.connection.BluetoothRoute.OWN -> R.string.carlink_diag_stereo_bt_proven_own
}

/** The check's sentence; a module socket Android keeps apps from is said plainly (#154). */
internal fun stereoBodyRes(classification: StereoBluetooth, socketDenied: Boolean): Int = when {
    classification == StereoBluetooth.NONE -> R.string.carlink_diag_stereo_bt_ok_body
    classification == StereoBluetooth.LIKELY_FALSE_POSITIVE -> R.string.carlink_diag_stereo_bt_maybe_body
    socketDenied -> R.string.carlink_diag_stereo_bt_external_denied_body
    else -> R.string.carlink_diag_stereo_bt_external_body
}

private fun signalText(signal: StereoBluetoothSignal): Int = when (signal) {
    StereoBluetoothSignal.MODULE_SERVICE_ANSWERS -> R.string.carlink_diag_stereo_signal_service
    StereoBluetoothSignal.FYT_SETTING -> R.string.carlink_diag_stereo_signal_fyt_setting
    StereoBluetoothSignal.FYT_SERIAL_PORT -> R.string.carlink_diag_stereo_signal_fyt_port
    StereoBluetoothSignal.MODULE_SERIAL_PORT -> R.string.carlink_diag_stereo_signal_module_port
    StereoBluetoothSignal.MODULE_SETTING -> R.string.carlink_diag_stereo_signal_module_setting
}

@Composable
private fun decoderDetail(decoder: DecoderInfo?): String? {
    decoder ?: return null
    val w = decoder.maxWidth
    val h = decoder.maxHeight
    return if (w != null && h != null) stringResource(R.string.carlink_diag_decoder_detail, ltr(decoder.name), ltr("$w×$h"))
    else ltr(decoder.name)
}
