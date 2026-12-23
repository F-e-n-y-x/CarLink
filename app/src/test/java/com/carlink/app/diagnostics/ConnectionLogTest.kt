package com.carlink.app.diagnostics

import android.app.Application
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.diagnostics.LogMasking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class ConnectionLogTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()

    @After fun clearEvents() = EventLog.clear()

    @Test fun masksBluetoothAddressesLikeDiAuto() {
        assertEquals("Phone [address] connected", LogMasking.mask("Phone AA:bb:01:23:45:67 connected"))
        assertEquals("id [address]", LogMasking.mask("id aa-bb-cc-dd-ee-ff"))
        // Times and versions are left alone.
        assertEquals("12:04:33.120 v1.2.3", LogMasking.mask("12:04:33.120 v1.2.3"))
    }

    @Test fun masksPasswordValues() {
        assertEquals("joined password=[hidden], psk: [hidden]", LogMasking.mask("joined password=s3cret!, psk: abc123"))
        assertEquals("passphrase=[hidden] ok", LogMasking.mask("passphrase=\"two words\" ok"))
        // Words alone are left alone.
        assertEquals("wrong password, try again", LogMasking.mask("wrong password, try again"))
    }

    @Test fun eventLogMasksAndKeepsOnlyTheNewestEntries() {
        repeat(EventLog.CAPACITY + 5) { EventLog.add("Test", "event $it") }
        EventLog.add("Bluetooth", "11:22:33:44:55:66 bonded")
        val entries = EventLog.entries.value
        assertEquals(EventLog.CAPACITY, entries.size)
        assertEquals("[address] bonded", entries.last().message)
    }

    @Test fun parsesDiAutoJournalLines() {
        val lines = ConnectionLog.parseDiAuto(listOf("1760000000000 [6] Handshake failed", "garbage", "1760000000500 [4] Started"))
        assertEquals(2, lines.size)
        assertEquals('E', lines[0].level)
        assertEquals(LogSource.ANDROID_AUTO, lines[0].source)
        assertEquals("Started", lines[1].text)
        assertEquals(1760000000500, lines[1].timeMillis)
    }

    @Test fun dropsDiAutoThreadIdPrefix() {
        val lines = ConnectionLog.parseDiAuto(listOf("1760000000000 [4] [2] Decoder stopped: New surface"))
        assertEquals("Decoder stopped: New surface", lines.single().text)
    }

    @Test fun datesDiPlayLinesFromTheHeaderAndRollsOverMidnight() {
        val lines = ConnectionLog.parseDiPlay(listOf(
            "DiPlay log started 2026-10-09 23:59:58.000 pid=1 path=x",
            "23:59:59.500  Video start failed",
            "00:00:01.000  Retrying",
        ), 0)
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        assertEquals(2, lines.size)
        assertEquals("2026-10-09 23:59:59.500", format.format(lines[0].timeMillis))
        assertEquals("2026-10-10 00:00:01.000", format.format(lines[1].timeMillis))
        assertEquals('E', lines[0].level)
    }

    @Test fun anIdleWiredControlReadIsNotAProblemButAFailureIs() {
        val counters = "elapsedMs=100 readCalls=1833 writeCalls=40 readTimeouts=1797 ends=0 failures=0 maxReadMs=104 maxWriteMs=6"
        val prefix = "CONNECTION_DIAGNOSTIC attempt=12 run=1 phase=CONTROL wired io"
        val lines = ConnectionLog.parseDiPlay(listOf(
            "DiPlay log started 2026-10-23 17:43:00.000 pid=1 path=x",
            "17:46:52.356  $prefix operation=READ result=TIMED_OUT $counters", // issue #5, every 10 s
            "17:46:52.400  $prefix operation=READ result=COMPLETED $counters",
            "17:46:52.500  CONNECTION_DIAGNOSTIC attempt=12 run=1 phase=CONTROL wired io final readCalls=9 readTimeouts=8",
            "17:46:53.000  $prefix operation=READ result=FAILED $counters",
            "17:46:54.000  $prefix operation=READ result=ENDED $counters",
            "17:46:55.000  AirPlay timeout waiting for RTSP SETUP",
        ), 0)
        assertEquals(listOf(null, null, null, 'E', 'W', 'W'), lines.map { it.level })
    }

    @Test fun readsEngineFilesAndEventsNewestFirstAndExportsThem() {
        File(context.filesDir, "diagnostics").apply { mkdirs() }.resolve("current.log")
            .writeText("1760000001000 [4] aa first\n1760000003000 [4] aa second\n")
        EventLog.add("Coordinator", "carlink event", 1760000002000)
        val lines = ConnectionLog.read(context)
        assertEquals(listOf("aa second", "Coordinator: carlink event", "aa first"), lines.map { it.text })

        val file = ConnectionLog.export(context, "header")
        assertTrue(file.path.contains("/cache/shared/"))
        val text = file.readText()
        assertTrue(text.startsWith("header"))
        assertTrue(text.indexOf("aa first") < text.indexOf("aa second"))
    }

    @Test fun theSharedLogKeepsEarlierDiPlayRunsPastALongSession() {
        val logs = File(context.filesDir, "logs").apply { mkdirs() }
        logs.resolve("previous-3.log").writeText("DiPlay log started 2026-11-29 10:15:00.000\n10:15:30.000  oldest run\n")
        logs.resolve("previous.log").writeText("DiPlay log started 2026-11-29 10:28:00.000\n10:28:30.000  failed run\n")
        logs.resolve("diplay.log").writeText("DiPlay log started 2026-11-29 10:37:00.000\n" +
            (0 until ConnectionLog.LINES_PER_SOURCE + 100).joinToString("\n") { "10:%02d:%02d.000  stats $it".format(37 + it / 60, it % 60) } + "\n")

        val text = ConnectionLog.export(context, "header").readText()
        assertTrue(text.indexOf("oldest run") in 0 until text.indexOf("failed run"))
        assertTrue(text.indexOf("failed run") < text.indexOf("stats 0"))
    }

    @Test fun theSharedLogCarriesTheStereoBluetoothBlockAfterTheHeader() {
        val file = ConnectionLog.export(context, "CarLink connection log")
        val text = file.readText()
        assertTrue(text, text.startsWith("CarLink connection log\n\nBluetooth: Home choice=not chosen; "))
        assertTrue(text, Regex("\nBluetooth now \\(\\d{4}-\\d{2}-\\d{2} [^)]+\\): adapter enabled=.* bonded=.* knownPhones=.*; stock apps ").containsMatchIn(text))
        assertTrue(text, Regex("\nProbe snapshot below: taken \\d+ (s|min) before sharing\nExternal Bluetooth probe: classification=").containsMatchIn(text))
        for (part in listOf("Android Auto route=NORMAL", "diauto.evidence=", "prop sys.fyt.bluetooth_type=", "node /dev/auto_serial=", "port 127.0.0.1:3152=",
            "packages=", "adapter present=", "bonded=", "knownPhones=")) {
            assertTrue("missing $part", part in text)
        }
    }

    @Test fun theBluetoothBlockLabelsTheSnapshotsAge() {
        assertEquals("choice\nBluetooth now (2026-12-03 10:00:00.000): live\nProbe snapshot below: taken 45 s before sharing\nprobe",
            ConnectionLog.bluetoothBlock("choice", "2026-12-03 10:00:00.000", "live", 45_400, "probe"))
        assertTrue("taken 72 min before" in ConnectionLog.bluetoothBlock("c", "n", "l", 72 * 60_000L + 5_000, "p"))
    }

    @Test fun savedCarLinkLinesComeBackForReportsAfterARestart() {
        val e = ConnectionLog.parseSaved("1793734323164 [CarLink] start CARPLAY WIRELESS known=true #s1")!!
        org.junit.Assert.assertEquals(1793734323164L, e.timeMillis)
        org.junit.Assert.assertEquals("CarLink", e.tag)
        org.junit.Assert.assertEquals("start CARPLAY WIRELESS known=true #s1", e.message)
        org.junit.Assert.assertNull(ConnectionLog.parseSaved("  signals=none"))
        // Written by an older CarLink; the position is made up.
        assertEquals("fix lat=[position]", ConnectionLog.parseSaved("1793734323164 [CarLink] fix lat=12.345678")!!.message)
    }
}
