package com.example.minifeed.playback

object SpeedPolicy {
    fun effectiveSpeed(
        requestedSpeed: Float,
        bandwidthEstimateBps: Long?,
        bufferAheadMs: Long
    ): Float {
        if (requestedSpeed <= 1.01f) return 1f
        val bandwidth = bandwidthEstimateBps ?: Long.MAX_VALUE
        return when {
            bandwidth < SPEED_2X_MIN_BANDWIDTH_BPS || bufferAheadMs < SPEED_2X_MIN_BUFFER_MS -> 1.25f
            bandwidth < SPEED_2X_GOOD_BANDWIDTH_BPS || bufferAheadMs < SPEED_2X_GOOD_BUFFER_MS -> 1.5f
            else -> requestedSpeed.coerceAtMost(2f)
        }
    }

    private const val SPEED_2X_MIN_BANDWIDTH_BPS = 1_200_000L
    private const val SPEED_2X_GOOD_BANDWIDTH_BPS = 2_500_000L
    private const val SPEED_2X_MIN_BUFFER_MS = 12_000L
    private const val SPEED_2X_GOOD_BUFFER_MS = 25_000L
}
