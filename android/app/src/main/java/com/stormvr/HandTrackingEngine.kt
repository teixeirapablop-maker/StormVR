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
    private var calibratedMinX = 0.15f
    private var calibratedMaxX = 0.85f
    private var calibratedMinY = 0.15f
    private var calibratedMaxY = 0.85f
    private var hasSpatialCalibration = false
    private var lastX = 0f
    private var lastY = 0f
    private var lastTimestamp = 0L
    private var hasSample = false
    private var invertHorizontal = false
    private var invertVertical = false
    private var responseProfile = 1
    private var velocityX = 0f
    private var velocityY = 0f
    private var lastOutputTimestamp = 0L
    private var maximumAngularSpeed = 360f
    private var yawOffset = 0f
    private var pitchOffset = 0f
    private var lastOrientation = Orientation(0f, 0f)
    private var awaitingReacquisition = false

    @Synchronized
    fun configureResponse(profile: Int) {
        responseProfile = profile.coerceIn(0, 2)
        val (cutoff, beta, slewRate) = when (responseProfile) {
            0 -> Triple(2.0f, 0.12f, 220f) // prioritize stability
            2 -> Triple(4.5f, 0.35f, 540f) // allow fast view turns
            else -> Triple(3.0f, 0.22f, 360f)
        }
        maximumAngularSpeed = slewRate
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
        velocityX = 0f
        velocityY = 0f
        lastOutputTimestamp = 0L
        yawOffset = 0f
        pitchOffset = 0f
        lastOrientation = Orientation(0f, 0f)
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
                // Re-anchor at the current palm position and carry the last view pose as an offset.
                // This works with both default and measured spatial bounds without a coordinate jump.
                neutralX = safeX
                neutralY = safeY
                yawOffset = lastOrientation.yaw
                pitchOffset = lastOrientation.pitch
                awaitingReacquisition = false
            }
            lastX = safeX
            lastY = safeY
            lastTimestamp = timestampNanos
            hasSample = true
            velocityX = 0f
            velocityY = 0f
            lastOutputTimestamp = timestampNanos
            lastOrientation = orientationFor(safeX, safeY)
            return lastOrientation
        }

        val dt = ((timestampNanos - lastTimestamp) / 1_000_000_000f).coerceIn(0.001f, 0.1f)
        val rawVx = ((safeX - lastX) / dt).coerceIn(-2.5f, 2.5f)
        val rawVy = ((safeY - lastY) / dt).coerceIn(-2.5f, 2.5f)
        // Smooth the velocity estimate so camera landmark noise is not amplified by prediction.
        val velocityAlpha = (dt / (0.045f + dt)).coerceIn(0.08f, 0.7f)
        velocityX += velocityAlpha * (rawVx - velocityX)
        velocityY += velocityAlpha * (rawVy - velocityY)
        lastX = safeX
        lastY = safeY
        lastTimestamp = timestampNanos

        val lead = predictionSeconds.coerceIn(0f, 0.018f)
        val predictedX = (safeX + velocityX * lead).coerceIn(0f, 1f)
        val predictedY = (safeY + velocityY * lead).coerceIn(0f, 1f)
        val filteredX = xFilter.update(predictedX, timestampNanos)
        val filteredY = yFilter.update(predictedY, timestampNanos)
        val target = orientationFor(filteredX, filteredY)
        val outputDt = if (lastOutputTimestamp > 0L) {
            ((timestampNanos - lastOutputTimestamp) / 1_000_000_000f).coerceIn(0.001f, 0.1f)
        } else dt
        val maximumStep = maximumAngularSpeed * outputDt
        lastOrientation = Orientation(
            lastOrientation.yaw + (target.yaw - lastOrientation.yaw).coerceIn(-maximumStep, maximumStep),
            lastOrientation.pitch + (target.pitch - lastOrientation.pitch).coerceIn(-maximumStep, maximumStep)
        )
        lastOutputTimestamp = timestampNanos
        return lastOrientation
    }

    /** Apply measured normalized camera bounds captured by the guided five-point calibration. */
    @Synchronized
    fun configureSpatialBounds(centerX: Float, centerY: Float, minX: Float, maxX: Float, minY: Float, maxY: Float) {
        val safeMinX = minX.coerceIn(0f, 0.95f)
        val safeMaxX = maxX.coerceIn(0.05f, 1f)
        val safeMinY = minY.coerceIn(0f, 0.95f)
        val safeMaxY = maxY.coerceIn(0.05f, 1f)
        if (safeMaxX - safeMinX < 0.08f || safeMaxY - safeMinY < 0.08f ||
            centerX <= safeMinX || centerX >= safeMaxX || centerY <= safeMinY || centerY >= safeMaxY) return
        neutralX = centerX.coerceIn(safeMinX + 0.01f, safeMaxX - 0.01f)
        neutralY = centerY.coerceIn(safeMinY + 0.01f, safeMaxY - 0.01f)
        calibratedMinX = safeMinX
        calibratedMaxX = safeMaxX
        calibratedMinY = safeMinY
        calibratedMaxY = safeMaxY
        hasSpatialCalibration = true
        xFilter.reset(); yFilter.reset(); hasSample = false; lastTimestamp = 0L
        velocityX = 0f; velocityY = 0f; lastOutputTimestamp = 0L
        yawOffset = 0f
        pitchOffset = 0f
        lastOrientation = Orientation(0f, 0f)
    }

    @Synchronized
    fun clearSpatialCalibration() {
        hasSpatialCalibration = false
        calibratedMinX = 0.15f; calibratedMaxX = 0.85f
        calibratedMinY = 0.15f; calibratedMaxY = 0.85f
        neutralX = 0.5f; neutralY = 0.5f
        yawOffset = 0f; pitchOffset = 0f
        xFilter.reset(); yFilter.reset(); hasSample = false; lastTimestamp = 0L
        velocityX = 0f; velocityY = 0f; lastOutputTimestamp = 0L
        lastOrientation = Orientation(0f, 0f)
    }

    @Synchronized
    fun recenter(x: Float = lastX, y: Float = lastY) {
        if (!hasSample) return
        neutralX = x.coerceIn(0f, 1f)
        neutralY = y.coerceIn(0f, 1f)
        yawOffset = 0f
        pitchOffset = 0f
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
        velocityX = 0f
        velocityY = 0f
        lastOutputTimestamp = 0L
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
        velocityX = 0f
        velocityY = 0f
        lastOutputTimestamp = 0L
        neutralX = 0.5f
        neutralY = 0.5f
        yawOffset = 0f
        pitchOffset = 0f
        lastOrientation = Orientation(0f, 0f)
        awaitingReacquisition = false
    }

    private fun softDeadZone(value: Float, zone: Float): Float {
        val magnitude = abs(value)
        if (magnitude <= zone) return 0f
        return kotlin.math.sign(value) * ((magnitude - zone) / (1f - zone)).coerceIn(0f, 1f)
    }

    private fun orientationFor(x: Float, y: Float): Orientation {
        var dx = if (hasSpatialCalibration) {
            val extent = if (x < neutralX) neutralX - calibratedMinX else calibratedMaxX - neutralX
            (x - neutralX) / extent.coerceAtLeast(0.04f) * 0.5f
        } else (x - neutralX) * 2f
        var dy = if (hasSpatialCalibration) {
            val extent = if (y < neutralY) neutralY - calibratedMinY else calibratedMaxY - neutralY
            (y - neutralY) / extent.coerceAtLeast(0.04f) * 0.5f
        } else (y - neutralY) * 2f
        if (invertHorizontal) dx = -dx
        if (invertVertical) dy = -dy
        dx = softDeadZone(dx, deadZone)
        dy = softDeadZone(dy, deadZone)
        val yaw = (dx * horizontalRangeDegrees).coerceIn(-horizontalRangeDegrees, horizontalRangeDegrees)
        val pitch = (-dy * verticalRangeDegrees).coerceIn(-verticalRangeDegrees, verticalRangeDegrees)
        return Orientation(
            (yaw + yawOffset).coerceIn(-horizontalRangeDegrees, horizontalRangeDegrees),
            (pitch + pitchOffset).coerceIn(-verticalRangeDegrees, verticalRangeDegrees)
        )
    }
}
