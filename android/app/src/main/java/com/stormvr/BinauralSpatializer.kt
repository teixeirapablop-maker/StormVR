package com.stormvr

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Lightweight head-tracked binaural renderer.
 * Uses interaural delay, level difference and far-ear filtering; it is an HRTF approximation,
 * not an individualized measured SOFA/HRTF dataset.
 */
internal class BinauralSpatializer(private val sampleRate: Int) {
    private val delayLine = FloatArray(128)
    private var writeIndex = 0
    private var smoothedAzimuth = 0f
    private var farEarLowPass = 0f

    fun process(pcm: ByteArray, inputChannels: Int, headYawDegrees: Float, enabled: Boolean): ByteArray {
        val frameBytes = inputChannels * 2
        if (pcm.isEmpty() || frameBytes <= 0 || pcm.size % frameBytes != 0) return ByteArray(0)
        val frames = pcm.size / frameBytes
        val output = ByteArray(frames * 4)
        if (!enabled) {
            if (inputChannels == 2) return pcm
            var source = 0
            var destination = 0
            repeat(frames) {
                output[destination] = pcm[source]
                output[destination + 1] = pcm[source + 1]
                output[destination + 2] = pcm[source]
                output[destination + 3] = pcm[source + 1]
                source += 2
                destination += 4
            }
            return output
        }
        val targetAzimuth = wrapDegrees(-headYawDegrees) * (PI.toFloat() / 180f)
        var delta = targetAzimuth - smoothedAzimuth
        val pi = PI.toFloat()
        while (delta > pi) delta -= 2f * pi
        while (delta < -pi) delta += 2f * pi
        smoothedAzimuth += delta * 0.18f

        val side = sin(smoothedAzimuth).coerceIn(-1f, 1f)
        val amount = abs(side)
        val delaySamples = amount * sampleRate * 0.00065f
        val farGain = 1f - 0.48f * amount
        val farAlpha = (0.72f - 0.48f * amount).coerceIn(0.18f, 0.72f)
        val sourceBehind = cos(smoothedAzimuth) < 0f
        val rearGain = if (sourceBehind) 0.88f else 1f

        var inputOffset = 0
        var outputOffset = 0
        repeat(frames) {
            val mono = if (inputChannels == 2) {
                val left = readSample(pcm, inputOffset)
                val right = readSample(pcm, inputOffset + 2)
                (left + right) * 0.5f
            } else readSample(pcm, inputOffset)
            inputOffset += frameBytes

            delayLine[writeIndex] = mono
            var readPosition = writeIndex - delaySamples
            while (readPosition < 0f) readPosition += delayLine.size
            val base = floor(readPosition).toInt() % delayLine.size
            val next = (base + 1) % delayLine.size
            val fraction = readPosition - floor(readPosition)
            val delayed = delayLine[base] * (1f - fraction) + delayLine[next] * fraction
            writeIndex = (writeIndex + 1) % delayLine.size

            val farInput = delayed * farGain
            farEarLowPass += (farInput - farEarLowPass) * farAlpha
            val far = (if (amount < 0.01f) mono else farEarLowPass * rearGain).coerceIn(-1f, 1f)
            val near = (mono * rearGain).coerceIn(-1f, 1f)
            val leftOut = if (side >= 0f) far else near
            val rightOut = if (side >= 0f) near else far
            writeSample(output, outputOffset, leftOut)
            writeSample(output, outputOffset + 2, rightOut)
            outputOffset += 4
        }
        return output
    }

    private fun readSample(data: ByteArray, offset: Int): Float {
        val value = (data[offset].toInt() and 0xff) or (data[offset + 1].toInt() shl 8)
        return value.toShort() / 32768f
    }

    private fun writeSample(data: ByteArray, offset: Int, value: Float) {
        val sample = (value.coerceIn(-1f, 1f) * 32767f).toInt().coerceIn(-32768, 32767)
        data[offset] = (sample and 0xff).toByte()
        data[offset + 1] = ((sample shr 8) and 0xff).toByte()
    }

    private fun wrapDegrees(value: Float): Float {
        var result = value % 360f
        if (result > 180f) result -= 360f
        if (result < -180f) result += 360f
        return result
    }
}
