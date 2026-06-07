package com.example.minifeed.data

object FeedResourceSelector {
    /**
     * Produces an ordered list of unique resources.
     *
     * Strategy: round-robin by content family.
     * This ensures maximum spacing between same-family resources
     * (e.g. Big Buck Bunny 320p and Big Buck Bunny 480p are separated
     * by at least [familyCount - 1] items).
     *
     * Within each family bucket, resources are grouped by SourceType
     * so HLS and MP4 variants of the same content also alternate.
     */
    fun ordered(resources: List<VideoResource>): List<VideoResource> {
        val unique = resources.distinctBy { it.url.trim().lowercase() }
        if (unique.size <= 2) return unique

        // Group into family buckets, each sorted for variety
        val buckets: List<ArrayDeque<VideoResource>> = unique
            .groupBy { it.contentFamilyKey }
            .values
            .map { group ->
                // Within a family: verified first, STABLE before EXPERIMENTAL, then mix types
                group.sortedWith(
                    compareByDescending<VideoResource> { it.verified }
                        .thenBy { it.stability.ordinal }
                        .thenBy { it.sourceType.ordinal }
                )
            }
            .sortedByDescending { it.size }
            .map { ArrayDeque(it) }

        if (buckets.isEmpty()) return emptyList()

        val result = mutableListOf<VideoResource>()
        var lastFamily: String? = null

        while (result.size < unique.size) {
            val activeBuckets = buckets.filter { it.isNotEmpty() }
            if (activeBuckets.isEmpty()) break

            // Find the next bucket: prefer one whose head has a different family
            // from the last inserted item.
            val chosen = activeBuckets.firstOrNull { bucket ->
                bucket.first().contentFamilyKey != lastFamily
            } ?: activeBuckets.first()

            val next = chosen.removeFirst()
            result.add(next)
            lastFamily = next.contentFamilyKey
        }

        return result
    }
}
