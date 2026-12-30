package com.carlink.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Network names, phone names and serial numbers in the engines' and CarLink's real message formats
 * (each format's source is named). All names and addresses are made up.
 */
class LogMaskingNamesTest {
    private fun check(raw: String, masked: String) {
        assertEquals(masked, LogMasking.mask(raw))
        assertEquals("masking again changes nothing", masked, LogMasking.mask(masked))
    }

    /** vendor/diplay ManualHotspotManager.start, wrapped by CarPlayController and written by SessionManager. */
    @Test fun theHotspotNameInAFailureIsHiddenInEveryLineThatRepeatsIt() {
        val why = "Could not establish MANUAL hotspot: Manual hotspot SSID does not match the active local AP configuration: "
        for (name in listOf("Tom's Car (5G)", "HomeNet", "a; b, c", "x #1")) {
            check("$why'$name'", "$why'[name]'")
            check("CARPLAY failed: WIFI_SETUP_FAILED ($why'$name') #s3", "CARPLAY failed: WIFI_SETUP_FAILED ($why'[name]') #s3")
            check("CARPLAY on CAR_HOTSPOT failed (WIFI_SETUP_FAILED: $why'$name'); trying SAME_WIFI #s3",
                "CARPLAY on CAR_HOTSPOT failed (WIFI_SETUP_FAILED: $why'[name]'); trying SAME_WIFI #s3")
            check("wireless recovery in 5s after WIFI_SETUP_FAILED ($why'$name') #s3", "wireless recovery in 5s after WIFI_SETUP_FAILED ($why'[name]') #s3")
        }
        assertEquals("cut inside the name", "x $why'[name]' #s3", LogMasking.mask("x $why'HomeN #s3"))
    }

    /** The reasons themselves must stay whole: ManualHotspotManager, ExistingWifiManager, WifiP2pGroupManager, AaSessionTracker, CarPlayAdapter. */
    @Test fun ordinaryReasonsStayAsTheyAre() {
        for (line in listOf(
            "Manual hotspot SSID is not configured",
            "Manual hotspot band 5 GHz does not match configured band 2.4 GHz",
            "Manual hotspot security WPA_WPA2 does not match configured security NONE",
            "passphrase is required for secured manual hotspots",
            "the network is open; iPhones start wireless CarPlay only on a network with a password",
            "Timed out after 15000ms waiting for a usable Wi-Fi P2P group: incomplete group details ssid=true passphrase=false interface=true",
            "NativeAA: Phone connected. Current credentials state: SSID=null, IP=null",
            "Hotspot name saved=true; password saved=true",
            "SoftApConfiguration applied (SSID=unchanged). Success=true",
            "the iPhone did not join the car's Wi-Fi (its Wi-Fi may be off, or the join was refused)",
            "the phone was still in an earlier Android Auto session; restarting its USB link",
            "Multiple bonded iPhones found and none is currently connected; connect one iPhone and retry",
            "NativeAA: the phone has not started Android Auto, and a call",
            "NativeAA: Not poking unnamed ([address]) — it is an Apple device.",
            "External Bluetooth probe: node /dev/auto_serial=exists",
            "wireless RFCOMM connected address=[address]",
        )) check(line, line)
    }

    /** DiAuto: NativeAaHandshakeManager, SoftApCredentialsProvider, WifiDirectManager, AapService, SoftApConfigCompat, WifiAutoStartReceiver; DiPlay: WirelessHotspotInfo, P2pIdentity. */
    @Test fun networkNamesAreHidden() {
        check("NativeAA: Credentials updated. SSID=Tom, Ann's car, IP=10.0.0.1, BSSID=02:11:22:33:44:55", "NativeAA: Credentials updated. SSID=[name], IP=10.0.0.1, BSSID=[address]")
        check("WifiDirectManager: onGroupInfoAvailable: SSID: DIRECT-ab-My Car, BSSID: 02:11:22:33:44:55, GO: true", "WifiDirectManager: onGroupInfoAvailable: SSID: [name], BSSID: [address], GO: true")
        check("  > Target SSID: HomeNet 5G", "  > Target SSID: [name]")
        check("NetworkMonitor: Capabilities changed: 101 → [ Transports: WIFI SSID: \"HomeNet\"]", "NetworkMonitor: Capabilities changed: 101 → [ Transports: WIFI SSID: [name]")
        check("WirelessHotspotInfo(backend=Manual, ssid='HomeNet', passphrase=<redacted>, bssid='02:11:22:33:44:55')", "WirelessHotspotInfo(backend=Manual, ssid=[name], passphrase=[hidden], bssid='[address]')")
        check("P2pIdentity(ssid=DIRECT-ab-My Car, passphrase=<redacted>)", "P2pIdentity(ssid=[name], passphrase=[hidden])")
        check("WifiAutoStartReceiver: Checking WiFi: HomeNet (Target: CarNet)", "WifiAutoStartReceiver: Checking WiFi: [name]")
    }

    /** WifiDirectManager, P2pGroupIdentityPolicy, and CarLink's AaCommandHandler and WifiDirectReset. */
    @Test fun wifiDirectGroupNamesAreHidden() {
        val g = "DIRECT-ab-My Car"
        check("WifiDirectManager: not delivering credentials for $g - that group was replaced", "WifiDirectManager: not delivering credentials for [name] - that group was replaced")
        check("WifiDirectManager: a group named $g is already up from before this bring-up; reading it", "WifiDirectManager: a group named [name] is already up from before this bring-up; reading it")
        check("group identity: a new network on every create ($g), as the setting asks", "group identity: a new network on every create ([name]), as the setting asks")
        check("group identity: asking for the kept network $g again, so a phone", "group identity: asking for the kept network [name] again, so a phone")
        check("group identity: no kept network yet (the car's name changed from the stored $g), so DIRECT-cd-New is drawn now and kept",
            "group identity: no kept network yet (the car's name changed from the stored [name]), so [name] is drawn now and kept")
        check("removing Android Auto's group $g left after the engine stopped", "removing Android Auto's group [name] left after the engine stopped")
        check("a Wi-Fi Direct group not owned by CarLink is up ($g); leaving it", "a Wi-Fi Direct group not owned by CarLink is up ([name]); leaving it")
        check("removing leftover group $g", "removing leftover group [name]")
    }

    /** CarPlayController's choice between several iPhones, and its module line. */
    @Test fun iPhoneNamesInAFailureAreHidden() {
        check("CARPLAY failed: BLUETOOTH (Multiple connected iPhones found: Robin's iPhone (02:11:22:33:44:55), Kim (work) iPhone (02:11:22:33:44:66)) #s2",
            "CARPLAY failed: BLUETOOTH (Multiple connected iPhones found: [names]) #s2")
        check("wireless RFCOMM connected address=module phone=Robin's iPhone", "wireless RFCOMM connected address=module phone=[name]")
    }

    /** DiAuto: NativeAaHandshakeManager, AutoStartReceiver, ZbtAaCarrier, WifiDirectManager, MicRecorder, NearbyManager, AapControl. */
    @Test fun phoneNamesInAndroidAutosLinesAreHidden() {
        val n = "Robin's Pixel (work)"; val a = "02:11:22:33:44:55"
        for (line in listOf(
            "NativeAA: Connection accepted from %s ($a) on local radio [x]",
            "NativeAA: Connection accepted (secondary radio 'b' [x]) from %s ($a)",
            "NativeAA: HFP connection accepted from %s ($a) on x",
            "NativeAA: Not poking %s ($a) — it is an Apple device.",
            "NativeAA: waking %s ($a) despite the hands-free link",
            "NativeAA: poking %s ($a) with a 3 s timeout",
            "NativeAA: Poke via HFP to %s ($a) failed: IOException: read failed",
            "NativeAA: leaving %s ($a) alone",
            "NativeAA: Attempting active poke to device: %s ($a)...",
            "NativeAA: Manual poke requested for %s ($a)",
            "NativeAA: Handling handshake for %s ($a) on local radio [x]",
            "NativeAA: Saving $a (%s) to the list of auto-start devices.",
            "BT Device connected: %s ($a)",
            "NativeAA: Calling socket.connect() for %s via HFP (x)...",
            "NativeAA: Successfully poked %s via HFP. Holding 500ms...",
            "NativeAA: Attempting manual poke to %s...",
            "NativeAA: Manual poke to %s finished (NO_ANSWER).",
            "NativeAA: %s was woken over its hands-free link",
            "NativeAA: %s has not started Android Auto, and a call",
            "NativeAA: %s is on this unit's Bluetooth hands-free link",
            "NativeAA: [ZBT] 9s on the module channel. Phone: connected (%s), Android Auto. Module MAC $a.",
            "NativeAA: [ZBT] 9s on the module channel. Phone: connected (%s), but not as an Android Auto device. Module MAC $a.",
            "WifiDirectManager: Local name: %s, Address: $a",
            "MicRecorder: Clearing communication device: %s",
            "MicRecorder: setCommunicationDevice result: true for device: %s (7)",
            "Service Discovery Request: %s brand=Google Pixel 8",
        )) check(line.format(n), line.format("[name]").replace(a, "[address]"))
        check("NearbyManager: Endpoint FOUND: $n (AB12)", "NearbyManager: Endpoint FOUND[name]")
        check("NearbyManager: Comparing found '$n' with last known 'x'", "NearbyManager: Comparing[name]")
    }

    @Test fun serialNumbersAreHidden() {
        check("usb serial=R5CT1234 found", "usb serial=[hidden] found")
        check("prop ro.serialno: ABC123", "prop ro.serialno: [hidden]")
        check("hasSerial=true serial=true", "hasSerial=true serial=true")
    }

    @Test fun knownNamesAreHiddenAsWholeWordsButNotTheLogsOwnWords() {
        val known = LogMasking.Names(listOf("Robin", "iPhone", "Home", "Car", "Net+1", "S8", "SM-X1"), listOf("made-up-pass", "short"))
        assertEquals("[name] at [name]: the iPhone left, Home shown, Robinson, CarPlay S8", known.hide("robin at Net+1: the iPhone left, Home shown, Robinson, CarPlay S8"))
        assertEquals("[hidden] short", known.hide("made-up-pass short"))
        assertEquals("Service Discovery Request: [name] brand=x SM-X1", known.hide("Service Discovery Request: [name] brand=x SM-X1"))
        assertEquals("nothing known", LogMasking.Names(emptyList()).hide("nothing known"))
    }

    @Test fun shortNamesInOtherScriptsAreHidden() {
        val known = LogMasking.Names(listOf("我家", "Ян", "家", "S8", "é8"))
        assertEquals("joined [name] with [name], 家 S8 é8", known.hide("joined 我家 with Ян, 家 S8 é8"))
        assertEquals("no spaces between words there", "在[name]里", known.hide("在我家里"))
    }

    @Test fun namesThatAreTheLogsOwnWordsOrShortNumbersAreLeft() {
        val line = "Video decoder: audio service started, android phone, session 1234, port 5000, media stream ready, 123456 bytes"
        val names = listOf("Video", "AUDIO", "Service", "Android", "Session", "Media", "Stream", "Decoder", "1234", "5000", "123456")
        assertEquals(line, LogMasking.Names(names).hide(line))
        assertEquals("call [name]", LogMasking.Names(listOf("5551234")).hide("call 5551234"))
        assertEquals("a password is hidden whatever it is", "key [hidden] on [hidden]", LogMasking.Names(names, listOf("12345678", "bluetooth")).hide("key 12345678 on bluetooth"))
    }

    @Test fun nothingIsStoredUnmasked() {
        EventLog.clear()
        EventLog.add("CarLink", "CARPLAY failed: X (Manual hotspot SSID does not match the active local AP configuration: 'HomeNet') #s1")
        assertEquals("CARPLAY failed: X (Manual hotspot SSID does not match the active local AP configuration: '[name]') #s1", EventLog.entries.value.last().message)
        EventLog.clear()
    }
}
