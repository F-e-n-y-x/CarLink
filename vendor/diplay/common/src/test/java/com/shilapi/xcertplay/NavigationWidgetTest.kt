// CarLink: new file, see docs/VENDOR_CHANGES.md.
package com.shilapi.xcertplay

import android.widget.FrameLayout
import android.widget.TextView
import com.shilapi.xcertplay.glance.CarPlayGlance
import com.shilapi.xcertplay.host.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class NavigationWidgetTest {
    private val context = RuntimeEnvironment.getApplication()
    private val standalone = CarPlayHostIntegration.appName

    @After fun reset() { CarPlayHostIntegration.appName = standalone }

    private fun title(glance: CarPlayGlance.Snapshot): String =
        NavigationWidgetUpdater.views(context, glance).apply(context, FrameLayout(context))
            .findViewById<TextView>(R.id.widget_distance).text.toString()

    @Test fun namesTheHostWhileCarPlayIsNotConnected() {
        assertEquals("DiPlay by itself", standalone, title(CarPlayGlance.Snapshot()))
        CarPlayHostIntegration.appName = "CarLink"
        assertEquals("CarLink", title(CarPlayGlance.Snapshot()))
        assertEquals("no route", "CarPlay", title(CarPlayGlance.Snapshot(connected = true)))
    }
}
