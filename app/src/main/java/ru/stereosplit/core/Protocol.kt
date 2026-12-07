package ru.stereosplit.core

import java.nio.ByteBuffer
import java.util.zip.CRC32

/** Audio block. sentUs and playAtUs are in the TX clock domain, microseconds. */
data class AudioPacket(val seq: Int, val sentUs: Long, val playAtUs: Long, val pcm: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is AudioPacket && seq == other.seq && sentUs == other.sentUs &&
            playAtUs == other.playAtUs && pcm.contentEquals(other.pcm)

    override fun hashCode(): Int = 31 * seq + pcm.contentHashCode()
}

/** Clock sync exchange. Request: t0 set. Reply: t0, t1, t2 set. */
data class SyncPacket(val isReply: Boolean, val seq: Int, val t0: Long, val t1: Long, val t2: Long)

/**
 * Wire format, big-endian:
 *   0  magic       u16  0x5353
 *   2  version     u8   1
 *   3  type        u8   1 = AUDIO, 2 = SYNC_REQ, 3 = SYNC_RESP
 *   4  seq         i32
 *   8  sentUs      i64  (AUDIO) / 0
 *  16  playAtUs    i64  (AUDIO) / 0
 *  24  payloadLen  u16
 *  26  payload
 *  ..  crc32       u32  over all preceding bytes
 */
object Protocol {
    const val MAGIC = 0x5353
    const val VERSION = 1
    const val TYPE_AUDIO = 1
    const val TYPE_SYNC_REQ = 2
    const val TYPE_SYNC_RESP = 3
    const val HEADER_SIZE = 26
    const val CRC_SIZE = 4
    const val MAX_PAYLOAD = 8192
    private const val SYNC_PAYLOAD_SIZE = 24

    class MalformedPacketException(message: String) : Exception(message)

    sealed class Message {
        data class Audio(val packet: AudioPacket) : Message()
        data class Sync(val packet: SyncPacket) : Message()
    }

    fun encodeAudio(p: AudioPacket): ByteArray =
        encode(TYPE_AUDIO, p.seq, p.sentUs, p.playAtUs, p.pcm)

    fun encodeSync(p: SyncPacket): ByteArray {
        val payload = ByteBuffer.allocate(SYNC_PAYLOAD_SIZE)
            .putLong(p.t0).putLong(p.t1).putLong(p.t2).array()
        return encode(if (p.isReply) TYPE_SYNC_RESP else TYPE_SYNC_REQ, p.seq, 0L, 0L, payload)
    }

    fun decode(bytes: ByteArray): Message {
        if (bytes.size < HEADER_SIZE + CRC_SIZE) throw MalformedPacketException("packet too short")
        val buf = ByteBuffer.wrap(bytes)

        if ((buf.short.toInt() and 0xFFFF) != MAGIC) throw MalformedPacketException("bad magic")
        val version = buf.get().toInt() and 0xFF
        if (version != VERSION) throw MalformedPacketException("unsupported version $version")
        val type = buf.get().toInt() and 0xFF
        val seq = buf.int
        val sentUs = buf.long
        val playAtUs = buf.long
        val len = buf.short.toInt() and 0xFFFF

        if (len > MAX_PAYLOAD || bytes.size != HEADER_SIZE + len + CRC_SIZE) {
            throw MalformedPacketException("length mismatch")
        }
        val payload = ByteArray(len).also { buf.get(it) }
        val expectedCrc = buf.int
        val actualCrc = CRC32().apply { update(bytes, 0, HEADER_SIZE + len) }.value.toInt()
        if (expectedCrc != actualCrc) throw MalformedPacketException("crc mismatch")

        return when (type) {
            TYPE_AUDIO -> Message.Audio(AudioPacket(seq, sentUs, playAtUs, payload))
            TYPE_SYNC_REQ, TYPE_SYNC_RESP -> {
                if (payload.size != SYNC_PAYLOAD_SIZE) throw MalformedPacketException("bad sync payload")
                val pb = ByteBuffer.wrap(payload)
                Message.Sync(SyncPacket(type == TYPE_SYNC_RESP, seq, pb.long, pb.long, pb.long))
            }
            else -> throw MalformedPacketException("unknown type $type")
        }
    }

    private fun encode(type: Int, seq: Int, sentUs: Long, playAtUs: Long, payload: ByteArray): ByteArray {
        require(payload.size <= MAX_PAYLOAD) { "payload too large" }
        val buf = ByteBuffer.allocate(HEADER_SIZE + payload.size + CRC_SIZE)
        buf.putShort(MAGIC.toShort())
            .put(VERSION.toByte())
            .put(type.toByte())
            .putInt(seq)
            .putLong(sentUs)
            .putLong(playAtUs)
            .putShort(payload.size.toShort())
            .put(payload)
        val crc = CRC32().apply { update(buf.array(), 0, buf.position()) }.value
        buf.putInt(crc.toInt())
        return buf.array()
    }
}
