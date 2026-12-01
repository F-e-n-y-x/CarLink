package com.carlink.core.ev

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtoWriterTest {
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test fun varintsMatchProtobuf() {
        assertEquals("08ac02", hex(ProtoWriter().int32(1, 300).toByteArray()))
        assertEquals("08ffffffffffffffffff01", hex(ProtoWriter().int32(1, -1).toByteArray()))
        assertEquals("10ffffffff0f", hex(ProtoWriter().uint32(2, 0xFFFF_FFFFL).toByteArray()))
        assertEquals("1801", hex(ProtoWriter().bool(3, true).toByteArray()))
    }

    @Test fun sint32IsZigZag() {
        assertEquals("0801", hex(ProtoWriter().sint32(1, -1).toByteArray()))
        assertEquals("0802", hex(ProtoWriter().sint32(1, 1).toByteArray()))
        assertEquals("08f03c", hex(ProtoWriter().sint32(1, 3896).toByteArray()))
    }

    @Test fun floatsAreLittleEndian() {
        assertEquals("0d0000803f", hex(ProtoWriter().float(1, 1f).toByteArray()))
    }

    @Test fun nestedMessagesAreLengthDelimited() {
        // The research note's worked example: vehicle info {3: {1: 50000}, 4: {1: 80000}}.
        val bytes = ProtoWriter().message(1) { message(3) { int32(1, 50_000) }; message(4) { int32(1, 80_000) } }.toByteArray()
        assertEquals("0a0c1a0408d0860322040880f104", hex(bytes))
    }
}

class EnergyModelTest {
    private val atto3 = EvCarModel.ATTO3_60.profile!!

    @Test fun energyFollowsTheDash() {
        assertEquals(38_720L, EvReading(64.0, 38_400, 310, false, 0).energyWh(60_500))
        assertEquals(1L, EvReading(0.0, 0, 0, false, 0).energyWh(60_000))
        assertEquals(60_000L, EvReading(101.0, null, 0, false, 0).energyWh(60_000))
    }

    @Test fun automaticPicksAConservativeBody() {
        assertEquals(EvCarModel.ATTO3_50.profile, EvCarModel.AUTOMATIC.profileFor(44_900))
        assertEquals(EvCarModel.ATTO3_60.profile, EvCarModel.AUTOMATIC.profileFor(60_480))
        assertEquals(EvCarModel.SEALION7_82.profile, EvCarModel.AUTOMATIC.profileFor(82_560))
        assertEquals(EvCarModel.SEAL_82.profile, EvCarModel.SEAL_82.profileFor(1))
    }

    @Test fun modelCarriesEnergyCapacityAndRoadLoad() {
        val model = Proto.parse(EnergyModel.encode(64.0, 60_500, atto3))
        val info = Proto.parse(model.single(1))
        assertEquals(38_720L, Proto.parse(info.single(3)).varint(1))
        assertEquals(60_500L, Proto.parse(info.single(4)).varint(1))
        assertEquals(1825L, Proto.parse(info.single(2)).varint(1))
        assertEquals(88_000L, info.varint(10))
        assertTrue("no peak motor power (1.9), as Open-HMG", info.all(9).isEmpty())
        val roadLoad = Proto.parse(model.single(2))
        assertEquals(atto3.roadLoadA, Proto.parse(roadLoad.single(1)).float(1))
        for (field in listOf(3, 4, 5, 8)) assertEquals("field $field", 1, model.all(field).size)
        assertEquals(11, model.all(7).size)
        // 4.1: the DC curve on the pack's axis, ending at the full pack.
        val curve = Proto.parse(model.single(4)).all(1).map { Proto.parse(it as ByteArray) }
        assertEquals(60_500L, curve.last().varint(1))
        assertEquals(88_000L, curve.maxOf { it.varint(2) })
    }

    @Test fun modelFitsOneFrame() {
        for (car in EvCarModel.entries) {
            val capacity = car.capacityWh ?: 77_000
            val size = EnergyModel.encode(80.0, capacity, car.profileFor(capacity)).size
            assertTrue("${car.name}: model is $size bytes", size in 1_000..12_000)
        }
    }

    @Test fun lossesArePlausible() {
        // 30 kW at the wheels at 100 km/h: ~3 kW lost (≈ 91 % efficient).
        val loss = EnergyModel.drivetrainLossW(27.8f, 30_000)
        assertTrue("$loss W", loss in 2_500..3_500)
        assertEquals(2_000, EnergyModel.batteryLossW(100_000))
    }

    @Test fun highwayConsumptionMatchesPublishedFigures() {
        // At the battery, 100 km/h, mild weather. Ranges are owner and test figures (kWh/100 km).
        val expected = mapOf(
            EvCarModel.DOLPHIN_60 to 14.5..18.0, EvCarModel.ATTO3_60 to 16.0..20.0, EvCarModel.SEAL_82 to 14.5..18.0,
            EvCarModel.SEALION7_82 to 17.5..22.0, EvCarModel.TANG_86 to 19.0..23.5, EvCarModel.TANG_109 to 19.5..24.0, EvCarModel.HAN_85 to 15.0..19.0,
        )
        for ((car, range) in expected) {
            val p = car.profile!!
            val v = 100 / 3.6f
            val wheelW = ((p.roadLoadA + p.roadLoadB * v + p.roadLoadC * v * v) * v).toInt()
            val batteryW = wheelW + EnergyModel.drivetrainLossW(v, wheelW) + EnergyModel.batteryLossW(wheelW) + 400
            val kwhPer100Km = batteryW / v * 100_000 / 3_600_000
            assertTrue("${car.name}: $kwhPer100Km kWh/100 km", kwhPer100Km in range)
        }
    }

    @Test fun chargeTablesRunFromFullDown() {
        val table = EnergyModel.chargeTable(60_000, 150_000, atto3)
        assertEquals(60_000, table.first().first)
        assertEquals(300, table.last().first) // 0.5 % of the pack
        assertTrue(table.zipWithNext().all { (a, b) -> a.first > b.first && a.second > b.second })
        // 10 → 80 % on a fast charger: 30-60 minutes for an 88 kW LFP car.
        val at10 = table.first { it.first == 54_000 }.second
        val at80 = table.first { it.first == 12_000 }.second
        assertTrue("${(at10 - at80) / 60} min", (at10 - at80) / 60 in 30..60)
        // An 11 kW wallbox from empty: about 6 hours.
        val ac = EnergyModel.chargeTable(60_000, 11_000, atto3).first().second / 3600.0
        assertTrue("$ac h", ac in 5.5..7.0)
    }

    @Test fun modelIsStableForTheSameInput() {
        assertArrayEquals(EnergyModel.encode(55.0, 82_500, EvCarModel.SEAL_82.profile!!),
            EnergyModel.encode(55.0, 82_500, EvCarModel.SEAL_82.profile!!))
    }
}

class EvCapacityTest {
    private fun reading(percent: Double, kwh: Double?) = EvReading(percent, kwh?.let { (it * 1000).toLong() }, 300, false, 0)

    @Test fun learnsOnlyFromHighReadings() {
        assertEquals(null, EvCapacity.learn(null, reading(30.0, 18.0)))
        assertEquals(60_000L, EvCapacity.learn(null, reading(80.0, 48.0)))
        assertEquals(null, EvCapacity.learn(null, reading(80.0, null)))
        assertEquals(null, EvCapacity.learn(null, reading(80.0, 4.0)))
    }

    @Test fun smoothsTowardNewEstimates() {
        assertEquals(61_000L, EvCapacity.learn(60_000, reading(50.0, 32.5)))
    }

    @Test fun aChosenModelWins() {
        assertEquals(60_480L, EvCapacity.forModel(EvCarModel.ATTO3_60, 50_000))
        assertEquals(50_000L, EvCapacity.forModel(EvCarModel.AUTOMATIC, 50_000))
        assertEquals(null, EvCapacity.forModel(EvCarModel.AUTOMATIC, null))
        // The car's state of health wears a chosen model's pack, not a learned one (already worn).
        assertEquals(54_432L, EvCapacity.forModel(EvCarModel.ATTO3_60, null, 90))
        assertEquals(60_480L, EvCapacity.forModel(EvCarModel.ATTO3_60, null, 30))
        assertEquals(50_000L, EvCapacity.forModel(EvCarModel.AUTOMATIC, 50_000, 90))
        assertEquals("60.5", EvCapacity.kwh(60_480))
    }

    @Test fun plugsUseAndroidAutoNumbers() {
        assertArrayEquals(intArrayOf(5, 2), EvPlugs.CCS2_TYPE2.androidAuto)
        assertArrayEquals(intArrayOf(4, 1), EvPlugs.CCS1_J1772.androidAuto)
        assertEquals(EvPlugs.CCS2_TYPE2, EvPlugs.fromName("nonsense"))
    }
}

/** A just-enough protobuf reader for the tests: field number → raw values. */
private class Proto(private val fields: Map<Int, List<Any>>) {
    fun all(field: Int): List<Any> = fields[field].orEmpty()
    fun single(field: Int): ByteArray = all(field).single() as ByteArray
    fun varint(field: Int): Long = all(field).single() as Long
    fun float(field: Int): Float = java.lang.Float.intBitsToFloat(all(field).single() as Int)

    companion object {
        fun parse(bytes: ByteArray): Proto {
            val fields = mutableMapOf<Int, MutableList<Any>>()
            var i = 0
            fun varint(): Long {
                var result = 0L; var shift = 0
                while (true) {
                    val b = bytes[i++].toInt() and 0xFF
                    result = result or ((b and 0x7F).toLong() shl shift)
                    if (b and 0x80 == 0) return result
                    shift += 7
                }
            }
            while (i < bytes.size) {
                val tag = varint()
                val value: Any = when ((tag and 7).toInt()) {
                    0 -> varint()
                    2 -> { val n = varint().toInt(); bytes.copyOfRange(i, i + n).also { i += n } }
                    5 -> (0 until 4).fold(0) { acc, k -> acc or ((bytes[i + k].toInt() and 0xFF) shl (8 * k)) }.also { i += 4 }
                    else -> error("wire type ${tag and 7}")
                }
                fields.getOrPut((tag ushr 3).toInt()) { mutableListOf() }.add(value)
            }
            return Proto(fields)
        }
    }
}
