package com.stormvr

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/** Bounded PCM queue keeps audio writes off the WebSocket callback thread. */
internal class PcmAudioPlayer {
    private var track: AudioTrack? = null
    private var sampleRate = 48000
    private var channels = 2
    private var volume = 1f
    private var muted = false
    private val queue = ArrayBlockingQueue<ByteArray>(12)
    private val running = AtomicBoolean(true)
    private val worker = Thread(::playQueuedAudio, "StormVR-Audio").apply { isDaemon = true; start() }

    @Synchronized
    fun setVolume(value: Float) {
        volume = value.coerceIn(0f, 1f)
        applyVolume()
    }

    @Synchronized
    fun setMuted(value: Boolean) {
        muted = value
        applyVolume()
    }

    private fun applyVolume() {
        track?.setVolume(if (muted) 0f else volume)
    }

    @Synchronized
    fun accept(packet: ByteArray) {
        if (packet.size < 20 || packet[0] != 83.toByte() || packet[1] != 86.toByte() ||
            packet[2] != 65.toByte() || packet[3] != 49.toByte()) return
        val header = ByteBuffer.wrap(packet, 4, 16).order(ByteOrder.LITTLE_ENDIAN)
        val rate = header.int.coerceIn(8000, 96000)
        val channelCount = header.int.coerceIn(1, 2)
        header.long
        val payloadSize = packet.size - 20
        if (payloadSize <= 0 || payloadSize % (channelCount * 2) != 0) return
        if (track == null || sampleRate != rate || channels != channelCount) {
            track?.let { runCatching { it.pause(); it.flush(); it.stop(); it.release() } }
            sampleRate = rate
            channels = channelCount
            queue.clear()
            val mask = if (channels == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
            val minimum = AudioTrack.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) return
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build())
                .setAudioFormat(AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(mask)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build())
                .setBufferSizeInBytes(maxOf(minimum * 2, sampleRate / 5 * channels * 2))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            applyVolume()
            track?.play()
        }
        val pcm = packet.copyOfRange(20, packet.size)
        if (!queue.offer(pcm)) {
            queue.poll()
            queue.offer(pcm)
        }
    }

    private fun playQueuedAudio() {
        while (running.get()) {
            try {
                val pcm = queue.take()
                val activeTrack = synchronized(this) { track }
                if (activeTrack != null && activeTrack.state == AudioTrack.STATE_INITIALIZED) {
                    var offset = 0
                    while (offset < pcm.size && running.get()) {
                        val written = activeTrack.write(pcm, offset, pcm.size - offset, AudioTrack.WRITE_BLOCKING)
                        if (written <= 0) break
                        offset += written
                    }
                }
            } catch (_: InterruptedException) {
                break
            } catch (_: Throwable) {
                // Drop a damaged audio chunk; video and tracking continue independently.
            }
        }
    }

    @Synchronized
    fun stop() {
        queue.clear()
        track?.let { runCatching { it.pause(); it.flush(); it.stop(); it.release() } }
        track = null
    }

    fun close() {
        stop()
        running.set(false)
        worker.interrupt()
    }
}
