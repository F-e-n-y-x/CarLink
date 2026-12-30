package com.carlink.app.ui.home

import android.app.Application
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import com.carlink.app.gallery.HomeFakes
import com.carlink.app.ui.theme.CarLinkTheme
import com.carlink.app.ui.theme.ThemeMode
import com.carlink.app.ui.theme.UiProfile
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkNotice
import com.carlink.core.core.LinkNoticeKind
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.Transport
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #97: the dropping hint is Home's own sentence, above the button, so a short screen shows it whole. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w860dp-h400dp-land-xxhdpi", application = Application::class)
class UsbDroppingHomeTest {
    @get:Rule val rule = createComposeRule()

    @Test fun theHintReplacesTheUsualSentence() {
        val link = LinkState(LinkStage.CONNECTING, Engine.CARPLAY, Transport.USB, HomeFakes.iphone.name, 2, 4,
            notice = LinkNotice(LinkNoticeKind.USB_DROPPING))
        rule.mainClock.autoAdvance = false
        rule.setContent { CarLinkTheme(UiProfile.HANDHELD, ThemeMode.DARK) { HomeContent(HomeFakes.ui(link = link), HomeFakes.actions) } }
        rule.mainClock.advanceTimeBy(1_000)
        rule.onAllNodesWithText("CarPlay keeps restarting", substring = true).assertCountEquals(1)
        rule.onAllNodesWithText("usually takes a few seconds", substring = true).assertCountEquals(0)
    }
}
