package com.example.minifeed.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.random.Random

class CatalogRepository(private val context: Context) {
    suspend fun loadBootstrap(): CatalogPayload = withContext(Dispatchers.IO) {
        context.assets.open("catalog/bootstrap_catalog.json").bufferedReader().use {
            CatalogJsonParser.parse(it.readText())
        }
    }

    fun buildFeed(resources: List<VideoResource>, size: Int = 10_000): List<FeedItem> {
        val ordered = FeedResourceSelector.ordered(resources)
        if (ordered.isEmpty()) return emptyList()
        val rounds = generateRounds(ordered, size)
        return List(size) { index ->
            val round = rounds[index / ordered.size]
            val resource = round[index % ordered.size]
            FeedItem(
                feedId = "feed-${index}-${resource.id}",
                resource = resource,
                ordinal = index
            )
        }
    }

    private fun generateRounds(
        ordered: List<VideoResource>,
        totalSize: Int
    ): List<List<VideoResource>> {
        val roundCount = (totalSize + ordered.size - 1) / ordered.size
        return List(roundCount) { roundIndex ->
            if (roundIndex == 0) {
                ordered
            } else {
                val shuffled = ordered.toMutableList().apply { shuffle(Random(roundIndex.toLong())) }
                fixAdjacentFamilies(shuffled)
                shuffled
            }
        }
    }

    private fun fixAdjacentFamilies(list: MutableList<VideoResource>) {
        for (i in 0 until list.size - 1) {
            if (list[i].contentFamilyKey == list[i + 1].contentFamilyKey) {
                for (j in i + 2 until list.size) {
                    val candidate = list[j]
                    val leftOk = i == 0 || candidate.contentFamilyKey != list[i - 1].contentFamilyKey
                    val rightOk = j == list.size - 1 || candidate.contentFamilyKey != list.getOrNull(j + 1)?.contentFamilyKey
                    if (candidate.contentFamilyKey != list[i].contentFamilyKey && leftOk) {
                        val temp = list[i + 1]
                        list[i + 1] = candidate
                        list[j] = temp
                        break
                    }
                }
            }
        }
    }
}
