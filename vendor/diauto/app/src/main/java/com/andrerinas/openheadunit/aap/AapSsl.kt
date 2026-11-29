package com.andrerinas.openheadunit.aap

import com.andrerinas.openheadunit.connection.AccessoryConnection

interface AapSsl {
    fun decrypt(start: Int, length: Int, buffer: ByteArray): ByteArrayWithLimit?
    fun encrypt(offset: Int, length: Int, buffer: ByteArray): ByteArrayWithLimit?
    fun postHandshakeReset()
    fun performHandshake(connection: AccessoryConnection): Boolean
    fun release()
    // CarLink (open-headunit ae83901e): TLS records the engine produced on its own (KeyUpdate, ...) in the
    // application phase; the writer sends them, in order, before the next message.
    fun setControlRecordListener(listener: (() -> Unit)?) {}
    fun drainControlRecords(): List<ByteArray> = emptyList()
}
