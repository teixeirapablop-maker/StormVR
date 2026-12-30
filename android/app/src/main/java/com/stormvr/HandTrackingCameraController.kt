package com.stormvr

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * CameraX + on-device MediaPipe hand landmark pipeline.
 * Uses KEEP_ONLY_LATEST and a single in-flight inference; stale frames are discarded.
 */
class HandTrackingCameraController(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onHandPosition: (x: Float, y: Float, confidence: Float, timestampNanos: Long) -> Unit
) {
    private val appContext = context.applicationContext
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val modelExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val inferenceInFlight = AtomicBoolean(false)
    @Volatile private var landmarker: HandLandmarker? = null
    private val pendingMpImage = java.util.concurrent.atomic.AtomicReference<MPImage?>(null)
    @Volatile private var closed = false
    private var cameraProvider: ProcessCameraProvider? = null
    private var boundOwner: LifecycleOwner? = null
    private var boundPreview: PreviewView? = null

    fun bind(previewView: PreviewView, owner: LifecycleOwner) {
        if (closed) return
        boundPreview = previewView
        boundOwner = owner
        previewView.scaleType = PreviewView.ScaleType.FILL_CENTER
        onStatus("Preparando rastreamento local…")
        prepareModel {
            if (closed) return@prepareModel
            val providerFuture = ProcessCameraProvider.getInstance(appContext)
            providerFuture.addListener({
                if (closed) return@addListener
                runCatching {
                    val provider = providerFuture.get()
                    cameraProvider = provider
                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setTargetResolution(android.util.Size(480, 360))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(cameraExecutor, ::analyze)
                    provider.unbindAll()
                    provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    onStatus("Câmera ativa • procurando uma mão")
                }.onFailure { onStatus("Não foi possível iniciar a câmera: ${it.message ?: "erro"}") }
            }, androidx.core.content.ContextCompat.getMainExecutor(appContext))
        }
    }

    private fun prepareModel(ready: () -> Unit) {
        if (landmarker != null) { ready(); return }
        modelExecutor.execute {
            try {
                val model = File(appContext.filesDir, "hand_landmarker.task")
                if (!model.exists() || model.length() < 1_000_000L) {
                    onStatus("Baixando modelo de mão (uma única vez)…")
                    val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 12000
                        readTimeout = 20000
                        requestMethod = "GET"
                    }
                    try {
                        connection.inputStream.use { input ->
                            model.outputStream().buffered().use { output -> input.copyTo(output) }
                        }
                    } finally { connection.disconnect() }
                }
                val base = BaseOptions.builder().setModelAssetPath(model.absolutePath).build()
                val options = HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(base)
                    .setRunningMode(RunningMode.LIVE_STREAM)
                    .setNumHands(1)
                    .setMinHandDetectionConfidence(0.55f)
                    .setMinHandPresenceConfidence(0.50f)
                    .setMinTrackingConfidence(0.50f)
                    .setResultListener { result, _ -> handleResult(result) }
                    .setErrorListener { error ->
                        pendingMpImage.getAndSet(null)?.close()
                        inferenceInFlight.set(false)
                        onStatus("Falha no reconhecimento: ${error.message ?: "erro"}")
                    }
                    .build()
                landmarker = HandLandmarker.createFromOptions(appContext, options)
                onStatus("Modelo pronto • iniciando câmera")
                ready()
            } catch (error: Exception) {
                onStatus("Não foi possível preparar o modelo: ${error.message ?: "erro"}")
            }
        }
    }

    private fun analyze(proxy: ImageProxy) {
        if (closed || landmarker == null || !inferenceInFlight.compareAndSet(false, true)) {
            proxy.close()
            return
        }
        var bitmap: Bitmap? = null
        try {
            bitmap = proxy.toBitmap()
            val rotated = rotateIfNeeded(bitmap, proxy.imageInfo.rotationDegrees)
            val image = BitmapImageBuilder(rotated).build()
            pendingMpImage.getAndSet(image)?.close()
            val timestamp = SystemClock.elapsedRealtimeNanos()
            landmarker?.detectAsync(image, timestamp / 1_000_000L)
            // MediaPipe consumes the MPImage asynchronously. The converted bitmap is independent
            // of CameraX's buffer, so the ImageProxy can be released immediately.
            if (rotated !== bitmap) rotated.recycle()
            bitmap.recycle()
        } catch (error: Exception) {
            bitmap?.recycle()
            inferenceInFlight.set(false)
            onStatus("Frame da câmera ignorado: ${error.message ?: "erro"}")
        } finally {
            proxy.close()
        }
    }

    private fun rotateIfNeeded(source: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return source
        val matrix = android.graphics.Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private fun handleResult(result: HandLandmarkerResult) {
        try {
            val hand = result.landmarks().firstOrNull()
            if (hand == null || hand.size < 18) {
                onStatus("Câmera ativa • mão não detectada")
                return
            }
            // Palm center: average of wrist and the four MCP knuckles, less noisy than fingertips.
            val points = listOf(hand[0], hand[5], hand[9], hand[13], hand[17])
            val x = points.map { it.x() }.average().toFloat().coerceIn(0f, 1f)
            val y = points.map { it.y() }.average().toFloat().coerceIn(0f, 1f)
            val confidence = 0.90f
            onHandPosition(x, y, confidence, SystemClock.elapsedRealtimeNanos())
            onStatus("Mão rastreada • acompanhamento ativo")
        } finally {
            pendingMpImage.getAndSet(null)?.close()
            inferenceInFlight.set(false)
        }
    }

    fun stop() {
        cameraProvider?.unbindAll()
        cameraProvider = null
        boundOwner = null
        boundPreview = null
        inferenceInFlight.set(false)
    }

    fun close() {
        if (closed) return
        closed = true
        stop()
        runCatching { pendingMpImage.getAndSet(null)?.close() }
        runCatching { landmarker?.close() }
        landmarker = null
        cameraExecutor.shutdownNow()
        modelExecutor.shutdownNow()
    }

    companion object {
        private const val MODEL_URL =
            "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task"
    }
}
