package com.example.minifeed.data

import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogJsonParserTest {
    @Test
    fun parseBootstrapCatalogShape() {
        val payload = CatalogJsonParser.parse(
            """
            {
              "remoteCatalogs": ["https://cdn.example.com/catalog.json"],
              "items": [
                {
                  "id": "one",
                  "title": "One",
                  "author": "Demo",
                  "url": "https://example.com/master.m3u8",
                  "sourceType": "HLS",
                  "width": 1280,
                  "height": 720,
                  "durationMs": 30000,
                  "contentFamilyKey": "family",
                  "license": "test",
                  "provenance": "unit",
                  "stability": "STABLE",
                  "tags": ["hls"]
                }
              ]
            }
            """.trimIndent()
        )

        assertEquals(listOf("https://cdn.example.com/catalog.json"), payload.remoteCatalogs)
        assertEquals(1, payload.resources.size)
        assertEquals(SourceType.HLS, payload.resources.first().sourceType)
        assertEquals("family", payload.resources.first().contentFamilyKey)
    }
}
