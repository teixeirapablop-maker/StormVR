package com.stormvr

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Low-latency hand-to-view controller.
 *
 * Input coordinates are normalized camera coordinates (0..1). Call from the
 * camera inference callback, not from the UI thread. A small velocity lead
 * compensates for camera/inference/display latency; adaptive One Euro filtering
 * suppresses jitter while keeping fast hand movements responsive.
 */
class HandTrackingEngine(
    private var horizontalRangeDegrees: Float = 58f,
    private var verticalRangeDegrees: Float = 42f,
    private val deadZone: Float = 0.018f,
    private val predictionSeconds: Float = 0.025f,
    private val minimumConfidence: Float = 0.55f
) {
    data class Orientation(val yaw: Float, val pitch: Float)

    private class OneEuroFilter(
        private var minCutoff: Float = 3.0f,
        private var beta: Float = 0.22f,
        private val derivativeCutoff: Float = 1.4f
    ) {
        private var initialized = false
        private var lastTime = 0L
        private var lastRaw = 0f
        private var filtered = 0f
        private var filteredDerivative = 0f

        fun configure(minimumCutoff: Float, speedResponse: Float) {
            minCutoff = minimumCutoff
            beta = speedResponse
            reset()
        }

        fun reset() {
            initialized = false
            lastTime = 0L
            lastRaw = 0f
            filtered = 0f
            filteredDerivative = 0f
        }

        fun update(value: Float, timestampNanos: Long): Float {
            if (!initialized || timestampNanos <= lastTime) {
                initialized = true
                lastTime = timestampNanos
                lastRaw = value
                filtered = value
                filteredDerivative = 0f
                return value
            }

            val dt = ((timestampNanos - lastTime) / 1_000_000_000f).coerceIn(0.001f, 0.1f)
            val derivative = (value - lastRaw) / dt
            val derivativeAlpha = smoothingAlpha(derivativeCutoff, dt)
            filteredDerivative += derivativeAlpha * (derivative - filteredDerivative)

            // Higher hand speed raises the cutoff, reducing lag during fast movement.
            val cutoff = minCutoff + beta * abs(filteredDerivative)
            val alpha = smoothingAlpha(cutoff, dt)
            filtered += alpha * (value - filtered)

            lastRaw = value
            lastTime = timestampNanos
            return filtered
        }

        private fun smoothingAlpha(cutoff: Float, dt: Float): Float {
            val tau = 1f / (2f * Math.PI.toFloat() * max(0.001f, cutoff))
            return 1f / (1f + tau / dt)
        }
    }

    private val xFilter = OneEuroFilter()
    private val yFilter = OneEuroFilter()
    private var neutralX = 0.5f
    private var neutralY = 0.5f
    private var lastX = 0f
    private var lastY = 0f
    private var lastTimestamp = 0L
    private var hasSample = false
    private var invertHorizontal = false
    private var invertVertical = false
    private var responseProfile = 1
    private var lastOrientation = Orientation(0f, 0f)
    private var awaitingReacquisition = false

    @Synchronized
    fun configureResponse(profile: Int) {
        responseProfile = profile.coerceIn(0, 2)
        val (cutoff, beta) = when (responseProfile) {
            0 -> 2.0f to 0.12f // smoother, with more filtering
            2 -> 4.5f to 0.35f // faster response during quick movements
            else -> 3.0f to 0.22f
        }
        xFilter.configure(cutoff, beta)
        yFilter.configure(cutoff, beta)
    }

    @Synchronized
    fun configure(horizontalDegrees: Float, verticalDegrees: Float, invertX: Boolean, invertY: Boolean) {
        horizontalRangeDegrees = horizontalDegrees.coerceIn(20f, 100f)
        verticalRangeDegrees = verticalDegrees.coerceIn(15f, 75f)
        invertHorizontal = invertX
        invertVertical = invertY
        xFilter.reset()
        yFilter.reset()
        hasSample = false
        lastTimestamp = 0L
    }

    @Synchronized
    fun update(x: Float, y: Float, confidence: Float, timestampNanos: Long): Orientation? {
        if (confidence < minimumConfidence || !x.isFinite() || !y.isFinite()) return null
        if (timestampNanos <= 0L) return null

        val safeX = x.coerceIn(0f, 1f)
        val safeY = y.coerceIn(0f, 1f)
        if (!hasSample || lastTimestamp == 0L || timestampNanos - lastTimestamp > 250_000_000L) {
            xFilter.reset()
            yFilter.reset()
            if (awaitingReacquisition) {
                // Re-anchor the new hand position to the last valid view orientation.
                val signedYaw = if (invertHorizontal) -lastOrientation.yaw else lastOrientation.yaw
                val signedPitch = if (invertVertical) -lastOrientation.pitch else lastOrientation.pitch
                neutralX = (safeX - signedYaw / horizontalRangeDegrees * 0.5f).coerceIn(-0.5f, 1.5f)
                neutralY = (safeY + signedPitch / verticalRangeDegrees * 0.5f).coerceIn(-0.5f, 1.5f)
                awaitingReacquisition = false
            }
            lastX = safeX
            lastY = safeY
            lastTimestamp = timestampNanos
            hasSample = true
            lastOrientation = orientationFor(safeX, safeY)
            return lastOrientation
        }

        val dt = ((timestampNanos - lastTimestamp) / 1_000_000_000f).coerceIn(0.001f, 0.1f)
        val vx = ((safeX - lastX) / dt).coerceIn(-4f, 4f)
        val vy = ((safeY - lastY) / dt).coerceIn(-4f, 4f)
        lastX = safeX
        lastY = safeY
        lastTimestamp = timestampNanos

        val lead = predictionSeconds.coerceIn(0f, 0.035f)
        val predictedX = (safeX + vx * lead).coerceIn(0f, 1f)
        val predictedY = (safeY + vy * lead).coerceIn(0f, 1f)
        val filteredX = xFilter.update(predictedX, timestampNanos)
        val filteredY = yFilter.update(predictedY, timestampNanos)
        lastOrientation = orientationFor(filteredX, filteredY)
        return lastOrientation
    }

    @Synchronized
    fun recenter(x: Float = lastX, y: Float = lastY) {
        if (!hasSample) return
        neutralX = x.coerceIn(0f, 1f)
        neutralY = y.coerceIn(0f, 1f)
        lastOrientation = Orientation(0f, 0f)
        awaitingReacquisition = false
    }

    /** Freeze the last view pose and re-anchor smoothly when a confident hand returns. */
    @Synchronized
    fun onTrackingLost() {
        if (!hasSample) return
        xFilter.reset()
        yFilter.reset()
        hasSample = false
        lastTimestamp = 0L
        awaitingReacquisition = true
    }

    @Synchronized
    fun reset() {
        xFilter.reset()
        yFilter.reset()
        hasSample = false
        lastTimestamp = 0L
        lastX = 0f
        lastY = 0f
        neutralX = 0.5f
        neutralY = 0.5f
        lastOrientation = Orientation(0f, 0f)
        awaitingReacquisition = false
    }

    private fun orientationFor(x: Float, y: Float): Orientation {
        var dx = x - neutralX
        var dy = y - neutralY
        if (invertHorizontal) dx = -dx
        if (invertVertical) dy = -dy
        if (abs(dx) < deadZone) dx = 0f
        if (abs(dy) < deadZone) dy = 0f
        val yaw = ((dx / 0.5f) * horizontalRangeDegrees).coerceIn(-horizontalRangeDegrees, horizontalRangeDegrees)
        val pitch = ((-dy / 0.5f) * verticalRangeDegrees).coerceIn(-verticalRangeDegrees, verticalRangeDegrees)
        return Orientation(yaw, pitch)
    }
}
