package com.example.minifeed.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekStrategyTest {
    @Test
    fun decideUsesSyncSeekWhenTargetIsInsideFastSeekableRange() {
        val decision = SeekStrategy.decide(
            requestedPositionMs = 8_000L,
            durationMs = 30_000L,
            fastSeekableStartMs = 5_000L,
            fastSeekableEndMs = 10_000L
        )

        assertEquals(8_000L, decision.targetMs)
        assertEquals(10_000L, decision.preloadedBoundaryMs)
        assertEquals(SeekMode.PRELOADED_SYNC, decision.mode)
        assertTrue(decision.isWithinPreload)
    }

    @Test
    fun decideUsesJumpSeekWhenTargetIsPastFastSeekableRange() {
        val decision = SeekStrategy.decide(
            requestedPositionMs = 18_000L,
            durationMs = 30_000L,
            fastSeekableStartMs = 5_000L,
            fastSeekableEndMs = 10_000L
        )

        assertEquals(18_000L, decision.targetMs)
        assertEquals(10_000L, decision.preloadedBoundaryMs)
        assertEquals(SeekMode.NETWORK_JUMP, decision.mode)
    }

    @Test
    fun decideUsesJumpSeekWhenTargetIsBeforeFastSeekableRange() {
        val decision = SeekStrategy.decide(
            requestedPositionMs = 2_000L,
            durationMs = 30_000L,
            fastSeekableStartMs = 5_000L,
            fastSeekableEndMs = 10_000L
        )

        assertEquals(2_000L, decision.targetMs)
        assertEquals(10_000L, decision.preloadedBoundaryMs)
        assertEquals(SeekMode.NETWORK_JUMP, decision.mode)
    }

    @Test
    fun decideClampsTargetAndFastSeekableBoundaryToDuration() {
        val decision = SeekStrategy.decide(
            requestedPositionMs = 45_000L,
            durationMs = 30_000L,
            fastSeekableStartMs = 10_000L,
            fastSeekableEndMs = 40_000L
        )

        assertEquals(30_000L, decision.targetMs)
        assertEquals(30_000L, decision.preloadedBoundaryMs)
        assertEquals(SeekMode.PRELOADED_SYNC, decision.mode)
    }
}
