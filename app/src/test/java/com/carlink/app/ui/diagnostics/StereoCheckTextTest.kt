package com.carlink.app.ui.diagnostics

import com.carlink.app.R
import com.carlink.app.diagnostics.CheckId
import com.carlink.app.diagnostics.CheckStatus
import com.carlink.app.diagnostics.Checks
import com.carlink.core.connection.BluetoothRoute
import com.carlink.core.detect.StereoBluetooth
import org.junit.Assert.assertEquals
import org.junit.Test

/** The car stereo Bluetooth check's sentence (#154: a socket Android blocks is named as such). */
class StereoCheckTextTest {
    @Test fun aDeniedModuleSocketIsSaidPlainly() {
        assertEquals(R.string.carlink_diag_stereo_bt_external_denied_body, stereoBodyRes(StereoBluetooth.EXTERNAL_UNKNOWN, socketDenied = true))
        assertEquals(R.string.carlink_diag_stereo_bt_external_body, stereoBodyRes(StereoBluetooth.EXTERNAL_UNKNOWN, socketDenied = false))
        assertEquals(R.string.carlink_diag_stereo_bt_maybe_body, stereoBodyRes(StereoBluetooth.LIKELY_FALSE_POSITIVE, socketDenied = false))
        assertEquals(R.string.carlink_diag_stereo_bt_ok_body, stereoBodyRes(StereoBluetooth.NONE, socketDenied = false))
    }

    /** #183: once sessions connected over one of the two Bluetooths, the check is fine and names it. */
    @Test fun aBluetoothThatConnectedIsFineAndNamed() {
        val report = previewStereoChecks(likely = false).first { it.id == CheckId.STEREO_BLUETOOTH }.stereo!!
        assertEquals(CheckStatus.WARN, Checks.stereoBluetooth(report, overridden = false).status)
        for ((route, text) in mapOf(BluetoothRoute.MODULE to R.string.carlink_diag_stereo_bt_proven_module,
            BluetoothRoute.OWN to R.string.carlink_diag_stereo_bt_proven_own)) {
            val check = Checks.stereoBluetooth(report, overridden = false, proven = route)
            assertEquals(CheckStatus.PASS, check.status)
            assertEquals(text, provenBodyRes(check.provenBluetooth!!))
        }
    }
}
