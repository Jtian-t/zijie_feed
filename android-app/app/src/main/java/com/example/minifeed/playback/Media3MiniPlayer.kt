package com.example.minifeed.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.DecoderReuseEvaluation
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
import java.io.IOException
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
    private var rebufferStartedMs: Long? = null
    private var rebufferStartPositionMs = 0L
    private var rebufferCount = 0
    private var firstRebufferWindowMs = 0L
    private var lastBandwidthEstimateBps: Long? = null
    private var lastBandwidthLogMs = 0L
    private var lastPlayWhenReady = true
    private val weakNetworkPolicy = WeakNetworkPolicy()
    private var lastWeakNetworkDecision: WeakNetworkDecision? = null
    private var lastSelfHealMs = 0L
    private var requestedSpeed = 1f
    private var lastVariantSwitchMs = 0L
    private var lastReportedVideoHeight = 0

    fun prepare(
        resource: VideoResource,
        playerView: PlayerView,
        startPositionMs: Long,
        playWhenReady: Boolean,
        speed: Float
    ) {
        val exoPlayer = ensurePlayer()
        firstReadyReported = false
        rebufferStartedMs = null
        rebufferStartPositionMs = 0L
        rebufferCount = 0
        firstRebufferWindowMs = 0L
        lastWeakNetworkDecision = null
        lastVariantSwitchMs = 0L
        lastReportedVideoHeight = 0
        prepareStartedMs = System.currentTimeMillis()
        activeResource = resource
        activePlayerView?.player = null
        activePlayerView = playerView
        playerView.player = exoPlayer

        mutableState.value = mutableState.value.copy(
            activeResourceId = resource.id,
            positionMs = startPositionMs,
            bufferedPositionMs = startPositionMs,
            fastSeekableStartMs = startPositionMs,
            fastSeekableEndMs = startPositionMs,
            durationMs = resource.durationMs.coerceAtLeast(1L),
            playing = false,
            playWhenReady = playWhenReady,
            preparing = true,
            buffering = false,
            speed = speed,
            requestedSpeed = speed,
            error = null
        )
        exoPlayer.stop()

        if (resource.sourceType == SourceType.MP4) {
            preCacheMp4Tail(resource)
        }

        val mediaItem = Media3SourceFactory.mediaItem(resource)
        exoPlayer.setMediaItem(mediaItem, startPositionMs)
        exoPlayer.playWhenReady = playWhenReady
        exoPlayer.playbackParameters = PlaybackParameters(speed, 1f)
        exoPlayer.prepare()
        lastPlayWhenReady = playWhenReady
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
        player?.playWhenReady = true
        player?.play()
        lastPlayWhenReady = true
        mutableState.value = mutableState.value.copy(playWhenReady = true, error = null)
    }

    fun pause() {
        player?.playWhenReady = false
        player?.pause()
        lastPlayWhenReady = false
        mutableState.value = mutableState.value.copy(playing = false, playWhenReady = false)
    }

    fun seekTo(positionMs: Long): SeekDecision {
        val currentState = mutableState.value
        val decision = SeekStrategy.decide(
            requestedPositionMs = positionMs,
            durationMs = currentState.durationMs,
            fastSeekableStartMs = currentState.fastSeekableStartMs,
            fastSeekableEndMs = currentState.fastSeekableEndMs
        )
        val exo = player
        val resource = activeResource
        if (exo != null && resource?.sourceType == SourceType.HLS && !decision.isWithinPreload) {
            rebuildForSeek(exo, resource, decision.targetMs)
        } else {
            exo?.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            exo?.seekTo(decision.targetMs)
        }
        mutableState.value = currentState.copy(
            positionMs = decision.targetMs,
            fastSeekableStartMs = decision.targetMs,
            fastSeekableEndMs = if (decision.isWithinPreload) currentState.fastSeekableEndMs else decision.targetMs,
            buffering = !decision.isWithinPreload,
            error = null
        )
        resource?.let {
            metrics.playback(
                PlaybackMetric(
                    event = "seek",
                    itemId = it.id,
                    positionMs = decision.targetMs,
                    detail = "mode=${decision.mode} boundary=${decision.preloadedBoundaryMs}"
                )
            )
        }
        return decision
    }

    fun setSpeed(speed: Float) {
        requestedSpeed = speed
        val effectiveSpeed = effectiveSpeedForCurrentConditions(speed)
        player?.playbackParameters = PlaybackParameters(effectiveSpeed, 1f)
        mutableState.value = mutableState.value.copy(speed = effectiveSpeed, requestedSpeed = speed)
        activeResource?.let {
            metrics.playback(
                PlaybackMetric(
                    event = "speed",
                    itemId = it.id,
                    detail = "requested=$speed effective=$effectiveSpeed bandwidthBps=${lastBandwidthEstimateBps ?: -1} bufferAhead=${bufferAheadMs()}"
                )
            )
        }
    }

    fun snapshot(activeIndex: Int): PlaybackSnapshot? {
        val resource = activeResource ?: return null
        val exo = player
        return PlaybackSnapshot(
            index = activeIndex,
            resourceId = resource.id,
            positionMs = exo?.currentPosition ?: mutableState.value.positionMs,
            playWhenReady = exo?.playWhenReady ?: mutableState.value.playWhenReady,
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
            playWhenReady = false,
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
        override fun onBandwidthEstimate(
            eventTime: AnalyticsListener.EventTime,
            totalLoadTimeMs: Int,
            totalBytesLoaded: Long,
            bitrateEstimate: Long
        ) {
            if (bitrateEstimate > 0) {
                lastBandwidthEstimateBps = bitrateEstimate
                applyWeakNetworkDecision(bitrateEstimate)
            }
            val now = System.currentTimeMillis()
            if (now - lastBandwidthLogMs >= BANDWIDTH_LOG_INTERVAL_MS) {
                lastBandwidthLogMs = now
                metrics.playback(
                    PlaybackMetric(
                        event = "bandwidth_estimate",
                        itemId = activeResource?.id,
                        detail = "bps=$bitrateEstimate loadMs=$totalLoadTimeMs bytes=$totalBytesLoaded"
                    )
                )
            }
        }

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
            maybeSelfHeal(detail)
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?
        ) {
            val height = format.height
            if (lastReportedVideoHeight > 0 && height > 0 && height != lastReportedVideoHeight) {
                lastVariantSwitchMs = System.currentTimeMillis()
                weakNetworkPolicy.onVariantSwitch()
                metrics.playback(
                    PlaybackMetric(
                        event = "variant_switch",
                        itemId = activeResource?.id,
                        detail = "from=${lastReportedVideoHeight}p to=${height}p bitrate=${format.bitrate} codecs=${format.codecs}"
                    )
                )
            }
            if (height > 0) lastReportedVideoHeight = height
            metrics.playback(
                PlaybackMetric(
                    event = "video_format",
                    itemId = activeResource?.id,
                    detail = "w=${format.width} h=${format.height} bitrate=${format.bitrate} codecs=${format.codecs}"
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
                if (requestedSpeed <= 1.01f) {
                    maybeSelfHeal("dropped_frames=$droppedFrameCount elapsed=$elapsedMs")
                }
                metrics.playback(
                    PlaybackMetric(
                        event = "dropped_frames",
                        itemId = activeResource?.id,
                        detail = "dropped=$droppedFrameCount elapsed=$elapsedMs"
                    )
                )
            }
        }

        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: IOException,
            wasCanceled: Boolean
        ) {
            metrics.playback(
                PlaybackMetric(
                    event = "load_error",
                    itemId = activeResource?.id,
                    detail = "canceled=$wasCanceled type=${mediaLoadData.dataType} track=${mediaLoadData.trackType} uri=${loadEventInfo.uri} bytes=${loadEventInfo.bytesLoaded} ${error.message}"
                )
            )
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val resource = activeResource
            val exo = player
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    val position = exo?.currentPosition ?: mutableState.value.positionMs
                    val fastWindow = fastSeekableWindow(exo, resource)
                    mutableState.value = mutableState.value.copy(
                        preparing = false,
                        buffering = true,
                        positionMs = position,
                        bufferedPositionMs = bufferedPosition(exo, resource),
                        fastSeekableStartMs = fastWindow.startMs,
                        fastSeekableEndMs = fastWindow.endMs
                    ).withPlayIntent(exo)
                    if (resource != null && firstReadyReported && rebufferStartedMs == null) {
                        rebufferStartedMs = System.currentTimeMillis()
                        rebufferStartPositionMs = position
                        val aheadMs = bufferAheadMs()
                        val isDecodingStall = aheadMs > DECODING_STALL_BUFFER_THRESHOLD
                        if (!isDecodingStall) recordRebuffer()
                        applyWeakNetworkDecision(lastBandwidthEstimateBps ?: -1L, isDecodingStall)
                        if (requestedSpeed > 1.01f) {
                            downgradeSpeedDuringRebuffer()
                        }
                        if (!isDecodingStall) {
                            maybeSelfHeal("rebuffer_count=$rebufferCount")
                        } else {
                            maybeSelfHeal("decoding_stall ahead=${aheadMs}ms")
                        }
                        metrics.playback(
                            PlaybackMetric(
                                event = if (isDecodingStall) "decoding_stall" else "rebuffer_start",
                                itemId = resource.id,
                                positionMs = position,
                                detail = playbackDiagnostics(exo, "state=buffering")
                            )
                        )
                    }
                }
                Player.STATE_READY -> {
                    val duration = exo?.duration?.takeIf { it > 0 } ?: resource?.durationMs ?: 1L
                    val fastWindow = fastSeekableWindow(exo, resource)
                    reportRebufferEndIfNeeded(exo, resource)
                    mutableState.value = mutableState.value.copy(
                        durationMs = duration,
                        bufferedPositionMs = bufferedPosition(exo, resource),
                        fastSeekableStartMs = fastWindow.startMs,
                        fastSeekableEndMs = fastWindow.endMs,
                        preparing = false,
                        buffering = false,
                        playing = exo?.isPlaying == true,
                        error = null
                    ).withPlayIntent(exo)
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
                    val duration = exo?.duration?.takeIf { it > 0 } ?: resource?.durationMs ?: 0L
                    val position = exo?.currentPosition ?: mutableState.value.positionMs
                    if (duration > 0L && position >= duration - END_LOOP_TOLERANCE_MS) {
                        exo?.seekTo(0L)
                        if (exo?.playWhenReady == true) exo.play()
                    } else {
                        metrics.playback(
                            PlaybackMetric(
                                event = "ended_ignored",
                                itemId = resource?.id,
                                positionMs = position,
                                detail = "duration=$duration"
                            )
                        )
                    }
                }
                Player.STATE_IDLE -> {
                    reportRebufferEndIfNeeded(exo, resource)
                    mutableState.value = mutableState.value.copy(
                        playing = false,
                        buffering = false
                    ).withPlayIntent(exo)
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
            mutableState.value = mutableState.value.copy(playing = isPlaying).withPlayIntent(player)
        }

        override fun onPlayerError(error: PlaybackException) {
            val resource = activeResource
            val errorMsg = error.message ?: error.errorCodeName
            reportRebufferEndIfNeeded(player, resource)
            mutableState.value = mutableState.value.copy(
                playing = false,
                playWhenReady = false,
                preparing = false,
                buffering = false,
                bufferedPositionMs = 0L,
                fastSeekableStartMs = 0L,
                fastSeekableEndMs = 0L,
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

    private fun reportRebufferEndIfNeeded(exo: ExoPlayer?, resource: VideoResource?) {
        val startedMs = rebufferStartedMs ?: return
        rebufferStartedMs = null
        metrics.playback(
            PlaybackMetric(
                event = "rebuffer_end",
                itemId = resource?.id,
                positionMs = exo?.currentPosition ?: rebufferStartPositionMs,
                elapsedMs = System.currentTimeMillis() - startedMs,
                detail = playbackDiagnostics(exo, "startPos=$rebufferStartPositionMs")
            )
        )
    }

    private fun recordRebuffer() {
        val now = System.currentTimeMillis()
        if (firstRebufferWindowMs == 0L || now - firstRebufferWindowMs > REBUFFER_WINDOW_MS) {
            firstRebufferWindowMs = now
            rebufferCount = 1
        } else {
            rebufferCount += 1
        }
    }

    private fun maybeSelfHeal(reason: String) {
        val exo = player ?: return
        val resource = activeResource ?: return
        val now = System.currentTimeMillis()
        if (!firstReadyReported) return
        if (requestedSpeed > 1.01f && !reason.startsWith("codec=")) return
        if (now - lastSelfHealMs < SELF_HEAL_COOLDOWN_MS) return
        val shouldHeal = rebufferCount >= SELF_HEAL_REBUFFER_THRESHOLD ||
            reason.startsWith("dropped_frames=") ||
            reason.startsWith("codec=")
        if (!shouldHeal) return
        lastSelfHealMs = now
        val position = exo.currentPosition.coerceAtLeast(0L)
        metrics.playback(
            PlaybackMetric(
                event = "video_self_heal",
                itemId = resource.id,
                positionMs = position,
                detail = reason
            )
        )
        rebuildForPlaybackRecovery(exo, resource, position)
    }

    private fun effectiveSpeedForCurrentConditions(requested: Float): Float {
        return SpeedPolicy.effectiveSpeed(requested, lastBandwidthEstimateBps, bufferAheadMs())
    }

    private fun downgradeSpeedDuringRebuffer() {
        if (requestedSpeed <= 1.01f) return
        val exo = player ?: return
        requestedSpeed = 1f
        exo.playbackParameters = PlaybackParameters(1f, 1f)
        mutableState.value = mutableState.value.copy(speed = 1f, requestedSpeed = 1f)
        metrics.playback(
            PlaybackMetric(
                event = "speed_downgrade",
                itemId = activeResource?.id,
                positionMs = exo.currentPosition,
                detail = "rebuffer bandwidthBps=${lastBandwidthEstimateBps ?: -1} bufferAhead=${bufferAheadMs()}"
            )
        )
    }

    private fun bufferAheadMs(): Long {
        val exo = player ?: return 0L
        return (exo.bufferedPosition - exo.currentPosition).coerceAtLeast(0L)
    }

    private fun rebuildForPlaybackRecovery(exoPlayer: ExoPlayer, resource: VideoResource, positionMs: Long) {
        val shouldPlay = exoPlayer.playWhenReady
        reportRebufferEndIfNeeded(exoPlayer, resource)
        exoPlayer.stop()
        activePlayerView?.player = null
        activePlayerView?.player = exoPlayer
        exoPlayer.setMediaItem(Media3SourceFactory.mediaItem(resource), positionMs)
        // Use adaptive bandwidth; don't force lowest bitrate during recovery —
        // the WeakNetworkPolicy will independently assess conditions and set
        // track parameters via applyWeakNetworkDecision.
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .setMaxVideoSizeSd()
            .build()
        lastVariantSwitchMs = System.currentTimeMillis()
        val forcedDecision = WeakNetworkDecision(
            quality = NetworkQuality.POOR,
            forceLowestBitrate = false,
            maxVideoHeight = SELF_HEAL_MAX_HEIGHT,
            reason = "self heal decoder recovery"
        )
        lastWeakNetworkDecision = forcedDecision
        weakNetworkPolicy.onVariantSwitch()
        exoPlayer.playWhenReady = shouldPlay
        lastPlayWhenReady = shouldPlay
        exoPlayer.playbackParameters = PlaybackParameters(mutableState.value.speed, 1f)
        exoPlayer.prepare()
    }

    private fun applyWeakNetworkDecision(bitrateEstimateBps: Long, isDecodingStall: Boolean = false) {
        val exo = player ?: return
        val decision = weakNetworkPolicy.update(bitrateEstimateBps, rebufferCount, isDecodingStall)
        if (decision == lastWeakNetworkDecision) return
        if (lastVariantSwitchMs > 0L) {
            val elapsedSinceSwitch = System.currentTimeMillis() - lastVariantSwitchMs
            if (elapsedSinceSwitch < VARIANT_SWITCH_COOLDOWN_MS) {
                metrics.playback(
                    PlaybackMetric(
                        event = "network_quality_cooldown",
                        itemId = activeResource?.id,
                        detail = "skipped quality=${decision.quality} cooldown=${elapsedSinceSwitch}/${VARIANT_SWITCH_COOLDOWN_MS}ms bps=$bitrateEstimateBps"
                    )
                )
                return
            }
        }
        lastWeakNetworkDecision = decision
        val builder = exo.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .setForceLowestBitrate(decision.forceLowestBitrate)
            .setMaxVideoSize(Int.MAX_VALUE, decision.maxVideoHeight)
        exo.trackSelectionParameters = builder.build()
        lastVariantSwitchMs = System.currentTimeMillis()
        weakNetworkPolicy.onVariantSwitch()
        metrics.playback(
            PlaybackMetric(
                event = "network_quality",
                itemId = activeResource?.id,
                detail = "quality=${decision.quality} lowest=${decision.forceLowestBitrate} maxH=${decision.maxVideoHeight} bps=$bitrateEstimateBps ${decision.reason}"
            )
        )
    }

    private fun rebuildForSeek(exoPlayer: ExoPlayer, resource: VideoResource, positionMs: Long) {
        val shouldPlay = exoPlayer.playWhenReady
        lastPlayWhenReady = shouldPlay
        metrics.playback(
            PlaybackMetric(
                event = "seek_rebuild",
                itemId = resource.id,
                positionMs = positionMs,
                detail = "hls network jump"
            )
        )
        exoPlayer.stop()
        exoPlayer.setMediaItem(Media3SourceFactory.mediaItem(resource), positionMs)
        exoPlayer.playWhenReady = shouldPlay
        exoPlayer.playbackParameters = PlaybackParameters(mutableState.value.speed, 1f)
        exoPlayer.prepare()
    }

    private fun playbackDiagnostics(exo: ExoPlayer?, extra: String): String {
        val position = exo?.currentPosition?.coerceAtLeast(0L) ?: mutableState.value.positionMs
        val buffered = exo?.bufferedPosition?.takeIf { it > 0 } ?: position
        val bufferAhead = (buffered - position).coerceAtLeast(0L)
        return "pos=$position buffered=$buffered ahead=$bufferAhead bandwidthBps=${lastBandwidthEstimateBps ?: -1} $extra"
    }

    private fun startProgressTicker() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                val exo = player
                if (exo != null && activeResource != null) {
                    val duration = exo.duration.takeIf { it > 0 } ?: activeResource?.durationMs ?: 1L
                    val fastWindow = fastSeekableWindow(exo, activeResource)
                    mutableState.value = mutableState.value.copy(
                        positionMs = exo.currentPosition.coerceAtLeast(0L),
                        bufferedPositionMs = bufferedPosition(exo, activeResource),
                        fastSeekableStartMs = fastWindow.startMs,
                        fastSeekableEndMs = fastWindow.endMs,
                        durationMs = duration,
                        videoHeight = lastReportedVideoHeight,
                        playing = exo.isPlaying,
                        playWhenReady = exo.playWhenReady,
                        buffering = exo.playbackState == Player.STATE_BUFFERING,
                        speed = exo.playbackParameters.speed
                    )
                }
                delay(PROGRESS_INTERVAL_MS)
            }
        }
    }

    private fun bufferedPosition(exo: ExoPlayer?, resource: VideoResource?): Long {
        val duration = exo?.duration?.takeIf { it > 0 } ?: resource?.durationMs ?: 1L
        return exo?.bufferedPosition
            ?.takeIf { it > 0 }
            ?.coerceIn(0L, duration)
            ?: 0L
    }

    private fun fastSeekableWindow(exo: ExoPlayer?, resource: VideoResource?): FastSeekableWindow {
        val duration = exo?.duration?.takeIf { it > 0 } ?: resource?.durationMs ?: 1L
        val position = exo?.currentPosition?.coerceIn(0L, duration) ?: mutableState.value.positionMs
        val buffered = bufferedPosition(exo, resource)
        return FastSeekableWindowStrategy.compute(duration, position, buffered, resource?.sourceType)
    }

    private fun FeedPlaybackState.withPlayIntent(exo: ExoPlayer?): FeedPlaybackState {
        return copy(playWhenReady = exo?.playWhenReady ?: playWhenReady)
    }

    private companion object {
        const val MIN_BUFFER_MS = 15_000
        const val MAX_BUFFER_MS = 90_000
        const val BUFFER_FOR_PLAYBACK_MS = 3_000
        const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 8_000
        const val PROGRESS_INTERVAL_MS = 250L
        const val BANDWIDTH_LOG_INTERVAL_MS = 10_000L
        const val TAIL_CACHE_BYTES = 512L * 1024L
        const val MIN_FILE_BYTES_FOR_MOOV_CACHE = 5L * 1024L * 1024L
        const val REBUFFER_WINDOW_MS = 12_000L
        const val SELF_HEAL_REBUFFER_THRESHOLD = 3
        const val SELF_HEAL_COOLDOWN_MS = 20_000L
        const val SELF_HEAL_MAX_HEIGHT = 360
        const val END_LOOP_TOLERANCE_MS = 1_500L
        const val VARIANT_SWITCH_COOLDOWN_MS = 15_000L
        const val DECODING_STALL_BUFFER_THRESHOLD = 8_000L
    }
}
