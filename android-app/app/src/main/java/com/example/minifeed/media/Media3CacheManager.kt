package com.example.minifeed.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class Media3CacheManager(context: Context) {
    private val appContext = context.applicationContext
    private val databaseProvider = StandaloneDatabaseProvider(appContext)
    private val cacheDir = File(appContext.cacheDir, "media3-playback-cache-v3")
    private val evictor = LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES)
    private val memoryTier = MemoryTierCache(AdvancedCachePolicy.MEMORY_TIER_BYTES)
    private var peakHeapUsedBytes = 0L

    val simpleCache: SimpleCache by lazy {
        SimpleCache(cacheDir, evictor, databaseProvider)
    }

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val upstreamFactory = DefaultDataSource.Factory(
        appContext,
        OkHttpDataSource.Factory(okHttpClient)
            .setUserAgent("NovaMiniFeed/1.0 Media3")
    )

    val cacheDataSourceFactory: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(simpleCache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setCacheKeyFactory { dataSpec ->
                CacheKeyNormalizer.normalize(dataSpec.key ?: dataSpec.uri.toString())
            }
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
    }

    fun memoryGet(key: String): ByteArray? = memoryTier.get(CacheKeyNormalizer.normalize(key))

    fun memoryPut(key: String, bytes: ByteArray): Boolean {
        recordHeapSample()
        if (bytes.size > AdvancedCachePolicy.SMALL_RESOURCE_MEMORY_LIMIT_BYTES) return false
        if (!isUnderMemoryBudget(bytes.size.toLong())) return false
        return memoryTier.put(CacheKeyNormalizer.normalize(key), bytes)
    }

    fun cacheBudgetSnapshot(): CacheBudgetSnapshot {
        val heapUsed = recordHeapSample()
        return CacheBudgetSnapshot(
            heapUsedBytes = heapUsed,
            heapMaxBytes = Runtime.getRuntime().maxMemory(),
            peakHeapUsedBytes = peakHeapUsedBytes,
            memoryTierBytes = memoryTier.sizeBytes(),
            memoryTierMaxBytes = AdvancedCachePolicy.MEMORY_TIER_BYTES,
            diskTierMaxBytes = MAX_CACHE_BYTES,
            memoryBudgetBytes = AdvancedCachePolicy.MEMORY_PEAK_BUDGET_BYTES
        )
    }

    private fun isUnderMemoryBudget(incomingBytes: Long): Boolean {
        val heapUsed = recordHeapSample()
        val projected = heapUsed + memoryTier.sizeBytes() + incomingBytes
        return projected <= AdvancedCachePolicy.MEMORY_PEAK_BUDGET_BYTES
    }

    private fun recordHeapSample(): Long {
        val heapUsed = AdvancedCachePolicy.heapUsedBytes()
        if (heapUsed > peakHeapUsedBytes) peakHeapUsedBytes = heapUsed
        return heapUsed
    }

    fun release() {
        memoryTier.clear()
        runCatching { simpleCache.release() }
    }

    companion object {
        const val MAX_CACHE_BYTES: Long = 512L * 1024L * 1024L
    }
}
