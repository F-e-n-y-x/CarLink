package com.carlink.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Where a status tapped on CarPlay's waiting view leads. */
class HomeSheetRouteTest {
    @Test fun `Home comes to the front from anywhere else`() {
        assertEquals(listOf(Route.HOME), stackForHomeSheet(listOf(Route.HOME)))
        assertEquals(listOf(Route.HOME), stackForHomeSheet(listOf(Route.HOME, Route.SETTINGS, Route.DIAGNOSTICS)))
    }

    @Test fun `a setup under way is not thrown away`() {
        listOf(Route.SETUP, Route.SETUP_PAIR, Route.SETUP_FINISH).forEach { assertNull(it.name, stackForHomeSheet(listOf(Route.HOME, it))) }
        assertNull(stackForHomeSheet(listOf(Route.HOME, Route.SETUP, Route.SETTINGS)))
    }
}
