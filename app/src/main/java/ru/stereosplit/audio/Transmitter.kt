package ru.stereosplit.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import ru.stereosplit.core.AudioFormatSpec
import ru.stereosplit.core.AudioPacket
import ru.stereosplit.core.MonotonicClock
import ru.stereosplit.core.Protocol
import ru.stereosplit.core.SyncPacket
import ru.stereosplit.net.UdpEndpoint
import java.io.IOException
import java.net.SocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Captures system audio and streams 10 ms blocks to the first receiver that
 * sends a sync request. The TX clock is the reference: every block is stamped
 * with playAt = sentUs + playoutDelayUs.
 */
class Transmitter(
    private val projection: MediaProjection,
    private val playoutDelayUs: Long,
    private val port: Int = AudioFormatSpec.DEFAULT_PORT,
) {
    data class TxStats(val packetsSent: Long, val peerConnected: Boolean)

    private val running = AtomicBoolean(false)
    private val packetsSent = AtomicLong(0)
    @Volatile private var peer: SocketAddress? = null
    private var record: AudioRecord? = null
    private var endpoint: UdpEndpoint? = null
    private var threads: List<Thread> = emptyList()

    fun stats(): TxStats = TxStats(packetsSent.get(), peer != null)

    @SuppressLint("MissingPermission")
    fun start() {
        check(running.compareAndSet(false, true)) { "already running" }
        try {
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(AudioFormatSpec.SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val minBuf = AudioRecord.getMinBufferSize(
                AudioFormatSpec.SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT
            )
            val rec = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuf, AudioFormatSpec.PACKET_BYTES * 8))
                .build()
            check(rec.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord not initialized" }
            record = rec
            val ep = UdpEndpoint(port)
            endpoint = ep
            rec.startRecording()
            threads = listOf(
                Thread({ syncLoop(ep) }, "tx-sync"),
                Thread({ sendLoop(rec, ep) }, "tx-send"),
            )
            threads.forEach { it.start() }
        } catch (e: Exception) {
            stop()
            throw e
        }
    }

    fun stop() {
        running.set(false)
        runCatching { record?.stop() }
        runCatching { endpoint?.close() }
        threads.forEach { runCatching { it.join(500) } }
        runCatching { record?.release() }
        record = null
        endpoint = null
        threads = emptyList()
    }

    private fun sendLoop(rec: AudioRecord, ep: UdpEndpoint) {
        val block = ByteArray(AudioFormatSpec.PACKET_BYTES)
        var seq = 0
        while (running.get()) {
            var filled = 0
            while (filled < block.size) {
                val n = rec.read(block, filled, block.size - filled)
                if (n < 0) {
                    running.set(false)
                    return
                }
                filled += n
            }
            val sentUs = MonotonicClock.nowUs()
            val to = peer
            if (to != null) {
                val packet = AudioPacket(seq, sentUs, sentUs + playoutDelayUs, block)
                try {
                    ep.send(Protocol.encodeAudio(packet), to)
                    packetsSent.incrementAndGet()
                } catch (_: IOException) {
                }
            }
            seq++
        }
    }

    private fun syncLoop(ep: UdpEndpoint) {
        while (running.get()) {
            try {
                val (bytes, from) = ep.receive()
                val msg = try {
                    Protocol.decode(bytes)
                } catch (_: Protocol.MalformedPacketException) {
                    continue
                }
                if (msg is Protocol.Message.Sync && !msg.packet.isReply) {
                    peer = from
                    val t1 = MonotonicClock.nowUs()
                    val reply = SyncPacket(true, msg.packet.seq, msg.packet.t0, t1, MonotonicClock.nowUs())
                    ep.send(Protocol.encodeSync(reply), from)
                }
            } catch (_: IOException) {
                if (!running.get()) return
            }
        }
    }
}
