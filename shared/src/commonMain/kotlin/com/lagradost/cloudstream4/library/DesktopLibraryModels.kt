// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.library

import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchQuality
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import kotlinx.serialization.Serializable

/**
 * Personal Media Library Watch Statuses.
 * Aligns with CloudStream Android WatchType:
 * Watching, Plan to Watch, Completed, Dropped.
 */
@Serializable
enum class DesktopWatchStatus(val id: Int, val label: String) {
    WATCHING(0, "Watching"),
    PLAN_TO_WATCH(1, "Plan to Watch"),
    COMPLETED(2, "Completed"),
    DROPPED(3, "Dropped");

    companion object {
        fun fromId(id: Int?): DesktopWatchStatus = entries.find { it.id == id } ?: WATCHING
    }
}

/**
 * CloudStream SearchResponse adapter for library items.
 * Allows seamless display in PosterCard and passing to ResultViewModel.load().
 */
data class DesktopLibrarySearchResponse(
    override val name: String,
    override val url: String,
    override val apiName: String,
    override var type: TvType? = TvType.Movie,
    override var posterUrl: String? = null,
    override var posterHeaders: Map<String, String>? = null,
    override var id: Int? = null,
    override var quality: SearchQuality? = null,
    override var score: Score? = null
) : SearchResponse

/**
 * Genuine playback progress representation.
 * Aligns with CloudStream Android DataStoreHelper.PosDur and fixVisual rules.
 * Safely handles invalid, zero, or completed progress values.
 */
@Serializable
data class DesktopPlaybackProgress(
    val positionMillis: Long,
    val durationMillis: Long,
) {
    /**
     * Calculates the safe progress fraction in the range [0.0f, 1.0f], or null if invalid or unknown.
     * Prevents division-by-zero, negative values, and handles edge cases safely.
     */
    fun calculateProgressRatio(): Float? {
        if (durationMillis <= 0L || positionMillis < 0L) return null
        val ratio = positionMillis.toDouble() / durationMillis.toDouble()
        if (ratio.isNaN() || ratio.isInfinite()) return null
        return ratio.coerceIn(0.0, 1.0).toFloat()
    }

    /**
     * Returns true if playback is effectively completed (e.g. >= 95% watched).
     */
    fun isEffectivelyCompleted(completionThreshold: Float = 0.95f): Boolean {
        val ratio = calculateProgressRatio() ?: return false
        return ratio >= completionThreshold
    }

    /**
     * Formats progress for visual indicators adhering to CloudStream fixVisual rules:
     * - Returns null if duration is invalid, unknown (<= 0), or position is negative.
     * - Returns 0.0f if ratio <= 1% (avoid tiny negligible slivers).
     * - Returns at least 0.05f (5%) if ratio is between 1% and 5% for visual visibility.
     * - Returns 1.0f if ratio >= 95% (completed).
     */
    fun toVisualProgressFraction(): Float? {
        val ratio = calculateProgressRatio() ?: return null
        return when {
            ratio <= 0.01f -> 0.0f
            ratio <= 0.05f -> 0.05f
            ratio >= 0.95f -> 1.0f
            else -> ratio
        }
    }
}

/**
 * Persistent representation of a title in the user's personal media library.
 * Completely decoupled from downloaded files and download queues.
 */
@Serializable
data class DesktopLibraryItem(
    val id: String, // Stable identifier: "${apiName.trim().lowercase()}:${url.trim()}"
    val title: String,
    val url: String,
    val apiName: String,
    val tvType: TvType = TvType.Movie,
    val posterUrl: String? = null,
    val year: Int? = null,
    val plot: String? = null,
    val status: DesktopWatchStatus = DesktopWatchStatus.WATCHING,
    val rating: Double? = null,
    val addedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val watchedEpisodes: Map<String, Long> = emptyMap(), // Episode key (e.g. "s1e1") -> timestamp
    val progress: DesktopPlaybackProgress? = null,
    val episodeProgress: Map<String, DesktopPlaybackProgress> = emptyMap(),
    val lastEpisodeKey: String? = null,
) {
    fun isEpisodeWatched(episodeKey: String): Boolean = watchedEpisodes.containsKey(episodeKey)
    fun watchedEpisodeCount(): Int = watchedEpisodes.size

    /**
     * Returns the visual progress fraction for Continue Watching cards.
     * Returns null if:
     * 1. Status is COMPLETED (completed items must not show in-progress bars).
     * 2. Progress is null, invalid, duration unknown, or already effectively completed.
     */
    fun getContinueWatchingProgress(): Float? {
        if (status == DesktopWatchStatus.COMPLETED) return null
        val p = progress ?: return null
        if (p.isEffectivelyCompleted()) return null
        val visual = p.toVisualProgressFraction() ?: return null
        return if (visual <= 0.0f) null else visual
    }

    /**
     * Converts to a clean SearchResponse instance for UI cards and navigation.
     */
    fun toSearchResponse(): SearchResponse {
        return DesktopLibrarySearchResponse(
            name = title,
            url = url,
            apiName = apiName,
            type = tvType,
            posterUrl = posterUrl,
            score = rating?.let { Score.from(it, 10) }
        )
    }
}

/**
 * Top-level root state for library.json persistence.
 */
@Serializable
data class DesktopLibraryState(
    val items: List<DesktopLibraryItem> = emptyList()
)

/**
 * Sorting modes for the Personal Media Library.
 * Supports: Recently Watched (default), Recently Added, and Alphabetical.
 */
@Serializable
enum class DesktopLibrarySorting(val id: String, val label: String) {
    RECENTLY_WATCHED("recently_watched", "Recently Watched"),
    RECENTLY_ADDED("recently_added", "Recently Added"),
    ALPHABETICAL("alphabetical", "Alphabetical");

    fun sort(items: List<DesktopLibraryItem>): List<DesktopLibraryItem> {
        return when (this) {
            RECENTLY_WATCHED -> items.sortedWith(
                compareByDescending<DesktopLibraryItem> { item ->
                    val epTime = item.watchedEpisodes.values.maxOrNull() ?: 0L
                    maxOf(epTime, item.updatedAt)
                }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            )
            RECENTLY_ADDED -> items.sortedWith(
                compareByDescending<DesktopLibraryItem> { it.addedAt }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            )
            ALPHABETICAL -> items.sortedWith(
                compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            )
        }
    }

    companion object {
        fun fromId(id: String?): DesktopLibrarySorting = entries.find { it.id == id } ?: RECENTLY_WATCHED
    }
}
