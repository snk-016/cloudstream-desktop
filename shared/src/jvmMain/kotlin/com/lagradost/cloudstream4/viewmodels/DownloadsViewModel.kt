// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.viewmodels

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.downloader.DesktopDownloadQueueItem
import com.lagradost.cloudstream4.downloader.DesktopDownloadQueueManager
import com.lagradost.cloudstream4.downloader.DesktopDownloadQueueState
import com.lagradost.cloudstream4.downloader.DownloadItemMetadata
import com.lagradost.cloudstream4.downloader.DownloadQueueState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.File
import java.util.Locale

/**
 * Utility formatting functions for download sizes, speeds, and episode strings.
 */
object DownloadFormatUtils {

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        val tb = gb * 1024.0

        return when {
            bytes >= tb -> String.format(Locale.US, "%.2f TB", bytes / tb)
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.1f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.1f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return "0 B/s"
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatEpisodeInfo(metadata: DownloadItemMetadata): String? {
        val parts = mutableListOf<String>()
        val season = metadata.season
        val episode = metadata.episode
        if (season != null && episode != null) {
            parts.add("S${season}:E${episode}")
        } else if (episode != null) {
            parts.add("Episode $episode")
        }

        metadata.episodeName?.takeIf { it.isNotBlank() && it != parts.firstOrNull() }?.let {
            parts.add(it)
        }

        return if (parts.isNotEmpty()) parts.joinToString(" • ") else null
    }

    /**
     * Safely opens the containing folder in the native file explorer.
     * On Windows, selects the exact file using 'explorer.exe /select,'.
     */
    fun openContainingFolder(filePath: String): Boolean {
        return try {
            val file = File(filePath)
            val os = System.getProperty("os.name")?.lowercase(Locale.ROOT) ?: ""
            if (os.contains("win")) {
                if (file.exists()) {
                    ProcessBuilder("explorer.exe", "/select,", file.absolutePath).start()
                    true
                } else {
                    val parent = file.parentFile
                    if (parent != null && parent.exists()) {
                        ProcessBuilder("explorer.exe", parent.absolutePath).start()
                        true
                    } else false
                }
            } else {
                val target = if (file.isDirectory) file else (file.parentFile ?: file)
                if (java.awt.Desktop.isDesktopSupported() && java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.OPEN)) {
                    java.awt.Desktop.getDesktop().open(target)
                    true
                } else false
            }
        } catch (_: Exception) {
            false
        }
    }
}

/**
 * UI representation of a single download item in either active or completed lists.
 */
data class DownloadItemUiState(
    val id: String,
    val title: String,
    val episodeInfo: String?,
    val posterUrl: String?,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeName: String? = null,
    val tvType: TvType = TvType.Movie,
    val state: DownloadQueueState,
    val progressPercentage: Float?, // null when totalBytes is unknown
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val downloadedBytesText: String,
    val totalBytesText: String?,
    val sizeText: String,
    val speedText: String,
    val bytesPerSecond: Long,
    val destinationPath: String,
    val errorMessage: String?,
    val isCompleted: Boolean,
    val isActive: Boolean,
    val isPaused: Boolean,
    val isFailed: Boolean,
    val isCancelled: Boolean,
    val isPending: Boolean,
    val canPause: Boolean,
    val canResume: Boolean,
    val canCancel: Boolean,
    val canRetry: Boolean,
    val canRemove: Boolean
)

/**
 * Group of episodes within a specific season of a TV series.
 */
data class SeasonGroupUiState(
    val seasonNumber: Int,
    val seasonName: String,
    val episodes: List<DownloadItemUiState>
)

/**
 * Root abstraction for an entry in the Downloads UI list.
 * A download entry can either be a standalone Movie or a grouped TV Series.
 */
sealed interface DownloadEntryUiState {
    val id: String
    val title: String
    val posterUrl: String?
    val totalBytes: Long?
    val downloadedBytes: Long

    /**
     * Standalone download entry (e.g., Movie or standalone media item).
     */
    data class Standalone(
        val item: DownloadItemUiState
    ) : DownloadEntryUiState {
        override val id: String get() = item.id
        override val title: String get() = item.title
        override val posterUrl: String? get() = item.posterUrl
        override val totalBytes: Long? get() = item.totalBytes
        override val downloadedBytes: Long get() = item.downloadedBytes
    }

    /**
     * Grouped TV Series entry containing episodes organized by season.
     */
    data class SeriesGroup(
        val seriesTitle: String,
        val apiName: String,
        override val posterUrl: String?,
        val episodes: List<DownloadItemUiState>,
        val seasons: List<SeasonGroupUiState>,
        val totalEpisodes: Int,
        val completedCount: Int,
        val activeCount: Int,
        val pausedCount: Int,
        val failedCount: Int,
        val totalBytesText: String?,
        val downloadedBytesText: String,
        val aggregateProgressPercentage: Float?,
        val isExpanded: Boolean = true,
    ) : DownloadEntryUiState {
        override val id: String get() = "series_group:${apiName.trim().lowercase()}:${seriesTitle.trim().lowercase()}"
        override val title: String get() = seriesTitle
        override val totalBytes: Long? get() = episodes.mapNotNull { it.totalBytes }.takeIf { it.size == episodes.size }?.sum()
        override val downloadedBytes: Long get() = episodes.sumOf { it.downloadedBytes }
    }
}

/**
 * Root UI state observed by DownloadsScreen.
 */
data class DownloadsUiState(
    val activeDownloads: List<DownloadItemUiState> = emptyList(),
    val completedDownloads: List<DownloadItemUiState> = emptyList(),
    val activeEntries: List<DownloadEntryUiState> = emptyList(),
    val completedEntries: List<DownloadEntryUiState> = emptyList(),
    val totalActiveCount: Int = 0,
    val totalCompletedCount: Int = 0,
    val totalCount: Int = 0,
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Desktop Downloads ViewModel bridging DesktopDownloadQueueManager into Compose UI.
 */
class DownloadsViewModel(
    val queueManager: DesktopDownloadQueueManager,
    coroutineScope: CoroutineScope? = null
) : Closeable {

    private val scope: CoroutineScope = coroutineScope ?: CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var observationJob: Job? = null

    // Track collapsed series groups by id (series start expanded by default)
    private val _collapsedSeriesIds = MutableStateFlow<Set<String>>(emptySet())
    val collapsedSeriesIds: StateFlow<Set<String>> = _collapsedSeriesIds.asStateFlow()

    private val _uiState = MutableStateFlow(mapQueueState(queueManager.queueState.value, _collapsedSeriesIds.value))
    val uiState: StateFlow<DownloadsUiState> = _uiState.asStateFlow()

    var state by mutableStateOf(_uiState.value)
        private set

    init {
        observationJob = scope.launch {
            combine(queueManager.queueState, _collapsedSeriesIds) { queueState, collapsedIds ->
                mapQueueState(queueState, collapsedIds)
            }.collect { mapped ->
                _uiState.value = mapped
                state = mapped
            }
        }
    }

    /**
     * Determines whether an item is considered a TV episode based on metadata.
     */
    private fun isTvEpisode(metadata: DownloadItemMetadata): Boolean {
        if (metadata.season != null || metadata.episode != null || !metadata.episodeName.isNullOrBlank()) {
            return true
        }
        return when (metadata.tvType) {
            TvType.TvSeries, TvType.Anime, TvType.OVA, TvType.Cartoon -> true
            TvType.Movie, TvType.AnimeMovie -> false
            else -> false
        }
    }

    /**
     * Groups a list of download items into standalone movies and TV series groups.
     */
    private fun groupEntries(
        items: List<Pair<DesktopDownloadQueueItem, DownloadItemUiState>>,
        collapsedIds: Set<String>
    ): List<DownloadEntryUiState> {
        val result = mutableListOf<DownloadEntryUiState>()

        // Separate TV episodes from standalone movies
        val (tvPairs, moviePairs) = items.partition { (raw, _) -> isTvEpisode(raw.metadata) }

        // Group TV episodes by normalized series title (and apiName if available)
        val tvGroups = tvPairs.groupBy { (raw, _) ->
            val api = raw.metadata.apiName.trim().lowercase()
            val title = raw.metadata.title.trim().lowercase()
            if (api.isNotBlank()) "$api:$title" else title
        }

        tvGroups.forEach { (_, groupPairs) ->
            val seriesTitle = groupPairs.first().first.metadata.title
            val apiName = groupPairs.first().first.metadata.apiName
            val posterUrl = groupPairs.mapNotNull { it.first.metadata.posterUrl }.firstOrNull()

            // Group episodes by season
            val episodesBySeason = groupPairs.groupBy { (raw, _) -> raw.metadata.season ?: 1 }
                .toSortedMap()

            val seasonGroups = episodesBySeason.map { (seasonNum, epPairs) ->
                val sortedEps = epPairs.sortedWith(
                    compareBy<Pair<DesktopDownloadQueueItem, DownloadItemUiState>> { it.first.metadata.episode ?: Int.MAX_VALUE }
                        .thenBy { it.second.title }
                ).map { it.second }

                val seasonLabel = if (seasonNum > 0) "Season $seasonNum" else "Specials / Extras"
                SeasonGroupUiState(
                    seasonNumber = seasonNum,
                    seasonName = seasonLabel,
                    episodes = sortedEps
                )
            }

            val allGroupUiEpisodes = groupPairs.map { it.second }
            val seriesId = "series_group:${apiName.trim().lowercase()}:${seriesTitle.trim().lowercase()}"
            val isExpanded = !collapsedIds.contains(seriesId)

            val totalEpisodes = allGroupUiEpisodes.size
            val completedCount = allGroupUiEpisodes.count { it.isCompleted }
            val activeCount = allGroupUiEpisodes.count { it.isActive }
            val pausedCount = allGroupUiEpisodes.count { it.isPaused }
            val failedCount = allGroupUiEpisodes.count { it.isFailed }

            val sumDownloaded = groupPairs.sumOf { it.first.downloadedBytes }
            val hasAllTotals = groupPairs.all { it.first.totalBytes != null && it.first.totalBytes!! > 0L }
            val sumTotal = if (hasAllTotals) groupPairs.mapNotNull { it.first.totalBytes }.sum() else null

            val downloadedBytesText = DownloadFormatUtils.formatBytes(sumDownloaded)
            val totalBytesText = sumTotal?.let { DownloadFormatUtils.formatBytes(it) }
            val aggProgress = if (sumTotal != null && sumTotal > 0L) {
                ((sumDownloaded.toDouble() / sumTotal.toDouble()) * 100.0).toFloat().coerceIn(0f, 100f)
            } else null

            result.add(
                DownloadEntryUiState.SeriesGroup(
                    seriesTitle = seriesTitle,
                    apiName = apiName,
                    posterUrl = posterUrl,
                    episodes = allGroupUiEpisodes,
                    seasons = seasonGroups,
                    totalEpisodes = totalEpisodes,
                    completedCount = completedCount,
                    activeCount = activeCount,
                    pausedCount = pausedCount,
                    failedCount = failedCount,
                    totalBytesText = totalBytesText,
                    downloadedBytesText = downloadedBytesText,
                    aggregateProgressPercentage = aggProgress,
                    isExpanded = isExpanded
                )
            )
        }

        // Add standalone movies
        moviePairs.forEach { (_, ui) ->
            result.add(DownloadEntryUiState.Standalone(ui))
        }

        return result
    }

    /**
     * Maps raw DesktopDownloadQueueState into UI-friendly DownloadsUiState.
     */
    private fun mapQueueState(
        queueState: DesktopDownloadQueueState,
        collapsedIds: Set<String> = _collapsedSeriesIds.value
    ): DownloadsUiState {
        val pairedItems = queueState.items.map { item ->
            val isKnownTotal = item.totalBytes != null && item.totalBytes > 0L
            val progress = if (isKnownTotal) {
                ((item.downloadedBytes.toDouble() / item.totalBytes!!.toDouble()) * 100.0).toFloat().coerceIn(0f, 100f)
            } else {
                null
            }

            val downloadedText = DownloadFormatUtils.formatBytes(item.downloadedBytes)
            val totalText = if (isKnownTotal) DownloadFormatUtils.formatBytes(item.totalBytes!!) else null
            val sizeText = if (isKnownTotal) {
                "$downloadedText / $totalText"
            } else {
                "$downloadedText / Unknown"
            }

            val speedText = if (item.state == DownloadQueueState.DOWNLOADING && item.bytesPerSecond > 0L) {
                DownloadFormatUtils.formatSpeed(item.bytesPerSecond)
            } else {
                ""
            }

            val uiItem = DownloadItemUiState(
                id = item.id,
                title = item.metadata.title,
                episodeInfo = DownloadFormatUtils.formatEpisodeInfo(item.metadata),
                posterUrl = item.metadata.posterUrl,
                season = item.metadata.season,
                episode = item.metadata.episode,
                episodeName = item.metadata.episodeName,
                tvType = item.metadata.tvType,
                state = item.state,
                progressPercentage = progress,
                downloadedBytes = item.downloadedBytes,
                totalBytes = item.totalBytes,
                downloadedBytesText = downloadedText,
                totalBytesText = totalText,
                sizeText = sizeText,
                speedText = speedText,
                bytesPerSecond = item.bytesPerSecond,
                destinationPath = item.destinationFilePath,
                errorMessage = item.errorMessage,
                isCompleted = item.state == DownloadQueueState.COMPLETED,
                isActive = item.state == DownloadQueueState.DOWNLOADING,
                isPaused = item.state == DownloadQueueState.PAUSED,
                isFailed = item.state == DownloadQueueState.FAILED,
                isCancelled = item.state == DownloadQueueState.CANCELLED,
                isPending = item.state == DownloadQueueState.PENDING,
                canPause = item.state.isPausable,
                canResume = item.state.isResumable,
                canCancel = !item.state.isTerminal,
                canRetry = item.state == DownloadQueueState.FAILED || item.state == DownloadQueueState.CANCELLED,
                canRemove = true
            )
            Pair(item, uiItem)
        }

        val completedPairs = pairedItems.filter { it.second.isCompleted }
        val activePairs = pairedItems.filterNot { it.second.isCompleted }

        val activeDownloads = activePairs.map { it.second }
        val completedDownloads = completedPairs.map { it.second }

        val activeEntries = groupEntries(activePairs, collapsedIds)
        val completedEntries = groupEntries(completedPairs, collapsedIds)

        return DownloadsUiState(
            activeDownloads = activeDownloads,
            completedDownloads = completedDownloads,
            activeEntries = activeEntries,
            completedEntries = completedEntries,
            totalActiveCount = activeDownloads.size,
            totalCompletedCount = completedDownloads.size,
            totalCount = pairedItems.size,
            isLoading = false,
            errorMessage = null
        )
    }

    /**
     * Toggles the expanded/collapsed state of a TV series group.
     */
    fun toggleSeriesExpanded(seriesId: String) {
        _collapsedSeriesIds.update { current ->
            if (current.contains(seriesId)) current - seriesId else current + seriesId
        }
    }

    /**
     * Checks if a TV series group is currently expanded.
     */
    fun isSeriesExpanded(seriesId: String): Boolean {
        return !_collapsedSeriesIds.value.contains(seriesId)
    }

    /**
     * Expands all series groups.
     */
    fun expandAllSeries() {
        _collapsedSeriesIds.value = emptySet()
    }

    /**
     * Collapses the specified series groups (or all).
     */
    fun collapseSeries(seriesId: String) {
        _collapsedSeriesIds.update { it + seriesId }
    }

    // --------------------------------------------------------------------------------------
    // UI Actions
    // --------------------------------------------------------------------------------------

    fun previewRescan() = queueManager.previewRescan()
    fun importRescan(preview: List<com.lagradost.cloudstream4.downloader.RecoveredVideo>) =
        queueManager.importRescan(preview)

    fun pause(id: String): Boolean = queueManager.pause(id)

    fun resume(id: String): Boolean = queueManager.resume(id)

    fun cancel(id: String): Boolean = queueManager.cancel(id)

    fun retry(id: String): Boolean = queueManager.retry(id)

    /**
     * Removes an item from the download queue history without deleting media on disk.
     */
    fun removeFromHistory(id: String): Boolean = queueManager.remove(id, deleteFiles = false)

    /**
     * Clears all completed downloads from history without deleting media on disk.
     */
    fun clearCompletedHistory() = queueManager.clearCompleted(deleteFiles = false)

    /**
     * Opens the containing folder or selects the media file in the native file explorer.
     */
    fun openFolder(id: String): Boolean {
        val item = queueManager.queueState.value.items.find { it.id == id } ?: return false
        return DownloadFormatUtils.openContainingFolder(item.destinationFilePath)
    }

    fun dispose() {
        close()
    }

    override fun close() {
        observationJob?.cancel()
        scope.cancel()
    }
}
