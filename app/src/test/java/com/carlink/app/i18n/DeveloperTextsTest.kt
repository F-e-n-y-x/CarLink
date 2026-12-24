package com.carlink.app.i18n

import android.content.Context
import com.carlink.app.diagnostics.IssueReporter
import com.carlink.app.diagnostics.LastSession
import com.carlink.app.diagnostics.LogSummaryReader
import com.carlink.app.ui.diagnostics.factLines
import com.carlink.app.ui.diagnostics.hostReason
import com.carlink.app.ui.diagnostics.hostTitle
import com.carlink.app.ui.diagnostics.logHeader
import com.carlink.core.connection.FailureReason
import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState
import com.carlink.core.core.Engine
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.Confidence
import com.carlink.core.detect.Fact
import com.carlink.core.detect.FactSource
import com.carlink.core.detect.HostFacts
import com.carlink.core.detect.HostKind
import com.carlink.core.detect.HostReason
import com.carlink.core.detect.HostSign
import com.carlink.core.detect.PhoneFacts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The log, the log summary and the issue report are read by the developers: English in every language ([PseudoContext]). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class DeveloperTextsTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val other = PseudoContext(RuntimeEnvironment.getApplication())

    @Test fun theLogHeaderAndTheSettingsInTheSummaryStayEnglish() {
        assertEquals(logHeader(app), logHeader(other))
        val rows = LogSummaryReader.settingRows(other, null)
        assertEquals(LogSummaryReader.settingRows(app, null), rows)
        assertTrue(rows.toString(), rows.any { it.first == "Appearance" || it.first == "Picture" })
    }

    @Test fun theIssueReportStaysEnglish() {
        val failed = SessionState.Failed(SessionRequest(Engine.CARPLAY, Transport.WIRELESS, null, null), null, FailureReason.WIFI_OFF, null)
        fun report(context: Context) = IssueReporter.build(context, IssueReporter.Inputs(mapOf(Engine.CARPLAY to LastSession(failed, 0)), emptyList(), null, emptyList()))
        val report = report(other)
        assertTrue(report.title, report.title.contains("CarPlay"))
        assertFalse(report.toString(), Regex("[àéîôù]").containsMatchIn(report.title + report.url))
        assertEquals(report(app).title, report.title)
    }

    /** Diagnostics › Detected kept its words when they moved to the resources. */
    @Test fun whatDiagnosticsDetectedSays() {
        val host = HostFacts(HostKind.HEAD_UNIT, Confidence.HIGH, listOf(HostReason(HostSign.SMALLEST_WIDTH, "600"), HostReason(HostSign.STEREO_FIRMWARE, "FYT")))
        assertEquals("This device: head unit (high confidence)", hostTitle(app, host))
        assertEquals(listOf("smallest width 600 dp", "FYT stereo firmware"), host.evidence.map { hostReason(app, it) })
        val facts = PhoneFacts(kind = Fact(PhoneKind.IPHONE, FactSource.DRIVER), maker = Fact("Apple", FactSource.BLUETOOTH_UUID),
            model = Fact("iPhone99,9", FactSource.SESSION), name = Fact("Mia", FactSource.NAME), session = PhoneKind.IPHONE)
        assertEquals(listOf("Type: iPhone (you chose)", "Has run: CarPlay", "Maker: Apple (Bluetooth services)",
            "Model: iPhone99,9 (phone's own report, not in the table yet)", "Name: Mia (name guess)"), factLines(app, facts))
    }
}
