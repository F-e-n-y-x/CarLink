package com.carlink.app.ui.home

import android.app.Application
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.carlink.app.ui.HomeActivity
import com.carlink.app.ui.Route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The CarPlay waiting window's Settings button opens Settings, not Home's front page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class CarPlayWaitingContentTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Test fun settingsOpensSettingsInHome() {
        val intent = CarPlayWaitingContent.homeIntent(context, Route.SETTINGS)
        assertEquals(HomeActivity::class.java.name, intent.component?.className)
        assertEquals("settings", intent.getStringExtra("page"))
    }

    @Test fun aTappedStatusOpensItsOwnSheetInHome() {
        HomeSheet.entries.forEach { sheet ->
            val intent = CarPlayWaitingContent.sheetIntent(context, sheet)
            assertEquals(HomeActivity::class.java.name, intent.component?.className)
            assertEquals(sheet, HomeSheet.of(intent.getStringExtra("page")))
            assertTrue(intent.flags and Intent.FLAG_ACTIVITY_REORDER_TO_FRONT != 0)
        }
        assertNull(HomeSheet.of("settings"))
        assertNull(HomeSheet.of(null))
    }

    @Test fun otherRoutesOpenHomeItselfInFront() {
        val intent = CarPlayWaitingContent.homeIntent(context, Route.HOME)
        assertEquals(HomeActivity::class.java.name, intent.component?.className)
        assertNull(intent.getStringExtra("page"))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_REORDER_TO_FRONT != 0)
    }
}
