package com.example.minifeed.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeakNetworkPolicyTest {
    @Test
    fun poorBandwidthForcesLowestBitrateAndLowResolution() {
        val decision = WeakNetworkPolicy().update(bitrateEstimateBps = 500_000L, rebufferCount = 0)

        assertEquals(NetworkQuality.POOR, decision.quality)
        assertTrue(decision.forceLowestBitrate)
        assertEquals(360, decision.maxVideoHeight)
    }

    @Test
    fun goodBandwidthAllowsAdaptiveWithinDecoderBudget() {
        val decision = WeakNetworkPolicy().update(bitrateEstimateBps = 5_000_000L, rebufferCount = 0)

        assertEquals(NetworkQuality.GOOD, decision.quality)
        assertFalse(decision.forceLowestBitrate)
        assertEquals(720, decision.maxVideoHeight)
    }

    @Test
    fun repeatedRebufferOverridesGoodBandwidth() {
        val decision = WeakNetworkPolicy().update(bitrateEstimateBps = 10_000_000L, rebufferCount = 2)

        assertEquals(NetworkQuality.POOR, decision.quality)
        assertTrue(decision.forceLowestBitrate)
        assertEquals(360, decision.maxVideoHeight)
    }

    @Test
    fun moderateBandwidthCapsAt480p() {
        val decision = WeakNetworkPolicy().update(bitrateEstimateBps = 1_500_000L, rebufferCount = 0)

        assertEquals(NetworkQuality.MODERATE, decision.quality)
        assertFalse(decision.forceLowestBitrate)
        assertEquals(480, decision.maxVideoHeight)
    }
}
