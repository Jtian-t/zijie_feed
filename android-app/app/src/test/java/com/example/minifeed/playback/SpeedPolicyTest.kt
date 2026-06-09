package com.example.minifeed.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedPolicyTest {
    @Test
    fun weakBandwidthCapsRequestedTwoTimesSpeed() {
        val speed = SpeedPolicy.effectiveSpeed(
            requestedSpeed = 2f,
            bandwidthEstimateBps = 369_155L,
            bufferAheadMs = 20_000L
        )

        assertEquals(1.25f, speed)
    }

    @Test
    fun lowBufferCapsRequestedTwoTimesSpeed() {
        val speed = SpeedPolicy.effectiveSpeed(
            requestedSpeed = 2f,
            bandwidthEstimateBps = 5_000_000L,
            bufferAheadMs = 5_000L
        )

        assertEquals(1.25f, speed)
    }

    @Test
    fun goodBandwidthAndBufferAllowTwoTimesSpeed() {
        val speed = SpeedPolicy.effectiveSpeed(
            requestedSpeed = 2f,
            bandwidthEstimateBps = 5_000_000L,
            bufferAheadMs = 30_000L
        )

        assertEquals(2f, speed)
    }
}
