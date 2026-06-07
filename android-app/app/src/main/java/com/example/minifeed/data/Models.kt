package com.example.minifeed.data

enum class SourceType {
    MP4,
    HLS
}

enum class ResourceStability {
    STABLE,
    EXPERIMENTAL
}

data class VideoResource(
    val id: String,
    val title: String,
    val author: String,
    val url: String,
    val sourceType: SourceType,
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val bitrateKbps: Int?,
    val contentFamilyKey: String,
    val license: String,
    val provenance: String,
    val stability: ResourceStability,
    val tags: List<String> = emptyList(),
    val verified: Boolean = false,
    val probeReason: String? = null
)

data class FeedItem(
    val feedId: String,
    val resource: VideoResource,
    val ordinal: Int
) {
    val stableId: Long = feedId.hashCode().toLong()
}

data class LocalSocialState(
    val liked: Boolean = false,
    val likeCount: Int = 0,
    val comments: List<String> = emptyList()
)

data class CatalogPayload(
    val remoteCatalogs: List<String>,
    val resources: List<VideoResource>
)
