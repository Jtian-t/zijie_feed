package com.example.minifeed.playback

import com.example.minifeed.data.SourceType
import org.junit.Assert.assertEquals
import org.junit.Test

class FastSeekableWindowStrategyTest {
    @Test
    fun hlsWindowSubtractsSegmentSafetyMargin() {
        val window = FastSeekableWindowStrategy.compute(
            durationMs = 60_000L,
            positionMs = 10_000L,
            bufferedPositionMs = 30_000L,
            sourceType = SourceType.HLS
        )

        assertEquals(10_000L, window.startMs)
        assertEquals(22_000L, window.endMs)
    }

    @Test
    fun hidesWindowWhenRemainingSafeBufferIsTooSmall() {
        val window = FastSeekableWindowStrategy.compute(
            durationMs = 60_000L,
            positionMs = 10_000L,
            bufferedPositionMs = 12_500L,
            sourceType = SourceType.MP4
        )

        assertEquals(10_000L, window.startMs)
        assertEquals(10_000L, window.endMs)
    }

    @Test
    fun clampsWindowToSafeBoundaryNearDuration() {
        val window = FastSeekableWindowStrategy.compute(
            durationMs = 20_000L,
            positionMs = 15_000L,
            bufferedPositionMs = 30_000L,
            sourceType = SourceType.MP4
        )

        assertEquals(15_000L, window.startMs)
        assertEquals(18_000L, window.endMs)
    }
}
