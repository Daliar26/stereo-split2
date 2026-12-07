package ru.stereosplit

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import ru.stereosplit.audio.Receiver
import ru.stereosplit.audio.Transmitter
import ru.stereosplit.core.AudioFormatSpec
import ru.stereosplit.core.ChannelMode
import ru.stereosplit.net.Discovery
import ru.stereosplit.net.localIpv4

class AudioBridgeService : Service() {
    companion object {
        const val ACTION_START_TX = "ru.stereosplit.START_TX"
        const val ACTION_START_RX = "ru.stereosplit.START_RX"
        const val ACTION_UPDATE_RX = "ru.stereosplit.UPDATE_RX"
        const val ACTION_STOP = "ru.stereosplit.STOP"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_PROJECTION_DATA = "projectionData"
        const val EXTRA_HOST = "host"
        const val EXTRA_CHANNEL = "channel"
        const val EXTRA_CALIBRATION_MS = "calibrationMs"

        /** Playout delay stamped on each TX block. Must exceed Wi-Fi delivery plus calibration headroom. */
        const val TX_PLAYOUT_DELAY_US = 250_000L

        private const val CHANNEL_ID = "stereosplit_audio"
        private const val NOTIFICATION_ID = 7
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var projection: MediaProjection? = null
    private var transmitter: Transmitter? = null
    private var receiver: Receiver? = null
    private var discovery: Discovery? = null
    private var statsJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_TX -> startTx(intent)
            ACTION_START_RX -> startRx(intent)
            ACTION_UPDATE_RX -> updateRx(intent)
            ACTION_STOP -> stopAll()
        }
        return START_NOT_STICKY
    }

    private fun startTx(intent: Intent) {
        if (transmitter != null || receiver != null) return
        // Must call startForeground before getMediaProjection on Android 14+.
        goForeground("Передача звука", ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val data = projectionData(intent)
        if (data == null || resultCode != Activity.RESULT_OK) {
            fail("Захват звука не получен")
            return
        }
        val proj = try {
            (getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager)
                .getMediaProjection(resultCode, data)
        } catch (e: Exception) {
            fail("MediaProjection: ${e.message}")
            return
        }
        projection = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopAll()
            }
        }, null)

        val tx = Transmitter(proj, TX_PLAYOUT_DELAY_US)
        try {
            tx.start()
        } catch (e: Exception) {
            fail("Не удалось начать захват: ${e.message}")
            return
        }
        transmitter = tx
        discovery = Discovery(this).also { it.register(AudioFormatSpec.DEFAULT_PORT) }
        StereoState.update { UiState(running = true, role = Role.TX, localIp = localIpv4()) }
        startStats()
    }

    private fun startRx(intent: Intent) {
        if (transmitter != null || receiver != null) return
        goForeground("Приём звука", ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        val host = intent.getStringExtra(EXTRA_HOST).orEmpty().trim()
        if (host.isEmpty()) {
            fail("Укажите IP передатчика")
            return
        }
        val rx = Receiver(host, channelFrom(intent), calibrationFrom(intent))
        try {
            rx.start()
        } catch (e: Exception) {
            fail("Не удалось открыть аудио или порт: ${e.message}")
            return
        }
        receiver = rx
        StereoState.update { UiState(running = true, role = Role.RX) }
        startStats()
    }

    private fun updateRx(intent: Intent) {
        val rx = receiver ?: return
        rx.channelMode = channelFrom(intent)
        rx.calibrationUs = calibrationFrom(intent)
    }

    private fun channelFrom(intent: Intent): ChannelMode =
        runCatching { ChannelMode.valueOf(intent.getStringExtra(EXTRA_CHANNEL) ?: "") }
            .getOrDefault(ChannelMode.STEREO)

    private fun calibrationFrom(intent: Intent): Long =
        intent.getIntExtra(EXTRA_CALIBRATION_MS, 0) * 1_000L

    private fun goForeground(text: String, type: Int) {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "StereoSplit", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("StereoSplit")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification, type)
    }

    private fun startStats() {
        statsJob?.cancel()
        statsJob = scope.launch {
            while (isActive) {
                val tx = transmitter?.stats()
                val rx = receiver?.stats()
                StereoState.update { it.copy(tx = tx, rx = rx) }
                delay(500)
            }
        }
    }

    private fun fail(message: String) {
        StereoState.update { it.copy(error = message) }
        stopAll()
    }

    private fun stopAll() {
        statsJob?.cancel()
        statsJob = null
        val tx = transmitter
        val rx = receiver
        val proj = projection
        transmitter = null
        receiver = null
        projection = null
        discovery?.unregister()
        discovery = null
        // Blocking teardown runs off the main thread.
        Thread {
            tx?.stop()
            rx?.stop()
            proj?.stop()
        }.start()
        StereoState.update { it.copy(running = false, role = Role.NONE, tx = null, rx = null) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    @Suppress("DEPRECATION")
    private fun projectionData(intent: Intent): Intent? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        else intent.getParcelableExtra(EXTRA_PROJECTION_DATA)

    override fun onDestroy() {
        scope.cancel()
        discovery?.unregister()
        super.onDestroy()
    }
}
