package com.carlink.core.connection.aa

import android.content.Intent
import android.os.SystemClock
import com.andrerinas.openheadunit.aap.protocol.proto.Control
import com.andrerinas.openheadunit.aap.protocol.proto.Sensors
import com.carlink.core.ev.EvCarModel
import com.carlink.core.ev.EvPlugs
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import android.app.Application
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AaVehicleEnergyTest {
    private val sent = mutableListOf<Pair<Int, ByteArray>>()
    private var transportUp = true
    private val sender: (Int, ByteArray) -> Boolean = { type, bytes -> if (transportUp) sent += type to bytes; transportUp }

    @After fun tearDown() = AaVehicleEnergy.clear()

    private fun start(capacityWh: Long? = 60_500, percent: Double? = null) = Intent().apply {
        putExtra(AaProtocol.EXTRA_COMMAND, AaProtocol.COMMAND_START_USB)
        capacityWh?.let {
            putExtra(AaProtocol.EXTRA_EV_CAPACITY_WH, it)
            putExtra(AaProtocol.EXTRA_EV_MODEL, EvCarModel.ATTO3_60.name)
            putExtra(AaProtocol.EXTRA_EV_PLUGS, EvPlugs.CCS2_TYPE2.androidAuto)
            putExtra(AaProtocol.EXTRA_EV_LOW_PERCENT, 20)
        }
        percent?.let { putReading(it) }
    }

    private fun Intent.putReading(percent: Double, rangeKm: Int = 300, takenAt: Long = SystemClock.elapsedRealtime()) = apply {
        putExtra(AaProtocol.EXTRA_BATTERY_PERCENT, percent)
        putExtra(AaProtocol.EXTRA_BATTERY_RANGE_KM, rangeKm)
        putExtra(AaProtocol.EXTRA_BATTERY_TAKEN_AT, takenAt)
    }

    private fun reading(percent: Double, rangeKm: Int = 300) = Intent().putReading(percent, rangeKm)

    @Test fun theCarsOutsideTemperatureReachesTheModel() {
        // The reading's outside °C replaces the 15 °C default in the model (1.7), with no other change.
        AaVehicleEnergy.configure(start())
        val profile = EvCarModel.ATTO3_60.profileFor(60_500)
        AaVehicleEnergy.onReading(reading(64.0).putExtra(AaProtocol.EXTRA_OUTSIDE_C, -8))
        AaVehicleEnergy.onSensorStarted(23, sender)
        val batch = sent.single { it.first == 23 }.second
        assertTrue(batch.contains(com.carlink.core.ev.EnergyModel.encode(64.0, 60_500, profile, -8f)))
        assertTrue(!batch.contains(com.carlink.core.ev.EnergyModel.encode(64.0, 60_500, profile)))
    }

    private fun ByteArray.contains(part: ByteArray) =
        (0..size - part.size).any { i -> part.indices.all { this[i + it] == part[it] } }

    @Test fun noPackMeansNoEv() {
        AaVehicleEnergy.configure(start(capacityWh = null, percent = 50.0))
        assertNull(AaVehicleEnergy.discovery())
        AaVehicleEnergy.onSensorStarted(23, sender)
        AaVehicleEnergy.onReading(reading(50.0))
        assertTrue(sent.isEmpty())
    }

    @Test fun announcesWithoutAReading() {
        AaVehicleEnergy.configure(start())
        val ev = AaVehicleEnergy.discovery()!!
        assertArrayEquals(intArrayOf(23, 6), ev.sensorTypes)
        assertArrayEquals(intArrayOf(10), ev.fuelTypes)
        assertArrayEquals(intArrayOf(5, 2), ev.connectorTypes)
    }

    @Test fun everyAnnouncedSensorParsesAsARequest() {
        // A number the phone's request cannot carry ends the session (required proto2 enum).
        AaVehicleEnergy.configure(start())
        val ev = AaVehicleEnergy.discovery()!!
        for (type in ev.sensorTypes) {
            val wire = byteArrayOf(0x08, type.toByte(), 0x10, 0x00) // SensorRequest{type, min_update_period 0}
            assertEquals(type, Sensors.SensorRequest.parseFrom(wire).type.number)
        }
        val service = Control.Service.SensorSourceService.newBuilder()
            .apply { ev.fuelTypes.forEach(::addSupportedFuelTypes); ev.connectorTypes.forEach(::addSupportedEvConnectorTypes) }
            .build()
        val parsed = Control.Service.SensorSourceService.parseFrom(service.toByteArray())
        assertEquals(listOf(10), parsed.supportedFuelTypesList)
        assertEquals(listOf(5, 2), parsed.supportedEvConnectorTypesList)
    }

    @Test fun firstValueWaitsForTheFirstReading() {
        AaVehicleEnergy.configure(start())
        AaVehicleEnergy.discovery()
        AaVehicleEnergy.onSensorStarted(23, sender)
        AaVehicleEnergy.onSensorStarted(6, sender)
        assertTrue(sent.isEmpty())
        AaVehicleEnergy.onReading(reading(64.0, rangeKm = 310))
        assertEquals(listOf(23, 6), sent.map { it.first })

        val batch = Sensors.SensorBatch.parseFrom(sent[0].second)
        assertEquals(1, batch.vehicleEnergyModelCount)
        val fuel = Sensors.SensorBatch.parseFrom(sent[1].second).getFuelData(0)
        assertEquals(64, fuel.fuellevel)
        assertEquals(310_000, fuel.range)
        assertEquals(false, fuel.lowfuel)
    }

    @Test fun aReadingAtStartIsSentAtOnce() {
        AaVehicleEnergy.configure(start(percent = 15.0))
        AaVehicleEnergy.discovery()
        AaVehicleEnergy.onSensorStarted(6, sender)
        assertTrue(Sensors.SensorBatch.parseFrom(sent.single().second).getFuelData(0).lowfuel)
    }

    @Test fun onlyChangesAreSentAtOnce() {
        AaVehicleEnergy.configure(start(percent = 50.0))
        AaVehicleEnergy.discovery()
        AaVehicleEnergy.onSensorStarted(6, sender)
        AaVehicleEnergy.onReading(reading(50.0))
        assertEquals(1, sent.size)
        AaVehicleEnergy.onReading(reading(49.0))
        assertEquals(2, sent.size)
    }

    @Test fun aStaleReadingIsNotSent() {
        AaVehicleEnergy.configure(start().putReading(70.0, takenAt = SystemClock.elapsedRealtime() - AaVehicleEnergy.FRESH_MILLIS - 1))
        AaVehicleEnergy.discovery()
        AaVehicleEnergy.onSensorStarted(23, sender)
        assertTrue(sent.isEmpty())
    }

    @Test fun aNewDiscoveryDropsTheOldTransport() {
        AaVehicleEnergy.configure(start(percent = 50.0))
        AaVehicleEnergy.discovery()
        AaVehicleEnergy.onSensorStarted(6, sender)
        assertEquals(1, sent.size)
        assertNotNull(AaVehicleEnergy.discovery()) // an engine-internal reconnect keeps the EV
        AaVehicleEnergy.onReading(reading(40.0))
        assertEquals(1, sent.size)
    }

    @Test fun readingsAfterTheStopAreIgnored() {
        AaVehicleEnergy.configure(start(percent = 50.0))
        AaVehicleEnergy.discovery()
        AaVehicleEnergy.onSensorStarted(6, sender)
        AaVehicleEnergy.clear()
        AaVehicleEnergy.onReading(reading(30.0))
        assertNull(AaVehicleEnergy.discovery())
        assertEquals(1, sent.size)
    }
}
