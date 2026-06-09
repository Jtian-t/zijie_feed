package com.example.minifeed.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeakNetworkPolicyTest {
    @Test
    fun poorBandwidthForcesLowestBitrateAndLowResolution() {
        val decision = stableDecision(bitrateEstimateBps = 500_000L, rebufferCount = 0)

        assertEquals(NetworkQuality.POOR, decision.quality)
        assertTrue(decision.forceLowestBitrate)
        assertEquals(360, decision.maxVideoHeight)
    }

    @Test
    fun goodBandwidthAllowsAdaptiveWithinDecoderBudget() {
        val decision = stableDecision(bitrateEstimateBps = 5_000_000L, rebufferCount = 0)

        assertEquals(NetworkQuality.GOOD, decision.quality)
        assertFalse(decision.forceLowestBitrate)
        assertEquals(720, decision.maxVideoHeight)
    }

    @Test
    fun repeatedRebufferOverridesGoodBandwidth() {
        val decision = stableDecision(bitrateEstimateBps = 10_000_000L, rebufferCount = 4)

        assertEquals(NetworkQuality.POOR, decision.quality)
        assertTrue(decision.forceLowestBitrate)
        assertEquals(360, decision.maxVideoHeight)
    }

    @Test
    fun moderateBandwidthCapsAt480p() {
        val decision = stableDecision(bitrateEstimateBps = 1_500_000L, rebufferCount = 0)

        assertEquals(NetworkQuality.MODERATE, decision.quality)
        assertFalse(decision.forceLowestBitrate)
        assertEquals(480, decision.maxVideoHeight)
    }

    @Test
    fun decodingStallDoesNotCountAsNetworkRebuffer() {
        val decision = stableDecision(
            bitrateEstimateBps = 10_000_000L,
            rebufferCount = 4,
            isDecodingStall = true
        )

        assertEquals(NetworkQuality.GOOD, decision.quality)
        assertFalse(decision.forceLowestBitrate)
        assertEquals(720, decision.maxVideoHeight)
    }

    private fun stableDecision(
        bitrateEstimateBps: Long,
        rebufferCount: Int,
        isDecodingStall: Boolean = false
    ): WeakNetworkDecision {
        val policy = WeakNetworkPolicy()
        var decision = policy.update(bitrateEstimateBps, rebufferCount, isDecodingStall)
        repeat(2) {
            decision = policy.update(bitrateEstimateBps, rebufferCount, isDecodingStall)
        }
        return decision
    }
}
