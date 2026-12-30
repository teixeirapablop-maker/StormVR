package com.stormvr

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Receives SVA1 PCM16 packets and plays desktop audio with a low-latency streaming AudioTrack. */
internal class PcmAudioPlayer {
    private var track: AudioTrack? = null
    private var sampleRate = 48000
    private var channels = 2

    @Synchronized
    fun accept(packet: ByteArray) {
        if (packet.size < 16 || packet[0] != 83.toByte() || packet[1] != 86.toByte() ||
            packet[2] != 65.toByte() || packet[3] != 49.toByte()) return
        val header = ByteBuffer.wrap(packet, 4, 12).order(ByteOrder.LITTLE_ENDIAN)
        val rate = header.int.coerceIn(8000, 96000)
        val channelCount = header.int.coerceIn(1, 2)
        header.long
        val payloadSize = packet.size - 16
        if (payloadSize <= 0 || payloadSize % (channelCount * 2) != 0) return
        if (track == null || sampleRate != rate || channels != channelCount) {
            stop()
            sampleRate = rate
            channels = channelCount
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
            track?.play()
        }
        track?.write(packet, 16, payloadSize, AudioTrack.WRITE_NON_BLOCKING)
    }

    @Synchronized
    fun stop() {
        track?.let {
            runCatching { it.pause(); it.flush(); it.stop(); it.release() }
        }
        track = null
    }
}
