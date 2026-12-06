package com.carlink.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** What a logcat line may carry into a shared log ([LogcatRedaction]). The lines are the engines' real ones. */
class LogcatRedactionTest {
    private val at = "12-03 16:59:05.817  1911  1911 I OPENHU  : "
    private fun redact(message: String, names: List<String> = emptyList()) = LogcatRedaction.redact(at + message, names)?.removePrefix(at)

    @Test fun theNetworkNameAndAddressesAreMaskedAndTheLineKept() {
        assertEquals("NativeAA: Credentials updated. SSID=[name], IP=[ip], BSSID=[address]",
            redact("NativeAA: Credentials updated. SSID=DIRECT-xy-My Car, IP=192.168.49.1, BSSID=4e:b1:c7:94:48:3f"))
        assertEquals("a name with a comma hides to the next field", "x SSID=[name], IP=[ip]", redact("x SSID=Tom, Ann's car, IP=10.0.0.1"))
        assertEquals("SoftApConfiguration applied (SSID=[name]", redact("SoftApConfiguration applied (SSID=BYD-1234). Success=true"))
        assertEquals("no name stays readable", "Pre-poke wait done. SSID=null, IP=[ip]", redact("Pre-poke wait done. SSID=null, IP=192.168.43.1"))
    }

    @Test fun anSsidWrittenAnyOtherWayDropsTheLine() {
        assertNull(redact("joining ssid HomeNet-5G now"))
        assertNull(redact("wifi config hasSsid=true"))
    }

    @Test fun aPhoneNameInDiAutosBluetoothLinesIsMasked() {
        assertEquals("NativeAA: poking [name] ([address]) with a 3 s timeout",
            redact("NativeAA: poking Kevin's Pixel 8 (AA:BB:01:23:45:67) with a 3 s timeout"))
        assertEquals("NativeAA: Not poking [name] ([address]) — it is an Apple device.",
            redact("NativeAA: Not poking iPhone de Carlos (AA:BB:01:23:45:67) — it is an Apple device."))
        assertEquals("NativeAA: Connection accepted from [name] ([address])",
            redact("NativeAA: Connection accepted from Pixel (work) (AA:BB:01:23:45:67)"))
        assertEquals("NativeAA: Calling socket.connect() for [name] via HFP ([identifier])...",
            redact("NativeAA: Calling socket.connect() for Kevin's Pixel 8 via HFP (0000111e-0000-1000-8000-00805f9b34fb)..."))
        assertEquals("no name says so", "NativeAA: poking unnamed ([address]) with a 3 s timeout",
            redact("NativeAA: poking unnamed (AA:BB:01:23:45:67) with a 3 s timeout"))
    }

    @Test fun aKnownPhoneNameIsMaskedWhereverItStands() {
        assertEquals("waiting on [name] to answer", redact("waiting on kevin's pixel 8 to answer", listOf("Kevin's Pixel 8", "S8")))
        assertEquals("a two-letter name would eat ordinary words", "the S8 codecs", redact("the S8 codecs", listOf("S8")))
    }

    @Test fun linesDiPlayWouldNeverExportAreDropped() {
        assertNull(redact("phone says name=Kevin's Pixel 8 brand=Google (stored under its id)"))
        assertNull(redact("device name: Kevin's iPhone"))
        assertNull(redact("PHONE -> 40 00 00 12"))
        assertNull(redact("TRACE iap2 link up"))
        assertNull(redact("hotspot passphrase is abc12345"))
        assertNull(redact("pair record loaded for host"))
        assertNull(redact("auth token refreshed"))
        assertNull(redact("wifi mPassword=abc12345"))
        assertNull(redact("authToken=abcdef"))
    }

    @Test fun wordsThatOnlyContainASecretWordStay() {
        val bad = "android.view.WindowManager\$BadTokenException: Unable to add window"
        assertEquals(bad, redact(bad))
        assertEquals("all checks passed", redact("all checks passed"))
        assertEquals("audio passthrough on, bypass off", redact("audio passthrough on, bypass off"))
        assertEquals("java.security.cert.CertificateException: expired", redact("java.security.cert.CertificateException: expired"))
    }

    @Test fun addressesAndIdentifiersAreMasked() {
        assertEquals("peer [ip] and [ip] and [ip] id [identifier]",
            redact("peer 10.0.0.7 and fe80::a8bb:ccff:fe00:1122 and fe80::1%wlan0 id 00008110001a2b3c4d5e6f7a8b9c"))
        assertEquals("the time, pids and versions stay", at + "CarLink 1.0.18 up", LogcatRedaction.redact(at + "CarLink 1.0.18 up"))
    }

    @Test fun aCrashStaysReadable() {
        val frame = "12-03 16:59:05.846  1911  5903 E AndroidRuntime: \tat com.shilapi.xcertplay.PairRecordStore.load(PairRecordStore.kt:41)"
        assertEquals(frame, LogcatRedaction.redact(frame))
        val native = "12-03 16:59:05.846  6001  6001 F DEBUG   : pid: 1911, tid: 5903, name: Thread-12  >>> com.carlink.app:aa <<<"
        assertEquals(native, LogcatRedaction.redact(native))
        val symbol = "12-03 16:59:05.846  6001  6001 F DEBUG   :     #01 pc 0001a2b4  /system/lib/libutils.so (android::Looper::pollOnce(int)+62)"
        assertEquals(symbol, LogcatRedaction.redact(symbol))
        assertEquals("12-03 16:59:05.846  1911  5903 E AndroidRuntime: java.lang.IllegalStateException: no route to [ip]",
            LogcatRedaction.redact("12-03 16:59:05.846  1911  5903 E AndroidRuntime: java.lang.IllegalStateException: no route to 192.168.49.1"))
    }

    @Test fun aLongLineIsCut() {
        assertEquals(LogcatRedaction.MAX_LINE_CHARS, LogcatRedaction.redact("x".repeat(5_000))!!.length)
    }
}
