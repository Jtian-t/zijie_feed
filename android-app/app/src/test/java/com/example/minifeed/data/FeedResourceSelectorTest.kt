package com.example.minifeed.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class FeedResourceSelectorTest {
    @Test
    fun orderedDeduplicatesUrlAndAvoidsAdjacentFamiliesWhenPossible() {
        val resources = listOf(
            resource("hls-a", SourceType.HLS, "family-a", "https://example.com/a.m3u8"),
            resource("hls-a-copy", SourceType.HLS, "family-a", "https://example.com/a.m3u8"),
            resource("mp4-b", SourceType.MP4, "family-b", "https://example.com/b.mp4"),
            resource("hls-c", SourceType.HLS, "family-c", "https://example.com/c.m3u8")
        )

        val ordered = FeedResourceSelector.ordered(resources)

        assertEquals(3, ordered.size)
        assertEquals(ordered.map { it.url }.distinct().size, ordered.size)
        assertNotEquals(ordered[0].contentFamilyKey, ordered[1].contentFamilyKey)
    }

    private fun resource(id: String, type: SourceType, family: String, url: String): VideoResource {
        return VideoResource(
            id = id,
            title = id,
            author = "unit",
            url = url,
            sourceType = type,
            width = 720,
            height = 1280,
            durationMs = 30_000,
            bitrateKbps = null,
            contentFamilyKey = family,
            license = "test",
            provenance = "unit",
            stability = ResourceStability.STABLE,
            verified = true
        )
    }
}
