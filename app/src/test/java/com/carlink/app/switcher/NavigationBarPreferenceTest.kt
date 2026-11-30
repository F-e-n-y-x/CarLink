package com.carlink.app.switcher

import android.app.Application
import android.graphics.PathMeasure
import com.carlink.core.core.Engine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class NavigationBarPreferenceTest {
    private lateinit var app: Application

    @Before fun clear() {
        app = RuntimeEnvironment.getApplication()
        NavigationBarPreference.preferences(app).edit().clear().commit()
    }

    @Test fun theBarIsOffUntilTheDriverTurnsItOn() {
        assertFalse(NavigationBarPreference.DEFAULT_ENABLED)
        assertFalse(NavigationBarPreference.enabled(app))
    }

    @Test fun theSwitchIsKept() {
        NavigationBarPreference.setEnabled(app, true)
        assertTrue(NavigationBarPreference.enabled(app))
        NavigationBarPreference.setEnabled(app, false)
        assertFalse(NavigationBarPreference.enabled(app))
    }

    @Test fun theAccessibilityServiceIsNotOnUntilAndroidListsIt() {
        assertFalse(NavigationBarService.isEnabled(app))
    }

    @Test fun swipeSideDefaultsToBothAndPersists() {
        assertEquals(NavigationBarPreference.Side.BOTH, NavigationBarPreference.side(app))
        NavigationBarPreference.setSide(app, NavigationBarPreference.Side.LEFT)
        assertEquals(NavigationBarPreference.Side.LEFT, NavigationBarPreference.side(app))
        NavigationBarPreference.setSide(app, NavigationBarPreference.Side.RIGHT)
        assertEquals(NavigationBarPreference.Side.RIGHT, NavigationBarPreference.side(app))
    }

    @Test fun projectionVisibilityIsOptInAndOffByDefault() {
        assertFalse(NavigationBarPreference.showDuringProjection(app))
        assertFalse(NavigationBarEdgePolicy.shouldShow(true, false, projectionVisible = true))
        assertTrue(NavigationBarEdgePolicy.shouldShow(true, false, projectionVisible = false))
        NavigationBarPreference.setShowDuringProjection(app, true)
        assertTrue(NavigationBarPreference.showDuringProjection(app))
        assertTrue(NavigationBarEdgePolicy.shouldShow(true, true, projectionVisible = true))
        assertFalse(NavigationBarEdgePolicy.shouldShow(false, true, projectionVisible = true))
    }

    @Test fun barBackRoutesToAndroidAutoOnlyWhenItsProjectionIsVisible() {
        assertTrue(NavigationBarEdgePolicy.shouldSendBackToAndroidAuto(setOf(Engine.ANDROID_AUTO)))
        assertFalse(NavigationBarEdgePolicy.shouldSendBackToAndroidAuto(setOf(Engine.CARPLAY)))
        assertFalse(NavigationBarEdgePolicy.shouldSendBackToAndroidAuto(emptySet()))
    }

    @Test fun touchReplayRetainsIntermediateScrollPoints() {
        val stroke = NavigationBarReplayStroke()
        stroke.start(10f, 10f)
        stroke.append(10f, 50f)
        val path = stroke.finish(40f, 50f)
        assertTrue(PathMeasure(path, false).length > 69f)
    }

    @Test fun onlyTheChosenSwipeEdgeIsAttached() {
        for (side in NavigationBarPreference.Side.entries) {
            assertFalse("disabled $side left", NavigationBarEdgePolicy.shouldAttach(false, side, onRight = false))
            assertFalse("disabled $side right", NavigationBarEdgePolicy.shouldAttach(false, side, onRight = true))
        }
        assertTrue(NavigationBarEdgePolicy.shouldAttach(true, NavigationBarPreference.Side.LEFT, onRight = false))
        assertFalse(NavigationBarEdgePolicy.shouldAttach(true, NavigationBarPreference.Side.LEFT, onRight = true))
        assertFalse(NavigationBarEdgePolicy.shouldAttach(true, NavigationBarPreference.Side.RIGHT, onRight = false))
        assertTrue(NavigationBarEdgePolicy.shouldAttach(true, NavigationBarPreference.Side.RIGHT, onRight = true))
        assertTrue(NavigationBarEdgePolicy.shouldAttach(true, NavigationBarPreference.Side.BOTH, onRight = false))
        assertTrue(NavigationBarEdgePolicy.shouldAttach(true, NavigationBarPreference.Side.BOTH, onRight = true))
    }
}
