package com.carlink.app.update

import android.app.Application
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/**
 * "Install manually": the verified APK in cache/updates is handed to Android's installer through
 * CarLinkFileProvider as a content:// URI with read access, never as a file:// path, and nothing
 * outside that folder is handed out.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class ManualInstallIntentTest {
    private val app: Application = RuntimeEnvironment.getApplication()

    @Test fun opensTheApkWithTheViewIntentOnAContentUri() {
        val file = File(File(app.cacheDir, "updates").apply { mkdirs() }, "CarLink-1.1.0.apk").apply { writeText("apk") }
        assertTrue(PackageInstallerUpdater(app).openForManualInstall(file))
        val intent = shadowOf(app).nextStartedActivity
        assertNotNull(intent)
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertEquals("content", intent.data!!.scheme)
        assertEquals("${app.packageName}.carlink.files", intent.data!!.authority)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertTrue("the file stays", file.exists())
    }

    @Test fun aFileOutsideTheUpdateFolderIsNotHandedOut() {
        val stray = File(app.filesDir.apply { mkdirs() }, "stray.apk").apply { writeText("apk") }
        assertFalse(PackageInstallerUpdater(app).openForManualInstall(stray))
        assertNull(shadowOf(app).nextStartedActivity)
    }
}
