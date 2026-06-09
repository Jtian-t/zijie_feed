package com.example.minifeed.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import com.example.minifeed.data.FeedItem
import com.example.minifeed.data.SourceType
import com.example.minifeed.data.VideoResource
import com.example.minifeed.media.AdvancedCachePolicy
import com.example.minifeed.media.CacheKeyNormalizer
import com.example.minifeed.media.CacheTier
import com.example.minifeed.media.Media3CacheManager
import com.example.minifeed.metrics.MetricsReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext
import kotlin.math.max

@OptIn(UnstableApi::class)
class Media3PreloadController(
    private val cacheManager: Media3CacheManager,
    private val metrics: MetricsReporter
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var nextItemsJob: Job? = null
    private var activeAheadJob: Job? = null
    private var lastActiveAheadResourceId: String? = null
    private var lastActiveAheadTargetMs = 0L
    private var lastActiveAheadStartedAtMs = 0L
    private var playbackBusy = false
    private var activeBufferStartMs = 0L
    private var activeBufferEndMs = 0L
    private var currentVariantHeight = 0
    private val mutableStatus = MutableStateFlow(PreloadStatus(cacheBudget = cacheManager.cacheBudgetSnapshot()))

    val status: StateFlow<PreloadStatus> = mutableStatus

    /**
     * Tells the preloader which time range the active player has already buffered.
     * Segments that fall within this window are skipped during HLS preloading to
     * avoid SimpleCache write contention with ExoPlayer.
     */
    fun setActiveBufferWindow(positionMs: Long, bufferedPositionMs: Long) {
        activeBufferStartMs = positionMs.coerceAtLeast(0L)
        activeBufferEndMs = bufferedPositionMs.coerceAtLeast(activeBufferStartMs)
    }

    /**
     * Tells the preloader which video height (in pixels) the active player is
     * currently decoding. Used by [selectPreloadVariant] to pick the HLS variant
     * whose quality matches the player's adaptive bitrate selection, maximizing
     * cache hits when the user switches to a preloaded item.
     */
    fun setCurrentVariantHeight(height: Int) {
        if (height > 0) currentVariantHeight = height
    }

    fun onPlaybackBusyChanged(busy: Boolean) {
        playbackBusy = busy
        if (busy) {
            nextItemsJob?.cancel()
            activeAheadJob?.cancel()
        }
    }

    fun onActiveItemChanged(activeIndex: Int, feedItems: List<FeedItem>) {
        if (playbackBusy) return
        val targets = (1..PRELOAD_ITEM_COUNT)
            .mapNotNull { offset -> feedItems.getOrNull(activeIndex + offset) }
            .distinctBy { CacheKeyNormalizer.normalize(it.resource.url) }
        nextItemsJob?.cancel()
        nextItemsJob = scope.launch {
            mutableStatus.value = mutableStatus.value.copy(nextItemCount = targets.size)
            targets.forEachIndexed { index, item ->
                val bytes = if (index == 0) PRELOAD_BYTES_NEAR else PRELOAD_BYTES_FAR
                val plan = PreloadPlan(
                    kind = PreloadKind.NEXT_ITEM,
                    resourceId = item.resource.id,
                    sourceType = item.resource.sourceType,
                    startPositionMs = 0L,
                    targetPositionMs = 0L,
                    maxBytes = bytes
                )
                warm(item.resource, plan)
            }
        }
    }

    fun onActivePlaybackProgress(resource: VideoResource, positionMs: Long, bufferedPositionMs: Long) {
        if (playbackBusy) return
        if (resource.sourceType == SourceType.HLS && !ENABLE_HLS_ACTIVE_AHEAD_PRELOAD) return
        val duration = resource.durationMs.coerceAtLeast(1L)
        val target = (positionMs + AdvancedCachePolicy.ACTIVE_AHEAD_TARGET_MS).coerceAtMost(duration)
        if (target - bufferedPositionMs < AdvancedCachePolicy.ACTIVE_AHEAD_MIN_GAP_MS) return
        val now = System.currentTimeMillis()
        val sameResource = lastActiveAheadResourceId == resource.id
        if (sameResource && target <= lastActiveAheadTargetMs + ACTIVE_AHEAD_TARGET_STEP_MS) return
        if (now - lastActiveAheadStartedAtMs < ACTIVE_AHEAD_COOLDOWN_MS) return
        if (activeAheadJob?.isActive == true) return
        lastActiveAheadResourceId = resource.id
        lastActiveAheadTargetMs = target
        lastActiveAheadStartedAtMs = now
        activeAheadJob = scope.launch {
            val plan = PreloadPlan(
                kind = PreloadKind.ACTIVE_AHEAD,
                resourceId = resource.id,
                sourceType = resource.sourceType,
                startPositionMs = max(positionMs, bufferedPositionMs),
                targetPositionMs = target,
                maxBytes = ACTIVE_AHEAD_PRELOAD_BYTES
            )
            val bytes = warm(resource, plan)
            val budget = cacheManager.cacheBudgetSnapshot()
            mutableStatus.value = mutableStatus.value.copy(
                activeAheadEndMs = target.takeIf { bytes > 0L } ?: bufferedPositionMs,
                lastKind = plan.kind,
                lastDetail = "active-ahead warmed=${bytes}B target=${target} budget=${budget.heapUsedBytes}/${budget.memoryBudgetBytes}",
                cacheBudget = budget
            )
        }
    }

    suspend fun cancel() {
        nextItemsJob?.cancelAndJoin()
        nextItemsJob = null
        activeAheadJob?.cancelAndJoin()
        activeAheadJob = null
        lastActiveAheadResourceId = null
        lastActiveAheadTargetMs = 0L
        lastActiveAheadStartedAtMs = 0L
    }

    private suspend fun warm(resource: VideoResource, plan: PreloadPlan): Long = withContext(Dispatchers.IO) {
        val warmed = when (resource.sourceType) {
            SourceType.HLS -> warmHls(resource, plan)
            SourceType.MP4 -> warmSingleResource(
                resource = resource,
                uri = Uri.parse(resource.url),
                position = mp4PreloadPosition(resource, plan),
                length = plan.maxBytes,
                key = CacheKeyNormalizer.normalize(resource.url),
                preferMemory = plan.kind == PreloadKind.NEXT_ITEM
            )
        }
        val budget = cacheManager.cacheBudgetSnapshot()
        mutableStatus.value = mutableStatus.value.copy(
            lastKind = plan.kind,
            lastDetail = "${plan.kind} warmed=${warmed}B tier=${if (resource.sourceType == SourceType.MP4) CacheTier.DISK else CacheTier.MEMORY}/${CacheTier.DISK}/${CacheTier.NETWORK}",
            cacheBudget = budget
        )
        warmed
    }

    private suspend fun warmHls(resource: VideoResource, plan: PreloadPlan): Long {
        var total = 0L
        val parser = HlsPlaylistParser()
        val rootUri = Uri.parse(resource.url)
        val rootKey = CacheKeyNormalizer.normalize(resource.url)
        total += warmSingleResource(resource, rootUri, 0L, PLAYLIST_PRELOAD_BYTES, rootKey, preferMemory = false)
        val rootPlaylist = runCatching {
            cacheManager.cacheDataSourceFactory.createDataSource().useDataSource { dataSource ->
                dataSource.open(dataSpec(rootUri, C.LENGTH_UNSET.toLong(), rootKey))
                parser.parse(rootUri, dataSource.openStream())
            }
        }.getOrElse { error ->
            metrics.preload(resource.id, resource.sourceType, "hls playlist skipped: ${error.message}")
            return total
        }

        val mediaPlaylists = when (rootPlaylist) {
            is HlsMediaPlaylist -> listOf(rootPlaylist)
            is HlsMultivariantPlaylist -> {
                val variant = selectPreloadVariant(rootPlaylist) ?: return total
                val variantUri = variant.url
                val videoPlaylist = loadMediaPlaylist(resource, variantUri, rootPlaylist)
                    ?.also { total += it.bytesRead }
                    ?.playlist ?: return total
                val audioPlaylist = selectAudioRendition(rootPlaylist, variant)
                    ?.takeUnless { it == variantUri }
                    ?.let { loadMediaPlaylist(resource, it, rootPlaylist) }
                    ?.also { total += it.bytesRead }
                    ?.playlist
                listOfNotNull(videoPlaylist, audioPlaylist)
            }
            else -> return total
        }

        val seen = linkedSetOf<String>()
        val segmentWarmResult = warmHlsSegments(resource, mediaPlaylists, plan, plan.maxBytes - total, seen)
        total += segmentWarmResult.bytesWarmed
        metrics.preload(
            resource.id,
            resource.sourceType,
            "${plan.kind} hls warmed ${total}B playlists=${mediaPlaylists.size} segments=${seen.size} skippedSegments=${segmentWarmResult.skippedSegments}"
        )
        return total
    }

    private suspend fun loadMediaPlaylist(
        resource: VideoResource,
        playlistUri: Uri,
        multivariantPlaylist: HlsMultivariantPlaylist
    ): WarmedMediaPlaylist? {
        val playlistKey = CacheKeyNormalizer.normalize(playlistUri.toString())
        val bytesRead = warmSingleResource(resource, playlistUri, 0L, PLAYLIST_PRELOAD_BYTES, playlistKey, preferMemory = false)
        val playlist = runCatching {
            cacheManager.cacheDataSourceFactory.createDataSource().useDataSource { dataSource ->
                dataSource.open(dataSpec(playlistUri, C.LENGTH_UNSET.toLong(), playlistKey))
                HlsPlaylistParser(multivariantPlaylist, null).parse(playlistUri, dataSource.openStream())
            } as? HlsMediaPlaylist
        }.getOrElse { error ->
            metrics.preload(resource.id, resource.sourceType, "hls media playlist skipped: ${error.message}")
            null
        }
        return playlist?.let { WarmedMediaPlaylist(it, bytesRead) }
    }

    private fun selectPreloadVariant(playlist: HlsMultivariantPlaylist): HlsMultivariantPlaylist.Variant? {
        val variants = playlist.variants
        if (variants.isEmpty()) return null
        val candidates = variants
            .filter { variant ->
                val height = variant.format.height
                height <= 0 || height <= MAX_PRELOAD_HEIGHT
            }
            .ifEmpty { variants }
        // Prefer the variant whose height best matches the player's current
        // adaptive selection. Cache hits only happen when the preloaded variant
        // URL matches what ExoPlayer will request — picking the same quality
        // tier maximises that probability.
        if (currentVariantHeight > 0) {
            val bestMatch = candidates.minByOrNull { variant ->
                val h = variant.format.height.takeIf { it > 0 } ?: Int.MAX_VALUE
                kotlin.math.abs(h - currentVariantHeight)
            }
            if (bestMatch != null) return bestMatch
        }
        // Fallback: pick the lowest-bitrate variant (conservative, small download)
        return candidates.minWithOrNull(
            compareBy<HlsMultivariantPlaylist.Variant> {
                it.format.bitrate.takeIf { bitrate -> bitrate > 0 } ?: Int.MAX_VALUE
            }.thenBy {
                it.format.height.takeIf { height -> height > 0 } ?: Int.MAX_VALUE
            }
        )
    }

    private fun selectAudioRendition(
        playlist: HlsMultivariantPlaylist,
        variant: HlsMultivariantPlaylist.Variant
    ): Uri? {
        val audioGroupId = variant.audioGroupId ?: return null
        return playlist.audios.firstOrNull { rendition ->
            rendition.groupId == audioGroupId && rendition.url != null
        }?.url
    }

    private suspend fun warmHlsSegments(
        resource: VideoResource,
        playlists: List<HlsMediaPlaylist>,
        plan: PreloadPlan,
        maxBytes: Long,
        seen: MutableSet<String>
    ): HlsSegmentWarmResult {
        if (maxBytes <= 0L || playlists.isEmpty()) return HlsSegmentWarmResult()
        var total = 0L
        var skippedSegments = 0
        val indexes = IntArray(playlists.size)
        while (total < maxBytes) {
            var progressed = false
            for (index in playlists.indices) {
                coroutineContext.ensureActive()
                val playlist = playlists[index]
                val segment = playlist.segments.getOrNull(indexes[index]++) ?: continue
                progressed = true
                if (segment.hasGapTag) continue
                if (plan.kind == PreloadKind.ACTIVE_AHEAD && !segmentMatchesActiveAhead(segment, plan)) continue
                if (segmentOverlapsActiveBuffer(segment)) {
                    skippedSegments++
                    continue
                }
                segment.initializationSegment?.let { init ->
                    val initWarmResult = warmHlsSegment(
                        resource = resource,
                        baseUri = playlist.baseUri,
                        segment = init,
                        remainingBytes = maxBytes - total,
                        seen = seen,
                        mediaSegment = false
                    )
                    total += initWarmResult.bytesWarmed
                }
                if (total >= maxBytes) break
                val warmResult = warmHlsSegment(
                    resource = resource,
                    baseUri = playlist.baseUri,
                    segment = segment,
                    remainingBytes = maxBytes - total,
                    seen = seen,
                    mediaSegment = true
                )
                total += warmResult.bytesWarmed
                skippedSegments += warmResult.skippedSegments
                if (total >= maxBytes) break
            }
            if (!progressed) break
        }
        return HlsSegmentWarmResult(total, skippedSegments)
    }

    private suspend fun warmHlsSegment(
        resource: VideoResource,
        baseUri: String,
        segment: HlsMediaPlaylist.SegmentBase,
        remainingBytes: Long,
        seen: MutableSet<String>,
        mediaSegment: Boolean
    ): HlsSegmentWarmResult {
        if (remainingBytes <= 0L) return HlsSegmentWarmResult()
        var total = 0L
        segment.fullSegmentEncryptionKeyUri?.let { keyUriString ->
            val keyUri = UriUtil.resolveToUri(baseUri, keyUriString)
            val key = CacheKeyNormalizer.normalize(keyUri.toString())
            val identity = "$key@0:$KEY_PRELOAD_BYTES"
            if (seen.add(identity)) {
                total += warmSingleResource(resource, keyUri, 0L, KEY_PRELOAD_BYTES, key, preferMemory = true)
            }
        }
        if (total >= remainingBytes) return HlsSegmentWarmResult(total)

        val uri = UriUtil.resolveToUri(baseUri, segment.url)
        val key = CacheKeyNormalizer.normalize(uri.toString())
        val start = segment.byteRangeOffset.coerceAtLeast(0L)
        val length = hlsWarmLength(segment, mediaSegment, remainingBytes - total)
        if (length == 0L) {
            return HlsSegmentWarmResult(total, skippedSegments = if (mediaSegment) 1 else 0)
        }
        val identity = "$key@$start:$length"
        if (!seen.add(identity)) return HlsSegmentWarmResult(total)
        return HlsSegmentWarmResult(total + warmSingleResource(resource, uri, start, length, key, preferMemory = !mediaSegment))
    }

    private fun hlsWarmLength(
        segment: HlsMediaPlaylist.SegmentBase,
        mediaSegment: Boolean,
        remainingBytes: Long
    ): Long {
        if (remainingBytes <= 0L) return 0L
        if (segment.byteRangeLength > 0) {
            return segment.byteRangeLength.takeIf { it <= remainingBytes } ?: 0L
        }
        if (mediaSegment && !ENABLE_FULL_HLS_MEDIA_SEGMENT_WARMING) return 0L
        return C.LENGTH_UNSET.toLong()
    }

    private fun segmentMatchesActiveAhead(segment: HlsMediaPlaylist.Segment, plan: PreloadPlan): Boolean {
        val segmentStartMs = segment.relativeStartTimeUs / 1000L
        val segmentEndMs = segmentStartMs + segment.durationUs / 1000L
        return segmentEndMs >= plan.startPositionMs && segmentStartMs <= plan.targetPositionMs
    }

    /**
     * Returns true when this segment's time range overlaps the active player's
     * currently buffered window. These segments are skipped during preloading to
     * avoid SimpleCache write contention with ExoPlayer.
     */
    private fun segmentOverlapsActiveBuffer(segment: HlsMediaPlaylist.Segment): Boolean {
        if (activeBufferEndMs <= activeBufferStartMs) return false
        val segmentStartMs = segment.relativeStartTimeUs / 1000L
        val segmentEndMs = segmentStartMs + segment.durationUs / 1000L
        return segmentEndMs > activeBufferStartMs && segmentStartMs < activeBufferEndMs
    }

    private fun mp4PreloadPosition(resource: VideoResource, plan: PreloadPlan): Long {
        if (plan.kind != PreloadKind.ACTIVE_AHEAD) return 0L
        val duration = resource.durationMs.takeIf { it > 0 } ?: return 0L
        val ratio = plan.startPositionMs.toDouble() / duration.toDouble()
        val estimatedContentBytes = (duration / 1000L).coerceAtLeast(1L) * ESTIMATED_MP4_BYTES_PER_SECOND
        return (estimatedContentBytes * ratio).toLong().coerceAtLeast(0L)
    }

    private suspend fun warmSingleResource(
        resource: VideoResource,
        uri: Uri,
        position: Long,
        length: Long,
        key: String,
        preferMemory: Boolean
    ): Long {
        if (length == 0L) return 0L
        val normalizedKey = CacheKeyNormalizer.normalize("$key@$position:$length")
        if (preferMemory) {
            cacheManager.memoryGet(normalizedKey)?.let { return it.size.toLong() }
        }
        val dataSource = cacheManager.cacheDataSourceFactory.createDataSource()
        val spec = DataSpec.Builder()
            .setUri(uri)
            .setPosition(position)
            .setLength(length)
            .setKey(key)
            .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION or DataSpec.FLAG_MIGHT_NOT_USE_FULL_NETWORK_SPEED)
            .build()
        var total = 0L
        return runCatching {
            val writer = CacheWriter(dataSource, spec, null) { _, _, newBytesCached ->
                total += newBytesCached
            }
            val cancelHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
                if (cause != null) writer.cancel()
            }
            try {
                writer.cache()
                if (preferMemory && length in 1..AdvancedCachePolicy.SMALL_RESOURCE_MEMORY_LIMIT_BYTES) {
                    readSmallResourceForMemory(resource, uri, position, length, key, normalizedKey)
                }
                total
            } finally {
                cancelHandle?.dispose()
                runCatching { dataSource.close() }
            }
        }.onFailure {
            metrics.preload(resource.id, resource.sourceType, "skipped: ${it.message}")
        }.getOrDefault(total)
    }

    private fun readSmallResourceForMemory(
        resource: VideoResource,
        uri: Uri,
        position: Long,
        length: Long,
        key: String,
        normalizedKey: String
    ) {
        runCatching {
            val dataSource = cacheManager.cacheDataSourceFactory.createDataSource()
            try {
                dataSource.open(
                    DataSpec.Builder()
                        .setUri(uri)
                        .setPosition(position)
                        .setLength(length)
                        .setKey(key)
                        .build()
                )
                val bytes = ByteArray(length.toInt())
                var offset = 0
                while (offset < bytes.size) {
                    val read = dataSource.read(bytes, offset, bytes.size - offset)
                    if (read <= 0) break
                    offset += read
                }
                if (offset > 0) {
                    cacheManager.memoryPut(normalizedKey, bytes.copyOf(offset))
                }
            } finally {
                dataSource.close()
            }
        }.onFailure {
            metrics.preload(resource.id, resource.sourceType, "memory tier skipped: ${it.message}")
        }
    }

    private fun androidx.media3.datasource.DataSource.openStream(): java.io.InputStream {
        return object : java.io.InputStream() {
            override fun read(): Int {
                val one = ByteArray(1)
                val count = read(one, 0, 1)
                return if (count == C.RESULT_END_OF_INPUT) -1 else one[0].toInt() and 0xFF
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val count = this@openStream.read(buffer, offset, length)
                return if (count == C.RESULT_END_OF_INPUT) -1 else count
            }
        }
    }

    private inline fun <T> androidx.media3.datasource.DataSource.useDataSource(
        block: (androidx.media3.datasource.DataSource) -> T
    ): T {
        try {
            return block(this)
        } finally {
            runCatching { close() }
        }
    }

    private fun dataSpec(uri: Uri, length: Long, key: String): DataSpec {
        return DataSpec.Builder()
            .setUri(uri)
            .setPosition(0L)
            .setLength(length)
            .setKey(key)
            .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
            .build()
    }

    private data class WarmedMediaPlaylist(
        val playlist: HlsMediaPlaylist,
        val bytesRead: Long
    )

    private data class HlsSegmentWarmResult(
        val bytesWarmed: Long = 0L,
        val skippedSegments: Int = 0
    )

    private companion object {
        const val PRELOAD_ITEM_COUNT = 3
        const val PRELOAD_BYTES_NEAR = 8L * 1024L * 1024L
        const val PRELOAD_BYTES_FAR = 3L * 1024L * 1024L
        const val ACTIVE_AHEAD_PRELOAD_BYTES = AdvancedCachePolicy.ACTIVE_AHEAD_MP4_BYTES
        const val PLAYLIST_PRELOAD_BYTES = 256L * 1024L
        const val KEY_PRELOAD_BYTES = 16L * 1024L
        const val MAX_PRELOAD_HEIGHT = 720
        const val ENABLE_FULL_HLS_MEDIA_SEGMENT_WARMING = true
        const val ENABLE_HLS_ACTIVE_AHEAD_PRELOAD = true
        const val ESTIMATED_MP4_BYTES_PER_SECOND = 256L * 1024L
        const val ACTIVE_AHEAD_COOLDOWN_MS = 8_000L
        const val ACTIVE_AHEAD_TARGET_STEP_MS = 15_000L
    }
}
