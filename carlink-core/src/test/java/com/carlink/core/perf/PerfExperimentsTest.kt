package com.carlink.core.perf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerfExperimentsTest {
    private class MapStore : PerfStore {
        val map = HashMap<String, String>()
        override fun getString(key: String) = map[key]
        override fun putString(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
    }

    private val api29 = PerfDeviceFacts(sdk = 29)
    private val low = PerfExperiment("low-latency-decoder", "decoder low latency", gate = { if (it.sdk < 30) "API ${it.sdk} < 30" else null })
    private val surface = PerfExperiment("surface-view", "SurfaceView by default", killThreshold = 2)

    private fun registry(store: PerfStore = MapStore(), ab: Boolean = false, build: Int = 10018, log: MutableList<String> = mutableListOf()) =
        PerfExperiments(listOf(low, surface), store, ab, build) { log += it }

    @Test fun defaultsAreOffOnNormalBuilds() {
        val s = registry().startSession(PerfDeviceFacts(sdk = 33))
        assertFalse(s.isOn("surface-view"))
        assertEquals("exp=low-latency-decoder=off(default),surface-view=off(default)", s.token())
    }

    @Test fun gateWinsOverEverything() {
        val r = registry(ab = true)
        r.setOverride("low-latency-decoder", PerfOverride.ON)
        val d = r.startSession(api29).decisions.first()
        assertFalse(d.on)
        assertEquals("gated: API 29 < 30", d.why)
    }

    @Test fun abAlternatesWithinEachPairOfSessions() {
        val r = registry(ab = true)
        val variants = (1..20).map { r.startSession(api29).isOn("surface-view") }
        // Sessions are numbered from 1: pairs are (2k, 2k+1) → (1), (2,3), (4,5) …
        for (k in 1 until 10) assertTrue("pair $k", variants[2 * k - 1] != variants[2 * k])
    }

    @Test fun abIsNotLockedInStepAcrossExperiments() {
        val same = (0L until 200L).count { PerfExperiments.abTreatment("a-one", it) == PerfExperiments.abTreatment("b-two", it) }
        assertTrue("agreement $same of 200", same in 60..140)
    }

    @Test fun sessionNumberPersists() {
        val store = MapStore()
        registry(store).startSession(api29)
        assertEquals(2L, registry(store).startSession(api29).number)
    }

    @Test fun killSwitchTripsAtThresholdOnlyInTreatment() {
        val store = MapStore()
        val log = mutableListOf<String>()
        val r = registry(store, ab = true, log = log)
        // Find a treatment session.
        var s = r.startSession(api29)
        while (!s.isOn("surface-view")) s = r.startSession(api29)
        r.reportSymptom("surface-view", "black screen")
        assertNull(r.killedBecause("surface-view"))
        r.reportSymptom("surface-view", "black screen")
        assertEquals("black screen", r.killedBecause("surface-view"))
        assertTrue(log.any { it.startsWith("PERF exp killed surface-view") })
        repeat(4) { assertEquals("killed: black screen", r.startSession(api29).decisions[1].why) }
    }

    @Test fun symptomsInControlDoNotKill() {
        val r = registry(ab = true)
        var s = r.startSession(api29)
        while (s.isOn("surface-view")) s = r.startSession(api29)
        repeat(5) { r.reportSymptom("surface-view", "x") }
        assertNull(r.killedBecause("surface-view"))
    }

    @Test fun killFromOlderBuildDoesNotHold() {
        val store = MapStore()
        val r = registry(store, ab = true, build = 1)
        var s = r.startSession(api29)
        while (!s.isOn("surface-view")) s = r.startSession(api29)
        repeat(2) { r.reportSymptom("surface-view", "x") }
        assertEquals("x", r.killedBecause("surface-view"))
        assertNull(registry(store, ab = true, build = 2).killedBecause("surface-view"))
    }

    @Test fun forcedOnIgnoresKillAndSymptoms() {
        val r = registry()
        r.setOverride("surface-view", PerfOverride.ON)
        assertTrue(r.startSession(api29).isOn("surface-view"))
        repeat(3) { r.reportSymptom("surface-view", "x") }
        assertNull(r.killedBecause("surface-view"))
        r.setOverride("surface-view", PerfOverride.AUTO)
        assertEquals(PerfOverride.AUTO, r.override("surface-view"))
    }

    @Test fun reviveClearsKills() {
        val r = registry(ab = true)
        var s = r.startSession(api29)
        while (!s.isOn("surface-view")) s = r.startSession(api29)
        repeat(2) { r.reportSymptom("surface-view", "x") }
        r.reviveAll()
        assertNull(r.killedBecause("surface-view"))
    }

    @Test(expected = IllegalArgumentException::class) fun rejectsBadKeys() { PerfExperiment("Bad Key", "") }
}

class PerfRegistryTest {
    @Test fun shippedExperimentsAreValidAndUnique() {
        val keys = Perf.EXPERIMENTS.map { it.key }
        assertEquals(keys.toSet().size, keys.size)
    }

    @Test fun sessionListsTheKeysThatAreOn() {
        val session = PerfSession(3, listOf(
            PerfDecision("a", PerfVariant.TREATMENT, "ab"), PerfDecision("b", PerfVariant.CONTROL, "ab"),
            PerfDecision("c", PerfVariant.TREATMENT, "forced")))
        assertEquals(setOf("a", "c"), session.onKeys())
        assertEquals(emptySet<String>(), PerfSession(1, emptyList()).onKeys())
    }
}
