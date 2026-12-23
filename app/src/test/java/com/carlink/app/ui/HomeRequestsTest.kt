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
class HomeRequestsTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Before fun clear() = HomeRequests.forgetAll()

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
        assertEquals(emptyList<HomeRequests.Request>(), HomeRequests.take(intent))
        assertFalse(intent.hasExtra(HomeActivity.EXTRA_AUTO_PHONE_ADDRESS))
        assertFalse(intent.hasExtra(HomeActivity.EXTRA_AUTO_PHONE_KIND))
    }

    @Test fun anotherAppsWirelessRecoveryIsIgnored() {
        val intent = external().putExtra("page", "wireless-recovery")
        assertEquals(emptyList<HomeRequests.Request>(), HomeRequests.take(intent))
        assertFalse(intent.hasExtra("page"))
    }

    @Test fun aGuessedOrMadeUpTokenIsIgnored() {
        val intent = external().putExtra("page", "wireless-recovery").putExtra(HomeRequests.EXTRA_TOKEN, "0123456789abcdef")
        assertEquals(emptyList<HomeRequests.Request>(), HomeRequests.take(intent))
        assertFalse(intent.hasExtra(HomeRequests.EXTRA_TOKEN))
    }

    @Test fun settingsPageIsLeftAlone() {
        val intent = HomeActivity.carSettingsIntent(context)
        assertEquals(emptyList<HomeRequests.Request>(), HomeRequests.take(intent))
        assertEquals("settings", intent.getStringExtra("page"))
    }

    @Test fun carLinksAutoPhoneRouteStillStartsThePhone() {
        val sent = HomeRequests.autoPhoneIntent(context, "AA:BB:CC:DD:EE:FF", PhoneKind.IPHONE, "iPhone")
        assertEquals(ComponentName(context, HomeActionActivity::class.java), sent.component)
        val home = viaTrampoline(sent)
        assertEquals(ComponentName(context, HomeActivity::class.java), home.component)
        assertEquals(listOf(HomeRequests.Request.AutoPhone("AA:BB:CC:DD:EE:FF", PhoneKind.IPHONE, "iPhone")), HomeRequests.take(home))
    }

    @Test fun theTrampolineKeepsHomeLaunchersFlagsAndStaysAnActionlessStart() {
        val sent = HomeRequests.autoPhoneIntent(context, "AA:BB:CC:DD:EE:FF", PhoneKind.ANDROID, null)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val home = viaTrampoline(sent)
        val wanted = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        assertEquals(wanted, home.flags and wanted)
        // LaunchIntoProjection (#176): CarLink's own starts carry no action, so they stay on Home.
        assertEquals(null, home.action)
    }

    @Test fun wirelessRecoveryThroughTheTrampolineIsHonoured() {
        val home = viaTrampoline(Intent(context, HomeActionActivity::class.java).putExtra("page", "wireless-recovery"))
        assertEquals(listOf(HomeRequests.Request.WifiRecovery), HomeRequests.take(home))
    }

    @Test fun diPlaysWifiResetGoesThroughTheTrampoline() {
        HomeRequests.wireDiPlay() // what CarLinkApplication does; DiPlay's reset button builds its intent with homeIntent
        val reset = com.shilapi.xcertplay.CarPlayHostIntegration.homeIntent(context, "wireless-recovery")
        assertEquals(HomeActionActivity::class.java.name, reset.component?.className)
        val settings = com.shilapi.xcertplay.CarPlayHostIntegration.homeIntent(context, "settings")
        assertEquals(HomeActivity::class.java.name, settings.component?.className)
        assertEquals(listOf(HomeRequests.Request.WifiRecovery), HomeRequests.take(viaTrampoline(reset)))
    }

    @Test fun aForwardedIntentWorksOnlyOnce() {
        val home = viaTrampoline(HomeRequests.autoPhoneIntent(context, "AA:BB:CC:DD:EE:FF", PhoneKind.ANDROID, null))
        val copy = Intent(home)
        assertEquals(1, HomeRequests.take(home).size)
        assertEquals(emptyList<HomeRequests.Request>(), HomeRequests.take(copy))
    }

    @Test fun aTokenFromAnEarlierProcessIsIgnored() {
        val home = viaTrampoline(HomeRequests.autoPhoneIntent(context, "AA:BB:CC:DD:EE:FF", PhoneKind.ANDROID, null))
        HomeRequests.forgetAll() // what a process restart does
        assertEquals(emptyList<HomeRequests.Request>(), HomeRequests.take(home))
    }

    @Test fun aTrampolineRelaunchedFromRecentsDoesNotRepeatTheAction() {
        val sent = HomeRequests.autoPhoneIntent(context, "AA:BB:CC:DD:EE:FF", PhoneKind.ANDROID, null)
            .addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY)
        assertEquals(emptyList<HomeRequests.Request>(), HomeRequests.take(viaTrampoline(sent)))
    }

    @Test fun theTrampolineIsNotExportedAndHomeIs() {
        val pm = context.packageManager
        assertFalse(pm.getActivityInfo(ComponentName(context, HomeActionActivity::class.java), PackageManager.GET_META_DATA).exported)
        assertTrue(pm.getActivityInfo(ComponentName(context, HomeActivity::class.java), PackageManager.GET_META_DATA).exported)
    }
}
