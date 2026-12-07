package ru.stereosplit

import android.app.*
import android.content.Intent
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.*
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.CRC32

class AudioBridgeService : Service() {
    companion object {
        const val START_TX = "ru.stereosplit.START_TX"
        const val START_RX = "ru.stereosplit.START_RX"
        const val EXTRA_RESULT = "resultCode"
        const val EXTRA_DATA = "projectionData"
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        private const val CHANNEL = "stereosplit_audio"
        private const val SAMPLE_RATE = 48000
        private const val HEADER = 24
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running = AtomicBoolean(false)
    private var projection: MediaProjection? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        val notification = Notification.Builder(this, CHANNEL).setContentTitle("StereoSplit")
            .setContentText("Аудиомост активен").setSmallIcon(android.R.drawable.ic_media_play).build()
        startForeground(7, notification)
        when (intent?.action) {
            START_TX -> {
                val data = getProjectionData(intent)
                if (data != null) {
                    val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    projection = mgr.getMediaProjection(intent.getIntExtra(EXTRA_RESULT, Activity.RESULT_CANCELED), data)
                    startTx(intent.getStringExtra(EXTRA_HOST) ?: "192.168.4.1", intent.getIntExtra(EXTRA_PORT, 45454))
                } else stopSelf()
            }
            START_RX -> startRx(intent.getStringExtra(EXTRA_HOST) ?: "192.168.4.1", intent.getIntExtra(EXTRA_PORT, 45454))
        }
        return START_NOT_STICKY
    }

    @Suppress("DEPRECATION")
    private fun getProjectionData(intent: Intent): Intent? {
        return if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else intent.getParcelableExtra(EXTRA_DATA)
    }

    private fun startTx(host: String, port: Int) {
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            try {
                val p = projection ?: return@launch
                val config = AudioPlaybackCaptureConfiguration.Builder(p)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME).build()
                val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(8192)
                val record = AudioRecord.Builder().setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(min * 2).setAudioPlaybackCaptureConfig(config).build()
                val socket = DatagramSocket()
                val address = InetAddress.getByName(host)
                val bytes = ByteArray(4096)
                var seq = 0L
                record.startRecording()
                while (running.get()) {
                    val n = record.read(bytes, 0, bytes.size)
                    if (n > 0) {
                        val payload = bytes.copyOf(n)
                        val crc = CRC32().apply { update(payload) }.value.toInt()
                        val packet = ByteBuffer.allocate(HEADER + n).order(ByteOrder.BIG_ENDIAN)
                            .putInt(0x5353504C).putLong(seq++).putLong(System.nanoTime()).putInt(crc).put(payload).array()
                        socket.send(DatagramPacket(packet, packet.size, address, port))
                    }
                }
                record.stop(); record.release(); socket.close()
            } catch (_: Exception) { stopSelf() }
        }
    }

    private fun startRx(host: String, port: Int) {
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            var socket: DatagramSocket? = null
            var track: AudioTrack? = null
            try {
                socket = DatagramSocket(port)
                val min = AudioTrack.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(8192)
                track = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(min * 2).setTransferMode(AudioTrack.MODE_STREAM).build()
                track.play()
                val buffer = ByteArray(65507)
                while (running.get()) {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    if (packet.length <= HEADER) continue
                    val bb = ByteBuffer.wrap(packet.data, packet.offset, packet.length).order(ByteOrder.BIG_ENDIAN)
                    if (bb.int != 0x5353504C) continue
                    bb.long; bb.long
                    val crc = bb.int
                    val pcm = ByteArray(packet.length - HEADER)
                    bb.get(pcm)
                    if (CRC32().apply { update(pcm) }.value.toInt() == crc) track.write(pcm, 0, pcm.size)
                }
            } catch (_: Exception) { if (running.get()) stopSelf() }
            finally { track?.pause(); track?.flush(); track?.release(); socket?.close() }
        }
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "StereoSplit", NotificationManager.IMPORTANCE_LOW))
        }
    }
    override fun onDestroy() {
        running.set(false)
        scope.cancel()
        projection?.stop()
        super.onDestroy()
    }
}
