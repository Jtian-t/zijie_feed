package com.example.minifeed.discovery

import com.example.minifeed.BuildConfig
import com.example.minifeed.data.CatalogPayload
import com.example.minifeed.data.CatalogRepository
import com.example.minifeed.data.SourceType
import com.example.minifeed.data.VideoResource
import com.example.minifeed.media.CacheKeyNormalizer
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.minifeed.network.RetryInterceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

data class DiscoveryReport(
    val resources: List<VideoResource>,
    val verifiedCount: Int,
    val rejectedCount: Int,
    val notes: List<String>
)

class ResourceDiscoveryService(
    private val repository: CatalogRepository,
    private val probe: ResourceProbe = ResourceProbe(),
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .callTimeout(5000, TimeUnit.MILLISECONDS)
        .addInterceptor(RetryInterceptor(maxRetries = 2, backoffMs = 800L))
        .build()
) {
    suspend fun discover(): DiscoveryReport {
        val bootstrap = repository.loadBootstrap()
        val remotePayloads = fetchRemoteCatalogs(bootstrap.remoteCatalogs + configuredRemoteCatalogs())
        val merged = (bootstrap.resources + remotePayloads.flatMap { it.resources })
            .dedupeByPlayableIdentity()
            .selectOnePerContent()

        val probed = coroutineScope {
            merged.map { resource ->
                async {
                    val result = probe.probe(resource)
                    resource.copy(
                        url = result.finalUrl,
                        verified = result.playable,
                        probeReason = result.reason
                    )
                }
            }.awaitAll()
        }

        val sorted = probed.sortedWith(
            compareByDescending<VideoResource> { it.verified }
                .thenBy { it.stability.ordinal }
        )
        return DiscoveryReport(
            resources = sorted,
            verifiedCount = probed.count { it.verified },
            rejectedCount = probed.count { !it.verified },
            notes = probed.filterNot { it.verified }.map { "${it.id}: ${it.probeReason}" }
        )
    }

    private suspend fun fetchRemoteCatalogs(urls: List<String>): List<CatalogPayload> = withContext(Dispatchers.IO) {
        urls.distinct()
            .filter { it.startsWith("https://") }
            .mapNotNull { url ->
                runCatching {
                    val request = Request.Builder().url(url).get().build()
                    httpClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@mapNotNull null
                        com.example.minifeed.data.CatalogJsonParser.parse(response.body?.string().orEmpty())
                    }
                }.getOrNull()
            }
    }

    private fun configuredRemoteCatalogs(): List<String> {
        return BuildConfig.REMOTE_CATALOG_URLS
            .split(',')
            .map { it.trim() }
            .filter { it.startsWith("https://") }
    }

    private fun List<VideoResource>.dedupeByPlayableIdentity(): List<VideoResource> {
        val seenUrls = linkedSetOf<String>()
        return filter { resource ->
            seenUrls.add(CacheKeyNormalizer.normalize(resource.url))
        }
    }

    private fun List<VideoResource>.selectOnePerContent(): List<VideoResource> {
        return groupBy { it.contentFamilyKey.contentRoot() }
            .values
            .map { familyResources ->
                val hlsEntries = familyResources.filter { it.sourceType == SourceType.HLS }
                if (hlsEntries.isNotEmpty()) {
                    hlsEntries.minWithOrNull(
                        compareByDescending<VideoResource> { it.verified }
                            .thenBy { it.stability.ordinal }
                            .thenBy { it.url.pathDepth() }
                            .thenBy { if (it.url.isMasterPlaylist()) 0 else 1 }
                            .thenBy { it.url.length }
                            .thenBy { it.bitrateKbps ?: Int.MAX_VALUE }
                    ) ?: hlsEntries.first()
                } else {
                    familyResources.maxWithOrNull(
                        compareByDescending<VideoResource> { it.verified }
                            .thenBy { it.stability.ordinal }
                            .thenByDescending { it.bitrateKbps ?: 0 }
                            .thenByDescending { it.width * it.height }
                    ) ?: familyResources.first()
                }
            }
            .sortedWith(
                compareByDescending<VideoResource> { it.verified }
                    .thenBy { it.stability.ordinal }
            )
    }

    private companion object {
        const val MAX_PER_CONTENT_FAMILY = 3
    }
}

private fun String.contentRoot(): String {
    return this
        .replace(Regex("(-r\\d+|-alt|-final|-ref|-\\d+)$"), "")
        .replace(Regex("(-variants.*)$"), "")
        .let { root ->
            when {
                root.startsWith("apple-bipbop") -> "apple-bipbop"
                else -> root
            }
        }
}

private fun String.pathDepth(): Int {
    return java.net.URI(this).path.count { it == '/' }
}

private fun String.isMasterPlaylist(): Boolean {
    val lower = this.lowercase()
    return lower.endsWith("/master.m3u8") ||
        lower.endsWith("/stream.m3u8") ||
        lower.contains("variant.m3u8")
}
