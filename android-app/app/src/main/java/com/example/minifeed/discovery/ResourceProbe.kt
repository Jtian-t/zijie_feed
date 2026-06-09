package com.example.minifeed.discovery

import com.example.minifeed.data.SourceType
import com.example.minifeed.data.VideoResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.minifeed.network.RetryInterceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ProbeResult(
    val playable: Boolean,
    val finalUrl: String,
    val sourceType: SourceType,
    val mimeType: String?,
    val reason: String
)

class ResourceProbe(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .callTimeout(5000, TimeUnit.MILLISECONDS)
        .addInterceptor(RetryInterceptor(maxRetries = 2, backoffMs = 800L))
        .build()
) {
    suspend fun probe(resource: VideoResource): ProbeResult = withContext(Dispatchers.IO) {
        val safeUrl = resource.url.trim()
        val guard = validateUrlSafety(safeUrl)
        if (guard != null) {
            return@withContext ProbeResult(false, safeUrl, resource.sourceType, null, guard)
        }
        when (resource.sourceType) {
            SourceType.HLS -> probeHls(safeUrl)
            SourceType.MP4 -> probeMp4(safeUrl)
        }
    }

    private fun probeMp4(url: String): ProbeResult {
        val headRequest = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-65535")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        val headResult = executeProbe(url, SourceType.MP4, headRequest) { body ->
            val header = body.take(32)
            val hasFtyp = header.contains("ftyp")
            if (hasFtyp) null else "MP4 header did not expose ftyp atom"
        }
        if (!headResult.playable) return headResult

        val contentLength = fetchContentLength(url)
        if (contentLength in 1..LARGE_FILE_THRESHOLD_BYTES) {
            return headResult
        }
        val tailOk = probeMp4Tail(url)
        return if (tailOk) {
            headResult
        } else {
            headResult.copy(
                playable = true,
                reason = "probe ok, large file (MOOV may be at end, playback may be slow)"
            )
        }
    }

    private fun probeMp4Tail(url: String): Boolean {
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=-262144")
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                response.code == 206
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun fetchContentLength(url: String): Long {
        val request = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", USER_AGENT)
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                response.header("Content-Length")?.toLongOrNull() ?: -1L
            }
        } catch (_: Exception) {
            -1L
        }
    }

    private fun probeHls(url: String): ProbeResult {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        return executeProbe(url, SourceType.HLS, request) { body ->
            val bounded = body.take(256 * 1024)
            val isPlaylist = bounded.contains("#EXTM3U") &&
                (bounded.contains("#EXT-X-STREAM-INF") || bounded.contains("#EXTINF"))
            if (isPlaylist) null else "HLS playlist markers missing"
        }
    }

    private fun executeProbe(
        originalUrl: String,
        sourceType: SourceType,
        request: Request,
        validator: (String) -> String?
    ): ProbeResult {
        return try {
            client.newCall(request).execute().use { response ->
                val mime = response.header("Content-Type")
                val finalUrl = response.request.url.toString()
                if (response.code !in listOf(200, 204, 206)) {
                    return ProbeResult(false, finalUrl, sourceType, mime, "HTTP ${response.code}")
                }
                val body = response.body?.string().orEmpty()
                val validationError = validator(body)
                if (validationError == null) {
                    ProbeResult(true, finalUrl, sourceType, mime, "probe ok")
                } else {
                    ProbeResult(false, finalUrl, sourceType, mime, validationError)
                }
            }
        } catch (error: IOException) {
            ProbeResult(false, originalUrl, sourceType, null, error.message ?: "network probe failed")
        } catch (error: IllegalArgumentException) {
            ProbeResult(false, originalUrl, sourceType, null, error.message ?: "invalid URL")
        }
    }

    private fun validateUrlSafety(url: String): String? {
        val uri = runCatching { URI(url) }.getOrElse { return "invalid URI" }
        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "https" && scheme != "http") return "only http/https resources are allowed"
        val host = uri.host ?: return "missing host"
        val addresses = runCatching { InetAddress.getAllByName(host).toList() }.getOrDefault(emptyList())
        if (addresses.any { address ->
                address.isAnyLocalAddress ||
                    address.isLoopbackAddress ||
                    address.isLinkLocalAddress ||
                    address.isSiteLocalAddress
            }
        ) {
            return "private or local network resource rejected"
        }
        return null
    }

    private companion object {
        const val USER_AGENT = "NovaMiniFeed/1.0 Media3ResourceProbe"
        const val LARGE_FILE_THRESHOLD_BYTES = 50L * 1024L * 1024L
    }
}
