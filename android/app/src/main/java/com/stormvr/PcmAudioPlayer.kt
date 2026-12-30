package com.stormvr

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.PlaybackParams
import android.os.Build
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Timestamp-aware bounded PCM playback. */
internal class PcmAudioPlayer {
    private data class AudioChunk(val timestampMs: Long, val pcm: ByteArray)
    private var track: AudioTrack? = null
    private var sampleRate = 48000
    private var channels = 2
    private var volume = 1f
    private var muted = false
    private var lastPlaybackSpeed = 1f
    @Volatile private var spatialAudioEnabled = false
    @Volatile private var headYawDegrees = 0f
    private var spatializer: BinauralSpatializer? = null
    private val queue = ArrayBlockingQueue<AudioChunk>(12)
    private val running = AtomicBoolean(true)
    private val worker = Thread(::playQueuedAudio, "StormVR-Audio").apply { isDaemon = true; start() }

    @Synchronized fun setVolume(value: Float) { volume = value.coerceIn(0f, 1f); applyVolume() }
    @Synchronized fun setMuted(value: Boolean) { muted = value; applyVolume() }
    fun setSpatialAudioEnabled(value: Boolean) { spatialAudioEnabled = value }
    fun setHeadYaw(value: Float) { headYawDegrees = value }
    private fun applyVolume() { track?.setVolume(if (muted) 0f else volume) }

    @Synchronized
    fun accept(packet: ByteArray) {
        if (packet.size < 20 || packet[0] != 83.toByte() || packet[1] != 86.toByte() ||
            packet[2] != 65.toByte() || packet[3] != 49.toByte()) return
        val header = ByteBuffer.wrap(packet, 4, 16).order(ByteOrder.LITTLE_ENDIAN)
        val rate = header.int.coerceIn(8000, 96000)
        val channelCount = header.int.coerceIn(1, 2)
        val timestampMs = header.long
        val payloadSize = packet.size - 20
        if (timestampMs <= 0L || payloadSize <= 0 || payloadSize % (channelCount * 2) != 0) return
        if (track == null || sampleRate != rate || channels != channelCount) {
            track?.let { runCatching { it.pause(); it.flush(); it.stop(); it.release() } }
            sampleRate = rate
            channels = channelCount
            lastPlaybackSpeed = 1f
            queue.clear()
            val mask = AudioFormat.CHANNEL_OUT_STEREO
            spatializer = BinauralSpatializer(sampleRate)
            val minimum = AudioTrack.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
            if (minimum <= 0) return
            track = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(sampleRate).setChannelMask(mask)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(maxOf(minimum, sampleRate / 20 * 2 * 2))
                .setTransferMode(AudioTrack.MODE_STREAM).build()
            applyVolume()
            track?.play()
        }
        val chunk = AudioChunk(timestampMs, packet.copyOfRange(20, packet.size))
        if (!queue.offer(chunk)) { queue.poll(); queue.offer(chunk) }
    }

    private fun playQueuedAudio() {
        while (running.get()) {
            try {
                val chunk = queue.poll(100, TimeUnit.MILLISECONDS) ?: continue
                val dueNs = MediaTimeline.toElapsedRealtimeNanos(chunk.timestampMs)
                val waitMs = (dueNs - SystemClock.elapsedRealtimeNanos()) / 1_000_000L
                if (waitMs > 0L) Thread.sleep(waitMs.coerceAtMost(250L))
                if (SystemClock.elapsedRealtimeNanos() - dueNs > 180_000_000L) continue
                val activeTrack = synchronized(this) { track }
                if (activeTrack != null && activeTrack.state == AudioTrack.STATE_INITIALIZED) {
                    adjustClockDrift(activeTrack)
                    val outputPcm = spatializer?.process(chunk.pcm, channels, headYawDegrees, spatialAudioEnabled) ?: chunk.pcm
                    var offset = 0
                    while (offset < outputPcm.size && running.get()) {
                        val written = activeTrack.write(outputPcm, offset, outputPcm.size - offset, AudioTrack.WRITE_BLOCKING)
                        if (written <= 0) break
                        offset += written
                    }
                }
            } catch (_: InterruptedException) { break }
            catch (_: Throwable) { /* Drop damaged audio; video and tracking continue. */ }
        }
    }

    private fun adjustClockDrift(activeTrack: AudioTrack) {
        if (Build.VERSION.SDK_INT < 23) return
        val queued = queue.size
        val correction = ((queued - 2) * 0.001f).coerceIn(-0.003f, 0.003f)
        val targetSpeed = 1f + correction
        if (kotlin.math.abs(targetSpeed - lastPlaybackSpeed) >= 0.0005f) {
            runCatching {
                activeTrack.playbackParams = PlaybackParams().setSpeed(targetSpeed).setPitch(1f)
                lastPlaybackSpeed = targetSpeed
            }
        }
    }

    @Synchronized fun stop() {
        queue.clear()
        track?.let { runCatching { it.pause(); it.flush(); it.stop(); it.release() } }
        track = null
        spatializer = null
        lastPlaybackSpeed = 1f
    }
    fun close() { stop(); running.set(false); worker.interrupt() }
}
