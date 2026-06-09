package com.example.minifeed.playback

import com.example.minifeed.data.FeedItem

data class FeedPlaybackState(
    val activeIndex: Int = -1,
    val activeResourceId: String? = null,
    val positionMs: Long = 0L,
    val bufferedPositionMs: Long = 0L,
    val fastSeekableStartMs: Long = 0L,
    val fastSeekableEndMs: Long = 0L,
    val activeAheadPreloadEndMs: Long = 0L,
    val cacheBudgetSummary: String = "",
    val durationMs: Long = 1L,
    val playing: Boolean = false,
    val playWhenReady: Boolean = true,
    val preparing: Boolean = false,
    val buffering: Boolean = false,
    val videoHeight: Int = 0,
    val speed: Float = 1f,
    val requestedSpeed: Float = 1f,
    val error: String? = null,
    val discoverySummary: String = ""
)

enum class PlaybackToggleAction {
    PLAY,
    PAUSE
}

object PlaybackTogglePolicy {
    fun actionFor(state: FeedPlaybackState): PlaybackToggleAction {
        return if (state.playWhenReady) PlaybackToggleAction.PAUSE else PlaybackToggleAction.PLAY
    }
}

data class PlaybackSnapshot(
    val index: Int,
    val resourceId: String,
    val positionMs: Long,
    val playWhenReady: Boolean,
    val speed: Float
)

data class FeedPageHandle(
    val index: Int,
    val item: FeedItem,
    val playerView: androidx.media3.ui.PlayerView
)
