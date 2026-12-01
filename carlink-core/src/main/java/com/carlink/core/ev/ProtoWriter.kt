package com.carlink.core.ev

import java.io.ByteArrayOutputStream

/**
 * A minimal protobuf (proto2) encoder for the vehicle energy model. CarLink writes the model's
 * bytes itself so the schema stays out of the engine; DiAuto carries them as `SensorBatch` field 23.
 * Fields are written in call order; nothing is written for a field the caller skips.
 */
internal class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun int32(field: Int, value: Int) = apply { tag(field, VARINT); raw(value.toLong()) }

    fun uint32(field: Int, value: Long) = apply {
        require(value in 0..0xFFFF_FFFFL) { "uint32 out of range: $value" }
        tag(field, VARINT); raw(value)
    }

    /** ZigZag, for `sint32` fields: small negative numbers stay short. */
    fun sint32(field: Int, value: Int) = apply { tag(field, VARINT); raw(((value shl 1) xor (value shr 31)).toLong() and 0xFFFF_FFFFL) }

    fun bool(field: Int, value: Boolean) = apply { tag(field, VARINT); raw(if (value) 1 else 0) }

    fun float(field: Int, value: Float) = apply {
        tag(field, FIXED32)
        val bits = java.lang.Float.floatToIntBits(value)
        for (shift in 0 until 32 step 8) out.write((bits ushr shift) and 0xFF)
    }

    fun bytes(field: Int, value: ByteArray) = apply {
        tag(field, LENGTH_DELIMITED); raw(value.size.toLong()); out.write(value)
    }

    fun message(field: Int, body: ProtoWriter.() -> Unit) = bytes(field, ProtoWriter().apply(body).toByteArray())

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun tag(field: Int, wireType: Int) = raw(((field shl 3) or wireType).toLong())

    /** Base-128 varint; a negative int32 is sign-extended to ten bytes, as protobuf does. */
    private fun raw(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) {
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
        out.write(v.toInt())
    }

    private companion object {
        const val VARINT = 0
        const val FIXED32 = 5
        const val LENGTH_DELIMITED = 2
    }
}
