package com.example.minifeed.playback

import com.example.minifeed.data.SourceType

data class FastSeekableWindow(
    val startMs: Long,
    val endMs: Long
)

object FastSeekableWindowStrategy {
    fun compute(
        durationMs: Long,
        positionMs: Long,
        bufferedPositionMs: Long,
        sourceType: SourceType?
    ): FastSeekableWindow {
        val duration = durationMs.coerceAtLeast(1L)
        val position = positionMs.coerceIn(0L, duration)
        val buffered = bufferedPositionMs.coerceIn(0L, duration)
        val safetyMargin = when (sourceType) {
            SourceType.HLS -> HLS_FAST_SEEK_SAFETY_MS
            SourceType.MP4 -> MP4_FAST_SEEK_SAFETY_MS
            null -> HLS_FAST_SEEK_SAFETY_MS
        }
        val safeEnd = (buffered - safetyMargin).coerceAtLeast(position).coerceAtMost(duration)
        val visibleEnd = if (safeEnd - position >= MIN_VISIBLE_FAST_SEEK_MS) safeEnd else position
        return FastSeekableWindow(startMs = position, endMs = visibleEnd)
    }

    private const val MP4_FAST_SEEK_SAFETY_MS = 2_000L
    private const val HLS_FAST_SEEK_SAFETY_MS = 8_000L
    private const val MIN_VISIBLE_FAST_SEEK_MS = 1_500L
}
