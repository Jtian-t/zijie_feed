package com.example.minifeed.media

import java.util.LinkedHashMap

enum class CacheTier {
    MEMORY,
    DISK,
    NETWORK
}

data class CacheBudgetSnapshot(
    val heapUsedBytes: Long,
    val heapMaxBytes: Long,
    val peakHeapUsedBytes: Long,
    val memoryTierBytes: Long,
    val memoryTierMaxBytes: Long,
    val diskTierMaxBytes: Long,
    val memoryBudgetBytes: Long
) {
    val underMemoryBudget: Boolean = heapUsedBytes <= memoryBudgetBytes && peakHeapUsedBytes <= memoryBudgetBytes
}

class MemoryTierCache(private val maxBytes: Long) {
    private data class Entry(
        val bytes: ByteArray,
        val timestampMs: Long
    )

    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var currentBytes = 0L

    @Synchronized
    fun get(key: String): ByteArray? = entries[key]?.bytes

    @Synchronized
    fun put(key: String, bytes: ByteArray): Boolean {
        if (bytes.size > maxBytes) return false
        entries.remove(key)?.let { currentBytes -= it.bytes.size.toLong() }
        entries[key] = Entry(bytes, System.currentTimeMillis())
        currentBytes += bytes.size.toLong()
        trimToBudget()
        return true
    }

    @Synchronized
    fun sizeBytes(): Long = currentBytes

    @Synchronized
    fun clear() {
        entries.clear()
        currentBytes = 0L
    }

    @Synchronized
    private fun trimToBudget() {
        val iterator = entries.entries.iterator()
        while (currentBytes > maxBytes && iterator.hasNext()) {
            val removed = iterator.next()
            currentBytes -= removed.value.bytes.size.toLong()
            iterator.remove()
        }
    }
}

object AdvancedCachePolicy {
    const val MEMORY_PEAK_BUDGET_BYTES = 200L * 1024L * 1024L
    const val MEMORY_TIER_BYTES = 24L * 1024L * 1024L
    const val SMALL_RESOURCE_MEMORY_LIMIT_BYTES = 512L * 1024L
    const val ACTIVE_AHEAD_MIN_GAP_MS = 12_000L
    const val ACTIVE_AHEAD_TARGET_MS = 45_000L
    const val ACTIVE_AHEAD_MP4_BYTES = 4L * 1024L * 1024L
    const val ACTIVE_AHEAD_HLS_SEGMENTS = 2

    fun heapUsedBytes(runtime: Runtime = Runtime.getRuntime()): Long {
        return runtime.totalMemory() - runtime.freeMemory()
    }
}
