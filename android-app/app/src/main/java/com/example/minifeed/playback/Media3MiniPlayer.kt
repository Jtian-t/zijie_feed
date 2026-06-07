package com.example.minifeed.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.PlayerView
import com.example.minifeed.data.SourceType
import com.example.minifeed.data.VideoResource
import com.example.minifeed.media.CacheKeyNormalizer
import com.example.minifeed.media.Media3CacheManager
import com.example.minifeed.media.Media3SourceFactory
import com.example.minifeed.metrics.MetricsReporter
import com.example.minifeed.metrics.PlaybackMetric
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class Media3MiniPlayer(
    context: Context,
    private val cacheManager: Media3CacheManager,
    private val metrics: MetricsReporter
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(FeedPlaybackState())
    val state: StateFlow<FeedPlaybackState> = mutableState

    private var player: ExoPlayer? = null
    private val headClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    var onFatalPlaybackError: ((resourceId: String, error: String) -> Unit)? = null

    private var activeResource: VideoResource? = null
    private var activePlayerView: PlayerView? = null
    private var progressJob: Job? = null
    private var firstReadyReported = false
    private var prepareStartedMs = 0L

    fun prepare(
        resource: VideoResource,
        playerView: PlayerView,
        startPositionMs: Long,
        playWhenReady: Boolean,
        speed: Float
    ) {
        val exoPlayer = ensurePlayer()
        firstReadyReported = false
        prepareStartedMs = System.currentTimeMillis()
        activeResource = resource
        activePlayerView?.player = null
        activePlayerView = playerView
        playerView.player = exoPlayer

        mutableState.value = mutableState.value.copy(
            activeResourceId = resource.id,
            positionMs = startPositionMs,
            durationMs = resource.durationMs.coerceAtLeast(1L),
            playing = false,
            preparing = true,
            buffering = false,
            speed = speed,
            error = null
        )
        exoPlayer.stop()

        if (resource.sourceType == SourceType.MP4) {
            preCacheMp4Tail(resource)
        }

        val mediaItem = Media3SourceFactory.mediaItem(resource)
        exoPlayer.setMediaItem(mediaItem, startPositionMs)
        exoPlayer.playWhenReady = playWhenReady
        exoPlayer.prepare()
        exoPlayer.playbackParameters = PlaybackParameters(speed, 1f)
        startProgressTicker()
        metrics.playback(
            PlaybackMetric(
                event = "prepare",
                itemId = resource.id,
                positionMs = startPositionMs,
                detail = "${resource.sourceType} ${resource.url}"
            )
        )
    }

    private fun preCacheMp4Tail(resource: VideoResource) {
        val started = System.currentTimeMillis()
        try {
            val headRequest = Request.Builder().url(resource.url).head().build()
            val contentLength = headClient.newCall(headRequest).execute().use { response ->
                response.header("Content-Length")?.toLongOrNull() ?: return
            }
            if (contentLength <= MIN_FILE_BYTES_FOR_MOOV_CACHE) return

            val tailStart = (contentLength - TAIL_CACHE_BYTES).coerceAtLeast(0)
            val ds = cacheManager.cacheDataSourceFactory.createDataSource()
            val spec = DataSpec.Builder()
                .setUri(Uri.parse(resource.url))
                .setPosition(tailStart)
                .setLength(TAIL_CACHE_BYTES)
                .setKey(CacheKeyNormalizer.normalize(resource.url))
                .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
                .build()

            ds.open(spec)
            val buf = ByteArray(8192)
            var total = 0L
            while (total < TAIL_CACHE_BYTES) {
                val read = ds.read(buf, 0, buf.size)
                if (read <= 0) break
                total += read
            }
            ds.close()
            metrics.playback(
                PlaybackMetric(
                    event = "moov_cached",
                    itemId = resource.id,
                    elapsedMs = System.currentTimeMillis() - started,
                    detail = "tail cached ${total}B of $contentLength"
                )
            )
        } catch (e: Exception) {
            metrics.playback(
                PlaybackMetric(
                    event = "moov_cache_skip",
                    itemId = resource.id,
                    elapsedMs = System.currentTimeMillis() - started,
                    detail = e.message ?: "unknown"
                )
            )
        }
    }

    fun rebind(playerView: PlayerView) {
        activePlayerView?.player = null
        activePlayerView = playerView
        playerView.player = player
    }

    fun play() {
        player?.play()
        mutableState.value = mutableState.value.copy(playing = true, error = null)
    }

    fun pause() {
        player?.pause()
        mutableState.value = mutableState.value.copy(playing = false)
    }

    fun seekTo(positionMs: Long) {
        player?.seekTo(positionMs)
        mutableState.value = mutableState.value.copy(positionMs = positionMs, error = null)
    }

    fun setSpeed(speed: Float) {
        player?.playbackParameters = PlaybackParameters(speed, 1f)
        mutableState.value = mutableState.value.copy(speed = speed)
    }

    fun snapshot(activeIndex: Int): PlaybackSnapshot? {
        val resource = activeResource ?: return null
        val exo = player
        return PlaybackSnapshot(
            index = activeIndex,
            resourceId = resource.id,
            positionMs = exo?.currentPosition ?: mutableState.value.positionMs,
            playWhenReady = exo?.playWhenReady ?: mutableState.value.playing,
            speed = mutableState.value.speed
        )
    }

    fun release() {
        progressJob?.cancel()
        progressJob = null
        activePlayerView?.player = null
        activePlayerView = null
        player?.release()
        player = null
        activeResource?.let {
            metrics.playback(PlaybackMetric(event = "release", itemId = it.id, positionMs = mutableState.value.positionMs))
        }
        activeResource = null
        mutableState.value = mutableState.value.copy(
            playing = false,
            preparing = false,
            buffering = false
        )
    }

    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val trackSelector = DefaultTrackSelector(appContext).apply {
            setParameters(
                buildUponParameters()
                    .setMaxVideoSizeSd()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            )
        }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            )
            .build()
        val renderersFactory = DefaultRenderersFactory(appContext)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
        return ExoPlayer.Builder(appContext)
            .setRenderersFactory(renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cacheManager.cacheDataSourceFactory))
            .build()
            .also { created ->
                created.repeatMode = Player.REPEAT_MODE_ONE
                created.addListener(playerListener)
                created.addAnalyticsListener(analyticsListener)
                player = created
            }
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onVideoCodecError(
            eventTime: AnalyticsListener.EventTime,
            error: Exception
        ) {
            val resource = activeResource
            val detail = "codec=${error.message ?: error::class.simpleName}"
            metrics.playback(
                PlaybackMetric(
                    event = "codec_error",
                    itemId = resource?.id,
                    detail = detail
                )
            )
        }

        override fun onAudioCodecError(
            eventTime: AnalyticsListener.EventTime,
            error: Exception
        ) {
            val resource = activeResource
            metrics.playback(
                PlaybackMetric(
                    event = "audio_codec_error",
                    itemId = resource?.id,
                    detail = error.message ?: error::class.simpleName
                )
            )
        }

        override fun onDroppedVideoFrames(
            eventTime: AnalyticsListener.EventTime,
            droppedFrameCount: Int,
            elapsedMs: Long
        ) {
            if (droppedFrameCount > 30) {
                metrics.playback(
                    PlaybackMetric(
                        event = "dropped_frames",
                        itemId = activeResource?.id,
                        detail = "dropped=$droppedFrameCount elapsed=$elapsedMs"
                    )
                )
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val resource = activeResource
            val exo = player
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    mutableState.value = mutableState.value.copy(
                        preparing = false,
                        buffering = true,
                        positionMs = exo?.currentPosition ?: mutableState.value.positionMs
                    )
                }
                Player.STATE_READY -> {
                    val duration = exo?.duration?.takeIf { it > 0 } ?: resource?.durationMs ?: 1L
                    mutableState.value = mutableState.value.copy(
                        durationMs = duration,
                        preparing = false,
                        buffering = false,
                        playing = exo?.isPlaying == true,
                        error = null
                    )
                    if (!firstReadyReported && resource != null) {
                        firstReadyReported = true
                        metrics.playback(
                            PlaybackMetric(
                                event = "first_ready",
                                itemId = resource.id,
                                elapsedMs = System.currentTimeMillis() - prepareStartedMs
                            )
                        )
                    }
                }
                Player.STATE_ENDED -> {
                    exo?.seekTo(0L)
                    if (exo?.playWhenReady == true) exo.play()
                }
                Player.STATE_IDLE -> {
                    mutableState.value = mutableState.value.copy(
                        playing = false,
                        buffering = false
                    )
                    metrics.playback(
                        PlaybackMetric(
                            event = "idle",
                            itemId = resource?.id
                        )
                    )
                }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            mutableState.value = mutableState.value.copy(playing = isPlaying, buffering = false)
        }

        override fun onPlayerError(error: PlaybackException) {
            val resource = activeResource
            val errorMsg = error.message ?: error.errorCodeName
            mutableState.value = mutableState.value.copy(
                playing = false,
                preparing = false,
                buffering = false,
                error = errorMsg
            )
            metrics.playback(
                PlaybackMetric(
                    event = "error",
                    itemId = resource?.id,
                    detail = "code=${error.errorCodeName} ${errorMsg}"
                )
            )
            if (error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
            ) {
                resource?.let {
                    onFatalPlaybackError?.invoke(it.id, errorMsg)
                }
            }
        }
    }

    private fun startProgressTicker() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                val exo = player
                if (exo != null && activeResource != null) {
                    val duration = exo.duration.takeIf { it > 0 } ?: activeResource?.durationMs ?: 1L
                    mutableState.value = mutableState.value.copy(
                        positionMs = exo.currentPosition.coerceAtLeast(0L),
                        durationMs = duration,
                        playing = exo.isPlaying,
                        buffering = exo.playbackState == Player.STATE_BUFFERING
                    )
                }
                delay(PROGRESS_INTERVAL_MS)
            }
        }
    }

    private companion object {
        const val MIN_BUFFER_MS = 8_000
        const val MAX_BUFFER_MS = 30_000
        const val BUFFER_FOR_PLAYBACK_MS = 3_000
        const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 5_000
        const val PROGRESS_INTERVAL_MS = 250L
        const val TAIL_CACHE_BYTES = 512L * 1024L
        const val MIN_FILE_BYTES_FOR_MOOV_CACHE = 5L * 1024L * 1024L
    }
}
