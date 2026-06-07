package com.example.minifeed.media

import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import com.example.minifeed.data.SourceType
import com.example.minifeed.data.VideoResource

object Media3SourceFactory {
    fun mediaItem(resource: VideoResource): MediaItem {
        val mime = when (resource.sourceType) {
            SourceType.HLS -> MimeTypes.APPLICATION_M3U8
            SourceType.MP4 -> MimeTypes.VIDEO_MP4
        }
        return MediaItem.Builder()
            .setMediaId(resource.id)
            .setUri(resource.url)
            .setMimeType(mime)
            .setCustomCacheKey(CacheKeyNormalizer.normalize(resource.url))
            .setTag(resource)
            .build()
    }
}
