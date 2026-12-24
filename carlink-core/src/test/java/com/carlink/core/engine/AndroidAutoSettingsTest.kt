package com.carlink.core.engine

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Bundle
import com.carlink.core.connection.aa.AaSessionSettings
import com.carlink.core.connection.aa.AaSessionValues
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** The main process's side of ":aa"'s settings when ":aa" is dead, broken or hung. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AndroidAutoSettingsTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val values = Bundle().apply { putInt("fps-limit", 60) }
    private val calls = AtomicInteger()
    private val hang = CountDownLatch(1)

    @After fun tearDown() {
        hang.countDown()
        AndroidAutoSettings.answerTimeoutMillis = 20_000
    }

    /** ":aa", with [answer] for the n-th call. */
    private fun engine(answer: (Int) -> Bundle?) = ShadowContentResolver.registerProviderInternal(
        AndroidAutoSettingsProvider.authority(app), object : ContentProvider() {
            override fun onCreate() = true
            override fun call(method: String, arg: String?, extras: Bundle?) = answer(calls.incrementAndGet())
            override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
            override fun getType(uri: Uri) = null
            override fun insert(uri: Uri, values: ContentValues?) = null
            override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
            override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
        })

    @Test fun aWriteThatWasTakenIsASuccess() {
        engine { Bundle() }
        assertTrue(AndroidAutoSettings.write(app, values))
        assertEquals(1, calls.get())
    }

    @Test fun aProcessThatDiedDuringTheWriteIsAskedOnceMore() {
        engine { n -> if (n == 1) throw IllegalStateException("the process died") else Bundle() }
        assertTrue(AndroidAutoSettings.write(app, values))
        assertEquals(2, calls.get())
    }

    @Test fun aWriteThatFailsTwiceIsReported() {
        engine { throw IllegalStateException("the process is gone") }
        assertFalse(AndroidAutoSettings.write(app, values))
        assertEquals(2, calls.get())
    }

    @Test fun aHungProcessDoesNotHoldTheCallerForever() {
        AndroidAutoSettings.answerTimeoutMillis = 200
        engine { hang.await(5, TimeUnit.SECONDS); Bundle() }
        assertFalse(AndroidAutoSettings.write(app, values))
        assertEquals("not asked again: it would only wait again", 1, calls.get())
        assertNull("a read does not wait forever either", AndroidAutoSettings.readOrNull(app))
    }

    @Test fun aProcessThatDiesAndThenHangsHasOneDeadline() {
        AndroidAutoSettings.answerTimeoutMillis = 2_000
        engine { n -> if (n == 1) { Thread.sleep(1_800); throw IllegalStateException("the process died") } else { hang.await(8, TimeUnit.SECONDS); Bundle() } }
        val started = System.nanoTime()
        assertFalse(AndroidAutoSettings.write(app, values))
        val took = (System.nanoTime() - started) / 1_000_000
        assertTrue("took $took ms", took < 3_000)
        assertEquals(2, calls.get())
    }

    /** The floating panel's size slider runs on the main thread. */
    @Test fun aCustomSizeDoesNotWaitForAndroidAutoAndIsAppliedAfterItsSetting() {
        engine { hang.await(5, TimeUnit.SECONDS); Bundle() }
        fun asked() = org.robolectric.Shadows.shadowOf(app).broadcastIntents.count { it.action == com.carlink.core.connection.aa.AaProtocol.ACTION_COMMAND }
        val started = System.nanoTime()
        com.carlink.core.connection.aa.AaLiveSize.requestCustom(app, 120) {}
        assertTrue("the caller goes on at once", (System.nanoTime() - started) / 1_000_000 < 2_000)
        assertEquals("the size waits for its setting", 0, asked())
        hang.countDown()
        com.carlink.core.connection.EngineWrites.submit {}.get(5, TimeUnit.SECONDS)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, asked())
    }

    @Test fun theSessionsSettingsFailLoudly() {
        engine { throw IllegalStateException("the process is gone") }
        assertThrows(EngineSettingsException::class.java) { AaSessionSettings.apply(app, AaSessionValues(mapOf("fps-limit" to 60), null)) }
    }

    @Test fun theRealProviderStoresWhatItIsGiven() {
        ShadowContentResolver.registerProviderInternal(AndroidAutoSettingsProvider.authority(app),
            Robolectric.buildContentProvider(AndroidAutoSettingsProvider::class.java).create(AndroidAutoSettingsProvider.authority(app)).get())
        assertTrue(AndroidAutoSettings.write(app, values))
        assertEquals(60, AndroidAutoSettings.read(app).getInt("fps-limit"))
    }
}
