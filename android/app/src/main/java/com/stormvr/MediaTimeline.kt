package com.stormvr

import android.os.SystemClock
import kotlin.math.abs

/** Maps the Windows host clock onto this phone's monotonic presentation clock. */
internal object MediaTimeline {
    const val TARGET_BUFFER_MS = 120L
    @Volatile private var hostAheadOfPhoneMs = 0.0
    @Volatile private var hasClockSync = false

    fun updateHostClockOffset(offsetMs: Double, roundTripMs: Long) {
        if (!offsetMs.isFinite() || roundTripMs !in 0L..500L) return
        val bounded = offsetMs.coerceIn(-86_400_000.0, 86_400_000.0)
        if (!hasClockSync) {
            hostAheadOfPhoneMs = bounded
            hasClockSync = true
        } else {
            val error = bounded - hostAheadOfPhoneMs
            // Smooth ordinary drift; allow a larger correction only when the estimate is credible.
            val alpha = if (roundTripMs < 80L) 0.18 else 0.06
            hostAheadOfPhoneMs += error.coerceIn(-25.0, 25.0) * alpha
        }
    }

    fun hostClockOffsetMs(): Double = hostAheadOfPhoneMs

    fun toElapsedRealtimeNanos(hostTimestampMs: Long, extraDelayMs: Long = TARGET_BUFFER_MS): Long {
        val phoneWallMs = hostTimestampMs - hostAheadOfPhoneMs
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val phoneElapsedMs = phoneWallMs + (nowElapsed - nowWall)
        return (phoneElapsedMs + extraDelayMs).toLong().coerceAtLeast(0L) * 1_000_000L
    }
}
