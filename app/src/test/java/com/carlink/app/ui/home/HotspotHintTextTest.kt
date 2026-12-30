package com.carlink.app.ui.home

import android.app.Application
import com.carlink.app.R
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class HotspotHintTextTest {
    /** Any metered router can look like an Android hotspot, so the doubtful text keeps the ordinary advice. */
    @Test fun theDoubtfulHotspotTextAlsoSaysToCheckThePassword() {
        val context = RuntimeEnvironment.getApplication()
        assertTrue("password" in context.getString(R.string.carlink_home_error_maybe_own_hotspot_body, "Net"))
    }
}
