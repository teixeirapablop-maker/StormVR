package com.stormvr

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.Surface
import java.nio.ByteBuffer

/**
 * Hardware H.264 decoder that renders directly to a SurfaceView.
 * Input packets are Annex-B access units from the SVF1 video transport.
 */
internal class H264SurfaceDecoder(
    private val surface: Surface,
    private val width: Int,
    private val height: Int
) : AutoCloseable {
    private var codec: MediaCodec? = null
    private var presentationTimeUs = 0L

    @Synchronized
    fun decode(accessUnit: ByteArray) {
        if (codec == null) {
            val parameterSets = findParameterSets(accessUnit) ?: return
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(parameterSets.first))
            format.setByteBuffer("csd-1", ByteBuffer.wrap(parameterSets.second))
            val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            decoder.configure(format, surface, null, 0)
            decoder.start()
            codec = decoder
        }

        val decoder = codec ?: return
        val inputIndex = decoder.dequeueInputBuffer(0)
        if (inputIndex >= 0) {
            val input = decoder.getInputBuffer(inputIndex) ?: return
            input.clear()
            if (accessUnit.size <= input.remaining()) {
                input.put(accessUnit)
                presentationTimeUs += 66_667L
                decoder.queueInputBuffer(inputIndex, 0, accessUnit.size, presentationTimeUs, 0)
            } else {
                decoder.queueInputBuffer(inputIndex, 0, 0, presentationTimeUs, 0)
            }
        }

        while (true) {
            val outputIndex = decoder.dequeueOutputBuffer(MediaCodec.BufferInfo(), 0)
            if (outputIndex < 0) break
            decoder.releaseOutputBuffer(outputIndex, true)
        }
    }

    @Synchronized
    override fun close() {
        try { codec?.stop() } catch (_: Exception) { }
        try { codec?.release() } catch (_: Exception) { }
        codec = null
    }

    private fun findParameterSets(data: ByteArray): Pair<ByteArray, ByteArray>? {
        val starts = findStartCodes(data)
        var sps: ByteArray? = null
        var pps: ByteArray? = null
        for (i in starts.indices) {
            val start = starts[i]
            val prefix = if (start + 3 < data.size && data[start + 2] == 1.toByte()) 3 else 4
            val end = if (i + 1 < starts.size) starts[i + 1] else data.size
            if (start + prefix >= end) continue
            when (data[start + prefix].toInt() and 0x1f) {
                7 -> sps = data.copyOfRange(start, end)
                8 -> pps = data.copyOfRange(start, end)
            }
        }
        return if (sps != null && pps != null) Pair(sps, pps) else null
    }

    private fun findStartCodes(data: ByteArray): List<Int> {
        val result = ArrayList<Int>()
        var i = 0
        while (i + 3 < data.size) {
            if (data[i] == 0.toByte() && data[i + 1] == 0.toByte() &&
                data[i + 2] == 1.toByte()) {
                result.add(i)
                i += 3
            } else if (i + 4 < data.size && data[i] == 0.toByte() &&
                data[i + 1] == 0.toByte() && data[i + 2] == 0.toByte() &&
                data[i + 3] == 1.toByte()) {
                result.add(i)
                i += 4
            } else i++
        }
        return result
    }
}
