package com.carlink.app.diagnostics

import com.carlink.core.detect.InstalledApp
import com.carlink.core.diagnostics.EventLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** The shared log's summary ([LogSummary]); every name, address and position here is made up. */
class LogSummaryTest {
    private val utc = TimeZone.getTimeZone("UTC")
    private val t0 = 1_798_000_000_000L // 2026-12-23 04:26:40 UTC
    private val hide = PrivateNames(names = listOf("Robin's Phone", "MadeUpNet"), secrets = listOf("made-up-pass"))

    private fun events(vararg lines: Pair<Long, String>) = lines.map { (s, m) -> EventLog.Entry(t0 + s * 1000, "CarLink", m) }
    private fun lines(earlier: List<EventLog.Entry>, current: List<EventLog.Entry> = emptyList(), processAge: Long = 200_000, now: Long = t0 + 1_000_000) =
        LogSummary.tryLines(LogSummary.tries(earlier, current), processAge, now, utc, hide)

    // ---- Android version

    @Test fun aFalseAndroidVersionIsNamed() {
        assertEquals("Android: says 13, but its API level is 29, so it is really Android 10. The stereo reports a false version.",
            LogSummary.stereo("13", 29, "Maker X1", "ums512")[0])
    }

    @Test fun trueAndUnknownVersionsAreNotCalledFalse() {
        for ((release, sdk) in listOf("10" to 29, "7.1.2" to 25, "8.1.0" to 27, "12" to 32, "18" to 99, "" to 29, "Baklava" to 36)) {
            assertFalse("$release/$sdk", "false version" in LogSummary.stereo(release, sdk, "m", "c")[0])
        }
        assertEquals(listOf("Android: unknown (API level 29)", "Stereo: unknown, chip unknown"), LogSummary.stereo("", 29, "", ""))
    }

    // ---- Tries

    @Test fun recordsAreListedNewestFirstInPlainWords() {
        val out = lines(events(
            30L to "try CARPLAY WIRELESS WIFI_DIRECT stage=HANDSHAKE ms=24000 picture=none result=FAILED reason=BLUETOOTH detail=the iPhone stopped answering #s1",
            100L to "try ANDROID_AUTO USB USB stage=STARTING_PROJECTION ms=63400 picture=3400 result=UNPLUGGED #s2",
            200L to "try CARPLAY WIRELESS CAR_HOTSPOT stage=JOINING_WIFI ms=9000 picture=none result=RETRIED reason=PHONE_NEVER_REACHED_CAR #s3",
        ))
        assertEquals(listOf(
            "Last connection tries, newest first (3 in this log):",
            "  2026-12-23 04:29:51  CarPlay wireless (car hotspot): NO CONNECTION, tried again, reached \"phone joining the Wi-Fi\", 9.0 s; PHONE_NEVER_REACHED_CAR: the iPhone did not connect over the car's Wi-Fi",
            "  2026-12-23 04:27:16  Android Auto by cable: picture after 3.4 s, ended 60 s later; the phone was unplugged",
            "  2026-12-23 04:26:46  CarPlay wireless (Wi-Fi Direct): FAILED, reached \"Bluetooth handshake\", 24 s; BLUETOOTH: the iPhone stopped answering",
        ), out)
    }

    @Test fun aRecordReplacesTheLinesItWasMadeFrom() {
        val tries = LogSummary.tries(events(
            0L to "start CARPLAY WIRELESS known=true #s1",
            1L to "CARPLAY starting on WIFI_DIRECT (attempt 1, previous path none) #s1",
            20L to "CARPLAY failed: BLUETOOTH (no answer) #s1",
            20L to "try CARPLAY WIRELESS WIFI_DIRECT stage=WAITING_FOR_PHONE ms=19000 picture=none result=FAILED reason=BLUETOOTH detail=no answer #s1",
            // A new start is written before the old attempt's record.
            30L to "start CARPLAY WIRELESS known=true #s2",
            31L to "CARPLAY starting on WIFI_DIRECT (attempt 1, previous path none) #s2",
            40L to "start ANDROID_AUTO USB known=false #s3",
            40L to "try CARPLAY WIRELESS WIFI_DIRECT stage=WAITING_FOR_PHONE ms=9000 picture=none result=STOPPED #s2",
        ))
        assertEquals(2, tries.size)
        assertTrue(tries.all { it.record != null })
    }

    @Test fun olderLogsWithoutRecordsStillGiveTheirTries() {
        val out = lines(events(
            0L to "start CARPLAY WIRELESS known=true #s1",
            1L to "CARPLAY starting on WIFI_DIRECT (attempt 1) #s1",
            5L to "CARPLAY retrying at HANDSHAKE (attempt 2, BLUETOOTH: the iPhone did not answer over Bluetooth) #s1",
            21L to "CARPLAY on WIFI_DIRECT failed (PHONE_NEVER_REACHED_CAR: no TCP (8 s)); trying CAR_HOTSPOT #s1",
            22L to "CARPLAY starting on CAR_HOTSPOT (attempt 2) #s1",
            42L to "CARPLAY failed: USB (unplug it (Starting the picture took 20 s)) #s1",
            50L to "start ANDROID_AUTO USB known=false #s2",
            51L to "ANDROID_AUTO starting on USB (attempt 1) #s2",
            54L to "ANDROID_AUTO connected on USB in 3000 ms #s2",
            90L to "ANDROID_AUTO session ended #s2",
        )).drop(1)
        assertEquals(3, out.size)
        assertTrue(out[0], "Android Auto by cable: picture after 3.0 s, ended 36 s later; ended by the phone" in out[0])
        assertTrue(out[1], out[1].endsWith("FAILED, reached at least \"waiting for the phone\", 20 s; USB: unplug it (Starting the picture took 20 s)"))
        assertTrue(out[2], out[2].endsWith("reached at least \"Bluetooth handshake\", 20 s; PHONE_NEVER_REACHED_CAR: no TCP (8 s)"))
    }

    @Test fun aTryCarLinkDiedInIsToldFromOneStillRunning() {
        val died = events(
            0L to "start CARPLAY USB known=false #s1",
            1L to "CARPLAY starting on USB (attempt 1, previous path none) #s1")
        val running = events(
            101L to "CARPLAY starting on USB (attempt 1, previous path none) #s1",
            104L to "CARPLAY connected on USB in 3000 ms #s1")
        val out = lines(died, running, now = t0 + 221_000)
        assertTrue(out[1], out[1].endsWith("still running after 2 min, picture after 3.0 s"))
        assertTrue(out[2], "NO END RECORDED, reached at least \"waiting for the phone\"; CarLink was closed, crashed or lost power during it" in out[2])
    }

    /** A stereo without a clock battery starts in the past and is set later. */
    @Test fun aClockSetDuringATryDoesNotEndIt() {
        val line = events(0L to "CARPLAY starting on USB (attempt 1, previous path none) #s1")
        for (now in listOf(t0 + 900_000_000, t0 - 900_000_000)) {
            val out = lines(emptyList(), line, processAge = 60_000, now = now)
            assertTrue(out[1], out[1].endsWith("CarPlay by cable: still running, reached at least \"waiting for the phone\""))
        }
    }

    @Test fun onlyTheLastTryCanStillRun() {
        val tries = LogSummary.tries(emptyList(), events(
            0L to "CARPLAY starting on USB (attempt 1, previous path none) #s5",
            9L to "start CARPLAY USB known=false #s1", // numbers began again: another process
            9L to "CARPLAY starting on USB (attempt 1, previous path none) #s1"))
        assertEquals(listOf(false, true), tries.map { it.current })
        val blockedAfter = LogSummary.tries(emptyList(), events(
            0L to "CARPLAY starting on USB (attempt 1, previous path none) #s5",
            9L to "start CARPLAY WIRELESS known=false #s1",
            9L to "CARPLAY blocked on SAME_WIFI: [WIFI_OFF] #s1"))
        assertEquals(listOf(false, false), blockedAfter.map { it.current })
    }

    @Test fun aBlockedStartCheckedAgainIsOneTry() {
        val again = events(
            0L to "start CARPLAY WIRELESS known=true #s1",
            0L to "CARPLAY blocked on SAME_WIFI: [WIFI_OFF] #s1",
            9L to "a network changed; checking the blocked start again #s1",
            9L to "CARPLAY blocked on SAME_WIFI: [WIFI_OFF] #s1",
            20L to "CARPLAY blocked on SAME_WIFI: [SAME_WIFI_NOT_JOINED] #s1")
        assertEquals("  2026-12-23 04:26:40  CarPlay wireless (same Wi-Fi): NOT STARTED: same wifi not joined", lines(again).drop(1).single())
        // A second tap is a second try.
        val tapped = again + events(60L to "start CARPLAY WIRELESS known=true #s2", 60L to "CARPLAY blocked on SAME_WIFI: [SAME_WIFI_NOT_JOINED] #s2")
        assertTrue("(×2 since 2026-12-23 04:26:40)" in lines(tapped).drop(1).single())
        // The same number in the next process is another start.
        assertEquals(2, LogSummary.tries(again, again).size)
    }

    @Test fun repeatedOutcomesAreOneLineAndTenAreKept() {
        val blocked = events(*(0L..15L).map { it * 60 to "ANDROID_AUTO blocked on WIFI_DIRECT: [PHONE_NOT_PAIRED, WIFI_OFF] #s$it" }.toTypedArray())
        val out = lines(blocked)
        assertEquals(2, out.size)
        assertTrue(out[1], out[1].endsWith("Android Auto wireless (Wi-Fi Direct) (×16 since 2026-12-23 04:26:40): NOT STARTED: phone not paired, wifi off"))
        val mixed = events(*(1L..40L).map { it * 60 to "${if (it % 2 == 0L) "CARPLAY" else "ANDROID_AUTO"} blocked on WIFI_DIRECT: [WIFI_OFF] #s$it" }.toTypedArray())
        assertEquals(1 + LogSummary.MAX_TRIES, lines(mixed).size)
    }

    // ---- The rest

    @Test fun phonesShowModelAndSystemWithoutTheOwner() {
        val log = listOf(
            LogLine(2, LogSource.ANDROID_AUTO, 'I', "Service Discovery Request: x brand=Robin's Phone"),
            LogLine(1, LogSource.CARPLAY, null, "Phone display peer model=iPhone15,2 ios=26.1"))
        val line = LogSummary.phones(log).single()
        assertTrue(line, line.startsWith("Phone: CarPlay: iPhone15,2, iOS 26.1; Android Auto: "))
        assertFalse(line, "Robin" in line)
        assertEquals(listOf("Phone: none has connected in this log"), LogSummary.phones(emptyList()))
    }

    @Test fun onlyChangedSettingsAreListedAndManyAreCut() {
        assertEquals(listOf("Settings changed from their defaults: none"), LogSummary.settings(listOf("A" to "on"), listOf("A" to "on")))
        assertEquals(listOf("Settings changed from their defaults (1):", "  B: off"),
            LogSummary.settings(listOf("A" to "on", "B" to "off"), listOf("A" to "on", "B" to "on")))
        assertEquals(listOf("Settings changed from their defaults: none (advanced Android Auto settings: not read, its process did not answer)"),
            LogSummary.settings(emptyList(), emptyList(), androidAutoRead = false))
        val many = LogSummary.settings((1..90).map { "A setting with a long name $it" to "on" }, emptyList())
        assertEquals(7, many.size)
        assertTrue(many.last(), Regex("; and \\d+ more$").containsMatchIn(many.last()))
        val shown = many.drop(1).sumOf { Regex("long name").findAll(it).count() }
        assertEquals(90, shown + Regex("and (\\d+) more").find(many.last())!!.groupValues[1].toInt())
    }

    @Test fun wifiSecurityIncludesTheMixedKind() {
        assertEquals("mixed WPA2/WPA3", LogSummary.security("[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS]", 4))
        assertEquals("WPA3", LogSummary.security("[RSN-SAE-CCMP][ESS]", null))
        assertEquals("WPA2", LogSummary.security("[WPA-PSK-TKIP][WPA2-PSK-CCMP][ESS]", null))
        assertEquals("open", LogSummary.security("[ESS]", null))
        assertEquals("WPA2 (if WPA3 is offered too is unknown)", LogSummary.security(null, 2))
        assertEquals("unknown", LogSummary.security(null, null))
    }

    @Test fun wifiSaysUnknownWhereAndroidDoesNotAnswer() {
        assertEquals("Wi-Fi: on, connected at 5180 MHz (5 GHz), security WPA2; hotspot off; 5 GHz supported; Wi-Fi Direct supported but it failed here, so CarLink skips it",
            LogSummary.wifi(LogSummary.Wifi(true, true, 5180, "[WPA2-PSK]", null, false, true, true, wifiDirectSkipped = true)).single())
        assertEquals("Wi-Fi: unknown, network unknown; hotspot unknown; 5 GHz unknown; Wi-Fi Direct unknown", LogSummary.wifi(LogSummary.Wifi()).single())
    }

    @Test fun otherAppsSayRunningOnlyWhenAndroidDid() {
        val apps = listOf(InstalledApp("com.zjinnova.zlink", "5.1", 51, true), InstalledApp("com.syu.carlink", null, 1, false))
        assertEquals("Other CarPlay/Android Auto apps: com.zjinnova.zlink 5.1, enabled; com.syu.carlink, disabled, force-stopped",
            LogSummary.otherApps(apps, stopped = setOf("com.syu.carlink")).single())
        assertTrue("enabled, running" in LogSummary.otherApps(apps, running = setOf("com.zjinnova.zlink")).single())
        assertEquals(listOf("Other CarPlay/Android Auto apps: none found"), LogSummary.otherApps(emptyList()))
        assertEquals(listOf("Other CarPlay/Android Auto apps: unknown"), LogSummary.otherApps(null))
    }

    @Test fun processEndsAreNamedAndLeftOutBeforeAndroid11() {
        assertEquals(emptyList<String>(), LogSummary.exits(null, utc))
        val out = LogSummary.exits(listOf(LogSummary.Exit("com.carlink.app:aa", t0, 6, 0, 125), LogSummary.Exit("com.carlink.app", t0, 3, 0, 400)), utc)
        assertEquals("  2026-12-23 04:26:40  Android Auto process: FROZE (not responding), while running a foreground service (125)", out[1])
        assertEquals("  2026-12-23 04:26:40  main process: killed because memory was low, while in the background (400)", out[2])
    }

    @Test fun coverageShowsWhichSourceIsMissing() {
        val cl = listOf(LogLine(t0, LogSource.CARLINK, null, "a"), LogLine(t0 + 60_000, LogSource.CARLINK, null, "b"))
        assertEquals(listOf("This log covers:",
            "  CL, CarLink: 2026-12-23 04:26:40 to 2026-12-23 04:27:40 (2 lines)", "  CP, CarPlay: no lines", "  AA, Android Auto: no lines",
            "  System log (logcat): 12-23 04:20:00 to 12-23 04:27:00 (2 lines)"),
            LogSummary.coverage(cl, emptyList(), emptyList(), "title\n12-23 04:20:00.123  1 1 I A: x\n12-23 04:27:00.456  1 1 I A: y\n", utc))
    }

    @Test fun anEmptyLogStillGivesASummary() {
        val text = LogSummary.compose(listOf(lines(emptyList()), LogSummary.phones(emptyList()),
            LogSummary.coverage(emptyList(), emptyList(), emptyList(), "", utc)), hide)
        assertTrue(text, text.startsWith("===== Summary =====\nConnection tries: none in this log\n"))
        assertTrue(text, text.endsWith("System log (logcat): no lines\n===== End of summary ====="))
    }

    @Test fun nothingPrivateGetsThrough() {
        val out = lines(events(
            1L to "try CARPLAY WIRELESS SAME_WIFI stage=HANDSHAKE ms=1000 picture=none result=FAILED reason=BLUETOOTH detail=Robin's Phone at AA:BB:CC:00:11:22 on MadeUpNet from 10.1.2.3 lat=12.345678 #s1",
            2L to "try CARPLAY WIRELESS SAME_WIFI stage=JOINING_WIFI ms=1000 picture=none result=FAILED reason=PHONE_REFUSED_WIFI detail=password made-up-pass refused #s2",
            // Written by an earlier version, unmasked.
            3L to "CARPLAY starting on CAR_HOTSPOT (attempt 1) #s3",
            4L to "CARPLAY failed: WIFI_SETUP_FAILED (Manual hotspot SSID does not match the active local AP configuration: 'OtherNet') #s3",
        ))
        val text = LogSummary.compose(listOf(out, listOf("x made-up-pass serial=ABC123 psk=zzz")), hide)
        for (secret in listOf("Robin", "AA:BB", "MadeUpNet", "OtherNet", "10.1.2.3", "12.345678", "made-up-pass", "ABC123", "zzz")) assertFalse("$secret in $text", secret in text)
        assertTrue(text, "BLUETOOTH: [name] at [address] on [name]" in text)
        assertTrue(text, "PHONE_REFUSED_WIFI: password [hidden] refused" in text)
        assertTrue(text, "Manual hotspot SSID does not match the active local AP configuration: '[name]'" in text)
    }

    @Test fun aReasonThatMentionsAPasswordIsKept() {
        val out = lines(events(1L to "try CARPLAY WIRELESS SAME_WIFI stage=WAITING_FOR_PHONE ms=1000 picture=none result=FAILED reason=WIFI_SETUP_FAILED " +
            "detail=the network is open; iPhones start wireless CarPlay only on a network with a password #s1"))
        assertTrue(out[1], out[1].endsWith("only on a network with a password"))
    }

    @Test fun theBlockStaysWithinItsLinesAndCharacters() {
        val text = LogSummary.compose(listOf(List(100) { "y".repeat(1_000) }), hide)
        assertEquals(LogSummary.MAX_LINES, text.lines().size)
        assertTrue(text.length <= LogSummary.MAX_CHARS && LogSummary.MAX_CHARS + 500 < ConnectionLog.CLIP_HEAD_CHARS)
    }
}
