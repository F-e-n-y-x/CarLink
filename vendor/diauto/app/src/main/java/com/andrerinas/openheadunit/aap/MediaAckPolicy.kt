package com.andrerinas.openheadunit.aap

/**
 * CarLink: which inbound media messages are acknowledged.
 *
 * The phone's window counts messages, and a message split into fragments is still one message:
 * header flags bit 0 marks its first fragment (9 first, 11 whole, 8 middle, 10 last). Only a first
 * or whole fragment starts with the 2-byte message type; the reader nevertheless fills
 * `AapMessage.type` from the first two payload bytes of every fragment, so a middle or last
 * fragment of video starting `00 00` or `00 01` (a zero run, an Annex B start code) read as type
 * 0 or 1 and sent a second acknowledgement for the same message. Each extra ack lets the phone
 * send one message more than the window the head unit offered.
 */
internal object MediaAckPolicy {
    private const val FLAG_FIRST = 0x01
    private const val TYPE_MEDIA_WITH_TIMESTAMP = 0
    private const val TYPE_MEDIA = 1

    /** True for the one fragment per message that carries the type and counts for an ack. */
    fun acks(flags: Int, type: Int): Boolean =
        flags and FLAG_FIRST != 0 && (type == TYPE_MEDIA_WITH_TIMESTAMP || type == TYPE_MEDIA)
}
