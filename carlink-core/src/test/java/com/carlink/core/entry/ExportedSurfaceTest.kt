package com.carlink.core.entry

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Engine entry points other apps must not reach. Both are upstream defaults that an engine update
 * (docs/VENDOR_CHANGES.md, upstream-diff procedure) would quietly bring back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class ExportedSurfaceTest {
    /** DiPlay's dashboard-map service for third-party launchers: CarLink has no switch to allow it. */
    @Test fun otherAppsCannotBindTheCarPlayMap() {
        val context = RuntimeEnvironment.getApplication()
        val service = ComponentName(context.packageName, "com.shilapi.xcertplay.MapEmbedService")
        assertFalse(context.packageManager.getServiceInfo(service, 0).exported)
        val byAction = context.packageManager.queryIntentServices(Intent("com.shihab.diplay.action.EMBED_MAP"), 0)
        assertTrue(byAction.toString(), byAction.isEmpty())
    }

    /**
     * Android Auto's projection screen turns key broadcasts into key presses on the phone. Only
     * DiAuto's own receivers send them (with setPackage), so the receiver is not exported.
     */
    @Test fun otherAppsCannotSendKeysIntoAndroidAuto() {
        val source = vendorFile("diauto/app/src/main/java/com/andrerinas/openheadunit/aap/AapProjectionActivity.kt").readText()
        val registrations = source.lines().filter { "registerReceiver(this, keyEventReceiver" in it }
        assertTrue("keyEventReceiver registration not found", registrations.isNotEmpty())
        for (line in registrations) assertTrue(line, "RECEIVER_NOT_EXPORTED" in line)
    }

    private fun vendorFile(path: String): File {
        var dir: File? = File(System.getProperty("user.dir")!!).absoluteFile
        while (dir != null && !File(dir, "vendor").isDirectory) dir = dir.parentFile
        return File(dir ?: error("vendor/ not found above ${System.getProperty("user.dir")}"), "vendor/$path")
    }
}
