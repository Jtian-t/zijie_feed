package com.example.minifeed.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryTierCacheTest {
    @Test
    fun evictsLeastRecentlyUsedEntryWhenBudgetIsExceeded() {
        val cache = MemoryTierCache(maxBytes = 6)

        assertTrue(cache.put("a", byteArrayOf(1, 2, 3)))
        assertTrue(cache.put("b", byteArrayOf(4, 5, 6)))
        assertNotNull(cache.get("a"))
        assertTrue(cache.put("c", byteArrayOf(7, 8, 9)))

        assertNotNull(cache.get("a"))
        assertNull(cache.get("b"))
        assertNotNull(cache.get("c"))
        assertEquals(6L, cache.sizeBytes())
    }

    @Test
    fun rejectsEntryLargerThanBudget() {
        val cache = MemoryTierCache(maxBytes = 2)

        assertFalse(cache.put("large", byteArrayOf(1, 2, 3)))
        assertEquals(0L, cache.sizeBytes())
    }
}
