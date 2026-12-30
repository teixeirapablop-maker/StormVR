package com.stormvr

import android.os.SystemClock

/** Maps sender UTC timestamps onto this device's monotonic clock. */
internal object MediaTimeline {
    const val TARGET_BUFFER_MS = 120L

    fun toElapsedRealtimeNanos(senderTimestampMs: Long, extraDelayMs: Long = TARGET_BUFFER_MS): Long {
        val nowWall = System.currentTimeMillis()
        val nowElapsed = SystemClock.elapsedRealtime()
        val senderElapsedMs = senderTimestampMs + (nowElapsed - nowWall)
        return (senderElapsedMs + extraDelayMs).coerceAtLeast(0L) * 1_000_000L
    }
}
