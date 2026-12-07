package ru.stereosplit

import android.app.Activity
import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private var txHost: String = "192.168.4.1"
    private var txPort: Int = 45454
    private val audioPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) requestProjection()
    }
    private fun requestProjection() {
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection.launch(mgr.createScreenCaptureIntent())
    }
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val i = Intent(this, AudioBridgeService::class.java).apply {
                action = AudioBridgeService.START_TX
                putExtra(AudioBridgeService.EXTRA_RESULT, result.resultCode)
                putExtra(AudioBridgeService.EXTRA_DATA, result.data)
                putExtra(AudioBridgeService.EXTRA_HOST, txHost)
                putExtra(AudioBridgeService.EXTRA_PORT, txPort)
            }
            ContextCompat.startForegroundService(this, i)
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                var ip by remember { mutableStateOf("192.168.4.1") }
                var port by remember { mutableStateOf("45454") }
                var status by remember { mutableStateOf("Ожидание") }
                var role by remember { mutableStateOf("TX") }
                Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Text("StereoSplit", style = MaterialTheme.typography.headlineLarge)
                    Text("Передача системного звука между устройствами")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = role == "TX", onClick = { role = "TX" }, label = { Text("Передатчик") })
                        FilterChip(selected = role == "RX", onClick = { role = "RX" }, label = { Text("Приёмник") })
                    }
                    OutlinedTextField(value = ip, onValueChange = { ip = it }, label = { Text("IP приёмника (на TX) / передатчика (на RX)") }, singleLine = true)
                    OutlinedTextField(value = port, onValueChange = { port = it.filter(Char::isDigit).take(5) }, label = { Text("UDP-порт") }, singleLine = true)
                    Button(onClick = {
                        status = "Запуск…"
                        if (role == "TX") {
                            txHost = ip
                            txPort = port.toIntOrNull() ?: 45454
                            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                requestProjection()
                            } else {
                                audioPermission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        } else {
                            val i = Intent(this@MainActivity, AudioBridgeService::class.java).apply {
                                action = AudioBridgeService.START_RX
                                putExtra(AudioBridgeService.EXTRA_HOST, ip)
                                putExtra(AudioBridgeService.EXTRA_PORT, port.toIntOrNull() ?: 45454)
                            }
                            ContextCompat.startForegroundService(this@MainActivity, i)
                            status = "Приём запущен"
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text(if (role == "TX") "Разрешить захват и передавать" else "Начать приём") }
                    OutlinedButton(onClick = {
                        stopService(Intent(this@MainActivity, AudioBridgeService::class.java))
                        status = "Остановлено"
                    }, modifier = Modifier.fillMaxWidth()) { Text("Стоп") }
                    Text("Статус: $status")
                    Text("TX: введите IP устройства-приёмника в настройках перед запуском. RX: укажите IP TX.")
                    Text("Для захвата Android обязательно покажет системный запрос разрешения.")
                }
            }
        }
    }
}
