package com.example.minifeed.metrics

import android.content.Context
import android.util.Log
import com.example.minifeed.data.SourceType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PlaybackMetric(
    val event: String,
    val itemId: String?,
    val positionMs: Long? = null,
    val elapsedMs: Long? = null,
    val detail: String? = null
)

class MetricsReporter {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var metricsDir: File? = null
    private var sessionFile: File? = null
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US)

    fun init(context: Context) {
        metricsDir = File(context.filesDir, "metrics").also { it.mkdirs() }
        val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        sessionFile = File(metricsDir, "session-${timestamp}.jsonl")
    }

    fun playback(metric: PlaybackMetric) {
        Log.d(
            "MiniFeedPlayback",
            "event=${metric.event} item=${metric.itemId} pos=${metric.positionMs} elapsed=${metric.elapsedMs} detail=${metric.detail}"
        )
        writeJson(buildJson {
            put("tag", "playback")
            put("ts", dateFormat.format(Date()))
            put("event", metric.event)
            metric.itemId?.let { put("item", it) }
            metric.positionMs?.let { put("pos_ms", it) }
            metric.elapsedMs?.let { put("elapsed_ms", it) }
            metric.detail?.let { put("detail", it) }
        })
    }

    fun preload(itemId: String, sourceType: SourceType, detail: String) {
        Log.d("MiniFeedPreload", "item=$itemId type=$sourceType detail=$detail")
        writeJson(buildJson {
            put("tag", "preload")
            put("ts", dateFormat.format(Date()))
            put("item", itemId)
            put("type", sourceType.name)
            put("detail", detail)
        })
    }

    fun discovery(detail: String) {
        Log.d("MiniFeedDiscovery", detail)
        writeJson(buildJson {
            put("tag", "discovery")
            put("ts", dateFormat.format(Date()))
            put("detail", detail)
        })
    }

    private fun writeJson(json: JSONObject) {
        val file = sessionFile ?: return
        scope.launch {
            runCatching {
                file.appendText(json.toString() + "\n")
            }
        }
    }

    private fun buildJson(block: JSONObject.() -> Unit): JSONObject {
        return JSONObject().apply(block)
    }
}
