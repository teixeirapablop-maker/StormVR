package com.stormvr

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.Surface
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import okhttp3.*
import okio.ByteString
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import kotlin.concurrent.thread
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private val Midnight = Color(0xFF080B16)
private val SurfaceDark = Color(0xFF151D30)
private val Violet = Color(0xFF8B7CFF)

private fun createOpticalCalibrationBitmap(): Bitmap {
    val side = 512
    val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bitmap)
    canvas.drawColor(android.graphics.Color.rgb(8, 10, 18))
    val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.rgb(75, 90, 120)
        strokeWidth = 1.5f
        style = Paint.Style.STROKE
    }
    val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    for (i in 1 until 10) {
        val p = side * i / 10f
        canvas.drawLine(p, 0f, p, side.toFloat(), gridPaint)
        canvas.drawLine(0f, p, side.toFloat(), p, gridPaint)
    }
    canvas.drawCircle(side / 2f, side / 2f, side * 0.28f, markPaint)
    canvas.drawCircle(side / 2f, side / 2f, side * 0.44f, gridPaint)
    canvas.drawLine(side / 2f, 0f, side / 2f, side.toFloat(), markPaint)
    canvas.drawLine(0f, side / 2f, side.toFloat(), side / 2f, markPaint)
    return bitmap
}

/** Cached barrel pre-warp. The expensive inverse lens map is rebuilt only when
 * the bitmap, viewport size, or optical calibration changes—not on every frame.
 */
@Composable
private fun LensCorrectedEye(
    bitmap: Bitmap, strength: Float, k1: Float, k2: Float, p1: Float, p2: Float,
    centerX: Float, centerY: Float, frameToken: Int = 0, modifier: Modifier = Modifier
) {
    val amount = strength.coerceIn(0f, 0.35f)
    val radial1 = k1.coerceIn(-0.35f, 0.35f)
    val radial2 = k2.coerceIn(-0.20f, 0.20f)
    val tangent1 = p1.coerceIn(-0.08f, 0.08f)
    val tangent2 = p2.coerceIn(-0.08f, 0.08f)
    val cx = (0.5f + centerX.coerceIn(-0.12f, 0.12f)) * 2f
    val cy = (0.5f + centerY.coerceIn(-0.12f, 0.12f)) * 2f
    val latestBitmap = rememberUpdatedState(bitmap)
    val latestFrameToken = rememberUpdatedState(frameToken)
    val cachedModifier = remember(amount, radial1, radial2, tangent1, tangent2, cx, cy, modifier) {
        modifier.drawWithCache {
        val mesh = 40
        val vertices = FloatArray((mesh + 1) * (mesh + 1) * 2)
        var index = 0
        for (row in 0..mesh) {
            val ny = row.toFloat() / mesh
            for (column in 0..mesh) {
                val nx = column.toFloat() / mesh
                val sourceX = nx * 2f - cx
                val sourceY = ny * 2f - cy
                var outputX = sourceX
                var outputY = sourceY
                repeat(5) {
                    val r2 = outputX * outputX + outputY * outputY
                    val radial = 1f + (amount + radial1) * r2 + radial2 * r2 * r2
                    val tx = 2f * tangent1 * outputX * outputY + tangent2 * (r2 + 2f * outputX * outputX)
                    val ty = tangent1 * (r2 + 2f * outputY * outputY) + 2f * tangent2 * outputX * outputY
                    outputX += sourceX - (outputX * radial + tx)
                    outputY += sourceY - (outputY * radial + ty)
                }
                vertices[index++] = size.width * (0.5f + outputX * 0.5f)
                vertices[index++] = size.height * (0.5f + outputY * 0.5f)
            }
        }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        onDrawBehind {
            latestFrameToken.value // Invalidate drawing when a reused eye buffer receives a new frame.
            drawContext.canvas.nativeCanvas.apply {
                save()
                clipRect(0f, 0f, size.width, size.height)
                drawBitmapMesh(latestBitmap.value, mesh, mesh, vertices, 0, null, 0, paint)
                restore()
            }
        }
        }
    }
    androidx.compose.foundation.layout.Box(cachedModifier)
}

class MainActivity : ComponentActivity(), SensorEventListener {
    private lateinit var sensors: SensorManager
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
        .writeTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .pingInterval(15, java.util.concurrent.TimeUnit.SECONDS)
        .build()
    private var socket: WebSocket? = null
    private var paired = false
    private var reconnectEnabled = false
    private var reconnectScheduled = false
    private var reconnectAttempt = 0
    private var reconnectIp = ""
    private var reconnectCode = ""
    private var lastPongAtMs = 0L
    private var smoothedRttMs = 0f
    private var rttJitterMs = 0f
    private var hasRttSample = false
    private val reconnectHandler = Handler(Looper.getMainLooper())
    private val heartbeatHandler = Handler(Looper.getMainLooper())
    private val connectionAttemptHandler = Handler(Looper.getMainLooper())
    private val streamWatchdogHandler = Handler(Looper.getMainLooper())
    private val streamWatchdogRunnable = object : Runnable {
        override fun run() {
            val active = socket
            if (!reconnectEnabled || !paired || active == null) return
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastFrameAtMs > 0L && now - lastFrameAtMs > 12000L) {
                connection = "Fluxo de vídeo travado • reconectando"
                active.cancel()
                return
            }
            streamWatchdogHandler.postDelayed(this, 3000L)
        }
    }
    private val connectionAttemptTimeout = Runnable {
        val pending = socket
        if (reconnectEnabled && !paired && pending != null) {
            connection = "Tempo de conexão esgotado • tentando novamente"
            pending.cancel()
        }
    }
    private val reconnectRunnable = Runnable {
        reconnectScheduled = false
        if (reconnectEnabled && socket == null) openHostSocket()
    }
    private val heartbeatRunnable = object : Runnable {
        override fun run() {
            val active = socket
            if (!reconnectEnabled || !paired || active == null) return
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastPongAtMs > 0L && now - lastPongAtMs > 8500L) {
                active.close(4000, "Heartbeat timeout")
                return
            }
            val sent = active.send(JSONObject().put("version", 1).put("type", "connection_ping")
                .put("timestampMs", now).toString())
            if (!sent) {
                active.cancel()
                return
            }
            heartbeatHandler.postDelayed(this, 2500L)
        }
    }
    private var streamFrame by mutableStateOf<Bitmap?>(null)
    private var streamLeftEye by mutableStateOf<Bitmap?>(null)
    private var streamRightEye by mutableStateOf<Bitmap?>(null)
    private var streamLayout by mutableStateOf("mono")
    private var receivedFrames by mutableIntStateOf(0)
    private var streamCodec by mutableStateOf("JPEG")
    private var streamFps by mutableFloatStateOf(0f)
    private var lastFrameAtMs = 0L
    private var lastFeedbackAtMs = 0L
    private var videoBytesSinceFeedback = 0L
    private val pcmAudioPlayer = PcmAudioPlayer()
    private val clockSynchronizer = ClockSynchronizer()
    private val clockSyncHandler = Handler(Looper.getMainLooper())
    private var clockSyncSocket: WebSocket? = null
    private val clockSyncRunnable = object : Runnable {
        override fun run() {
            val activeSocket = clockSyncSocket
            if (paired && activeSocket != null) {
                activeSocket.send(clockSynchronizer.createRequest().toString())
                clockSyncHandler.postDelayed(this, 5000L)
            }
        }
    }
    private var audioVolume by mutableFloatStateOf(0.8f)
    private var audioMuted by mutableStateOf(false)
    private var audioSpatialEnabled by mutableStateOf(false)
    private var h264Decoder: H264SurfaceDecoder? = null
    private var h264Surface: Surface? = null
    private var streamWidth = 640
    private var streamHeight = 360
    // JPEG is opaque; RGB_565 halves decoded pixel storage versus ARGB_8888.
    private val jpegDecodeOptions = BitmapFactory.Options().apply {
        inPreferredConfig = Bitmap.Config.RGB_565
        inDither = true
        inScaled = false
    }
    private val pendingH264 = ArrayDeque<Pair<ByteArray, Long>>()
    private val videoHandler = Handler(Looper.getMainLooper())
    private data class PendingJpegFrame(val bitmap: Bitmap, val layout: String, val measuredFps: Float)
    private data class PendingJpegPacket(val bytes: ByteArray, val offset: Int, val timestampMs: Long, val layout: String, val measuredFps: Float, val webSocket: WebSocket)
    private var pendingJpegFrame: PendingJpegFrame? = null
    private val latestJpegPacket = AtomicReference<PendingJpegPacket?>(null)
    private val jpegWorkerRunning = AtomicBoolean(false)
    private var reusableLeftEye: Bitmap? = null
    private var reusableRightEye: Bitmap? = null
    private var reusableLeftCanvas: android.graphics.Canvas? = null
    private var reusableRightCanvas: android.graphics.Canvas? = null
    private val eyeCropPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private var pendingJpegRunnable: Runnable? = null
    private var hasGyro by mutableStateOf(false)
    private var mode by mutableStateOf("gyro")
    private var yaw by mutableFloatStateOf(0f)
    private var pitch by mutableFloatStateOf(0f)
    private var rawYaw = 0f
    private var rawPitch = 0f
    private var yawOffset = 0f
    private var pitchOffset = 0f
    private var connection by mutableStateOf("PC não conectado")
    private var discoveredIp by mutableStateOf("")
    private var discoveryStatus by mutableStateOf("")
    @Volatile private var discoveryThread: Thread? = null
    private var immersiveActive by mutableStateOf(false)
    private var lastSensorTimestamp = 0L
    private var hasRotationVector = false
    private var previousRequestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private var panoramaView: PanoramaView? = null
    private lateinit var cameraPermissionLauncher: ActivityResultLauncher<String>
    private var handCameraController: HandTrackingCameraController? = null
    private var handPreviewView: PreviewView? = null
    private val handTrackingEngine = HandTrackingEngine()
    private var handTrackingStatus by mutableStateOf("Câmera ainda não iniciada")
    private var handTrackingLatencyMs by mutableIntStateOf(0)
    private var handTrackingFps by mutableIntStateOf(0)
    private var handCursorX by mutableFloatStateOf(-1f)
    private var handCursorY by mutableFloatStateOf(-1f)
    private var handCameraAspectRatio by mutableFloatStateOf(4f / 3f)
    private var handHorizontalRange by mutableFloatStateOf(58f)
    private var handVerticalRange by mutableFloatStateOf(42f)
    private var handInvertHorizontal by mutableStateOf(false)
    private var handInvertVertical by mutableStateOf(false)
    private var handResponseProfile by mutableIntStateOf(1)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) { mode = "hand"; refreshSensor() }
            else { handTrackingStatus = "Permissão da câmera negada • use Toque"; mode = "fake" }
        }
        sensors = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        hasRotationVector = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null
        hasGyro = hasRotationVector || sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
        mode = if (hasGyro) "gyro" else "fake"
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Violet, background = Midnight, surface = SurfaceDark)) {
                HomeScreen(hasGyro, hasRotationVector, mode, yaw, pitch, connection, discoveredIp, discoveryStatus, streamFrame, streamLeftEye, streamRightEye, streamLayout, receivedFrames, streamCodec, streamWidth, streamHeight, streamFps, immersiveActive, handTrackingStatus, handTrackingLatencyMs, handTrackingFps, handCursorX, handCursorY, handCameraAspectRatio,
                    handHorizontalRange, handVerticalRange, handInvertHorizontal, handInvertVertical, handResponseProfile,
                    onHandResponseChange = { profile -> handResponseProfile = profile; handTrackingEngine.configureResponse(profile) },
                    onHandCalibrationChange = { horizontal, vertical, invertX, invertY ->
                        handHorizontalRange = horizontal
                        handVerticalRange = vertical
                        handInvertHorizontal = invertX
                        handInvertVertical = invertY
                        handTrackingEngine.configure(horizontal, vertical, invertX, invertY)
                    },
                    onHandSpatialCalibrationChange = { cx, cy, minX, maxX, minY, maxY ->
                        if (cx >= 0f) handTrackingEngine.configureSpatialBounds(cx, cy, minX, maxX, minY, maxY)
                        else handTrackingEngine.clearSpatialCalibration()
                    },
                    onRecenter = ::recenterTracking,
                    onPanoramaCreated = { panoramaView = it },
                    onVideoSurfaceCreated = ::onVideoSurfaceCreated,
                    onVideoSurfaceDestroyed = ::onVideoSurfaceDestroyed,
                    onConnect = ::connectToHost,
                    onDiscover = ::discoverHost,
                    onUseDiscovered = { discoveredIp.takeIf { it.isNotBlank() } },
                    onDisconnect = ::disconnectHost,
                    onImmersiveChange = ::setImmersiveMode,
                    onModeChange = { selected ->
                        if (selected == "hand" && checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            cameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
                        } else { mode = selected; refreshSensor() }
                    },
                    onHandPreviewCreated = { preview, owner ->
                        handPreviewView = preview
                        if (checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            if (handCameraController == null) {
                                handCameraController = HandTrackingCameraController(
                                    this,
                                    { status -> runOnUiThread { handTrackingStatus = status } },
                                    { x, y, confidence, timestamp ->
                                    val orientation = handTrackingEngine.update(x, y, confidence, timestamp)
                                    if (orientation != null) runOnUiThread {
                                        handCursorX = x
                                        handCursorY = y
                                        if (mode == "hand") {
                                            yaw = wrapDegrees(orientation.yaw)
                                            pitch = orientation.pitch.coerceIn(-85f, 85f)
                                            pcmAudioPlayer.setHeadYaw(yaw)
                                            sendTracking()
                                        }
                                    }
                                    },
                                    {
                                        handTrackingEngine.onTrackingLost()
                                        runOnUiThread { handCursorX = -1f; handCursorY = -1f }
                                    },
                                    { width, height -> runOnUiThread {
                                        handCameraAspectRatio = (width.toFloat() / height.toFloat()).coerceIn(0.5f, 2f)
                                    } },
                                    { ageMs, fps -> runOnUiThread { handTrackingLatencyMs = ageMs.toInt(); handTrackingFps = fps } },
                                    { gesture -> if (gesture == "pinch") runOnUiThread { if (mode == "hand") recenterTracking() } }
                                )
                            }
                            handCameraController?.bind(preview, owner)
                        }
                    },
                    audioVolume = audioVolume,
                    audioMuted = audioMuted,
                    audioSpatialEnabled = audioSpatialEnabled,
                    onAudioSpatialChange = { audioSpatialEnabled = it; pcmAudioPlayer.setSpatialAudioEnabled(it) },
                    onAudioVolumeChange = { audioVolume = it; pcmAudioPlayer.setVolume(it) },
                    onAudioMuteChange = { audioMuted = it; pcmAudioPlayer.setMuted(it) },
                    onDrag = { dx, dy ->
                        if (mode == "fake") {
                            yaw = wrapDegrees(yaw + dx * 0.25f)
                            pitch = (pitch + dy * 0.25f).coerceIn(-85f, 85f)
                            pcmAudioPlayer.setHeadYaw(yaw)
                            sendTracking()
                        }
                    })
            }
        }
    }

    private fun setImmersiveMode(enabled: Boolean) {
        if (enabled && !immersiveActive) {
            previousRequestedOrientation = requestedOrientation
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else if (!enabled && immersiveActive) {
            requestedOrientation = previousRequestedOrientation
        }
        immersiveActive = enabled
        window.decorView.systemUiVisibility = if (enabled) {
            (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        } else {
            View.SYSTEM_UI_FLAG_VISIBLE
        }
    }

    private fun discoverHost() {
        discoveryThread?.interrupt()
        discoveredIp = ""
        discoveryStatus = "Procurando StormVR Desktop na rede..."
        discoveryThread = thread(name = "StormVR-Discovery", isDaemon = true) {
            val found = LinkedHashSet<String>()
            try {
                DatagramSocket().use { udp ->
                    udp.broadcast = true
                    udp.soTimeout = 350
                    val payload = "STORMVR_DISCOVER_V1".toByteArray(Charsets.UTF_8)
                    val targets = LinkedHashSet<InetAddress>()
                    targets.add(InetAddress.getByName("255.255.255.255"))
                    runCatching {
                        val interfaces = NetworkInterface.getNetworkInterfaces()
                        while (interfaces.hasMoreElements()) {
                            val network = interfaces.nextElement()
                            if (!network.isUp || network.isLoopback) continue
                            for (entry in network.interfaceAddresses) {
                                val broadcast = entry.broadcast
                                if (entry.address is Inet4Address && broadcast is Inet4Address)
                                    targets.add(broadcast)
                            }
                        }
                    }
                    for (target in targets) {
                        runCatching { udp.send(DatagramPacket(payload, payload.size, target, 8764)) }
                    }
                    val deadline = System.currentTimeMillis() + 3200L
                    while (!Thread.currentThread().isInterrupted && System.currentTimeMillis() < deadline) {
                        try {
                            val buffer = ByteArray(2048)
                            val packet = DatagramPacket(buffer, buffer.size)
                            udp.receive(packet)
                            val response = JSONObject(String(packet.data, 0, packet.length, Charsets.UTF_8))
                            if (response.optInt("version") == 1 && response.optString("type") == "discovery_response") {
                                val ip = response.optString("hostIp").trim()
                                if (ip.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}"))) found.add(ip)
                            }
                        } catch (_: java.net.SocketTimeoutException) { }
                        catch (_: Exception) { }
                    }
                }
            } catch (e: Exception) {
                if (!Thread.currentThread().isInterrupted) {
                    runOnUiThread { discoveryStatus = "Busca falhou • digite o IP manualmente" }
                }
            }
            if (!Thread.currentThread().isInterrupted) {
                runOnUiThread {
                    discoveredIp = found.firstOrNull().orEmpty()
                    discoveryStatus = when {
                        found.size > 1 -> "Vários PCs encontrados • usando " + found.first()
                        found.size == 1 -> "PC encontrado: " + found.first()
                        else -> "Nenhum PC encontrado • confira rede/firewall ou digite o IP"
                    }
                }
            }
        }
    }

    private fun connectToHost(ip: String, code: String) {
        disconnectHost()
        if (ip.isBlank() || code.length != 6) {
            connection = "Informe o IP e o código de 6 dígitos"
            return
        }
        reconnectIp = ip.trim()
        reconnectCode = code
        reconnectEnabled = true
        reconnectAttempt = 0
        openHostSocket()
    }

    private fun openHostSocket() {
        if (!reconnectEnabled || reconnectIp.isBlank() || reconnectCode.length != 6) return
        reconnectScheduled = false
        connection = if (reconnectAttempt == 0) "Conectando a $reconnectIp..." else "Reconectando ao PC (tentativa $reconnectAttempt)..."
        val request = Request.Builder().url("ws://$reconnectIp:8765/stormvr/").build()
        socket = http.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!reconnectEnabled) { webSocket.close(1000, "Cancelled"); return }
                webSocket.send(JSONObject().put("version", 1).put("type", "pair_request")
                    .put("code", reconnectCode)
                    .put("videoCodecs", org.json.JSONArray().put("h264").put("jpeg"))
                    .toString())
                runOnUiThread { if (socket === webSocket) connection = "Conectado • validando pareamento" }
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                val message = runCatching { JSONObject(text) }.getOrNull() ?: return
                val type = message.optString("type")
                runOnUiThread {
                    if (socket !== webSocket) return@runOnUiThread
                    when (type) {
                        "pair_approved" -> {
                            connectionAttemptHandler.removeCallbacks(connectionAttemptTimeout)
                            paired = true
                            reconnectAttempt = 0
                            lastFrameAtMs = android.os.SystemClock.elapsedRealtime()
                            lastFeedbackAtMs = 0L
                            videoBytesSinceFeedback = 0L
                            streamFps = 0f
                            lastPongAtMs = android.os.SystemClock.elapsedRealtime()
                            smoothedRttMs = 0f
                            rttJitterMs = 0f
                            hasRttSample = false
                            connection = "StormVR Desktop conectado"
                            startClockSynchronization(webSocket)
                            streamWatchdogHandler.removeCallbacks(streamWatchdogRunnable)
                            streamWatchdogHandler.postDelayed(streamWatchdogRunnable, 3000L)
                            heartbeatHandler.removeCallbacks(heartbeatRunnable)
                            heartbeatHandler.postDelayed(heartbeatRunnable, 2500L)
                        }
                        "clock_sync_response" -> {
                            val result = runCatching { clockSynchronizer.acceptResponse(message) }.getOrNull()
                            if (result != null) {
                                val (_, rtt) = result
                                connection = "StormVR Desktop conectado • relógios sincronizados ($rtt ms)"
                            }
                        }
                        "connection_pong" -> {
                            val receivedAt = android.os.SystemClock.elapsedRealtime()
                            lastPongAtMs = receivedAt
                            val echoed = message.optLong("timestampMs", -1L)
                            val sample = if (echoed >= 0L) (receivedAt - echoed).toFloat() else -1f
                            if (sample in 0f..5000f) {
                                if (!hasRttSample) {
                                    smoothedRttMs = sample
                                    rttJitterMs = 0f
                                    hasRttSample = true
                                } else {
                                    rttJitterMs = 0.8f * rttJitterMs + 0.2f * kotlin.math.abs(sample - smoothedRttMs)
                                    smoothedRttMs = 0.8f * smoothedRttMs + 0.2f * sample
                                }
                                connection = "StormVR • RTT ${smoothedRttMs.toInt()} ms • variação ${rttJitterMs.toInt()} ms"
                            }
                        }
                        "connection_ping" -> webSocket.send(JSONObject().put("version", 1).put("type", "connection_pong")
                            .put("timestampMs", message.optLong("timestampMs", 0L)).toString())
                        "pair_rejected" -> {
                            connectionAttemptHandler.removeCallbacks(connectionAttemptTimeout)
                            paired = false
                            reconnectEnabled = false
                            reconnectHandler.removeCallbacks(reconnectRunnable)
                            heartbeatHandler.removeCallbacks(heartbeatRunnable)
                            connection = "Código incorreto ou pareamento recusado"
                        }
                        "host_announcement" -> connection = "Host encontrado • enviando pareamento"
                        "stream_info" -> {
                            val previousWidth = streamWidth
                            val previousHeight = streamHeight
                            streamCodec = message.optString("codec", "jpeg").uppercase()
                            streamWidth = message.optInt("width", 640).coerceIn(160, 1920)
                            streamHeight = message.optInt("height", 360).coerceIn(90, 1080)
                            streamLayout = if (message.optString("layout", "mono") == "side_by_side") "side_by_side" else "mono"
                            if (streamCodec == "H264" && (previousWidth != streamWidth || previousHeight != streamHeight) && h264Surface != null) {
                                onVideoSurfaceCreated(h264Surface!!)
                            }
                            connection = "Conectado • vídeo $streamCodec"
                        }
                    }
                }
            }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (socket !== webSocket || bytes.size > 1500016) return
                val packet = bytes.toByteArray()
                if (packet.size >= 16 && packet[0] == 83.toByte() && packet[1] == 86.toByte() && packet[2] == 65.toByte() && packet[3] == 49.toByte()) {
                    pcmAudioPlayer.accept(packet)
                    return
                }
                val framed = packet.size >= 16 && packet[0] == 83.toByte() && packet[1] == 86.toByte() && packet[2] == 70.toByte() && packet[3] == 49.toByte()
                if (framed) videoBytesSinceFeedback += packet.size.toLong()
                val codec = if (framed) packet[4].toInt() and 0xff else 1
                val offset = if (framed) 16 else 0
                val senderTimestampMs = if (framed) java.nio.ByteBuffer.wrap(packet, 8, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).long else System.currentTimeMillis()
                if (codec == 2) {
                    val accessUnit = packet.copyOfRange(offset, packet.size)
                    handleH264AccessUnit(accessUnit, senderTimestampMs)
                    val now = android.os.SystemClock.elapsedRealtime()
                    val measuredFps = if (lastFrameAtMs > 0L && now > lastFrameAtMs) 1000f / (now - lastFrameAtMs).toFloat() else streamFps
                    runOnUiThread {
                        if (socket !== webSocket) return@runOnUiThread
                        receivedFrames += 1
                        if (measuredFps > 0f) streamFps = measuredFps
                        lastFrameAtMs = now
                        streamCodec = "H264"
                    }
                    sendStreamFeedback(webSocket, measuredFps)
                    return
                }
                if (codec != 1) return
                val now = android.os.SystemClock.elapsedRealtime()
                val measuredFps = if (lastFrameAtMs > 0L && now > lastFrameAtMs) 1000f / (now - lastFrameAtMs).toFloat() else streamFps
                latestJpegPacket.set(PendingJpegPacket(packet, offset, senderTimestampMs, streamLayout, measuredFps, webSocket))
                startJpegWorkerIfNeeded()
                sendStreamFeedback(webSocket, measuredFps)
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                runOnUiThread { handleSocketLost(webSocket, "Conexão perdida • ${t.message ?: "tentando novamente"}") }
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                runOnUiThread { handleSocketLost(webSocket, "Conexão encerrada • tentando novamente") }
            }
        })
        connectionAttemptHandler.removeCallbacks(connectionAttemptTimeout)
        connectionAttemptHandler.postDelayed(connectionAttemptTimeout, 12000L)
    }

    /** Reject malformed or unexpectedly huge JPEG payloads before allocating the pixel buffer. */
    private fun decodeJpegSafely(item: PendingJpegPacket): Bitmap? {
        val length = item.bytes.size - item.offset
        if (item.offset < 0 || length <= 0 || length > 16 * 1024 * 1024) return null
        return try {
            jpegDecodeOptions.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(item.bytes, item.offset, length, jpegDecodeOptions)
            val width = jpegDecodeOptions.outWidth
            val height = jpegDecodeOptions.outHeight
            if (width <= 0 || height <= 0 || width > 4096 || height > 4096 ||
                width.toLong() * height.toLong() > 12_000_000L) return null
            jpegDecodeOptions.inJustDecodeBounds = false
            BitmapFactory.decodeByteArray(item.bytes, item.offset, length, jpegDecodeOptions)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            jpegDecodeOptions.inJustDecodeBounds = false
        }
    }

    /** Decode only the newest queued JPEG frame; stale compressed frames are discarded. */
    private fun startJpegWorkerIfNeeded() {
        if (!jpegWorkerRunning.compareAndSet(false, true)) return
        thread(name = "StormVR-JPEG", isDaemon = true) {
            try {
                while (true) {
                    val item = latestJpegPacket.getAndSet(null) ?: break
                    if (socket !== item.webSocket) continue
                    val bitmap = decodeJpegSafely(item) ?: continue
                    if (latestJpegPacket.get() != null || socket !== item.webSocket) {
                        bitmap.recycle()
                        continue
                    }
                    runOnUiThread {
                        if (socket !== item.webSocket || latestJpegPacket.get() != null) {
                            bitmap.recycle()
                            return@runOnUiThread
                        }
                        pendingJpegFrame = PendingJpegFrame(bitmap, item.layout, item.measuredFps)
                        if (pendingJpegRunnable == null) {
                            val delayMs = ((MediaTimeline.toElapsedRealtimeNanos(item.timestampMs) - android.os.SystemClock.elapsedRealtimeNanos()) / 1000000L).coerceIn(0L, 200L)
                            val update = Runnable {
                                val frame = pendingJpegFrame
                                pendingJpegFrame = null
                                pendingJpegRunnable = null
                                if (frame != null && socket === item.webSocket) {
                                    val eyes = updateJpegEyeBuffers(frame.bitmap, frame.layout)
                                    streamFrame = frame.bitmap
                                    streamLeftEye = eyes.first
                                    streamRightEye = eyes.second
                                    receivedFrames += 1
                                    if (frame.measuredFps > 0f) streamFps = frame.measuredFps
                                    lastFrameAtMs = android.os.SystemClock.elapsedRealtime()
                                    streamCodec = "JPEG"
                                }
                            }
                            pendingJpegRunnable = update
                            videoHandler.postDelayed(update, delayMs)
                        }
                    }
                }
            } finally {
                jpegWorkerRunning.set(false)
                if (latestJpegPacket.get() != null) startJpegWorkerIfNeeded()
            }
        }
    }

    /** Reuses RGB_565 eye buffers; called on the UI thread to avoid drawing races. */
    private fun updateJpegEyeBuffers(source: Bitmap, layout: String): Pair<Bitmap?, Bitmap?> {
        if (layout != "side_by_side" || source.width < 2) return Pair(null, null)
        val leftWidth = source.width / 2
        val rightWidth = source.width - leftWidth
        if (reusableLeftEye?.let { it.width == leftWidth && it.height == source.height && !it.isRecycled } != true) {
            reusableLeftEye = Bitmap.createBitmap(leftWidth, source.height, Bitmap.Config.RGB_565)
            reusableLeftCanvas = android.graphics.Canvas(reusableLeftEye!!)
        }
        if (reusableRightEye?.let { it.width == rightWidth && it.height == source.height && !it.isRecycled } != true) {
            reusableRightEye = Bitmap.createBitmap(rightWidth, source.height, Bitmap.Config.RGB_565)
            reusableRightCanvas = android.graphics.Canvas(reusableRightEye!!)
        }
        val left = reusableLeftEye ?: return Pair(null, null)
        val right = reusableRightEye ?: return Pair(null, null)
        reusableLeftCanvas?.drawBitmap(source, android.graphics.Rect(0, 0, leftWidth, source.height),
            android.graphics.Rect(0, 0, leftWidth, source.height), eyeCropPaint)
        reusableRightCanvas?.drawBitmap(source, android.graphics.Rect(leftWidth, 0, source.width, source.height),
            android.graphics.Rect(0, 0, rightWidth, source.height), eyeCropPaint)
        return Pair(left, right)
    }

    private fun handleSocketLost(webSocket: WebSocket, message: String) {
        if (socket !== webSocket) return
        socket = null
        paired = false
        connectionAttemptHandler.removeCallbacks(connectionAttemptTimeout)
        streamWatchdogHandler.removeCallbacks(streamWatchdogRunnable)
        heartbeatHandler.removeCallbacks(heartbeatRunnable)
        clockSyncHandler.removeCallbacks(clockSyncRunnable)
        clockSyncSocket = null
        clockSynchronizer.clear()
        pcmAudioPlayer.stop()
        pendingJpegRunnable?.let { videoHandler.removeCallbacks(it) }
        pendingJpegRunnable = null
        pendingJpegFrame = null
        latestJpegPacket.set(null)
        onVideoSurfaceDestroyed()
        pendingH264.clear()
        streamFrame = null
        streamLeftEye = null
        streamRightEye = null
        streamLayout = "mono"
        receivedFrames = 0
        lastFrameAtMs = 0L
        lastFeedbackAtMs = 0L
        videoBytesSinceFeedback = 0L
        streamFps = 0f
        if (!reconnectEnabled) {
            connection = "PC não conectado"
            return
        }
        if (reconnectScheduled) return
        val exponent = reconnectAttempt.coerceAtMost(5)
        val delay = (1000L shl exponent).coerceAtMost(30000L) + kotlin.random.Random.nextLong(0L, 501L)
        reconnectAttempt += 1
        reconnectScheduled = true
        connection = "$message • nova tentativa em ${delay / 1000L} s"
        reconnectHandler.postDelayed(reconnectRunnable, delay)
    }

    private fun startClockSynchronization(webSocket: WebSocket) {
        clockSyncSocket = webSocket
        clockSyncHandler.removeCallbacks(clockSyncRunnable)
        clockSynchronizer.clear()
        clockSyncRunnable.run()
    }

    private fun sendStreamFeedback(webSocket: WebSocket, measuredFps: Float) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastFeedbackAtMs == 0L) {
            lastFeedbackAtMs = now
            videoBytesSinceFeedback = 0L
            return
        }
        if (now - lastFeedbackAtMs < 2000L) return
        val elapsedMs = (now - lastFeedbackAtMs).coerceAtLeast(1L)
        lastFeedbackAtMs = now
        val receivedMbps = (videoBytesSinceFeedback.toDouble() * 8.0 / elapsedMs.toDouble() / 1000.0).coerceIn(0.0, 1000.0)
        videoBytesSinceFeedback = 0L
        val safeFps = measuredFps.coerceIn(0f, 60f)
        val maxWidth = when {
            safeFps < 8f -> 480
            safeFps < 11f -> 720
            else -> 960
        }
        val feedback = JSONObject()
            .put("version", 1)
            .put("type", "stream_feedback")
            .put("clientFps", safeFps.toDouble())
            .put("maxWidth", maxWidth)
            .put("clientRttMs", if (hasRttSample) smoothedRttMs.toDouble() else -1.0)
            .put("clientJitterMs", if (hasRttSample) rttJitterMs.toDouble() else -1.0)
            .put("clientReceiveMbps", receivedMbps)
            .put("timestampMs", now)
        webSocket.send(feedback.toString())
    }

    @Synchronized
    private fun handleH264AccessUnit(accessUnit: ByteArray, senderTimestampMs: Long) {
        val decoder = h264Decoder
        if (decoder != null) {
            runCatching { decoder.decode(accessUnit, senderTimestampMs) }
                .onFailure { runOnUiThread { connection = "Erro no decoder H.264: ${it.message}" } }
        } else {
            if (pendingH264.size >= 8) pendingH264.removeFirst()
            pendingH264.addLast(Pair(accessUnit, senderTimestampMs))
        }
    }

    @Synchronized
    private fun onVideoSurfaceCreated(surface: Surface) {
        h264Surface = surface
        h264Decoder?.close()
        h264Decoder = H264SurfaceDecoder(surface, streamWidth, streamHeight)
        while (pendingH264.isNotEmpty()) {
            val packet = pendingH264.removeFirst()
            runCatching { h264Decoder?.decode(packet.first, packet.second) }
        }
    }

    @Synchronized
    private fun onVideoSurfaceDestroyed() {
        h264Decoder?.close()
        h264Decoder = null
        h264Surface = null
    }

    private fun disconnectHost() {
        reconnectEnabled = false
        reconnectScheduled = false
        reconnectAttempt = 0
        reconnectIp = ""
        reconnectCode = ""
        reconnectHandler.removeCallbacks(reconnectRunnable)
        connectionAttemptHandler.removeCallbacks(connectionAttemptTimeout)
        streamWatchdogHandler.removeCallbacks(streamWatchdogRunnable)
        heartbeatHandler.removeCallbacks(heartbeatRunnable)
        clockSyncHandler.removeCallbacks(clockSyncRunnable)
        clockSyncSocket = null
        clockSynchronizer.clear()
        pcmAudioPlayer.stop()
        pendingJpegRunnable?.let { videoHandler.removeCallbacks(it) }
        pendingJpegRunnable = null
        pendingJpegFrame = null
        latestJpegPacket.set(null)
        onVideoSurfaceDestroyed()
        pendingH264.clear()
        paired = false
        streamFrame = null
        streamLeftEye = null
        streamRightEye = null
        streamLayout = "mono"
        receivedFrames = 0
        socket?.close(1000, "User disconnected")
        socket = null
        connection = "PC não conectado"
    }

    private fun refreshSensor() {
        sensors.unregisterListener(this)
        lastSensorTimestamp = 0L
        if (mode == "hand" && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) && handPreviewView != null && checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            handPreviewView?.let { handCameraController?.bind(it, this) }
        }
        if (mode == "gyro" && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            val preferred = if (hasRotationVector) Sensor.TYPE_ROTATION_VECTOR else Sensor.TYPE_GYROSCOPE
            sensors.getDefaultSensor(preferred)?.let {
                sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
            }
        }
    }

    override fun onResume() { super.onResume(); panoramaView?.onResume(); refreshSensor() }
    override fun onPause() { panoramaView?.onPause(); handCameraController?.stop(); sensors.unregisterListener(this); super.onPause() }
    override fun onDestroy() { handCameraController?.close(); discoveryThread?.interrupt(); disconnectHost(); pcmAudioPlayer.close(); http.dispatcher.executorService.shutdown(); super.onDestroy() }

    override fun onSensorChanged(event: SensorEvent) {
        if (mode != "gyro") return
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            val rotation = FloatArray(9)
            val remapped = FloatArray(9)
            val orientation = FloatArray(3)
            SensorManager.getRotationMatrixFromVector(rotation, event.values)
            val (axisX, axisY) = displayAxes()
            SensorManager.remapCoordinateSystem(rotation, axisX, axisY, remapped)
            SensorManager.getOrientation(remapped, orientation)
            rawYaw = Math.toDegrees(orientation[0].toDouble()).toFloat()
            rawPitch = Math.toDegrees(orientation[1].toDouble()).toFloat()
            applyTrackingCalibration()
            sendTracking()
            return
        }
        if (event.sensor.type != Sensor.TYPE_GYROSCOPE) return
        if (lastSensorTimestamp != 0L) {
            val dt = ((event.timestamp - lastSensorTimestamp) / 1_000_000_000f).coerceIn(0f, 0.05f)
            val (gyroX, gyroY) = remapGyroAxes(event.values[0], event.values[1])
            rawYaw = wrapDegrees(rawYaw + Math.toDegrees((gyroY * dt).toDouble()).toFloat())
            rawPitch = (rawPitch - Math.toDegrees((gyroX * dt).toDouble()).toFloat()).coerceIn(-85f, 85f)
            applyTrackingCalibration()
            sendTracking()
        }
        lastSensorTimestamp = event.timestamp
    }
    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun displayAxes(): Pair<Int, Int> = when (windowManager.defaultDisplay.rotation) {
        Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
        Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
        Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
        else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
    }

    private fun remapGyroAxes(x: Float, y: Float): Pair<Float, Float> = when (windowManager.defaultDisplay.rotation) {
        Surface.ROTATION_90 -> y to -x
        Surface.ROTATION_180 -> -x to -y
        Surface.ROTATION_270 -> -y to x
        else -> x to y
    }

    private fun wrapDegrees(value: Float): Float = ((value + 540f) % 360f) - 180f

    private fun applyTrackingCalibration() {
        yaw = wrapDegrees(rawYaw - yawOffset)
        pitch = (rawPitch - pitchOffset).coerceIn(-85f, 85f)
        pcmAudioPlayer.setHeadYaw(yaw)
    }

    private fun recenterTracking() {
        if (mode == "hand") handTrackingEngine.recenter()
        if (mode == "gyro") {
            yawOffset = rawYaw
            pitchOffset = rawPitch
        }
        yaw = 0f
        pitch = 0f
        pcmAudioPlayer.setHeadYaw(0f)
        sendTracking()
    }

    private fun sendTracking() {
        if (!paired) return
        val y = Math.toRadians(yaw.toDouble()) / 2.0
        val p = Math.toRadians(pitch.toDouble()) / 2.0
        val cy = cos(y); val sy = sin(y); val cp = cos(p); val sp = sin(p)
        val qx = -sp * cy; val qy = cp * sy; val qz = sp * sy; val qw = cp * cy
        val payload = JSONObject().put("version", 1).put("type", "tracking_sample")
            .put("mode", mode).put("timestampMs", System.currentTimeMillis())
            .put("orientation", JSONObject().put("x", qx).put("y", qy).put("z", qz).put("w", qw))
        socket?.send(payload.toString())
    }
}

@Composable
private fun HomeScreen(
    hasGyro: Boolean, hasRotationVector: Boolean, mode: String, yaw: Float, pitch: Float, connection: String, discoveredIp: String, discoveryStatus: String,
    streamFrame: Bitmap?, streamLeftEye: Bitmap?, streamRightEye: Bitmap?, streamLayout: String,
    receivedFrames: Int, streamCodec: String, streamWidth: Int, streamHeight: Int, streamFps: Float, immersive: Boolean, handTrackingStatus: String, handTrackingLatencyMs: Int, handTrackingFps: Int, handCursorX: Float, handCursorY: Float, handCameraAspectRatio: Float,
    handHorizontalRange: Float, handVerticalRange: Float, handInvertHorizontal: Boolean, handInvertVertical: Boolean, handResponseProfile: Int,
    onHandResponseChange: (Int) -> Unit,
    onHandCalibrationChange: (Float, Float, Boolean, Boolean) -> Unit,
    onHandSpatialCalibrationChange: (Float, Float, Float, Float, Float, Float) -> Unit,
    onRecenter: () -> Unit,
    onPanoramaCreated: (PanoramaView) -> Unit,
    onVideoSurfaceCreated: (Surface) -> Unit,
    onVideoSurfaceDestroyed: () -> Unit,
    onConnect: (String, String) -> Unit, onDiscover: () -> Unit, onUseDiscovered: () -> String?, onDisconnect: () -> Unit, onImmersiveChange: (Boolean) -> Unit,
    onModeChange: (String) -> Unit,
    onHandPreviewCreated: (PreviewView, LifecycleOwner) -> Unit,
    audioVolume: Float, audioMuted: Boolean, audioSpatialEnabled: Boolean, onAudioSpatialChange: (Boolean) -> Unit, onAudioVolumeChange: (Float) -> Unit, onAudioMuteChange: (Boolean) -> Unit,
    onDrag: (Float, Float) -> Unit
) {
    val appContext = LocalContext.current
    val opticsPrefs = remember(appContext) { appContext.getSharedPreferences("stormvr_optics_shinecon", Context.MODE_PRIVATE) }
    val handPrefs = remember(appContext) { appContext.getSharedPreferences("stormvr_hand_calibration", Context.MODE_PRIVATE) }
    var handHorizontal by remember(handPrefs) { mutableFloatStateOf(handPrefs.getFloat("horizontal_range", 58f)) }
    var handVertical by remember(handPrefs) { mutableFloatStateOf(handPrefs.getFloat("vertical_range", 42f)) }
    var handInvertX by remember(handPrefs) { mutableStateOf(handPrefs.getBoolean("invert_x", false)) }
    var handInvertY by remember(handPrefs) { mutableStateOf(handPrefs.getBoolean("invert_y", false)) }
    var handResponse by remember(handPrefs) { mutableIntStateOf(handPrefs.getInt("response_profile", 1).coerceIn(0, 2)) }
    var spatialCenterX by remember(handPrefs) { mutableFloatStateOf(handPrefs.getFloat("spatial_center_x", -1f)) }
    var spatialCenterY by remember(handPrefs) { mutableFloatStateOf(handPrefs.getFloat("spatial_center_y", -1f)) }
    var spatialMinX by remember(handPrefs) { mutableFloatStateOf(handPrefs.getFloat("spatial_min_x", -1f)) }
    var spatialMaxX by remember(handPrefs) { mutableFloatStateOf(handPrefs.getFloat("spatial_max_x", -1f)) }
    var spatialMinY by remember(handPrefs) { mutableFloatStateOf(handPrefs.getFloat("spatial_min_y", -1f)) }
    var spatialMaxY by remember(handPrefs) { mutableFloatStateOf(handPrefs.getFloat("spatial_max_y", -1f)) }
    var guidedCalibrationStep by remember { mutableIntStateOf(-1) }
    val guidedCalibrationPoints = remember { mutableStateListOf<Pair<Float, Float>>() }
    val guidedCalibrationLabels = listOf("Centro", "Extremo esquerdo", "Extremo direito", "Extremo superior", "Extremo inferior")
    LaunchedEffect(handHorizontal, handVertical, handInvertX, handInvertY, handResponse) {
        handPrefs.edit().putFloat("horizontal_range", handHorizontal).putFloat("vertical_range", handVertical)
            .putBoolean("invert_x", handInvertX).putBoolean("invert_y", handInvertY)
            .putInt("response_profile", handResponse).apply()
        onHandCalibrationChange(handHorizontal, handVertical, handInvertX, handInvertY)
        onHandResponseChange(handResponse)
    }
    LaunchedEffect(spatialCenterX, spatialCenterY, spatialMinX, spatialMaxX, spatialMinY, spatialMaxY) {
        handPrefs.edit().putFloat("spatial_center_x", spatialCenterX).putFloat("spatial_center_y", spatialCenterY)
            .putFloat("spatial_min_x", spatialMinX).putFloat("spatial_max_x", spatialMaxX)
            .putFloat("spatial_min_y", spatialMinY).putFloat("spatial_max_y", spatialMaxY).apply()
        if (spatialCenterX >= 0f && spatialCenterY >= 0f && spatialMinX >= 0f && spatialMaxX > spatialMinX &&
            spatialMinY >= 0f && spatialMaxY > spatialMinY) {
            onHandSpatialCalibrationChange(spatialCenterX, spatialCenterY, spatialMinX, spatialMaxX, spatialMinY, spatialMaxY)
        } else onHandSpatialCalibrationChange(-1f, -1f, -1f, -1f, -1f, -1f)
    }
    var ip by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var viewMode by remember { mutableStateOf("normal") }
    var ipd by remember(opticsPrefs) { mutableFloatStateOf(opticsPrefs.getFloat("ipd", 64f)) }
    var lensStrength by remember(opticsPrefs) { mutableFloatStateOf(opticsPrefs.getFloat("strength", 0.12f)) }
    var radialK1 by remember(opticsPrefs) { mutableFloatStateOf(opticsPrefs.getFloat("radial_k1", 0f)) }
    var radialK2 by remember(opticsPrefs) { mutableFloatStateOf(opticsPrefs.getFloat("radial_k2", 0f)) }
    var tangentialP1 by remember(opticsPrefs) { mutableFloatStateOf(opticsPrefs.getFloat("tangential_p1", 0f)) }
    var tangentialP2 by remember(opticsPrefs) { mutableFloatStateOf(opticsPrefs.getFloat("tangential_p2", 0f)) }
    var leftLensX by remember(opticsPrefs) { mutableFloatStateOf(opticsPrefs.getFloat("left_x", 0f)) }
    var leftLensY by remember(opticsPrefs) { mutableFloatStateOf(opticsPrefs.getFloat("left_y", 0f)) }
    var rightLensX by remember(opticsPrefs) { mutableFloatStateOf(opticsPrefs.getFloat("right_x", 0f)) }
    var rightLensY by remember(opticsPrefs) { mutableFloatStateOf(opticsPrefs.getFloat("right_y", 0f)) }
    var calibrationPattern by remember { mutableStateOf(false) }
    val opticalCalibrationBitmap = remember { createOpticalCalibrationBitmap() }
    var selectedOpticalProfile by remember { mutableStateOf("Shinecon padrão") }
    var profileMenuExpanded by remember { mutableStateOf(false) }
    var showSaveProfile by remember { mutableStateOf(false) }
    var newProfileName by remember { mutableStateOf("") }
    var opticalProfileNames by remember { mutableStateOf(opticsPrefs.getStringSet("profile_names", emptySet())?.toList() ?: emptyList()) }
    fun applyOpticalProfile(name: String) {
        if (name == "Shinecon padrão") {
            ipd = 64f; lensStrength = 0.12f; radialK1 = 0f; radialK2 = 0f
            tangentialP1 = 0f; tangentialP2 = 0f
            leftLensX = 0f; leftLensY = 0f; rightLensX = 0f; rightLensY = 0f
        } else {
            val saved = opticsPrefs.getString("profile:$name", null)
            if (saved != null) runCatching {
                val p = JSONObject(saved)
                ipd = p.optDouble("ipd", 64.0).toFloat()
                lensStrength = p.optDouble("strength", 0.12).toFloat()
                radialK1 = p.optDouble("k1", 0.0).toFloat(); radialK2 = p.optDouble("k2", 0.0).toFloat()
                tangentialP1 = p.optDouble("p1", 0.0).toFloat(); tangentialP2 = p.optDouble("p2", 0.0).toFloat()
                leftLensX = p.optDouble("lx", 0.0).toFloat(); leftLensY = p.optDouble("ly", 0.0).toFloat()
                rightLensX = p.optDouble("rx", 0.0).toFloat(); rightLensY = p.optDouble("ry", 0.0).toFloat()
            }
        }
        selectedOpticalProfile = name
    }
    LaunchedEffect(ipd, lensStrength, radialK1, radialK2, tangentialP1, tangentialP2, leftLensX, leftLensY, rightLensX, rightLensY) {
        opticsPrefs.edit()
            .putFloat("ipd", ipd)
            .putFloat("strength", lensStrength)
            .putFloat("radial_k1", radialK1).putFloat("radial_k2", radialK2)
            .putFloat("tangential_p1", tangentialP1).putFloat("tangential_p2", tangentialP2)
            .putFloat("left_x", leftLensX)
            .putFloat("left_y", leftLensY)
            .putFloat("right_x", rightLensX)
            .putFloat("right_y", rightLensY)
            .apply()
    }
    if (showSaveProfile) {
        AlertDialog(
            onDismissRequest = { showSaveProfile = false },
            title = { Text("Salvar perfil óptico") },
            text = { OutlinedTextField(value = newProfileName, onValueChange = { newProfileName = it.take(32) }, label = { Text("Nome do headset/perfil") }, singleLine = true) },
            confirmButton = { TextButton(onClick = {
                val name = newProfileName.trim()
                if (name.isNotEmpty() && name != "Shinecon padrão") {
                    val data = JSONObject().put("ipd", ipd).put("strength", lensStrength)
                        .put("k1", radialK1).put("k2", radialK2).put("p1", tangentialP1).put("p2", tangentialP2)
                        .put("lx", leftLensX).put("ly", leftLensY).put("rx", rightLensX).put("ry", rightLensY)
                    opticsPrefs.edit().putString("profile:$name", data.toString()).apply()
                    opticalProfileNames = (opticalProfileNames + name).distinct()
                    opticsPrefs.edit().putStringSet("profile_names", opticalProfileNames.toSet()).apply()
                    selectedOpticalProfile = name
                }
                newProfileName = ""; showSaveProfile = false
            }) { Text("Salvar") } },
            dismissButton = { TextButton(onClick = { showSaveProfile = false }) { Text("Cancelar") } }
        )
    }
    var cinemaMode by remember { mutableStateOf(false) }
    var environment by remember { mutableStateOf("Espaço") }
    val environmentColors = when (environment) {
        "Cinema" -> listOf(Color(0xFF09070D), Color(0xFF24121D), Color(0xFF050509))
        "Montanhas" -> listOf(Color(0xFF10243A), Color(0xFF52677A), Color(0xFF18202B))
        "Aurora" -> listOf(Color(0xFF071B2A), Color(0xFF174B55), Color(0xFF160F35))
        else -> listOf(Color(0xFF020617), Color(0xFF101B3C), Color(0xFF03040B))
    }
    BackHandler(enabled = immersive) { onImmersiveChange(false) }
    if (immersive) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = { context -> PanoramaView(context).also { onPanoramaCreated(it); it.onResume() }.apply { setEnvironment(environment); setHeadOrientation(yaw, pitch) } },
                update = { view -> view.setEnvironment(environment); view.setHeadOrientation(yaw, pitch) },
                modifier = Modifier.fillMaxSize()
            )
            if (streamCodec == "H264") {
                AndroidView(
                    factory = { context ->
                        StereoH264View(context, streamWidth, streamHeight, onVideoSurfaceCreated, onVideoSurfaceDestroyed).apply {
                            setLayout(streamLayout == "side_by_side")
                            setLensStrength(lensStrength)
                            setDistortion(radialK1, radialK2, tangentialP1, tangentialP2)
                            setIpd(ipd)
                            setLensCenters(leftLensX, leftLensY, rightLensX, rightLensY)
                            setCalibrationPattern(calibrationPattern)
                        }
                    },
                    update = { view ->
                        view.setVideoSize(streamWidth, streamHeight)
                        view.setLayout(streamLayout == "side_by_side")
                        view.setLensStrength(lensStrength)
                        view.setDistortion(radialK1, radialK2, tangentialP1, tangentialP2)
                        view.setIpd(ipd)
                        view.setLensCenters(leftLensX, leftLensY, rightLensX, rightLensY)
                        view.setCalibrationPattern(calibrationPattern)
                    },
                    modifier = Modifier.fillMaxWidth().fillMaxHeight(0.72f).padding(vertical = 8.dp)
                )
            } else if (streamFrame != null) {
                Row(
                    Modifier.fillMaxWidth().fillMaxHeight(0.72f).padding(horizontal = ((ipd - 48f) / 24f * 18f).dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val leftSource = if (calibrationPattern) opticalCalibrationBitmap else if (streamLayout == "side_by_side") streamLeftEye else streamFrame
                    val rightSource = if (calibrationPattern) opticalCalibrationBitmap else if (streamLayout == "side_by_side") streamRightEye else streamFrame
                    if (leftSource != null) LensCorrectedEye(leftSource, lensStrength, radialK1, radialK2, tangentialP1, tangentialP2, leftLensX, leftLensY, receivedFrames, Modifier.weight(1f).fillMaxHeight())
                    if (rightSource != null) LensCorrectedEye(rightSource, lensStrength, radialK1, radialK2, tangentialP1, tangentialP2, rightLensX, rightLensY, receivedFrames, Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("STORMVR", color = Color.White, fontSize = 28.sp, fontWeight = FontWeight.Black)
                    Text("Ambiente: $environment", color = Color.White.copy(alpha = 0.72f), fontSize = 13.sp)
                    Text("Aguardando vídeo do PC...", color = Color.White.copy(alpha = 0.8f))
                }
            }
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onRecenter) { Text("RECENTRALIZAR", color = Color.White) }
                TextButton(onClick = { calibrationPattern = !calibrationPattern }) { Text(if (calibrationPattern) "VÍDEO" else "GRADE ÓPTICA", color = Color.White) }
                TextButton(onClick = { onImmersiveChange(false) }) { Text("SAIR DO VR", color = Color.White) }
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = 300.dp)
                    .background(Color(0xDD090D1A)).verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("CALIBRAÇÃO DAS LENTES", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Box {
                        TextButton(onClick = { profileMenuExpanded = true }) { Text("PERFIL: $selectedOpticalProfile ▾", color = Violet, fontSize = 10.sp) }
                        DropdownMenu(expanded = profileMenuExpanded, onDismissRequest = { profileMenuExpanded = false }) {
                            (listOf("Shinecon padrão") + opticalProfileNames).distinct().forEach { profile ->
                                DropdownMenuItem(text = { Text(profile) }, onClick = { applyOpticalProfile(profile); profileMenuExpanded = false })
                            }
                        }
                    }
                    TextButton(onClick = {
                        leftLensX = 0f; leftLensY = 0f; rightLensX = 0f; rightLensY = 0f
                        lensStrength = 0.12f; ipd = 64f
                        radialK1 = 0f; radialK2 = 0f; tangentialP1 = 0f; tangentialP2 = 0f
                        selectedOpticalProfile = "Shinecon padrão"
                    }) { Text("REDEFINIR", color = Violet, fontSize = 10.sp) }
                }
                Text("IPD: ${ipd.roundToInt()} mm", color = Color.White, fontSize = 11.sp)
                Slider(value = ipd, onValueChange = { ipd = it }, valueRange = 48f..72f)
                Text("Distorção radial: ${(lensStrength * 100).roundToInt()}%", color = Color.White, fontSize = 11.sp)
                Slider(value = lensStrength, onValueChange = { lensStrength = it }, valueRange = 0f..0.35f)
                Text("Radial K1: ${"%.3f".format(radialK1)}", color = Color.LightGray, fontSize = 10.sp)
                Slider(value = radialK1, onValueChange = { radialK1 = it }, valueRange = -0.35f..0.35f)
                Text("Radial K2: ${"%.3f".format(radialK2)}", color = Color.LightGray, fontSize = 10.sp)
                Slider(value = radialK2, onValueChange = { radialK2 = it }, valueRange = -0.20f..0.20f)
                Text("Tangencial P1: ${"%.3f".format(tangentialP1)}", color = Color.LightGray, fontSize = 10.sp)
                Slider(value = tangentialP1, onValueChange = { tangentialP1 = it }, valueRange = -0.08f..0.08f)
                Text("Tangencial P2: ${"%.3f".format(tangentialP2)}", color = Color.LightGray, fontSize = 10.sp)
                Slider(value = tangentialP2, onValueChange = { tangentialP2 = it }, valueRange = -0.08f..0.08f)
                TextButton(onClick = { showSaveProfile = true }) { Text("SALVAR COMO NOVO PERFIL", color = Violet, fontSize = 10.sp) }
                Text("Olho esquerdo • centro horizontal: ${(leftLensX * 100).roundToInt()}", color = Color.LightGray, fontSize = 10.sp)
                Slider(value = leftLensX, onValueChange = { leftLensX = it }, valueRange = -0.12f..0.12f)
                Text("Olho esquerdo • centro vertical: ${(leftLensY * 100).roundToInt()}", color = Color.LightGray, fontSize = 10.sp)
                Slider(value = leftLensY, onValueChange = { leftLensY = it }, valueRange = -0.12f..0.12f)
                Text("Olho direito • centro horizontal: ${(rightLensX * 100).roundToInt()}", color = Color.LightGray, fontSize = 10.sp)
                Slider(value = rightLensX, onValueChange = { rightLensX = it }, valueRange = -0.12f..0.12f)
                Text("Olho direito • centro vertical: ${(rightLensY * 100).roundToInt()}", color = Color.LightGray, fontSize = 10.sp)
                Slider(value = rightLensY, onValueChange = { rightLensY = it }, valueRange = -0.12f..0.12f)
            }
        }
    } else {
    Column(Modifier.fillMaxSize().background(Midnight).verticalScroll(rememberScrollState()).padding(22.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("STORMVR", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Black)
        Text("YOUR VR SPACE", color = Violet, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Conexão com o PC", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(connection, color = Color.LightGray, fontSize = 13.sp)
                OutlinedTextField(ip, { ip = it }, Modifier.fillMaxWidth(), label = { Text("IP do PC") }, singleLine = true,
                    placeholder = { Text("192.168.0.100") })
                OutlinedTextField(code, { code = it.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(),
                    label = { Text("Código de pareamento") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true)
                OutlinedButton(onClick = onDiscover, modifier = Modifier.fillMaxWidth()) { Text("BUSCAR PC AUTOMATICAMENTE") }
                if (discoveryStatus.isNotBlank()) Text(discoveryStatus, color = Color.LightGray, fontSize = 12.sp)
                if (discoveredIp.isNotBlank()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("PC: $discoveredIp", color = Violet, fontSize = 13.sp)
                        TextButton(onClick = { onUseDiscovered()?.let { ip = it } }) { Text("Usar este IP") }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { onConnect(ip.trim(), code) }, modifier = Modifier.weight(1f)) { Text("Conectar") }
                    OutlinedButton(onClick = onDisconnect) { Text("Desconectar") }
                }
                Text("Busca automática por Wi-Fi ou USB tethering. Se não encontrar, digite o IP exibido no PC.", color = Color.Gray, fontSize = 11.sp)
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Tela do PC • Preview", color = Color.White, fontWeight = FontWeight.Bold)
                    Text(if (streamFrame != null) "AO VIVO" else "AGUARDANDO", color = if (streamFrame != null) Violet else Color.Gray, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
                Text("Ambiente imersivo", color = Color.White, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Espaço", "Cinema", "Montanhas", "Aurora").forEach { scene ->
                        FilterChip(selected = environment == scene, onClick = { environment = scene }, label = { Text(scene, fontSize = 10.sp) })
                    }
                }
                if (streamCodec == "H264") {
                    AndroidView(
                        factory = { context ->
                            StereoH264View(context, streamWidth, streamHeight, onVideoSurfaceCreated, onVideoSurfaceDestroyed).apply {
                                setLayout(streamLayout == "side_by_side")
                                setLensStrength(lensStrength)
                                setDistortion(radialK1, radialK2, tangentialP1, tangentialP2)
                                setIpd(ipd)
                            }
                        },
                        update = { view ->
                            view.setVideoSize(streamWidth, streamHeight)
                            view.setLayout(streamLayout == "side_by_side")
                            view.setLensStrength(lensStrength)
                            view.setDistortion(radialK1, radialK2, tangentialP1, tangentialP2)
                            view.setIpd(ipd)
                        },
                        modifier = Modifier.fillMaxWidth().height(190.dp)
                    )
                    Text("$receivedFrames quadros • ${streamFps.roundToInt()} FPS • H.264", color = Color.Gray, fontSize = 10.sp)
                } else if (streamFrame != null) {
                    if (viewMode == "vr") {
                        Row(
                            Modifier.fillMaxWidth().background(Color.Black, RoundedCornerShape(10.dp)).padding(horizontal = ((ipd - 48f) / 24f * 8f).dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            LensCorrectedEye(if (streamLayout == "side_by_side") streamLeftEye ?: streamFrame else streamFrame, lensStrength, radialK1, radialK2, tangentialP1, tangentialP2, leftLensX, leftLensY, receivedFrames, Modifier.weight(1f).height(190.dp))
                            LensCorrectedEye(if (streamLayout == "side_by_side") streamRightEye ?: streamFrame else streamFrame, lensStrength, radialK1, radialK2, tangentialP1, tangentialP2, rightLensX, rightLensY, receivedFrames, Modifier.weight(1f).height(190.dp))
                        }
                    } else {
                        Image(
                            bitmap = streamFrame.asImageBitmap(),
                            contentDescription = "Transmissão da tela do computador",
                            modifier = Modifier.fillMaxWidth().height(190.dp),
                            contentScale = ContentScale.Fit
                        )
                    }
                    Text("$receivedFrames quadros • ${streamFps.roundToInt()} FPS • $streamCodec • ${if (streamLayout == "side_by_side") "estéreo SBS" else "2D duplicado"}", color = Color.Gray, fontSize = 10.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = viewMode == "normal", onClick = { viewMode = "normal" }, label = { Text("Normal") })
                        FilterChip(selected = viewMode == "vr", onClick = { viewMode = "vr" }, label = { Text("VR • 2 olhos") })
                        FilterChip(selected = cinemaMode, onClick = { cinemaMode = !cinemaMode }, label = { Text("Cinema") })
                    }
                    if (viewMode == "vr") {
                        Text("Distância entre lentes (IPD): ${ipd.roundToInt()} mm", color = Color.LightGray, fontSize = 11.sp)
                        Slider(value = ipd, onValueChange = { ipd = it }, valueRange = 48f..72f)
                        Text("Correção óptica: ${(lensStrength * 100).roundToInt()}%", color = Color.LightGray, fontSize = 11.sp)
                        Slider(value = lensStrength, onValueChange = { lensStrength = it }, valueRange = 0f..0.35f)
                    }
                    if (cinemaMode) {
                        Text("Modo Cinema ativo • tela ampliada em visualização dupla quando VR estiver selecionado.", color = Violet, fontSize = 11.sp)
                    }
                    if (viewMode == "vr") {
                        Button(onClick = { onImmersiveChange(true) }, modifier = Modifier.fillMaxWidth()) {
                            Text("ENTRAR NO VISOR VR")
                        }
                    }
                } else {
                    Box(Modifier.fillMaxWidth().height(150.dp), contentAlignment = Alignment.Center) {
                        Text("Conecte ao StormVR Desktop para receber a tela.", color = Color.Gray, fontSize = 12.sp)
                    }
                }
            }
        }
        Card(colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(18.dp)) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Áudio do PC", color = Color.White, fontWeight = FontWeight.Bold)
                    Text(if (audioMuted) "MUDO" else "${(audioVolume * 100).roundToInt()}%", color = Violet, fontSize = 12.sp)
                    FilterChip(selected = audioMuted, onClick = { onAudioMuteChange(!audioMuted) }, label = { Text(if (audioMuted) "Ativar som" else "Mudo") })
                }
                Slider(value = audioVolume, onValueChange = onAudioVolumeChange, valueRange = 0f..1f, enabled = !audioMuted)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Áudio espacial", color = Color.White, fontWeight = FontWeight.Medium)
                    FilterChip(selected = audioSpatialEnabled, onClick = { onAudioSpatialChange(!audioSpatialEnabled) }, label = { Text(if (audioSpatialEnabled) "Ativado" else "Desativado") })
                }
                Text("Binaural aproximado: o som do PC permanece à frente enquanto você vira a cabeça. Use fones estéreo.", color = Color.Gray, fontSize = 11.sp)
            }
        }
        Card(
            Modifier.fillMaxWidth().height(if (mode == "hand") 660.dp else 230.dp).pointerInput(mode) {
                detectDragGestures { change, drag -> change.consume(); onDrag(drag.x, drag.y) }
            }, colors = CardDefaults.cardColors(containerColor = SurfaceDark), shape = RoundedCornerShape(20.dp)
        ) {
            Column(Modifier.fillMaxSize().padding(18.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Rastreamento de cabeça", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(when { hasRotationVector -> "Sensor de orientação avançado detectado"; hasGyro -> "Giroscópio físico detectado (com deriva)"; else -> "Sensor de movimento não encontrado" }, color = Color.LightGray)
                }
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("YAW ${yaw.roundToInt()}°    PITCH ${pitch.roundToInt()}°", color = Violet, fontWeight = FontWeight.Bold)
                    Text(when (mode) { "gyro" -> "Mova o celular para olhar ao redor"; "hand" -> handTrackingStatus; else -> "Arraste aqui para simular o movimento" }, color = Color.Gray, fontSize = 12.sp)
                    if (mode == "hand") {
                        val handDetected = handTrackingStatus.startsWith("Mão rastreada") || handTrackingStatus.startsWith("Pinça detectada")
                        BoxWithConstraints(
                            Modifier.fillMaxWidth().height(190.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            val frameWidth = (190.dp * handCameraAspectRatio).coerceAtMost(maxWidth)
                            Box(
                                Modifier.width(frameWidth).fillMaxHeight()
                                    .background(Color.Black, RoundedCornerShape(12.dp))
                            ) {
                                AndroidView(
                                    factory = { context -> PreviewView(context).also {
                                        it.scaleType = PreviewView.ScaleType.FIT_CENTER
                                        onHandPreviewCreated(it, appContext as LifecycleOwner)
                                    } },
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (handCursorX >= 0f && handCursorY >= 0f) {
                                    Box(
                                        Modifier.offset(
                                            x = (frameWidth * handCursorX.coerceIn(0f, 1f)) - 8.dp,
                                            y = (190.dp * handCursorY.coerceIn(0f, 1f)) - 8.dp
                                        ).size(16.dp).background(Color(0xFF72E6A5), CircleShape)
                                    )
                                }
                                Text(
                                    if (handDetected) "MÃO DETECTADA" else "VISÃO DA CÂMERA",
                                    color = if (handDetected) Color(0xFF72E6A5) else Color.White,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                                        .background(Color(0x99080B16), RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 4.dp)
                                )
                            }
                        }
                        Text("Mostre a palma inteira à câmera traseira. Mantenha boa iluminação e deixe a lente desobstruída pelo suporte do headset.", color = Color.Gray, fontSize = 11.sp)
                        Text(
                            if (handTrackingLatencyMs > 0) "Resposta: ${handTrackingLatencyMs} ms • ${handTrackingFps} FPS • pinça para recentralizar" else "Aguardando primeira medição • pinça para recentralizar",
                            color = Violet, fontSize = 11.sp
                        )
                        Text("Se a prévia ficar preta ou não detectar a mão, confira se o encaixe do Shinecon não está cobrindo a câmera traseira.", color = Color(0xFFFFC978), fontSize = 10.sp)
                        Text("CALIBRAÇÃO GUIADA DA MÃO", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        Text(
                            when {
                                guidedCalibrationStep in 0..4 -> "Etapa ${guidedCalibrationStep + 1}/5: ${guidedCalibrationLabels[guidedCalibrationStep]}. Posicione a palma e toque em Capturar."
                                guidedCalibrationStep == 5 -> "Calibração concluída • limites espaciais salvos neste aparelho."
                                spatialCenterX >= 0f -> "Perfil espacial personalizado ativo."
                                else -> "Faça 5 capturas: centro, esquerda, direita, cima e baixo."
                            },
                            color = if (guidedCalibrationStep == 5 || spatialCenterX >= 0f) Color(0xFF72E6A5) else Color.Gray,
                            fontSize = 10.sp
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { guidedCalibrationPoints.clear(); guidedCalibrationStep = 0 },
                                modifier = Modifier.weight(1f)
                            ) { Text(if (guidedCalibrationStep in 0..4) "Reiniciar" else "Iniciar calibração") }
                            Button(
                                onClick = {
                                    if (handCursorX >= 0f && handCursorY >= 0f && guidedCalibrationStep in 0..4) {
                                        guidedCalibrationPoints.add(handCursorX to handCursorY)
                                        if (guidedCalibrationPoints.size == 5) {
                                            val center = guidedCalibrationPoints[0]
                                            val left = guidedCalibrationPoints[1]
                                            val right = guidedCalibrationPoints[2]
                                            val top = guidedCalibrationPoints[3]
                                            val bottom = guidedCalibrationPoints[4]
                                            val minX = minOf(left.first, right.first)
                                            val maxX = maxOf(left.first, right.first)
                                            val minY = minOf(top.second, bottom.second)
                                            val maxY = maxOf(top.second, bottom.second)
                                            if (center.first > minX && center.first < maxX && center.second > minY && center.second < maxY &&
                                                maxX - minX >= 0.08f && maxY - minY >= 0.08f) {
                                                spatialCenterX = center.first; spatialCenterY = center.second
                                                spatialMinX = minX; spatialMaxX = maxX
                                                spatialMinY = minY; spatialMaxY = maxY
                                                guidedCalibrationStep = 5
                                            } else {
                                                guidedCalibrationPoints.clear()
                                                guidedCalibrationStep = 0
                                            }
                                        } else guidedCalibrationStep = guidedCalibrationPoints.size
                                    }
                                },
                                enabled = guidedCalibrationStep in 0..4 && handCursorX >= 0f && handCursorY >= 0f,
                                modifier = Modifier.weight(1f)
                            ) { Text("Capturar posição") }
                        }
                        if (guidedCalibrationStep == 5 || spatialCenterX >= 0f) {
                            TextButton(onClick = {
                                spatialCenterX = -1f; spatialCenterY = -1f
                                spatialMinX = -1f; spatialMaxX = -1f
                                spatialMinY = -1f; spatialMaxY = -1f
                                guidedCalibrationPoints.clear(); guidedCalibrationStep = -1
                            }) { Text("Remover calibração espacial", color = Violet, fontSize = 10.sp) }
                        }
                        Text("RESPOSTA DO RASTREAMENTO", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(selected = handResponse == 0, onClick = { handResponse = 0 }, label = { Text("Suave") })
                            FilterChip(selected = handResponse == 1, onClick = { handResponse = 1 }, label = { Text("Equilibrada") })
                            FilterChip(selected = handResponse == 2, onClick = { handResponse = 2 }, label = { Text("Rápida") })
                        }
                        Text(when (handResponse) { 0 -> "Mais filtragem para reduzir tremores."; 2 -> "Menos atraso percebido em movimentos rápidos."; else -> "Equilíbrio entre estabilidade e velocidade." }, color = Color.Gray, fontSize = 10.sp)
                        Text("CALIBRAÇÃO DO MOVIMENTO", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                        Text("Sensibilidade horizontal: ${handHorizontal.roundToInt()}°", color = Color.LightGray, fontSize = 10.sp)
                        Slider(value = handHorizontal, onValueChange = { handHorizontal = it }, valueRange = 20f..100f)
                        Text("Sensibilidade vertical: ${handVertical.roundToInt()}°", color = Color.LightGray, fontSize = 10.sp)
                        Slider(value = handVertical, onValueChange = { handVertical = it }, valueRange = 15f..75f)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = handInvertX, onClick = { handInvertX = !handInvertX }, label = { Text("Inverter horizontal") })
                            FilterChip(selected = handInvertY, onClick = { handInvertY = !handInvertY }, label = { Text("Inverter vertical") })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onRecenter, modifier = Modifier.weight(1f)) { Text("Calibrar centro da mão") }
                            TextButton(onClick = { handHorizontal = 58f; handVertical = 42f; handInvertX = false; handInvertY = false; handResponse = 1 }) { Text("RESTAURAR", color = Violet, fontSize = 10.sp) }
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = onRecenter) { Text("Centralizar visão") }
                    FilterChip(selected = mode == "gyro", onClick = { if (hasGyro) onModeChange("gyro") }, enabled = hasGyro, label = { Text("Real") })
                    FilterChip(selected = mode == "fake", onClick = { onModeChange("fake") }, label = { Text("Toque") })
                    FilterChip(selected = mode == "hand", onClick = { onModeChange("hand") }, label = { Text("Hand Tracking") })
                }
            }
        }
        Text("StormVR • VR preview alpha • imagem duplicada para os dois olhos (sem profundidade 3D)", color = Color.Gray, fontSize = 11.sp)
     }
    }
}
