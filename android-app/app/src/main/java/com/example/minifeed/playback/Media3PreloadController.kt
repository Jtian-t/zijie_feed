package com.example.minifeed.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import com.example.minifeed.data.FeedItem
import com.example.minifeed.media.CacheKeyNormalizer
import com.example.minifeed.media.Media3CacheManager
import com.example.minifeed.metrics.MetricsReporter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
                val bytes = when {
                    index == 0 -> PRELOAD_BYTES_NEAR
                    else -> PRELOAD_BYTES_FAR
                }
                warm(item, bytes)
            }
        }
    }

    suspend fun cancel() {
        activeJob?.cancelAndJoin()
        activeJob = null
    }

    private suspend fun warm(item: FeedItem, maxBytes: Long) = withContext(Dispatchers.IO) {
        val dataSource = cacheManager.cacheDataSourceFactory.createDataSource()
        val dataSpec = DataSpec.Builder()
            .setUri(Uri.parse(item.resource.url))
            .setPosition(0)
            .setLength(maxBytes)
            .setKey(CacheKeyNormalizer.normalize(item.resource.url))
            .setFlags(DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
            .build()
        val buffer = ByteArray(32 * 1024)
        var total = 0L
        runCatching {
            dataSource.open(dataSpec)
            while (total < maxBytes) {
                val read = dataSource.read(buffer, 0, buffer.size)
                if (read <= 0) break
                total += read
            }
        }.onSuccess {
            metrics.preload(item.resource.id, item.resource.sourceType, "warmed ${total}B")
        }.onFailure {
            metrics.preload(item.resource.id, item.resource.sourceType, "skipped: ${it.message}")
        }
        runCatching { dataSource.close() }
    }

    private companion object {
        const val PRELOAD_ITEM_COUNT = 3
        const val PRELOAD_BYTES_NEAR = 3L * 1024L * 1024L
        const val PRELOAD_BYTES_FAR = 1L * 1024L * 1024L
    }
}
