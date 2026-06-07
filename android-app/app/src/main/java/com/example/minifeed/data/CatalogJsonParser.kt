package com.example.minifeed.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

object CatalogJsonParser {
    fun parse(json: String): CatalogPayload {
        val root = JSONObject(json)
        val remotes = root.optJSONArray("remoteCatalogs").toStringList()
        val items = root.optJSONArray("items").toResources()
        return CatalogPayload(remotes, items)
    }

    private fun JSONArray?.toStringList(): List<String> {
        if (this == null) return emptyList()
        return buildList {
            for (index in 0 until length()) {
                optString(index).trim().takeIf { it.isNotEmpty() }?.let(::add)
            }
        }
    }

    private fun JSONArray?.toResources(): List<VideoResource> {
        if (this == null) return emptyList()
        return buildList {
            for (index in 0 until length()) {
                val item = optJSONObject(index) ?: continue
                val url = item.optString("url").trim()
                if (url.isEmpty()) continue
                val sourceType = when (item.optString("sourceType").uppercase(Locale.US)) {
                    "HLS" -> SourceType.HLS
                    else -> SourceType.MP4
                }
                val stability = when (item.optString("stability").uppercase(Locale.US)) {
                    "EXPERIMENTAL" -> ResourceStability.EXPERIMENTAL
                    else -> ResourceStability.STABLE
                }
                add(
                    VideoResource(
                        id = item.optString("id").ifBlank { "resource-${url.hashCode()}" },
                        title = item.optString("title").ifBlank { url.substringAfterLast('/') },
                        author = item.optString("author").ifBlank { "Unknown" },
                        url = url,
                        sourceType = sourceType,
                        width = item.optInt("width", 720),
                        height = item.optInt("height", 1280),
                        durationMs = item.optLong("durationMs", 30_000L).coerceAtLeast(1_000L),
                        bitrateKbps = item.optInt("bitrateKbps").takeIf { it > 0 },
                        contentFamilyKey = item.optString("contentFamilyKey").ifBlank { url },
                        license = item.optString("license").ifBlank { "Unknown" },
                        provenance = item.optString("provenance").ifBlank { "local-bootstrap" },
                        stability = stability,
                        tags = item.optJSONArray("tags").toStringList()
                    )
                )
            }
        }
    }
}
