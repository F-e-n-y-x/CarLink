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
        assertTrue(text, text.startsWith("CarLink connection log\n\n===== Summary =====\nAndroid: "))
        assertTrue(text, "\n===== End of summary =====\n\nBluetooth: Home choice=not chosen; " in text)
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

    @Test fun theSummarySurvivesARestartAndNamesNoNetwork() {
        com.carlink.core.settings.UnifiedSettingsStore(context).let {
            it.save(it.load().copy(carHotspot = com.carlink.core.settings.WifiDetails("MadeUpHotspot", "made-up-pass"), resumeMusic = true))
        }
        // Written by the process before this one.
        File(context.filesDir, "logs").apply { mkdirs() }.resolve("carlink.log").writeText(
            "1793734323164 [CarLink] try CARPLAY WIRELESS WIFI_DIRECT stage=HANDSHAKE ms=24000 picture=none result=FAILED reason=BLUETOOTH detail=no answer on MadeUpHotspot #s1\n")
        val summary = ConnectionLog.export(context, "header").readText().substringBefore("===== End of summary")
        assertTrue(summary, "CarPlay wireless (Wi-Fi Direct): FAILED, reached \"Bluetooth handshake\", 24 s; BLUETOOTH: no answer on [name]" in summary)
        assertTrue(summary, "Settings changed from their defaults (2):\n  Car hotspot: set; Resume music after reconnecting: on\n" in summary)
        assertTrue(summary, "MadeUp" !in summary && "made-up" !in summary)
        assertTrue(summary, ": unknown\n" !in summary)
    }

    @Test fun aFreshInstallHasNoChangedSettings() {
        assertTrue("Settings changed from their defaults: none\n" in ConnectionLog.export(context, "header").readText())
    }

    @Test fun aPartThatThrowsOrHangsSaysUnknown() {
        assertEquals(listOf("Wi-Fi: unknown"), LogSummaryReader.part("Wi-Fi") { error("odd firmware") })
        assertEquals(null, LogSummaryReader.guarded(50) { Thread.sleep(5_000); "late" })
    }

    @Test fun aLongClipKeepsTheWholeSummaryAndTheNewestLines() {
        val head = "version\n\n" + "s".repeat(LogSummary.MAX_CHARS) + "END-OF-SUMMARY"
        val clip = ConnectionLog.clip(head + "x".repeat(ConnectionLog.CLIP_MAX_CHARS) + "NEWEST")
        assertTrue("END-OF-SUMMARY" in clip && clip.endsWith("NEWEST"))
        assertTrue(clip.length <= ConnectionLog.CLIP_MAX_CHARS + 3)
        assertEquals("short", ConnectionLog.clip("short"))
    }

    @Test fun aProbeBlockRepeatedInTheLogIsCutToItsFirstLineOnlyWhenIdentical() {
        val top = "choice\nExternal Bluetooth probe: classification=NONE took=5ms\n  signals=none\n  bonded=1"
        fun line(bonded: Int) = LogLine(1, LogSource.CARLINK, null, "CarLink: External Bluetooth probe: classification=NONE took=9ms\n  signals=none\n  bonded=$bonded")
        val (same, other) = ConnectionLog.withoutProbeRepeats(listOf(line(1), line(2)), top)
        assertEquals("CarLink: External Bluetooth probe: classification=NONE took=9ms (details as in the probe snapshot at the top)", same.text)
        assertEquals(line(2), other)
    }

    // ---- This process's events and earlier ones

    private fun entry(at: Long, text: String) = EventLog.Entry(at, "CarLink", text)

    @Test fun earlierEventsAreKeptWhenTheClockWentBack() {
        val saved = listOf(entry(9_000_000_000_000, "earlier"), entry(1_000_000_000, "mine 1"), entry(1_793_734_323_164, "mine 2"))
        val memory = saved.drop(1)
        val split = ConnectionLog.split(saved, memory, first = memory[0])
        assertEquals(listOf("earlier"), split.earlier.map { it.message })
        assertEquals(memory, split.current)
    }

    @Test fun thisProcessesOlderEntriesStayItsOwn() {
        val saved = listOf("old", "first", "second", "third").mapIndexed { i, t -> entry(10L + i, t) }
        // Memory lost "first" and holds one not written yet; "third" has a second line, which the file keeps apart.
        val memory = listOf(saved[2], entry(13, "third\n  detail"), entry(14, "pending"))
        val split = ConnectionLog.split(saved, memory, first = saved[1])
        assertEquals(listOf("old"), split.earlier.map { it.message })
        assertEquals(listOf("first", "second", "third\n  detail", "pending"), split.current.map { it.message })
        // Its first entry fell out of the part that is read: then everything there is this process's.
        assertEquals(4, ConnectionLog.split(saved.drop(1), memory, first = entry(1, "gone")).current.size)
        // Nothing written yet: all of the file is older.
        assertEquals(saved, ConnectionLog.split(saved, listOf(entry(20, "new")), first = entry(20, "new")).earlier)
    }

    // ---- What a stereo knows

    private val aSettings get() = ConnectionLog.export(context, "header").readText().substringAfter("Settings changed").substringBefore("Wi-Fi: ")

    @Test fun aDrivingSideTheStereoReportedIsNotTheDriversChange() {
        val store = com.carlink.core.settings.UnifiedSettingsStore(context)
        store.saveStereoDriveSide(true)
        assertTrue(store.load().rightHandDrive)
        assertTrue(aSettings, "Driving side" !in aSettings)
        store.save(store.load().copy(rightHandDrive = false)); store.save(store.load().copy(rightHandDrive = true))
        assertTrue(aSettings, "Driving side: " in aSettings)
    }

    /** The ":aa" process, with [answer] for every call. */
    private fun androidAutoAnswers(answer: () -> android.os.Bundle?) = org.robolectric.shadows.ShadowContentResolver.registerProviderInternal(
        com.carlink.core.engine.AndroidAutoSettingsProvider.authority(context), object : android.content.ContentProvider() {
            override fun onCreate() = true
            override fun call(method: String, arg: String?, extras: android.os.Bundle?) = answer()
            override fun query(uri: android.net.Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
            override fun getType(uri: android.net.Uri) = null
            override fun insert(uri: android.net.Uri, values: android.content.ContentValues?) = null
            override fun delete(uri: android.net.Uri, s: String?, a: Array<String>?) = 0
            override fun update(uri: android.net.Uri, v: android.content.ContentValues?, s: String?, a: Array<String>?) = 0
        })

    @Test fun androidAutosSettingsAreNotTakenForDefaultsWhenTheyCannotBeRead() {
        val notRead = "(advanced Android Auto settings: not read"
        androidAutoAnswers { throw IllegalStateException("the process is gone") }
        assertTrue(aSettings, notRead in aSettings)
        androidAutoAnswers { null }
        assertTrue(aSettings, notRead in aSettings)
        androidAutoAnswers { android.os.Bundle() } // nothing saved: the defaults
        assertTrue(aSettings, notRead !in aSettings)
    }

    @Test fun theLateSettingsAreListedToo() {
        com.carlink.core.settings.UnifiedSettingsStore(context).let {
            it.save(it.load().copy(evModel = com.carlink.core.ev.EvCarModel.SEAL_82, chargingPlugs = com.carlink.core.ev.EvPlugs.GB_T))
        }
        com.carlink.app.ui.UiPreferences(context).let { it.autoCheckUpdates = !it.autoCheckUpdates; it.testVersions = true }
        for (name in listOf("Car model: ", "Charging plugs: GB/T", "Automatically check for updates: ", "Versions you get: Beta")) assertTrue("$name in $aSettings", name in aSettings)
    }

    @Test fun knownPhonesAreHiddenWithoutBluetooth() {
        com.carlink.core.detect.KnownPhones(context).rememberName("02:11:22:33:44:55", "Robin Fone")
        assertTrue("Robin Fone" in PrivateNames.read(context).names)
        File(context.filesDir, "logs").apply { mkdirs() }.resolve("carlink.log").writeText("1793734323164 [CarLink] waiting for Robin Fone to answer #s1\n")
        val text = ConnectionLog.export(context, "header").readText()
        assertTrue("waiting for [name] to answer" in text && "Robin" !in text)
    }

    @Test fun namesInOlderSavedLogsAreHiddenWhenRead() {
        val line = "CARPLAY failed: X (Manual hotspot SSID does not match the active local AP configuration: 'HomeNet') #s1"
        assertTrue("HomeNet" !in ConnectionLog.parseSaved("1793734323164 [CarLink] $line")!!.message)
        assertTrue("Robin" !in ConnectionLog.parseDiAuto(listOf("1793734323164 [4] NativeAA: Manual poke to Robin's Pixel finished (OK).")).single().text)
        assertTrue("Robin" !in ConnectionLog.parseDiPlay(listOf("10:00:00.000  wireless RFCOMM connected address=module phone=Robin"), 0).single().text)
    }

    // ---- A clock that went back between two runs

    private fun saveCarLink(vararg lines: Pair<Long, String>) =
        File(context.filesDir, "logs").apply { mkdirs() }.resolve("carlink.log").writeText(lines.joinToString("") { "${it.first} [CarLink] ${it.second}\n" })

    private fun saveAndroidAuto(vararg lines: Pair<Long, String>) =
        File(context.filesDir, "diagnostics").apply { mkdirs() }.resolve("current.log").writeText(lines.joinToString("") { "${it.first} [4] ${it.second}\n" })

    private val lastDrive = 1_793_734_000_000

    @Test fun theNewestDriveIsThisProcessesWhenTheClockWentBack() {
        val today = lastDrive - 300L * 24 * 3_600_000
        saveCarLink(lastDrive to "start ANDROID_AUTO WIRELESS known=true #s7", lastDrive + 9_000 to "old drive ends #s7")
        saveAndroidAuto(lastDrive + 5_000 to "old engine line", today + 1_000 to "new engine line 1", today + 3_000 to "new engine line 2")
        val log = ConnectionLog.read(context, listOf(entry(today, "start ANDROID_AUTO USB known=true #s1"), entry(today + 2_000, "opening #s1")))
        assertEquals(listOf("new engine line 2", "CarLink: opening #s1", "new engine line 1", "CarLink: start ANDROID_AUTO USB known=true #s1",
            "CarLink: old drive ends #s7", "old engine line", "CarLink: start ANDROID_AUTO WIRELESS known=true #s7"), log.map { it.text })
        assertEquals(1, GitHubIssueReport.sessionNumber(GitHubIssueReport.lastStart(log, com.carlink.core.core.Engine.ANDROID_AUTO)!!))
        // The older drive's later dates do not make its lines steps of this one.
        assertTrue("old" !in GitHubIssueReport.timeline(log, com.carlink.core.core.Engine.ANDROID_AUTO)!!)
    }

    /** No clock battery: each start is in 1970 until the network gives the time. */
    @Test fun aStereoThatStartsIn1970KeepsItsRunsApart() {
        saveCarLink(20_000L to "boot one", lastDrive to "drive one")
        saveAndroidAuto(21_000L to "aa boot one", lastDrive + 1_000 to "aa drive one", 31_000L to "aa boot two", lastDrive + 86_401_000 to "aa drive two")
        val log = ConnectionLog.read(context, listOf(entry(30_000, "boot two"), entry(lastDrive + 86_400_000, "drive two")))
        assertEquals(listOf("CarLink: boot one", "aa boot one", "CarLink: drive one", "aa drive one",
            "CarLink: boot two", "aa boot two", "CarLink: drive two", "aa drive two"), log.asReversed().map { it.text })
    }

    @Test fun theSharedFileKeepsTheRunsInOrderToo() {
        saveCarLink(lastDrive to "old drive")
        saveAndroidAuto(lastDrive + 1_000 to "old engine line", 31_000L to "new engine line")
        EventLog.clear()
        EventLog.add("CarLink", "new drive", 30_000)
        val text = ConnectionLog.export(context, "header").readText()
        EventLog.clear()
        assertTrue(text, text.indexOf("old engine line") in 0 until text.indexOf("CarLink: new drive"))
        assertTrue(text, text.indexOf("CarLink: new drive") < text.indexOf("new engine line"))
    }

    @Test fun engineLinesStayInTimeOrderWhenTheClockWasRight() {
        saveCarLink(lastDrive to "old drive")
        saveAndroidAuto(lastDrive + 1_000 to "old engine line", lastDrive + 50_000 to "new engine line")
        assertEquals(listOf("CarLink: old drive", "old engine line", "CarLink: new drive", "new engine line"),
            ConnectionLog.read(context, listOf(entry(lastDrive + 40_000, "new drive"))).asReversed().map { it.text })
    }

    @Test fun anOldTryIsNotRunningWhenThisProcessWroteMoreThanIsRead() {
        val logs = File(context.filesDir, "logs").apply { mkdirs() }
        logs.resolve("carlink.previous.log").writeText("$lastDrive [CarLink] CARPLAY starting on USB (attempt 1, previous path none) #s4\n")
        val mine = List(3_000) { entry(lastDrive + 60_000 + it, "a line of this process, long enough to push the first one out of reach $it") }
        logs.resolve("carlink.log").writeText(mine.joinToString("") { "${it.timeMillis} [${it.tag}] ${it.message}\n" })
        val events = ConnectionLog.events(context, mine.takeLast(400), first = mine.first())
        assertEquals(1, events.earlier.size)
        assertEquals(listOf(false), LogSummary.tries(events.earlier, events.current).map { it.current })
        // Its first entry is in the older file: then the newer one is all its own.
        logs.resolve("carlink.log").renameTo(logs.resolve("carlink.previous.log"))
        logs.resolve("carlink.log").writeText("${lastDrive + 90_000} [CarLink] newest\n")
        assertEquals(0, ConnectionLog.events(context, listOf(entry(lastDrive + 90_000, "newest")), first = mine.first()).earlier.size)
    }

    @Test fun knownPasswordsAreHiddenInTheSystemLog() {
        val hide = PrivateNames(listOf("Robin Fone"), listOf("20262027"))
        val block = OwnLogcat.block(context, hide) { OwnLogcat.Dump(listOf("12-03 16:59:05.817  1911  1911 I CarLink : joining Robin Fone with 20262027 now")) }
        assertTrue(block, "joining [name] with [hidden] now" in block)
    }
}
