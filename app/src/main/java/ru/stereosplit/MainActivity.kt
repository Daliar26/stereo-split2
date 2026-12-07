package ru.stereosplit

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import ru.stereosplit.core.AudioFormatSpec
import ru.stereosplit.core.ChannelMode
import ru.stereosplit.net.Discovery
import ru.stereosplit.net.localIpv4
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("stereosplit", Context.MODE_PRIVATE) }
    private val discovery by lazy { Discovery(this) }

    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) requestProjection()
        else StereoState.update { it.copy(error = "Нужно разрешение на запись аудио") }
    }

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            ContextCompat.startForegroundService(this, Intent(this, AudioBridgeService::class.java).apply {
                action = AudioBridgeService.ACTION_START_TX
                putExtra(AudioBridgeService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(AudioBridgeService.EXTRA_PROJECTION_DATA, data)
            })
        } else {
            StereoState.update { it.copy(error = "Захват звука не разрешён") }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                StereoScreen(
                    initialHost = prefs.getString("host", "") ?: "",
                    onHostChanged = { prefs.edit().putString("host", it).apply() },
                    onStartTx = { startTx() },
                    onStartRx = { host, channel, calMs -> startRx(host, channel, calMs) },
                    onUpdateRx = { channel, calMs -> updateRx(channel, calMs) },
                    onStop = { stopBridge() },
                    onDiscover = { found ->
                        discovery.discover { ip ->
                            discovery.stopDiscovery()
                            found(ip)
                        }
                    },
                )
            }
        }
    }

    private fun startTx() {
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) requestProjection() else audioPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun requestProjection() {
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mgr.createScreenCaptureIntent())
    }

    private fun startRx(host: String, channel: ChannelMode, calibrationMs: Int) {
        ContextCompat.startForegroundService(this, Intent(this, AudioBridgeService::class.java).apply {
            action = AudioBridgeService.ACTION_START_RX
            putExtra(AudioBridgeService.EXTRA_HOST, host)
            putExtra(AudioBridgeService.EXTRA_CHANNEL, channel.name)
            putExtra(AudioBridgeService.EXTRA_CALIBRATION_MS, calibrationMs)
        })
    }

    private fun updateRx(channel: ChannelMode, calibrationMs: Int) {
        startService(Intent(this, AudioBridgeService::class.java).apply {
            action = AudioBridgeService.ACTION_UPDATE_RX
            putExtra(AudioBridgeService.EXTRA_CHANNEL, channel.name)
            putExtra(AudioBridgeService.EXTRA_CALIBRATION_MS, calibrationMs)
        })
    }

    private fun stopBridge() {
        startService(Intent(this, AudioBridgeService::class.java).apply {
            action = AudioBridgeService.ACTION_STOP
        })
    }
}

@Composable
private fun StereoScreen(
    initialHost: String,
    onHostChanged: (String) -> Unit,
    onStartTx: () -> Unit,
    onStartRx: (String, ChannelMode, Int) -> Unit,
    onUpdateRx: (ChannelMode, Int) -> Unit,
    onStop: () -> Unit,
    onDiscover: ((String) -> Unit) -> Unit,
) {
    val ui by StereoState.state.collectAsState()
    var role by remember { mutableStateOf(Role.TX) }
    var host by remember { mutableStateOf(initialHost) }
    var channel by remember { mutableStateOf(ChannelMode.STEREO) }
    var calMs by remember { mutableStateOf(0f) }
    val myIp = remember { localIpv4() }
    val running = ui.running
    val shownRole = if (running) ui.role else role

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("StereoSplit", style = MaterialTheme.typography.headlineMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = role == Role.TX, enabled = !running,
                onClick = { role = Role.TX }, label = { Text("Передатчик") },
            )
            FilterChip(
                selected = role == Role.RX, enabled = !running,
                onClick = { role = Role.RX }, label = { Text("Приёмник") },
            )
        }

        if (shownRole == Role.TX) {
            Text("Адрес этого телефона: ${myIp ?: "нет Wi-Fi"}:${AudioFormatSpec.DEFAULT_PORT}")
            Text("Приёмник может найти этот телефон сам в той же Wi-Fi сети или по адресу выше.")
        } else {
            OutlinedTextField(
                value = host,
                onValueChange = {
                    host = it.trim()
                    onHostChanged(host)
                },
                label = { Text("IP передатчика") },
                singleLine = true,
                enabled = !running,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                onClick = { onDiscover { found -> host = found; onHostChanged(found) } },
                enabled = !running,
            ) { Text("Найти передатчик в сети") }

            Text("Канал на этом телефоне")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    ChannelMode.STEREO to "Стерео",
                    ChannelMode.LEFT to "Левый",
                    ChannelMode.RIGHT to "Правый",
                ).forEach { (mode, label) ->
                    FilterChip(
                        selected = channel == mode,
                        onClick = {
                            channel = mode
                            if (running) onUpdateRx(mode, calMs.roundToInt())
                        },
                        label = { Text(label) },
                    )
                }
            }

            Text("Подстройка задержки: ${calMs.roundToInt()} мс")
            Slider(
                value = calMs,
                onValueChange = { calMs = it },
                valueRange = -150f..300f,
                onValueChangeFinished = { if (running) onUpdateRx(channel, calMs.roundToInt()) },
            )
        }

        Button(
            onClick = {
                when {
                    running -> onStop()
                    role == Role.TX -> onStartTx()
                    else -> onStartRx(host, channel, calMs.roundToInt())
                }
            },
            enabled = running || role == Role.TX || host.isNotBlank(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (running) "Остановить" else "Запустить") }

        val error = ui.error ?: ui.rx?.error
        if (error != null) Text(error, color = MaterialTheme.colorScheme.error)

        Text("Статус", style = MaterialTheme.typography.titleMedium)
        Text(statusText(ui))
        ui.tx?.let { Text("Отправлено пакетов: ${it.packetsSent}") }
        ui.rx?.let { rx ->
            Text("Получено пакетов: ${rx.packetsReceived}, в буфере: ${rx.queued}")
            Text("Смещение часов: ${rx.offsetUs?.let { fmtMs(it) } ?: "—"}, задержка сети: ${rx.rttUs?.let { fmtMs(it) } ?: "—"}")
            Text("Джиттер: ${fmtMs(rx.jitterUs)}, поздних пакетов: ${rx.lateDrops}, заполнено пауз: ${rx.gapsFilled}")
        }
    }
}

private fun statusText(ui: UiState): String = when {
    !ui.running -> "Остановлено"
    ui.role == Role.TX -> if (ui.tx?.peerConnected == true) "Передача: приёмник подключён" else "Передача: ждём приёмник"
    (ui.rx?.syncSamples ?: 0) > 0 -> "Приём: часы синхронизированы"
    else -> "Приём: синхронизация часов…"
}

private fun fmtMs(us: Long): String = String.format(Locale.US, "%.1f мс", us / 1000.0)
