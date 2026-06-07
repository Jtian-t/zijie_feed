package com.example.minifeed.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

class LocalSocialStore(context: Context) {
    private val prefs = context.getSharedPreferences("local_social", Context.MODE_PRIVATE)

    fun load(resourceId: String): LocalSocialState {
        val raw = prefs.getString(resourceId, null) ?: return LocalSocialState(
            likeCount = 100 + kotlin.math.abs(resourceId.hashCode() % 900)
        )
        return runCatching {
            val json = JSONObject(raw)
            LocalSocialState(
                liked = json.optBoolean("liked", false),
                likeCount = json.optInt("likeCount", 0),
                comments = json.optJSONArray("comments").toList()
            )
        }.getOrDefault(LocalSocialState())
    }

    fun save(resourceId: String, state: LocalSocialState) {
        val comments = JSONArray()
        state.comments.forEach(comments::put)
        val json = JSONObject()
            .put("liked", state.liked)
            .put("likeCount", state.likeCount)
            .put("comments", comments)
        prefs.edit().putString(resourceId, json.toString()).apply()
    }

    private fun JSONArray?.toList(): List<String> {
        if (this == null) return emptyList()
        return buildList {
            for (index in 0 until length()) {
                optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }
}
