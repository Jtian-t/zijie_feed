package com.example.minifeed.playback

enum class NetworkQuality {
    UNKNOWN,
    POOR,
    MODERATE,
    GOOD
}

data class WeakNetworkDecision(
    val quality: NetworkQuality,
    val forceLowestBitrate: Boolean,
    val maxVideoHeight: Int,
    val reason: String
)

class WeakNetworkPolicy {
    private var effectiveQuality = NetworkQuality.UNKNOWN
    private var consecutiveSamples = 0
    private var lastRawQuality = NetworkQuality.UNKNOWN

    /**
     * @param bitrateEstimateBps  current bandwidth estimate in bits per second
     * @param rebufferCount       number of rebuffers in current window
     * @param isDecodingStall     true when rebuffer happened despite sufficient buffer ahead (decoder issue, not network)
     */
    fun update(
        bitrateEstimateBps: Long,
        rebufferCount: Int,
        isDecodingStall: Boolean
    ): WeakNetworkDecision {
        val rawQuality = assessRawQuality(bitrateEstimateBps, rebufferCount, isDecodingStall)

        if (rawQuality == lastRawQuality) {
            consecutiveSamples++
        } else {
            lastRawQuality = rawQuality
            consecutiveSamples = 1
        }

        val threshold = when {
            rawQuality.ordinal > effectiveQuality.ordinal -> UPGRADE_SAMPLES
            rawQuality.ordinal < effectiveQuality.ordinal -> DOWNGRADE_SAMPLES
            else -> 0
        }

        if (consecutiveSamples >= threshold) {
            effectiveQuality = rawQuality
        }

        return decisionForQuality(effectiveQuality)
    }

    /** Call after a variant switch completes to prevent immediate re-evaluation churn. */
    fun onVariantSwitch() {
        consecutiveSamples = 0
        lastRawQuality = effectiveQuality
    }

    private fun assessRawQuality(
        bitrateEstimateBps: Long,
        rebufferCount: Int,
        isDecodingStall: Boolean
    ): NetworkQuality {
        val networkRebuffers = if (isDecodingStall) 0 else rebufferCount
        return when {
            networkRebuffers >= REBUFFER_POOR_THRESHOLD -> NetworkQuality.POOR
            bitrateEstimateBps in 1 until POOR_BANDWIDTH_BPS -> NetworkQuality.POOR
            bitrateEstimateBps in POOR_BANDWIDTH_BPS until GOOD_BANDWIDTH_BPS -> NetworkQuality.MODERATE
            bitrateEstimateBps >= GOOD_BANDWIDTH_BPS -> NetworkQuality.GOOD
            else -> effectiveQuality
        }
    }

    private fun decisionForQuality(quality: NetworkQuality): WeakNetworkDecision = when (quality) {
        NetworkQuality.POOR -> WeakNetworkDecision(
            quality = quality,
            forceLowestBitrate = true,
            maxVideoHeight = 360,
            reason = "poor bandwidth or repeated rebuffer"
        )
        NetworkQuality.MODERATE -> WeakNetworkDecision(
            quality = quality,
            forceLowestBitrate = false,
            maxVideoHeight = 480,
            reason = "moderate bandwidth"
        )
        NetworkQuality.GOOD -> WeakNetworkDecision(
            quality = quality,
            forceLowestBitrate = false,
            maxVideoHeight = 720,
            reason = "good bandwidth, capped by decoder budget"
        )
        NetworkQuality.UNKNOWN -> WeakNetworkDecision(
            quality = quality,
            forceLowestBitrate = true,
            maxVideoHeight = 360,
            reason = "waiting for bandwidth estimate"
        )
    }

    private companion object {
        const val POOR_BANDWIDTH_BPS = 600_000L
        const val GOOD_BANDWIDTH_BPS = 3_000_000L
        const val REBUFFER_POOR_THRESHOLD = 4
        const val UPGRADE_SAMPLES = 3
        const val DOWNGRADE_SAMPLES = 2
    }
}
