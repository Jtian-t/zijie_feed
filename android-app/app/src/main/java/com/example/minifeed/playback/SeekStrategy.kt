package com.example.minifeed.playback

enum class SeekMode {
    PRELOADED_SYNC,
    NETWORK_JUMP
}

data class SeekDecision(
    val targetMs: Long,
    val preloadedBoundaryMs: Long,
    val mode: SeekMode
) {
    val isWithinPreload: Boolean = mode == SeekMode.PRELOADED_SYNC
}

object SeekStrategy {
    fun decide(
        requestedPositionMs: Long,
        durationMs: Long,
        fastSeekableStartMs: Long,
        fastSeekableEndMs: Long
    ): SeekDecision {
        val duration = durationMs.coerceAtLeast(1L)
        val target = requestedPositionMs.coerceIn(0L, duration)
        val fastStart = fastSeekableStartMs.coerceIn(0L, duration)
        val fastEnd = fastSeekableEndMs.coerceIn(fastStart, duration)
        val withinPreload = target in fastStart..fastEnd
        return SeekDecision(
            targetMs = target,
            preloadedBoundaryMs = fastEnd,
            mode = if (withinPreload) SeekMode.PRELOADED_SYNC else SeekMode.NETWORK_JUMP
        )
    }
}
