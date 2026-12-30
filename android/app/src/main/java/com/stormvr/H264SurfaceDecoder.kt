package com.stormvr

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.view.Surface
import java.nio.ByteBuffer

/**
 * Low-latency H.264 decoder that renders directly to a SurfaceView.
 * Input packets are Annex-B access units from the SVF1 video transport.
 */
internal class H264SurfaceDecoder(
    private val surface: Surface,
    private val width: Int,
    private val height: Int
) : AutoCloseable {
    private var codec: MediaCodec? = null
    private var lastPresentationTimeUs = 0L

    @Synchronized
    fun decode(accessUnit: ByteArray, senderTimestampMs: Long) {
        if (accessUnit.isEmpty()) return
        if (codec == null) {
            val parameterSets = findParameterSets(accessUnit) ?: return
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
            format.setByteBuffer("csd-0", ByteBuffer.wrap(parameterSets.first))
            format.setByteBuffer("csd-1", ByteBuffer.wrap(parameterSets.second))
            // Ask Android's decoder for its low-latency path where supported.
            if (Build.VERSION.SDK_INT >= 30) {
                runCatching { format.setInteger("low-latency", 1) }
                runCatching { format.setInteger(MediaFormat.KEY_PRIORITY, 0) }
            }
            val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            decoder.configure(format, surface, null, 0)
            decoder.start()
            codec = decoder
        }

        val decoder = codec ?: return
        // Wait briefly for an input slot. If still busy, drop this frame rather
        // than queueing stale desktop frames and increasing motion-to-photon delay.
        val inputIndex = decoder.dequeueInputBuffer(8_000)
        if (inputIndex >= 0) {
            val input = decoder.getInputBuffer(inputIndex)
            if (input == null) {
                decoder.queueInputBuffer(inputIndex, 0, 0, presentationTimeUs(senderTimestampMs), 0)
            } else {
                input.clear()
                if (accessUnit.size <= input.remaining()) {
                    input.put(accessUnit)
                    decoder.queueInputBuffer(inputIndex, 0, accessUnit.size, presentationTimeUs(senderTimestampMs), 0)
                } else {
                    decoder.queueInputBuffer(inputIndex, 0, 0, presentationTimeUs(senderTimestampMs), 0)
                }
            }
        }

        val info = MediaCodec.BufferInfo()
        while (true) {
            val outputIndex = decoder.dequeueOutputBuffer(info, 0)
            if (outputIndex < 0) break
            val renderAtNs = info.presentationTimeUs * 1_000L + MediaTimeline.TARGET_BUFFER_MS * 1_000_000L
            decoder.releaseOutputBuffer(outputIndex, renderAtNs)
        }
    }

    private fun presentationTimeUs(senderTimestampMs: Long): Long {
        val dueUs = MediaTimeline.toElapsedRealtimeNanos(senderTimestampMs, 0L) / 1_000L
        lastPresentationTimeUs = maxOf(dueUs, lastPresentationTimeUs + 1L)
        return lastPresentationTimeUs
    }

    @Synchronized
    override fun close() {
        try { codec?.stop() } catch (_: Exception) { }
        try { codec?.release() } catch (_: Exception) { }
        codec = null
        lastPresentationTimeUs = 0L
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
