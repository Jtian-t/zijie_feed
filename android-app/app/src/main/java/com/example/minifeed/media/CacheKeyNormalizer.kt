package com.example.minifeed.media

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

object CacheKeyNormalizer {
    private val volatileQueryKeys = setOf(
        "token",
        "signature",
        "expires",
        "x-amz-signature",
        "x-amz-credential",
        "x-amz-date",
        "x-amz-expires",
        "x-amz-security-token"
    )

    fun normalize(url: String): String {
        val uri = URI(url.trim())
        val scheme = uri.scheme?.lowercase(Locale.US) ?: "https"
        val host = uri.host?.lowercase(Locale.US).orEmpty()
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        val query = uri.rawQuery
            .orEmpty()
            .split('&')
            .filter { it.isNotBlank() }
            .map { rawPair ->
                val key = rawPair.substringBefore('=').decodeQueryPart()
                val value = rawPair.substringAfter('=', "").decodeQueryPart()
                key to value
            }
            .filterNot { (key, _) -> key.lowercase(Locale.US) in volatileQueryKeys }
            .sortedWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second })
            .map { (key, value) -> "${key.encodeQueryPart()}=${value.encodeQueryPart()}" }
            .joinToString("&")
        return buildString {
            append(scheme)
            append("://")
            append(host)
            append(port)
            append(path)
            if (query.isNotBlank()) {
                append('?')
                append(query)
            }
        }
    }

    private fun String.decodeQueryPart(): String {
        return URLDecoder.decode(this, StandardCharsets.UTF_8)
    }

    private fun String.encodeQueryPart(): String {
        return URLEncoder.encode(this, StandardCharsets.UTF_8).replace("+", "%20")
    }
}
