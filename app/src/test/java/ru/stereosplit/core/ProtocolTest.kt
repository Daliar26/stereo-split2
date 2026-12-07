package ru.stereosplit.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ProtocolTest {
    @Test
    fun audioPacketRoundTrip() {
        val pcm = ByteArray(AudioFormatSpec.PACKET_BYTES) { (it % 251).toByte() }
        val p = AudioPacket(seq = 42, sentUs = 1_000_000L, playAtUs = 1_250_000L, pcm = pcm)
        val decoded = (Protocol.decode(Protocol.encodeAudio(p)) as Protocol.Message.Audio).packet
        assertEquals(p, decoded)
    }

    @Test
    fun syncPacketRoundTrip() {
        val s = SyncPacket(isReply = true, seq = 7, t0 = 1L, t1 = 2L, t2 = 3L)
        val decoded = (Protocol.decode(Protocol.encodeSync(s)) as Protocol.Message.Sync).packet
        assertEquals(s, decoded)
    }

    @Test(expected = Protocol.MalformedPacketException::class)
    fun corruptedPayloadFailsCrc() {
        val bytes = Protocol.encodeAudio(AudioPacket(1, 2, 3, ByteArray(64) { 9 }))
        bytes[30] = (bytes[30] + 1).toByte()
        Protocol.decode(bytes)
    }

    @Test(expected = Protocol.MalformedPacketException::class)
    fun truncatedPacketRejected() {
        val bytes = Protocol.encodeAudio(AudioPacket(1, 2, 3, ByteArray(64)))
        Protocol.decode(bytes.copyOf(bytes.size - 1))
    }
}
