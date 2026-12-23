package com.carlink.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Logs people share must not say where the car is, also when an older CarLink wrote them. The positions are made up. */
class LogMaskingPositionTest {
    @Test fun androidLocationIsHidden() {
        val line = "Last known location:  Location[gps 12.345678,-98.765432 hAcc=4 et=+1d2h alt=81.0 {Bundle[{satellites=9}]}]"
        assertEquals("Last known location:  Location[gps [position]", LogMasking.mask(line))
        // Stereos set to a language that writes 1,5 for 1.5.
        assertEquals("Location[gps [position]", LogMasking.mask("Location[gps -12,345678,-98,765432 hAcc=4 et=0]"))
        assertEquals("Last known location:  Unknown", LogMasking.mask("Last known location:  Unknown"))
    }

    @Test fun nmeaSentencesAreHidden() {
        val line = "  [0] NMEA: \"\$GPGGA,101112.00,1234.5678,N,09876.5432,W,1,08,1.9,81.0,M,0.0,M,,*60\\r\\n" +
            "\$GPRMC,101112.00,A,1234.5678,N,09876.5432,W,0.05,,221226,,*2A\\r\\n\""
        assertEquals("  [0] NMEA: \"[position]\\r\\n[position]\\r\\n\"", LogMasking.mask(line))
        assertFalse("1234" in LogMasking.mask("\$GNRMC,101112.00,A,1234.5678,S,09876.5432,E"))
    }

    @Test fun rawNmeaBytesAreHidden() {
        assertEquals(
            "  raw-body=00 5c 00 00 [position]",
            LogMasking.mask("  raw-body=00 5c 00 00 24 47 50 47 47 41 2c 31 30 31 31 31 32 2e 30 30 2c 31 32 33 ... (92 bytes)"),
        )
    }

    @Test fun namedCoordinatesAreHidden() {
        assertEquals("latitude=[position], longitude: [position]", LogMasking.mask("latitude=12.345678, longitude: -98.765432"))
        assertEquals("lat=[position] lon=[position]", LogMasking.mask("lat=-12.34 lon=98.76"))
    }

    @Test fun otherSpellingsOfCoordinatesAreHidden() {
        assertEquals("{\"latitude\":[position],\"longitude\":[position]}", LogMasking.mask("{\"latitude\":12.345,\"longitude\":-98.765}"))
        assertEquals("latitudeDegrees=[position] mLongitude=[position]", LogMasking.mask("latitudeDegrees=12.345 mLongitude=-98.765"))
        assertEquals("latitude: [position]", LogMasking.mask("latitude: 123456789"))
    }

    @Test fun ordinaryLinesStay() {
        for (line in listOf("GpsLocation: first fix after 12s", "raw-body=24 47 00 01", "latency=12.5 ms", "flat=1.0", "Location: last 10 s updates=9 withPosition=9")) {
            assertEquals(line, LogMasking.mask(line))
        }
    }
}
