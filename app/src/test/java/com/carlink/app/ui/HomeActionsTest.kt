package com.carlink.app.ui

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.carlink.core.core.PhoneKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * HomeActivity is exported (launcher, HOME, CAR_DOCK), so its sensitive extras (auto-connect a
 * Bluetooth phone, reset CarPlay's Wi-Fi) count only when they came through CarLink's own
 * non-exported [HomeActionActivity].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HomeActionsTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Before fun clear() = HomeActions.forgetAll()

    private fun external(): Intent = Intent(context, HomeActivity::class.java)

    private fun viaTrampoline(sent: Intent): Intent {
        val controller = Robolectric.buildActivity(HomeActionActivity::class.java, sent).create()
        val started = shadowOf(controller.get()).nextStartedActivity
        assertTrue("the trampoline finishes at once", controller.get().isFinishing)
        return started
    }

    @Test fun anotherAppsAutoPhoneExtrasAreIgnoredAndRemoved() {
        val intent = external()
            .putExtra(HomeActivity.EXTRA_AUTO_PHONE_ADDRESS, "AA:BB:CC:DD:EE:FF")
            .putExtra(HomeActivity.EXTRA_AUTO_PHONE_KIND, PhoneKind.ANDROID.name)
            .putExtra(HomeActivity.EXTRA_AUTO_PHONE_NAME, "Pixel")
        assertEquals(emptyList<HomeActions.Request>(), HomeActions.take(intent))
        assertFalse(intent.hasExtra(HomeActivity.EXTRA_AUTO_PHONE_ADDRESS))
        assertFalse(intent.hasExtra(HomeActivity.EXTRA_AUTO_PHONE_KIND))
    }

    @Test fun anotherAppsWirelessRecoveryIsIgnored() {
        val intent = external().putExtra("page", "wireless-recovery")
        assertEquals(emptyList<HomeActions.Request>(), HomeActions.take(intent))
        assertFalse(intent.hasExtra("page"))
    }

    @Test fun aGuessedOrMadeUpTokenIsIgnored() {
        val intent = external().putExtra("page", "wireless-recovery").putExtra(HomeActions.EXTRA_TOKEN, "0123456789abcdef")
        assertEquals(emptyList<HomeActions.Request>(), HomeActions.take(intent))
        assertFalse(intent.hasExtra(HomeActions.EXTRA_TOKEN))
    }

    @Test fun settingsPageIsLeftAlone() {
        val intent = HomeActivity.carSettingsIntent(context)
        assertEquals(emptyList<HomeActions.Request>(), HomeActions.take(intent))
        assertEquals("settings", intent.getStringExtra("page"))
    }

    @Test fun carLinksAutoPhoneRouteStillStartsThePhone() {
        val sent = HomeActions.autoPhoneIntent(context, "AA:BB:CC:DD:EE:FF", PhoneKind.IPHONE, "iPhone")
        assertEquals(ComponentName(context, HomeActionActivity::class.java), sent.component)
        val home = viaTrampoline(sent)
        assertEquals(ComponentName(context, HomeActivity::class.java), home.component)
        assertEquals(listOf(HomeActions.Request.AutoPhone("AA:BB:CC:DD:EE:FF", PhoneKind.IPHONE, "iPhone")), HomeActions.take(home))
    }

    @Test fun theTrampolineKeepsHomeLaunchersFlagsAndStaysAnActionlessStart() {
        val sent = HomeActions.autoPhoneIntent(context, "AA:BB:CC:DD:EE:FF", PhoneKind.ANDROID, null)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val home = viaTrampoline(sent)
        val wanted = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        assertEquals(wanted, home.flags and wanted)
        // LaunchIntoProjection (#176): CarLink's own starts carry no action, so they stay on Home.
        assertEquals(null, home.action)
    }

    @Test fun wirelessRecoveryThroughTheTrampolineIsHonoured() {
        val home = viaTrampoline(Intent(context, HomeActionActivity::class.java).putExtra("page", "wireless-recovery"))
        assertEquals(listOf(HomeActions.Request.WifiRecovery), HomeActions.take(home))
    }

    @Test fun aForwardedIntentWorksOnlyOnce() {
        val home = viaTrampoline(HomeActions.autoPhoneIntent(context, "AA:BB:CC:DD:EE:FF", PhoneKind.ANDROID, null))
        val copy = Intent(home)
        assertEquals(1, HomeActions.take(home).size)
        assertEquals(emptyList<HomeActions.Request>(), HomeActions.take(copy))
    }

    @Test fun aTokenFromAnEarlierProcessIsIgnored() {
        val home = viaTrampoline(HomeActions.autoPhoneIntent(context, "AA:BB:CC:DD:EE:FF", PhoneKind.ANDROID, null))
        HomeActions.forgetAll() // what a process restart does
        assertEquals(emptyList<HomeActions.Request>(), HomeActions.take(home))
    }

    @Test fun aTrampolineRelaunchedFromRecentsDoesNotRepeatTheAction() {
        val sent = HomeActions.autoPhoneIntent(context, "AA:BB:CC:DD:EE:FF", PhoneKind.ANDROID, null)
            .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertEquals(emptyList<HomeActions.Request>(), HomeActions.take(viaTrampoline(sent)))
    }

    @Test fun theTrampolineIsNotExportedAndHomeIs() {
        val pm = context.packageManager
        assertFalse(pm.getActivityInfo(ComponentName(context, HomeActionActivity::class.java), PackageManager.GET_META_DATA).exported)
        assertTrue(pm.getActivityInfo(ComponentName(context, HomeActivity::class.java), PackageManager.GET_META_DATA).exported)
    }
}
