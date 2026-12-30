package com.carlink.app.ui.settings

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.carlink.app.R
import com.carlink.app.ui.premium.IonButton
import com.carlink.core.connection.StereoCarLink

/** The adb command for a computer, as the stereo's Car Link is [off] or on now. Not translated. */
internal fun stereoCarLinkCommand(off: Boolean) =
    if (off) "adb shell pm enable com.syu.carlink" else "adb shell pm disable-user --user 0 com.syu.carlink"

/** What came of switching the stereo's Car Link 2.0, when it did not simply work. [off]: how the app is now. */
@Composable
internal fun StereoCarLinkDialog(result: StereoCarLink.Result, off: Boolean, onDismiss: () -> Unit, onOpenApp: () -> Unit) =
    com.carlink.app.ui.flow.FlowMaterial {
        val scheme = MaterialTheme.colorScheme
        val byHand = result == StereoCarLink.Result.NO_ACCESS || result == StereoCarLink.Result.REFUSED
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(when {
                result == StereoCarLink.Result.RESTART -> R.string.carlink_stereo_car_link_restart_title
                result == StereoCarLink.Result.NOT_APPROVED -> R.string.carlink_stereo_car_link_approve_title
                else -> R.string.carlink_stereo_car_link_by_hand_title
            })) },
            text = { Text(when (result) {
                StereoCarLink.Result.RESTART -> stringResource(R.string.carlink_stereo_car_link_restart)
                StereoCarLink.Result.NOT_APPROVED -> stringResource(R.string.carlink_stereo_car_link_approve_retry)
                else -> stringResource(when {
                    off -> R.string.carlink_stereo_car_link_by_hand_on
                    // Refused: the command got through, so debugging is on already.
                    result == StereoCarLink.Result.REFUSED -> R.string.carlink_stereo_car_link_by_hand_off
                    else -> R.string.carlink_stereo_car_link_need_debugging
                },
                    stereoCarLinkCommand(off))
            }, Modifier.verticalScroll(rememberScrollState()), color = scheme.onSurfaceVariant) },
            confirmButton = {
                if (byHand) IonButton(stringResource(R.string.carlink_stereo_car_link_open), onOpenApp)
                else IonButton(stringResource(R.string.carlink_restore_error_ok), onDismiss)
            },
            dismissButton = if (byHand) ({ GhostDismiss(onDismiss) }) else null,
            containerColor = scheme.surfaceContainerHigh,
        )
    }

@Composable
private fun GhostDismiss(onDismiss: () -> Unit) =
    com.carlink.app.ui.premium.GlassButton(stringResource(R.string.carlink_wheel_key_cancel), onDismiss)
