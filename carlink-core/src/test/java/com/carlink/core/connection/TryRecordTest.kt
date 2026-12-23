package com.carlink.core.connection

import com.carlink.core.core.Engine
import com.carlink.core.core.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TryRecordTest {
    private val failed = TryRecord(Engine.CARPLAY, Transport.WIRELESS, "WIFI_DIRECT", ProgressStage.HANDSHAKE, 24_100, null,
        TryResult.FAILED, FailureReason.BLUETOOTH, "the iPhone stopped answering (24 s)")

    @Test fun aRecordComesBackFromItsLogLine() {
        val line = failed.format()
        assertEquals("try CARPLAY WIRELESS WIFI_DIRECT stage=HANDSHAKE ms=24100 picture=none result=FAILED " +
            "reason=BLUETOOTH detail=the iPhone stopped answering (24 s)", line)
        assertEquals(failed, TryRecord.parse(line))
        assertEquals(failed, TryRecord.parse("$line #s12"))
        val left = TryRecord(Engine.ANDROID_AUTO, Transport.USB, "USB", ProgressStage.STARTING_PROJECTION, 900_000, 3_800, TryResult.PHONE_LEFT)
        assertEquals(left, TryRecord.parse(left.format() + " #s3"))
    }

    @Test fun onlyTheFirstLineOfALongDetailIsKept() {
        assertEquals("a", TryRecord.parse(failed.copy(detail = "a\nb").format())!!.detail)
        assertEquals(160, TryRecord.parse(failed.copy(detail = "x".repeat(500)).format())!!.detail!!.length)
    }

    @Test fun otherLinesAndUnknownWordsAreNotRecords() {
        assertNull(TryRecord.parse("CARPLAY starting on USB (attempt 1, previous path none) #s1"))
        assertNull(TryRecord.parse(failed.format().replace("result=FAILED", "result=NEW_WORD")))
        assertNull(TryRecord.parse("try "))
    }
}
