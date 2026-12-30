package com.stormvr

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import java.nio.ByteBuffer

/**
 * Low-latency Annex-B H.264 decoder.
 * Keeps parameter sets across access units and waits for an IDR after every
 * codec reset so a resolution/profile transition cannot feed dependent P-frames
 * into an uninitialized decoder.
 */
internal class H264SurfaceDecoder(
    private val surface: Surface,
    private val width: Int,
    private val height: Int
) : AutoCloseable {
    private var codec: MediaCodec? = null
    private var lastPresentationTimeUs = 0L
    private var cachedSps: ByteArray? = null
    private var cachedPps: ByteArray? = null
    private var waitingForKeyframe = true
    private var consecutiveInputDrops = 0

    @Synchronized
    fun decode(accessUnit: ByteArray, senderTimestampMs: Long) {
        if (accessUnit.isEmpty()) return

        val nals = splitNals(accessUnit)
        for (nal in nals) {
            if (nal.isEmpty()) continue
            when (nal[0].toInt() and 0x1f) {
                7 -> cachedSps = annexB(nal)
                8 -> cachedPps = annexB(nal)
            }
        }
        val hasIdr = nals.any { it.isNotEmpty() && (it[0].toInt() and 0x1f) == 5 }
        try {
            if (codec == null) {
                if (!hasIdr || cachedSps == null || cachedPps == null) return
                startDecoder()
            }
            if (waitingForKeyframe && !hasIdr) return

            val decoder = codec ?: return
            val inputIndex = decoder.dequeueInputBuffer(8_000)
            if (inputIndex < 0) {
                consecutiveInputDrops++
                if (consecutiveInputDrops >= 12) resetDecoder()
                return
            }
            consecutiveInputDrops = 0
            val input = decoder.getInputBuffer(inputIndex)
            if (input == null || accessUnit.size > input.capacity()) {
                decoder.queueInputBuffer(inputIndex, 0, 0, presentationTimeUs(senderTimestampMs), 0)
                if (hasIdr) resetDecoder()
                return
            }
            input.clear()
            input.put(accessUnit)
            decoder.queueInputBuffer(inputIndex, 0, accessUnit.size, presentationTimeUs(senderTimestampMs), 0)
            if (hasIdr) waitingForKeyframe = false

            val info = MediaCodec.BufferInfo()
            while (true) {
                val outputIndex = decoder.dequeueOutputBuffer(info, 0)
                if (outputIndex < 0) break
                if (Build.VERSION.SDK_INT >= 21) {
                    val renderAtNs = info.presentationTimeUs * 1_000L +
                        MediaTimeline.TARGET_BUFFER_MS * 1_000_000L
                    decoder.releaseOutputBuffer(outputIndex, renderAtNs)
                } else {
                    decoder.releaseOutputBuffer(outputIndex, true)
                }
            }
        } catch (_: IllegalStateException) {
            resetDecoder()
        } catch (_: RuntimeException) {
            resetDecoder()
        }
    }

    private fun startDecoder() {
        val sps = cachedSps ?: return
        val pps = cachedPps ?: return
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
        format.setByteBuffer("csd-0", ByteBuffer.wrap(sps))
        format.setByteBuffer("csd-1", ByteBuffer.wrap(pps))
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching { format.setInteger("low-latency", 1) }
            runCatching { format.setInteger(MediaFormat.KEY_PRIORITY, 0) }
        }
        val decoder = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            decoder.configure(format, surface, null, 0)
            decoder.start()
            codec = decoder
            waitingForKeyframe = true
            lastPresentationTimeUs = 0L
        } catch (error: Throwable) {
            runCatching { decoder.release() }
            throw error
        }
    }

    private fun resetDecoder() {
        val old = codec
        codec = null
        waitingForKeyframe = true
        consecutiveInputDrops = 0
        lastPresentationTimeUs = 0L
        try { old?.stop() } catch (_: Exception) { }
        try { old?.release() } catch (_: Exception) { }
    }

    private fun presentationTimeUs(senderTimestampMs: Long): Long {
        val dueUs = MediaTimeline.toElapsedRealtimeNanos(senderTimestampMs, 0L) / 1_000L
        lastPresentationTimeUs = maxOf(dueUs, lastPresentationTimeUs + 1L)
        return lastPresentationTimeUs
    }

    @Synchronized
    override fun close() {
        resetDecoder()
        cachedSps = null
        cachedPps = null
    }

    private fun annexB(nal: ByteArray): ByteArray = byteArrayOf(0, 0, 0, 1) + nal

    /** Returns NAL payloads without their Annex-B start codes. */
    private fun splitNals(data: ByteArray): List<ByteArray> {
        val starts = findStartCodes(data)
        if (starts.isEmpty()) return emptyList()
        val result = ArrayList<ByteArray>(starts.size)
        for (i in starts.indices) {
            val start = starts[i]
            val prefix = if (start + 2 < data.size && data[start + 2] == 1.toByte()) 3 else 4
            val payloadStart = start + prefix
            val end = if (i + 1 < starts.size) starts[i + 1] else data.size
            if (payloadStart < end) result.add(data.copyOfRange(payloadStart, end))
        }
        return result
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
