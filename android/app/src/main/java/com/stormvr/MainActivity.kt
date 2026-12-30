package com.stormvr

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

private val Midnight = Color(0xFF080B16)
private val SurfaceDark = Color(0xFF151D30)
private val Violet = Color(0xFF8B7CFF)

class MainActivity : ComponentActivity(), SensorEventListener {
    private lateinit var sensors: SensorManager
    private var hasGyro by mutableStateOf(false)
    private var mode by mutableStateOf("gyro")
    private var yaw by mutableFloatStateOf(0f)
    private var pitch by mutableFloatStateOf(0f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sensors = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        hasGyro = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
        mode = if (hasGyro) "gyro" else "fake"
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Violet, background = Midnight, surface = SurfaceDark)) {
                HomeScreen(hasGyro, mode, yaw, pitch, { mode = it }) { dx, dy ->
                    if (mode == "fake") {
                        yaw = (yaw + dx * 0.25f).coerceIn(-180f, 180f)
                        pitch = (pitch + dy * 0.25f).coerceIn(-85f, 85f)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::sensors.isInitialized && mode == "gyro") {
            sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
                sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            }
        }
    }
    override fun onPause() {
        if (::sensors.isInitialized) sensors.unregisterListener(this)
        super.onPause()
    }
    override fun onSensorChanged(event: SensorEvent) {
        if (mode != "gyro" || event.sensor.type != Sensor.TYPE_GYROSCOPE) return
        yaw = (yaw + event.values[1] * 1.5f).coerceIn(-180f, 180f)
        pitch = (pitch - event.values[0] * 1.5f).coerceIn(-85f, 85f)
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}

@Composable
private fun HomeScreen(
    hasGyro: Boolean, mode: String, yaw: Float, pitch: Float,
    onModeChange: (String) -> Unit, onDrag: (Float, Float) -> Unit
) {
    var connection by remember { mutableStateOf("PC não conectado") }
    Column(Modifier.fillMaxSize().background(Midnight).padding(22.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("STORMVR", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black)
        Text("YOUR VR SPACE", color = Violet, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Conexão com o PC", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(connection, color = Color.LightGray)
                Button(onClick = { connection = "Pareamento estará disponível no próximo marco." }) { Text("Conectar ao PC") }
                Text("Wi-Fi primeiro • USB planejado", color = Color.Gray, fontSize = 12.sp)
            }
        }
        Card(
            Modifier.fillMaxWidth().weight(1f).pointerInput(mode) {
                detectDragGestures { change, drag -> change.consume(); onDrag(drag.x, drag.y) }
            },
            colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(20.dp)
        ) {
            Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Rastreamento de cabeça", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(if (hasGyro) "Giroscópio físico detectado" else "Giroscópio físico não encontrado", color = Color.LightGray)
                }
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("YAW ${yaw.roundToInt()}°    PITCH ${pitch.roundToInt()}°", color = Violet, fontWeight = FontWeight.Bold)
                    Text(if (mode == "gyro") "Mova o celular para olhar ao redor" else "Arraste aqui para simular o movimento", color = Color.Gray, fontSize = 12.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = mode == "gyro", onClick = { if (hasGyro) onModeChange("gyro") }, enabled = hasGyro, label = { Text("Real") })
                    FilterChip(selected = mode == "fake", onClick = { onModeChange("fake") }, label = { Text("Fake Gyroscope") })
                }
            }
        }
        Text("StormVR • protótipo inicial", color = Color.Gray, fontSize = 11.sp)
    }
}
