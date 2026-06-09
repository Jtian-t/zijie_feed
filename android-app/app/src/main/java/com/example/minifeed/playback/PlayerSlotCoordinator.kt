package com.example.minifeed.playback

import android.content.Context
import com.example.minifeed.data.FeedItem
import com.example.minifeed.media.Media3CacheManager
import com.example.minifeed.metrics.MetricsReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class PlayerSlotCoordinator(
    context: Context,
    private val feedItems: List<FeedItem>,
    cacheManager: Media3CacheManager,
    private val metrics: MetricsReporter,
    discoverySummary: String
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val player = Media3MiniPlayer(context, cacheManager, metrics)
    private val preloader = Media3PreloadController(cacheManager, metrics)
    private val attachedPages = mutableMapOf<Int, FeedPageHandle>()
    private val mutableState = MutableStateFlow(FeedPlaybackState(discoverySummary = discoverySummary))

    val state: StateFlow<FeedPlaybackState> = mutableState
    private var activeIndex = -1
    private var snapshot: PlaybackSnapshot? = null
    private var userPaused = false
    private var latestPreloadStatus = PreloadStatus()

    init {
        scope.launch {
            player.state.collect { playerState ->
                preloader.onPlaybackBusyChanged(playerState.preparing || playerState.buffering)
                feedItems.getOrNull(activeIndex)?.let { activeItem ->
                    preloader.setActiveBufferWindow(
                        positionMs = playerState.positionMs,
                        bufferedPositionMs = playerState.bufferedPositionMs
                    )
                    preloader.setCurrentVariantHeight(playerState.videoHeight)
                    preloader.onActivePlaybackProgress(
                        resource = activeItem.resource,
                        positionMs = playerState.positionMs,
                        bufferedPositionMs = playerState.bufferedPositionMs
                    )
                }
                mutableState.value = mutableState.value.copy(
                    activeResourceId = playerState.activeResourceId,
                    positionMs = playerState.positionMs,
                    bufferedPositionMs = playerState.bufferedPositionMs,
                    fastSeekableStartMs = playerState.fastSeekableStartMs,
                    fastSeekableEndMs = playerState.fastSeekableEndMs,
                    activeAheadPreloadEndMs = latestPreloadStatus.activeAheadEndMs,
                    durationMs = playerState.durationMs,
                    playing = playerState.playing,
                    playWhenReady = playerState.playWhenReady,
                    preparing = playerState.preparing,
                    buffering = playerState.buffering,
                    speed = playerState.speed,
                    requestedSpeed = playerState.requestedSpeed,
                    error = playerState.error
                )
            }
        }
        scope.launch {
            preloader.status.collect { status ->
                latestPreloadStatus = status
                mutableState.value = mutableState.value.copy(
                    activeAheadPreloadEndMs = status.activeAheadEndMs,
                    cacheBudgetSummary = status.cacheBudget?.let { budget ->
                        "cache mem=${budget.heapUsedBytes / MB}MB peak=${budget.peakHeapUsedBytes / MB}MB l1=${budget.memoryTierBytes / MB}MB"
                    }.orEmpty()
                )
            }
        }
        player.onFatalPlaybackError = { resourceId, errorMsg ->
            metrics.playback(
                com.example.minifeed.metrics.PlaybackMetric(
                    event = "fatal_skip",
                    itemId = resourceId,
                    detail = "auto-skip due to $errorMsg"
                )
            )
            skipToNext()
        }
    }

    fun skipToNext() {
        val nextIndex = activeIndex + 1
        if (nextIndex in feedItems.indices) {
            val handle = attachedPages[nextIndex]
            if (handle != null) {
                selectPage(nextIndex, reason = "fatal-error-skip")
            }
        }
    }

    fun attachPage(handle: FeedPageHandle) {
        attachedPages[handle.index] = handle
        if (handle.index == activeIndex) {
            player.rebind(handle.playerView)
        }
    }

    fun detachPage(index: Int) {
        attachedPages.remove(index)
    }

    fun selectPage(index: Int, reason: String) {
        if (index !in feedItems.indices) return
        val handle = attachedPages[index] ?: return
        val item = feedItems[index]
        activeIndex = index
        userPaused = false
        val restore = snapshot?.takeIf { it.index == index && it.resourceId == item.resource.id }
        val startPosition = restore?.positionMs ?: 0L
        val shouldPlay = restore?.playWhenReady ?: true
        val speed = restore?.speed ?: 1f
        mutableState.value = mutableState.value.copy(
            activeIndex = index,
            activeResourceId = item.resource.id,
            positionMs = startPosition,
            bufferedPositionMs = startPosition,
            fastSeekableStartMs = startPosition,
            fastSeekableEndMs = startPosition,
            activeAheadPreloadEndMs = startPosition,
            durationMs = item.resource.durationMs,
            preparing = true,
            buffering = false,
            playing = false,
            playWhenReady = shouldPlay,
            speed = speed,
            error = null
        )
        player.prepare(item.resource, handle.playerView, startPosition, shouldPlay, speed)
        scope.launch {
            kotlinx.coroutines.delay(NEXT_ITEM_PRELOAD_DELAY_MS)
            if (activeIndex == index) {
                preloader.onActiveItemChanged(index, feedItems)
            }
        }
        metrics.playback(
            com.example.minifeed.metrics.PlaybackMetric(
                event = "page_selected",
                itemId = item.resource.id,
                detail = reason
            )
        )
    }

    fun togglePlayback() {
        when (PlaybackTogglePolicy.actionFor(mutableState.value)) {
            PlaybackToggleAction.PAUSE -> {
                userPaused = true
                player.pause()
            }
            PlaybackToggleAction.PLAY -> {
                userPaused = false
                player.play()
            }
        }
    }

    fun seekTo(positionMs: Long) {
        player.seekTo(positionMs)
    }

    fun setSpeed(speed: Float) {
        player.setSpeed(speed)
    }

    fun onBackgrounded() {
        snapshot = player.snapshot(activeIndex)
        metrics.playback(
            com.example.minifeed.metrics.PlaybackMetric(
                event = "background_release",
                itemId = snapshot?.resourceId,
                positionMs = snapshot?.positionMs,
                detail = "playWhenReady=${snapshot?.playWhenReady} speed=${snapshot?.speed}"
            )
        )
        player.release()
        mutableState.value = mutableState.value.copy(
            playing = false,
            playWhenReady = false,
            buffering = false,
            preparing = false
        )
        scope.launch { preloader.cancel() }
    }

    fun onForegrounded() {
        val restore = snapshot ?: return
        val attached = attachedPages[restore.index] ?: return
        metrics.playback(
            com.example.minifeed.metrics.PlaybackMetric(
                event = "foreground_restore",
                itemId = restore.resourceId,
                positionMs = restore.positionMs,
                detail = "playWhenReady=${restore.playWhenReady} speed=${restore.speed}"
            )
        )
        selectPage(attached.index, reason = "foreground-restore")
    }

    fun release() {
        scope.launch { preloader.cancel() }
        player.release()
    }

    private companion object {
        const val MB = 1024L * 1024L
        const val NEXT_ITEM_PRELOAD_DELAY_MS = 0L
    }
}
