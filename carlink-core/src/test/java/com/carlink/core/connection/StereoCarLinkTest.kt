package com.carlink.core.connection

import com.andrerinas.openheadunit.connection.blink.StockCarLink.State
import com.carlink.core.connection.StereoCarLink.Result
import com.shilapi.xcertplay.adb.LocalAdb.Access
import org.junit.Assert.assertEquals
import org.junit.Test

/** Switching the stereo's Car Link 2.0: Android's own state decides, whatever the shell said. */
class StereoCarLinkTest {
    private var now = State.ENABLED
    private val asked = mutableListOf<String>()

    private fun set(off: Boolean, adb: Access, root: Boolean = false, after: State? = null, by: String = "adb") =
        StereoCarLink.set(off, "cmd", { now },
            { asked += "adb"; if (by == "adb" && after != null) now = after; adb },
            { asked += "root"; if (by == "root" && after != null) now = after; root })

    @Test fun adbDoesItAndRootIsNotAsked() {
        assertEquals(Result.DONE, set(true, Access.READY, after = State.DISABLED))
        assertEquals(listOf("adb"), asked)
        assertEquals(Result.DONE, set(false, Access.READY, after = State.ENABLED))
    }

    @Test fun rootWhereThereIsNoAdb() =
        assertEquals(Result.DONE, set(true, Access.UNREACHABLE, root = true, after = State.DISABLED, by = "root"))

    @Test fun aPersistentAppNeedsARestart() =
        assertEquals(Result.RESTART, set(true, Access.READY, after = State.DISABLED_PERSISTENT))

    @Test fun whatWentWrong() {
        assertEquals(Result.NO_ACCESS, set(true, Access.UNREACHABLE))
        assertEquals(Result.NOT_APPROVED, set(true, Access.NOT_APPROVED))
        // The shell ran it, but the firmware kept the app on.
        assertEquals(Result.REFUSED, set(true, Access.READY))
        assertEquals(Result.REFUSED, set(true, Access.UNREACHABLE, root = true))
    }

    @Test fun aSlowStereoIsWaitedFor() {
        var waits = 0
        val result = StereoCarLink.set(true, "cmd", { now }, { Access.READY }, { false }) { if (++waits == 3) now = State.DISABLED }
        assertEquals(Result.DONE, result)
    }

    @Test fun alreadyThereAsksNobody() {
        assertEquals(Result.DONE, set(false, Access.READY))
        now = State.DISABLED_PERSISTENT
        assertEquals(Result.RESTART, set(true, Access.READY))
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun commandsNameTheUser() {
        assertEquals("pm disable-user --user 10 com.syu.carlink", StereoCarLink.command(true, 10))
        assertEquals("pm enable --user 0 com.syu.carlink", StereoCarLink.command(false, 0))
    }

    @Test fun offIsUnknownWithoutTheApp() {
        assertEquals(null, StereoCarLink.off(State.ABSENT))
        assertEquals(null, StereoCarLink.off(State.UNKNOWN))
        assertEquals(false, StereoCarLink.off(State.ENABLED))
        assertEquals("force stop is not the switch", false, StereoCarLink.off(State.STOPPED))
        assertEquals(true, StereoCarLink.off(State.DISABLED_PERSISTENT))
    }
}
