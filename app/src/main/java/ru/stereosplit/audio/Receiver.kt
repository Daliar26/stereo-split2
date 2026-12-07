package ru.stereosplit.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import ru.stereosplit.core.AudioFormatSpec
import ru.stereosplit.core.AudioPacket
import ru.stereosplit.core.ChannelMode
import ru.stereosplit.core.ClockSync
import ru.stereosplit.core.JitterBuffer
import ru.stereosplit.core.MonotonicClock
import ru.stereosplit.core.Protocol
import ru.stereosplit.core.SyncPacket
import ru.stereosplit.net.UdpEndpoint
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Receives audio from a Transmitter, schedules each block at its TX-clock playout
 * time (shifted by the local calibration), and writes it to a low-latency AudioTrack.
 */
class Receiver(
    private val txHost: String,
    initialChannel: ChannelMode,
    initialCalibrationUs: Long,
    private val port: Int = AudioFormatSpec.DEFAULT_PORT,
) {
    data class RxStats(
        val packetsReceived: Long,
        val syncSamples: Int,
        val offsetUs: Long?,
        val rttUs: Long?,
        val jitterUs: Long,
        val queued: Int,
        val lateDrops: Long,
        val gapsFilled: Long,
        val error: String?,
    )

    /** Playback channel. Changed live from the UI. */
    @Volatile var channelMode: ChannelMode = initialChannel
    /** Extra local delay in microseconds. Positive plays later. */
    @Volatile var calibrationUs: Long = initialCalibrationUs
    @Volatile private var error: String? = null

    private val running = AtomicBoolean(false)
    private val lock = Any()
    private val clock = ClockSync()
    private val jitter = JitterBuffer(maxLatenessUs = 60_000L)
    private val packetsReceived = AtomicLong(0)
    private val gapsFilled = AtomicLong(0)
    private val syncSeq = AtomicInteger(0)
    private var endpoint: UdpEndpoint? = null
    private var track: AudioTrack? = null
    private var threads: List<Thread> = emptyList()

    fun start() {
        check(running.compareAndSet(false, true)) { "already running" }
        try {
            val ep = UdpEndpoint(port)
            endpoint = ep
            val at = buildTrack()
            track = at
            at.play()
            threads = listOf(
                Thread({ receiveLoop(ep) }, "rx-recv"),
                Thread({ syncLoop(ep) }, "rx-sync"),
                Thread({ playLoop(at) }, "rx-play"),
            )
            threads.forEach { it.start() }
        } catch (e: Exception) {
            stop()
            throw e
        }
    }

    fun stop() {
        running.set(false)
        runCatching { endpoint?.close() }
        threads.forEach { runCatching { it.join(500) } }
        runCatching {
            track?.pause()
            track?.flush()
            track?.release()
        }
        track = null
        endpoint = null
        threads = emptyList()
    }

    fun stats(): RxStats = synchronized(lock) {
        RxStats(
            packetsReceived = packetsReceived.get(),
            syncSamples = clock.sampleCount,
            offsetUs = clock.offsetUs(),
            rttUs = clock.bestDelayUs(),
            jitterUs = jitter.jitterEstimateUs,
            queued = jitter.size,
            lateDrops = jitter.lateDrops,
            gapsFilled = gapsFilled.get(),
            error = error,
        )
    }

    private fun buildTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            AudioFormatSpec.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(AudioFormatSpec.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(minBuf, AudioFormatSpec.PACKET_BYTES * 4))
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun receiveLoop(ep: UdpEndpoint) {
        while (running.get()) {
            val bytes = try {
                ep.receive().first
            } catch (_: IOException) {
                break
            }
            val nowLocal = MonotonicClock.nowUs()
            val msg = try {
                Protocol.decode(bytes)
            } catch (_: Protocol.MalformedPacketException) {
                continue
            }
            when (msg) {
                is Protocol.Message.Audio -> {
                    packetsReceived.incrementAndGet()
                    synchronized(lock) {
                        val remoteNow = clock.toRemote(nowLocal) ?: return@synchronized
                        jitter.push(msg.packet, remoteNow)
                    }
                }
                is Protocol.Message.Sync -> {
                    if (msg.packet.isReply) {
                        synchronized(lock) {
                            clock.addSample(msg.packet.t0, msg.packet.t1, msg.packet.t2, nowLocal)
                        }
                    }
                }
            }
        }
    }

    private fun syncLoop(ep: UdpEndpoint) {
        val target = try {
            InetSocketAddress(InetAddress.getByName(txHost), port)
        } catch (e: Exception) {
            error = "Не удалось найти адрес $txHost: ${e.message}"
            return
        }
        while (running.get()) {
            val t0 = MonotonicClock.nowUs()
            try {
                ep.send(Protocol.encodeSync(SyncPacket(false, syncSeq.incrementAndGet(), t0, 0L, 0L)), target)
            } catch (_: IOException) {
            }
            try {
                Thread.sleep(500)
            } catch (_: InterruptedException) {
                return
            }
        }
    }

    private fun playLoop(at: AudioTrack) {
        var nextSeq: Int? = null
        val silence = ByteArray(AudioFormatSpec.PACKET_BYTES)
        while (running.get()) {
            val nowLocal = MonotonicClock.nowUs()
            var ready: AudioPacket? = null
            var waitUs = 2_000L
            synchronized(lock) {
                val remoteNow = clock.toRemote(nowLocal)
                if (remoteNow == null) {
                    waitUs = 5_000L
                } else {
                    val playNow = remoteNow - calibrationUs
                    ready = jitter.pollReady(playNow)
                    if (ready == null) {
                        val next = jitter.nextPlayAtUs()
                        if (next != null) waitUs = (next - playNow).coerceIn(200L, 5_000L)
                    }
                }
                Unit
            }
            val pkt = ready
            if (pkt == null) {
                sleepUs(waitUs)
                continue
            }
            val expected = nextSeq
            if (expected != null && pkt.seq > expected) {
                repeat(minOf(pkt.seq - expected, 5)) {
                    gapsFilled.incrementAndGet()
                    writeAll(at, silence)
                }
            }
            nextSeq = pkt.seq + 1
            writeAll(at, applyChannel(pkt.pcm))
        }
    }

    private fun applyChannel(pcm: ByteArray): ByteArray {
        val mode = channelMode
        if (mode == ChannelMode.STEREO) return pcm
        // Frame layout: [L lo, L hi, R lo, R hi]. Silence the channel this device should not play.
        var i = if (mode == ChannelMode.LEFT) 2 else 0
        while (i + 1 < pcm.size) {
            pcm[i] = 0
            pcm[i + 1] = 0
            i += AudioFormatSpec.BYTES_PER_FRAME
        }
        return pcm
    }

    private fun writeAll(at: AudioTrack, data: ByteArray) {
        var off = 0
        while (off < data.size && running.get()) {
            val n = at.write(data, off, data.size - off, AudioTrack.WRITE_BLOCKING)
            if (n <= 0) break
            off += n
        }
    }

    private fun sleepUs(us: Long) {
        try {
            Thread.sleep(us / 1000, ((us % 1000) * 1000).toInt())
        } catch (_: InterruptedException) {
        }
    }
}
