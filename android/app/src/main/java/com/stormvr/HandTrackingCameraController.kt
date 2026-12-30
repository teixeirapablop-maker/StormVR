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
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sqrt

class HandTrackingCameraController(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onHandPosition: (x: Float, y: Float, confidence: Float, timestampNanos: Long) -> Unit,
    private val onHandLost: () -> Unit,
    private val onFrameSize: (width: Int, height: Int) -> Unit,
    private val onMetrics: (frameAgeMs: Long, fps: Int) -> Unit,
    private val onGesture: (String) -> Unit
) {
    private data class PendingFrame(val image: MPImage, val bitmaps: List<Bitmap>)

    private val appContext = context.applicationContext
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val modelExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val inferenceInFlight = AtomicBoolean(false)
    private val pendingFrame = AtomicReference<PendingFrame?>(null)
    @Volatile private var landmarker: HandLandmarker? = null
    @Volatile private var closed = false
    private var cameraProvider: ProcessCameraProvider? = null
    private var lastStatus = ""
    private var lastGestureAtMs = 0L
    private var pinchWasActive = false
    private var fpsWindowStartMs = 0L
    private var fpsFrameCount = 0
    private var reportedFps = 0
    private var lastMetricsAtMs = 0L
    private var handWasTracked = false
    private var reportedFrameWidth = 0
    private var reportedFrameHeight = 0

    private fun status(value: String) {
        if (value != lastStatus) { lastStatus = value; onStatus(value) }
    }

    fun bind(previewView: PreviewView, owner: LifecycleOwner) {
        if (closed) return
        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
        status("Preparando rastreamento local…")
        prepareModel {
            if (closed) return@prepareModel
            val providerFuture = ProcessCameraProvider.getInstance(appContext)
            providerFuture.addListener({
                if (closed) return@addListener
                runCatching {
                    val provider = providerFuture.get()
                    cameraProvider = provider
                    val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                    val analysis = ImageAnalysis.Builder()
                        .setTargetResolution(android.util.Size(480, 360))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(cameraExecutor, ::analyze)
                    provider.unbindAll()
                    provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                    status("Câmera ativa • procurando uma mão")
                }.onFailure { status("Não foi possível iniciar a câmera: ${it.message ?: "erro"}") }
            }, androidx.core.content.ContextCompat.getMainExecutor(appContext))
        }
    }

    private fun prepareModel(ready: () -> Unit) {
        if (landmarker != null) { ready(); return }
        modelExecutor.execute {
            try {
                val model = File(appContext.filesDir, "hand_landmarker.task")
                if (!model.exists() || model.length() < MIN_MODEL_BYTES) {
                    downloadModelAtomically(model)
                }
                val gpuLandmarker = runCatching { createLandmarker(model, Delegate.GPU) }
                landmarker = gpuLandmarker.getOrElse { gpuError ->
                    status("GPU indisponível • usando CPU")
                    createLandmarker(model, Delegate.CPU).also {
                        if (gpuError.message != null) {
                            android.util.Log.i(TAG, "MediaPipe GPU indisponível; fallback para CPU: ${gpuError.message}")
                        }
                    }
                }
                status(if (gpuLandmarker.isSuccess) "Modelo pronto • aceleração GPU ativa" else "Modelo pronto • CPU compatível ativa")
                ready()
            } catch (error: Exception) {
                status("Não foi possível preparar o modelo: ${error.message ?: "erro"}")
            }
        }
    }

    /**
     * Download to a temporary file and only publish it after a complete HTTP
     * response has been written and validated. A failed download never leaves
     * a truncated model that the next launch mistakes for a valid asset.
     */
    private fun downloadModelAtomically(model: File) {
        status("Baixando modelo de mão (uma única vez)…")
        val temporary = File(appContext.filesDir, "${model.name}.download")
        temporary.delete()
        val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12000
            readTimeout = 20000
            requestMethod = "GET"
            instanceFollowRedirects = true
        }
        try {
            val response = connection.responseCode
            if (response != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("servidor do modelo respondeu HTTP $response")
            }
            val expectedBytes = connection.contentLengthLong
            if (expectedBytes in 1 until MIN_MODEL_BYTES) {
                throw IllegalStateException("arquivo do modelo muito pequeno")
            }
            var written = 0L
            connection.inputStream.buffered().use { input ->
                temporary.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        written += count
                    }
                    output.flush()
                }
            }
            if (written < MIN_MODEL_BYTES || (expectedBytes > 0 && written != expectedBytes)) {
                throw IllegalStateException("download incompleto (${written} bytes)")
            }
            if (model.exists() && !model.delete()) {
                throw IllegalStateException("não foi possível substituir o modelo antigo")
            }
            if (!temporary.renameTo(model)) {
                throw IllegalStateException("não foi possível finalizar o arquivo do modelo")
            }
        } finally {
            connection.disconnect()
            temporary.delete()
        }
    }

    /** GPU delegate must be initialized and receive detectAsync calls on modelExecutor. */
    private fun createLandmarker(model: File, delegate: Delegate): HandLandmarker {
        val base = BaseOptions.builder()
            .setModelAssetPath(model.absolutePath)
            .setDelegate(delegate)
            .build()
        val options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(base)
            .setRunningMode(RunningMode.LIVE_STREAM)
            .setNumHands(1)
            .setMinHandDetectionConfidence(0.55f)
            .setMinHandPresenceConfidence(0.50f)
            .setMinTrackingConfidence(0.50f)
            .setResultListener { result, _ -> handleResult(result, result.timestampMs()) }
            .setErrorListener { error ->
                releasePendingFrame()
                markHandLost()
                status("Falha no reconhecimento: ${error.message ?: "erro"}")
            }
            .build()
        return HandLandmarker.createFromOptions(appContext, options)
    }

    private fun analyze(proxy: ImageProxy) {
        if (closed || landmarker == null || !inferenceInFlight.compareAndSet(false, true)) {
            proxy.close()
            return
        }
        var source: Bitmap? = null
        var rotated: Bitmap? = null
        val timestampMs = SystemClock.elapsedRealtime()
        try {
            source = proxy.toBitmap()
            rotated = rotateIfNeeded(source, proxy.imageInfo.rotationDegrees)
            if (rotated.width != reportedFrameWidth || rotated.height != reportedFrameHeight) {
                reportedFrameWidth = rotated.width
                reportedFrameHeight = rotated.height
                onFrameSize(rotated.width, rotated.height)
            }
            val image = BitmapImageBuilder(rotated).build()
            val bitmaps = if (rotated === source) listOf(source) else listOf(source, rotated)
            pendingFrame.getAndSet(PendingFrame(image, bitmaps))?.let(::releaseFrame)
            modelExecutor.execute {
                if (closed) {
                    releasePendingFrame()
                } else {
                    try {
                        landmarker?.detectAsync(image, timestampMs) ?: releasePendingFrame()
                    } catch (error: Exception) {
                        releasePendingFrame()
                        status("Falha ao processar a mão: ${error.message ?: "erro"}")
                    }
                }
            }
        } catch (error: Exception) {
            if (rotated != null && rotated !== source && !rotated.isRecycled) rotated.recycle()
            if (source != null && !source.isRecycled) source.recycle()
            releasePendingFrame()
            status("Frame da câmera ignorado: ${error.message ?: "erro"}")
        } finally { proxy.close() }
    }

    private fun rotateIfNeeded(source: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return source
        val matrix = android.graphics.Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private fun handleResult(result: HandLandmarkerResult, inputTimestampMs: Long) {
        try {
            val nowMs = SystemClock.elapsedRealtime()
            val frameAgeMs = (nowMs - inputTimestampMs).coerceAtLeast(0L)
            updateFps(nowMs)
            if (nowMs - lastMetricsAtMs >= 250L) {
                lastMetricsAtMs = nowMs
                onMetrics(frameAgeMs, reportedFps)
            }
            val hand = result.landmarks().firstOrNull()
            if (hand == null || hand.size < 21) {
                markHandLost()
                status("Mão não detectada • mostre a palma à câmera")
                return
            }
            val palmPoints = listOf(hand[0], hand[5], hand[9], hand[13], hand[17])
            val x = palmPoints.map { it.x() }.average().toFloat().coerceIn(0f, 1f)
            val y = palmPoints.map { it.y() }.average().toFloat().coerceIn(0f, 1f)
            // Handedness score is a classification score, not detector confidence.
            // Reject weak classifications before they can move the virtual viewpoint.
            val confidence = result.handedness().firstOrNull()?.firstOrNull()?.score() ?: 0f
            if (confidence < MIN_HANDEDNESS_SCORE) {
                markHandLost()
                status("Mão encontrada • aguardando reconhecimento estável")
                return
            }
            handWasTracked = true
            onHandPosition(x, y, confidence, SystemClock.elapsedRealtimeNanos())

            val thumb = hand[4]
            val index = hand[8]
            val pinchDistance = sqrt(
                (thumb.x() - index.x()) * (thumb.x() - index.x()) +
                (thumb.y() - index.y()) * (thumb.y() - index.y())
            )
            val pinchActive = pinchDistance < 0.055f
            if (pinchActive && !pinchWasActive && nowMs - lastGestureAtMs > 700L) {
                lastGestureAtMs = nowMs
                onGesture("pinch")
                status("Pinça detectada • visão recentralizada")
            } else {
                status("Mão rastreada • acompanhamento ativo")
            }
            pinchWasActive = pinchActive
        } finally { releasePendingFrame() }
    }

    private fun markHandLost() {
        pinchWasActive = false
        if (handWasTracked) {
            handWasTracked = false
            onHandLost()
        }
    }

    private fun updateFps(nowMs: Long) {
        if (fpsWindowStartMs == 0L) fpsWindowStartMs = nowMs
        fpsFrameCount++
        val elapsed = nowMs - fpsWindowStartMs
        if (elapsed >= 1000L) {
            reportedFps = (fpsFrameCount * 1000f / elapsed).toInt()
            fpsFrameCount = 0
            fpsWindowStartMs = nowMs
        }
    }

    private fun releaseFrame(frame: PendingFrame) {
        runCatching { frame.image.close() }
        frame.bitmaps.forEach { if (!it.isRecycled) it.recycle() }
    }

    private fun releasePendingFrame() {
        pendingFrame.getAndSet(null)?.let(::releaseFrame)
        inferenceInFlight.set(false)
    }

    fun stop() {
        cameraProvider?.unbindAll()
        cameraProvider = null
        markHandLost()
    }

    fun close() {
        if (closed) return
        closed = true
        stop()
        runCatching { landmarker?.close() }
        landmarker = null
        releasePendingFrame()
        cameraExecutor.shutdownNow()
        modelExecutor.shutdownNow()
    }

    companion object {
        private const val TAG = "StormVRHandTracking"
        private const val MIN_MODEL_BYTES = 1_000_000L
        private const val MIN_HANDEDNESS_SCORE = 0.55f
        private const val MODEL_URL = "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task"
    }
}
