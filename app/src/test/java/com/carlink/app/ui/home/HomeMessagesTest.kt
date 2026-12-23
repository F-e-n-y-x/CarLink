package com.carlink.app.ui.home

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeMessagesTest {
    @After fun tearDown() = HomeMessages.close()

    @Test fun `a message about the attempt ends with the picture`() {
        HomeMessages.post(HomeMessage.PHONE_BLUETOOTH_AGAIN)
        HomeMessages.onConnected()
        assertNull(HomeMessages.current.value)
    }

    @Test fun `a changed setting stays until the driver closes it`() {
        HomeMessages.post(HomeMessage.DIRECT_VIDEO_ON)
        HomeMessages.onConnected()
        assertEquals(HomeMessage.DIRECT_VIDEO_ON, HomeMessages.current.value)
        HomeMessages.close()
        assertNull(HomeMessages.current.value)
    }
}
