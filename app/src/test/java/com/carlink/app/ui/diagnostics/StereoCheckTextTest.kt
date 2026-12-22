package com.carlink.app.ui.diagnostics

import com.carlink.app.R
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
}
