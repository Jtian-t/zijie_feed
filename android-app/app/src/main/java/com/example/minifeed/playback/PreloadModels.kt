package com.example.minifeed.playback

import com.example.minifeed.data.SourceType
import com.example.minifeed.media.CacheBudgetSnapshot

enum class PreloadKind {
    NEXT_ITEM,
    ACTIVE_AHEAD
}

data class PreloadPlan(
    val kind: PreloadKind,
    val resourceId: String,
    val sourceType: SourceType,
    val startPositionMs: Long,
    val targetPositionMs: Long,
    val maxBytes: Long
)

data class PreloadStatus(
    val activeAheadEndMs: Long = 0L,
    val nextItemCount: Int = 0,
    val lastKind: PreloadKind? = null,
    val lastDetail: String = "",
    val cacheBudget: CacheBudgetSnapshot? = null
)
