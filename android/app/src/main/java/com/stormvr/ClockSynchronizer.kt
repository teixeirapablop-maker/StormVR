package com.stormvr

import android.os.SystemClock
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Four-timestamp clock-offset estimator (phone -> Windows host). */
internal class ClockSynchronizer {
    private data class Probe(val wallSentMs: Long, val elapsedSentMs: Long)
    private val nextId = AtomicLong(1L)
    private val pending = ConcurrentHashMap<Long, Probe>()

    fun createRequest(): JSONObject {
        val id = nextId.getAndIncrement()
        val wall = System.currentTimeMillis()
        pending[id] = Probe(wall, SystemClock.elapsedRealtime())
        // Bound stale probes if a host stops responding.
        if (pending.size > 16) {
            val oldest = pending.keys.minOrNull()
            if (oldest != null) pending.remove(oldest)
        }
        return JSONObject()
            .put("version", 1)
            .put("type", "clock_sync_request")
            .put("syncId", id)
            .put("clientSendMs", wall)
    }

    fun acceptResponse(message: JSONObject): Pair<Double, Long>? {
        val id = message.optLong("syncId", -1L)
        val probe = pending.remove(id) ?: return null
        val hostReceive = message.optLong("hostReceiveMs", 0L)
        val hostSend = message.optLong("hostSendMs", 0L)
        val clientReceive = System.currentTimeMillis()
        val elapsedRoundTrip = SystemClock.elapsedRealtime() - probe.elapsedSentMs
        if (hostReceive <= 0L || hostSend < hostReceive || elapsedRoundTrip < 0L) return null
        val hostProcessing = hostSend - hostReceive
        val networkRoundTrip = elapsedRoundTrip - hostProcessing
        if (networkRoundTrip !in 0L..500L) return null

        // NTP-style estimate: positive means the Windows host clock is ahead.
        val offset = ((hostReceive - probe.wallSentMs) + (hostSend - clientReceive)) / 2.0
        if (!offset.isFinite()) return null
        MediaTimeline.updateHostClockOffset(offset, networkRoundTrip)
        return offset to networkRoundTrip
    }

    fun clear() = pending.clear()
}
