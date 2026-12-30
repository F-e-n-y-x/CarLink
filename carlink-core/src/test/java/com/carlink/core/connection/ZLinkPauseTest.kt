package com.carlink.core.connection

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class ZLinkPauseTest {
    private val app: Application = org.robolectric.RuntimeEnvironment.getApplication()
    private fun sent() = shadowOf(app).broadcastIntents.filter { it.action == ZLinkPause.PACKAGE }

    private fun installZLink(enabled: Boolean = true) {
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = ZLinkPause.PACKAGE
            applicationInfo = ApplicationInfo().apply { packageName = ZLinkPause.PACKAGE; this.enabled = enabled }
        })
    }

    @Test fun offByDefaultAndSilentWithoutZLink() {
        assertFalse(ZLinkPause.paused(app))
        ZLinkPause.setPaused(app, true)
        assertTrue("the choice is kept", ZLinkPause.paused(app))
        assertTrue("no zLink: nothing is sent", sent().isEmpty())
    }

    @Test fun pauseAndResumeUseZLinksOwnCommandsOnlyForZLink() {
        installZLink()
        ZLinkPause.setPaused(app, true)
        ZLinkPause.setPaused(app, false)
        val (exit, enter) = sent()
        assertEquals(ZLinkPause.PACKAGE, exit.`package`)
        assertEquals("ACTION_EXIT", exit.getStringExtra("command"))
        assertEquals("ACTION_ENTER", enter.getStringExtra("command"))
    }

    @Test fun reassertSendsThePauseOnlyWhileTheDriverKeepsIt() {
        installZLink()
        ZLinkPause.reassert(app)
        assertTrue(sent().isEmpty())
        ZLinkPause.setPaused(app, true)
        ZLinkPause.reassert(app)
        assertEquals(listOf("ACTION_EXIT", "ACTION_EXIT"), sent().map { it.getStringExtra("command") })
    }

    @Test fun aDisabledZLinkIsNotOffered() {
        installZLink(enabled = false)
        assertFalse(ZLinkPause.installed(app))
    }
}
