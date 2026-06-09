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
import com.example.minifeed.media.CacheKeyNormalizer
import com.example.minifeed.media.Media3CacheManager
import com.example.minifeed.metrics.MetricsReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

@OptIn(UnstableApi::class)
class Media3PreloadController(
    private val cacheManager: Media3CacheManager,
    private val metrics: MetricsReporter
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null

    fun onActiveItemChanged(activeIndex: Int, feedItems: List<FeedItem>) {
        val targets = (1..PRELOAD_ITEM_COUNT)
            .mapNotNull { offset -> feedItems.getOrNull(activeIndex + offset) }
            .distinctBy { CacheKeyNormalizer.normalize(it.resource.url) }
        activeJob?.cancel()
        activeJob = scope.launch {
            targets.forEachIndexed { index, item ->
                val bytes = if (index == 0) PRELOAD_BYTES_NEAR else PRELOAD_BYTES_FAR
                warm(item, bytes)
            }
        }
    }

    suspend fun cancel() {
        activeJob?.cancelAndJoin()
        activeJob = null
    }

    private suspend fun warm(item: FeedItem, maxBytes: Long) = withContext(Dispatchers.IO) {
        when (item.resource.sourceType) {
            SourceType.HLS -> warmHls(item.resource, maxBytes)
            SourceType.MP4 -> warmSingleResource(
                resource = item.resource,
                uri = Uri.parse(item.resource.url),
                position = 0L,
                length = maxBytes,
                key = CacheKeyNormalizer.normalize(item.resource.url)
            )
        }
    }

    private suspend fun warmHls(resource: VideoResource, maxBytes: Long) {
        var total = 0L
        val parser = HlsPlaylistParser()
        val rootUri = Uri.parse(resource.url)
        val rootKey = CacheKeyNormalizer.normalize(resource.url)
        total += warmSingleResource(resource, rootUri, 0L, PLAYLIST_PRELOAD_BYTES, rootKey)
        val rootPlaylist = runCatching {
            cacheManager.cacheDataSourceFactory.createDataSource().useDataSource { dataSource ->
                dataSource.open(dataSpec(rootUri, C.LENGTH_UNSET.toLong(), rootKey))
                parser.parse(rootUri, dataSource.openStream())
            }
        }.getOrElse { error ->
            metrics.preload(resource.id, resource.sourceType, "hls playlist skipped: ${error.message}")
            return
        }

        val mediaPlaylists = when (rootPlaylist) {
            is HlsMediaPlaylist -> listOf(rootPlaylist)
            is HlsMultivariantPlaylist -> {
                val variant = selectPreloadVariant(rootPlaylist) ?: return
                val variantUri = variant.url
                val videoPlaylist = loadMediaPlaylist(resource, variantUri, rootPlaylist)
                    ?.also { total += it.bytesRead }
                    ?.playlist ?: return
                val audioPlaylist = selectAudioRendition(rootPlaylist, variant)
                    ?.takeUnless { it == variantUri }
                    ?.let { loadMediaPlaylist(resource, it, rootPlaylist) }
                    ?.also { total += it.bytesRead }
                    ?.playlist
                listOfNotNull(videoPlaylist, audioPlaylist)
            }
            else -> return
        }

        val seen = linkedSetOf<String>()
        val segmentWarmResult = warmHlsSegments(resource, mediaPlaylists, maxBytes - total, seen)
        total += segmentWarmResult.bytesWarmed
        metrics.preload(
            resource.id,
            resource.sourceType,
            "hls warmed ${total}B playlists=${mediaPlaylists.size} segments=${seen.size} skippedSegments=${segmentWarmResult.skippedSegments}"
        )
    }

    private suspend fun loadMediaPlaylist(
        resource: VideoResource,
        playlistUri: Uri,
        multivariantPlaylist: HlsMultivariantPlaylist
    ): WarmedMediaPlaylist? {
        val playlistKey = CacheKeyNormalizer.normalize(playlistUri.toString())
        val bytesRead = warmSingleResource(resource, playlistUri, 0L, PLAYLIST_PRELOAD_BYTES, playlistKey)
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
        return variants
            .filter { variant ->
                val height = variant.format.height
                height <= 0 || height <= MAX_PRELOAD_HEIGHT
            }
            .ifEmpty { variants }
            .minWithOrNull(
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
                total += warmSingleResource(resource, keyUri, 0L, KEY_PRELOAD_BYTES, key)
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
        return HlsSegmentWarmResult(total + warmSingleResource(resource, uri, start, length, key))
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

    private suspend fun warmSingleResource(
        resource: VideoResource,
        uri: Uri,
        position: Long,
        length: Long,
        key: String
    ): Long {
        if (length == 0L) return 0L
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
                total
            } finally {
                cancelHandle?.dispose()
                runCatching { dataSource.close() }
            }
        }.onFailure {
            metrics.preload(resource.id, resource.sourceType, "skipped: ${it.message}")
        }.getOrDefault(total)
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
        const val PRELOAD_BYTES_NEAR = 3L * 1024L * 1024L
        const val PRELOAD_BYTES_FAR = 1L * 1024L * 1024L
        const val PLAYLIST_PRELOAD_BYTES = 256L * 1024L
        const val KEY_PRELOAD_BYTES = 16L * 1024L
        const val MAX_PRELOAD_HEIGHT = 720
        const val ENABLE_FULL_HLS_MEDIA_SEGMENT_WARMING = false
    }
}
