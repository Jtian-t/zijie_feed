package com.example.minifeed.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackTogglePolicyTest {
    @Test
    fun playingAndReadyTapPauses() {
        val state = FeedPlaybackState(playing = true, playWhenReady = true)

        assertEquals(PlaybackToggleAction.PAUSE, PlaybackTogglePolicy.actionFor(state))
    }

    @Test
    fun preparingAndReadyTapPauses() {
        val state = FeedPlaybackState(preparing = true, playWhenReady = true)

        assertEquals(PlaybackToggleAction.PAUSE, PlaybackTogglePolicy.actionFor(state))
    }

    @Test
    fun bufferingAndReadyTapPauses() {
        val state = FeedPlaybackState(buffering = true, playWhenReady = true)

        assertEquals(PlaybackToggleAction.PAUSE, PlaybackTogglePolicy.actionFor(state))
    }

    @Test
    fun bufferingAndPausedTapPlays() {
        val state = FeedPlaybackState(buffering = true, playWhenReady = false)

        assertEquals(PlaybackToggleAction.PLAY, PlaybackTogglePolicy.actionFor(state))
    }
}
