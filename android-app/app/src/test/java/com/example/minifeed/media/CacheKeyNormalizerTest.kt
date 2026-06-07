package com.example.minifeed.media

import org.junit.Assert.assertEquals
import org.junit.Test

class CacheKeyNormalizerTest {
    @Test
    fun normalizeRemovesVolatileSignatureQueryKeys() {
        val normalized = CacheKeyNormalizer.normalize(
            "HTTPS://Example.COM/video.mp4?token=abc&quality=720p&expires=123"
        )

        assertEquals("https://example.com/video.mp4?quality=720p", normalized)
    }

    @Test
    fun normalizeSortsStableQueryKeys() {
        val normalized = CacheKeyNormalizer.normalize(
            "https://example.com/hls/master.m3u8?b=2&a=1"
        )

        assertEquals("https://example.com/hls/master.m3u8?a=1&b=2", normalized)
    }
}
