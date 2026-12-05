// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.viewmodels

import com.lagradost.cloudstream3.TvType
import kotlinx.serialization.Serializable

/**
 * Representation of a recent search query.
 * Aligns with CloudStream Android SearchHistoryItem.
 */
@Serializable
data class SearchHistoryItem(
    val query: String,
    val timestamp: Long = 0L,
)

/**
 * High-level content type filters for search results.
 * Strictly checks reliable TvType metadata without guessing.
 */
enum class SearchContentTypeFilter(val label: String) {
    ALL("All Types"),
    MOVIES("Movies"),
    SERIES("TV Series"),
    ANIME("Anime");

    fun matches(type: TvType?): Boolean {
        if (type == null) return false
        return when (this) {
            ALL -> true
            MOVIES -> type == TvType.Movie || type == TvType.AnimeMovie
            SERIES -> type == TvType.TvSeries || type == TvType.AsianDrama
            ANIME -> type == TvType.Anime || type == TvType.AnimeMovie || type == TvType.OVA
        }
    }
}

/**
 * Platform-agnostic contract for search history persistence.
 */
interface SearchHistoryProvider {
    fun getHistory(): List<SearchHistoryItem>
    fun addQuery(query: String)
    fun removeQuery(query: String)
    fun clearHistory()
}

/**
 * In-memory fallback implementation for testing and non-persistent environments.
 */
class InMemorySearchHistoryProvider(
    private val maxItems: Int = 15
) : SearchHistoryProvider {
    private val items = mutableListOf<SearchHistoryItem>()

    override fun getHistory(): List<SearchHistoryItem> = synchronized(items) { items.toList() }

    override fun addQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.length < 2) return
        synchronized(items) {
            items.removeAll { it.query.equals(trimmed, ignoreCase = true) }
            items.add(0, SearchHistoryItem(query = trimmed, timestamp = System.currentTimeMillis()))
            while (items.size > maxItems) {
                items.removeAt(items.lastIndex)
            }
        }
    }

    override fun removeQuery(query: String) {
        synchronized(items) {
            items.removeAll { it.query.equals(query.trim(), ignoreCase = true) }
        }
    }

    override fun clearHistory() {
        synchronized(items) {
            items.clear()
        }
    }
}
