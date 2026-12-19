// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.library

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.storage.PlatformPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Desktop Personal Media Library Manager.
 *
 * Provides persistent storage and reactive state for personal watch collections:
 * Watching, Plan to Watch, Completed, Dropped.
 *
 * Guarantees:
 * - Isolated storage in 'library.json' within active profile directory.
 * - Thread-safe StateFlow observation for UI.
 * - Atomic persistence with .tmp files preventing corruption on crash or shutdown.
 * - Strict separation from download queues and files.
 */
class DesktopLibraryManager(
    val persistenceFile: File = File(PlatformPaths.appDir, "library.json"),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : Closeable {

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

        fun generateId(apiName: String, url: String): String {
            return "${apiName.trim().lowercase()}:${url.trim()}"
        }

        fun generateEpisodeKey(season: Int?, episode: Int?, data: String? = null): String {
            return if (season != null || episode != null) {
                "s${season ?: 0}e${episode ?: 0}"
            } else if (!data.isNullOrBlank()) {
                "data:${data.trim()}"
            } else {
                "s0e0"
            }
        }
    }

    private val mutex = Mutex()
    private val isClosed = AtomicBoolean(false)

    private val _libraryState = MutableStateFlow(loadInitialState())
    val libraryState: StateFlow<DesktopLibraryState> = _libraryState.asStateFlow()

    private fun loadInitialState(): DesktopLibraryState {
        return try {
            if (persistenceFile.exists() && persistenceFile.length() > 0) {
                val content = persistenceFile.readText()
                json.decodeFromString<DesktopLibraryState>(content)
            } else {
                DesktopLibraryState()
            }
        } catch (t: Throwable) {
            println("[LibraryManager] Failed to read ${persistenceFile.name}: ${t.message}. Initializing empty.")
            DesktopLibraryState()
        }
    }

    private fun persist(state: DesktopLibraryState) {
        try {
            val parent = persistenceFile.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val tempFile = File(persistenceFile.absolutePath + ".tmp")
            val content = json.encodeToString(state)
            tempFile.writeText(content)
            Files.move(
                tempFile.toPath(),
                persistenceFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (t: Throwable) {
            println("[LibraryManager] Error persisting library: ${t.message}")
        }
    }

    fun getStatus(id: String): DesktopWatchStatus? {
        return _libraryState.value.items.find { it.id == id }?.status
    }

    fun getStatus(apiName: String, url: String): DesktopWatchStatus? {
        return getStatus(generateId(apiName, url))
    }

    fun getItem(id: String): DesktopLibraryItem? {
        return _libraryState.value.items.find { it.id == id }
    }

    fun getItem(apiName: String, url: String): DesktopLibraryItem? {
        return getItem(generateId(apiName, url))
    }

    suspend fun setStatus(item: DesktopLibraryItem, status: DesktopWatchStatus) {
        if (isClosed.get()) return
        mutex.withLock {
            val now = System.currentTimeMillis()
            val existing = _libraryState.value.items.find { it.id == item.id }
            val updatedList = if (existing != null) {
                _libraryState.value.items.map { current ->
                    if (current.id == item.id) {
                        current.copy(
                            title = item.title.ifBlank { current.title },
                            posterUrl = item.posterUrl ?: current.posterUrl,
                            tvType = item.tvType,
                            year = item.year ?: current.year,
                            plot = item.plot ?: current.plot,
                            rating = item.rating ?: current.rating,
                            status = status,
                            updatedAt = now
                        )
                    } else current
                }
            } else {
                _libraryState.value.items + item.copy(
                    status = status,
                    addedAt = now,
                    updatedAt = now
                )
            }

            val newState = DesktopLibraryState(items = updatedList)
            persist(newState)
            _libraryState.update { newState }
        }
    }

    suspend fun setStatus(
        loadResponse: LoadResponse,
        status: DesktopWatchStatus
    ) {
        val scoreVal = loadResponse.score?.toDouble(10)
        val item = DesktopLibraryItem(
            id = generateId(loadResponse.apiName, loadResponse.url),
            title = loadResponse.name,
            url = loadResponse.url,
            apiName = loadResponse.apiName,
            tvType = loadResponse.type,
            posterUrl = loadResponse.posterUrl,
            year = loadResponse.year,
            plot = loadResponse.plot,
            rating = scoreVal,
            status = status
        )
        setStatus(item, status)
    }

    suspend fun setStatus(
        searchResponse: SearchResponse,
        status: DesktopWatchStatus,
        year: Int? = null,
        plot: String? = null
    ) {
        val scoreVal = searchResponse.score?.toDouble(10)
        val item = DesktopLibraryItem(
            id = generateId(searchResponse.apiName, searchResponse.url),
            title = searchResponse.name,
            url = searchResponse.url,
            apiName = searchResponse.apiName,
            tvType = searchResponse.type ?: TvType.Movie,
            posterUrl = searchResponse.posterUrl,
            year = year,
            plot = plot,
            rating = scoreVal,
            status = status
        )
        setStatus(item, status)
    }

    suspend fun remove(id: String) {
        if (isClosed.get()) return
        mutex.withLock {
            val updatedList = _libraryState.value.items.filterNot { it.id == id }
            if (updatedList.size != _libraryState.value.items.size) {
                val newState = DesktopLibraryState(items = updatedList)
                persist(newState)
                _libraryState.update { newState }
            }
        }
    }

    suspend fun remove(apiName: String, url: String) {
        remove(generateId(apiName, url))
    }

    fun isEpisodeWatched(mediaId: String, episodeKey: String): Boolean {
        return getItem(mediaId)?.isEpisodeWatched(episodeKey) == true
    }

    fun isEpisodeWatched(apiName: String, url: String, episodeKey: String): Boolean {
        return isEpisodeWatched(generateId(apiName, url), episodeKey)
    }

    fun getWatchedEpisodes(mediaId: String): Set<String> {
        return getItem(mediaId)?.watchedEpisodes?.keys ?: emptySet()
    }

    suspend fun setEpisodeWatched(
        mediaId: String,
        episodeKey: String,
        isWatched: Boolean,
        fallbackItemProvider: (() -> DesktopLibraryItem)? = null
    ) {
        if (isClosed.get()) return
        mutex.withLock {
            val now = System.currentTimeMillis()
            val existing = _libraryState.value.items.find { it.id == mediaId }
            val targetItem = existing ?: fallbackItemProvider?.invoke()
            if (targetItem == null) return@withLock

            val updatedWatched = if (isWatched) {
                targetItem.watchedEpisodes + (episodeKey to now)
            } else {
                targetItem.watchedEpisodes - episodeKey
            }

            if (existing != null && existing.watchedEpisodes == updatedWatched) {
                return@withLock
            }

            val updatedItem = targetItem.copy(
                watchedEpisodes = updatedWatched,
                updatedAt = now
            )

            val updatedList = if (existing != null) {
                _libraryState.value.items.map { if (it.id == mediaId) updatedItem else it }
            } else {
                _libraryState.value.items + updatedItem
            }

            val newState = DesktopLibraryState(items = updatedList)
            persist(newState)
            _libraryState.update { newState }
        }
    }

    suspend fun setEpisodeWatched(
        loadResponse: LoadResponse,
        season: Int?,
        episode: Int?,
        data: String? = null,
        isWatched: Boolean
    ) {
        val mediaId = generateId(loadResponse.apiName, loadResponse.url)
        val epKey = generateEpisodeKey(season, episode, data)
        setEpisodeWatched(
            mediaId = mediaId,
            episodeKey = epKey,
            isWatched = isWatched,
            fallbackItemProvider = {
                val scoreVal = loadResponse.score?.toDouble(10)
                DesktopLibraryItem(
                    id = mediaId,
                    title = loadResponse.name,
                    url = loadResponse.url,
                    apiName = loadResponse.apiName,
                    tvType = loadResponse.type,
                    posterUrl = loadResponse.posterUrl,
                    year = loadResponse.year,
                    plot = loadResponse.plot,
                    rating = scoreVal,
                    status = DesktopWatchStatus.WATCHING
                )
            }
        )
    }

    suspend fun toggleEpisodeWatched(
        loadResponse: LoadResponse,
        season: Int?,
        episode: Int?,
        data: String? = null
    ): Boolean {
        val mediaId = generateId(loadResponse.apiName, loadResponse.url)
        val epKey = generateEpisodeKey(season, episode, data)
        val currentlyWatched = isEpisodeWatched(mediaId, epKey)
        val targetState = !currentlyWatched
        setEpisodeWatched(loadResponse, season, episode, data, targetState)
        return targetState
    }

    suspend fun updatePlaybackProgress(
        mediaId: String,
        positionMillis: Long?,
        durationMillis: Long?,
        fallbackItemProvider: (() -> DesktopLibraryItem)? = null
    ) {
        if (isClosed.get()) return
        mutex.withLock {
            val now = System.currentTimeMillis()
            val existing = _libraryState.value.items.find { it.id == mediaId }
            val targetItem = existing ?: fallbackItemProvider?.invoke()
            if (targetItem == null) return@withLock

            val newProgress = if (positionMillis != null && durationMillis != null && durationMillis > 0L && positionMillis >= 0L) {
                DesktopPlaybackProgress(positionMillis, durationMillis)
            } else {
                null
            }

            if (existing != null && existing.progress == newProgress) {
                return@withLock
            }

            // If progress is effectively completed (>= 95%), automatically update status to COMPLETED if currently WATCHING
            val newStatus = if (newProgress?.isEffectivelyCompleted() == true && targetItem.status == DesktopWatchStatus.WATCHING) {
                DesktopWatchStatus.COMPLETED
            } else {
                targetItem.status
            }

            val updatedItem = targetItem.copy(
                progress = newProgress,
                status = newStatus,
                updatedAt = now
            )

            val updatedList = if (existing != null) {
                _libraryState.value.items.map { if (it.id == mediaId) updatedItem else it }
            } else {
                _libraryState.value.items + updatedItem
            }

            val newState = DesktopLibraryState(items = updatedList)
            persist(newState)
            _libraryState.update { newState }
        }
    }

    suspend fun updatePlaybackProgress(
        loadResponse: LoadResponse,
        positionMillis: Long?,
        durationMillis: Long?
    ) {
        val mediaId = generateId(loadResponse.apiName, loadResponse.url)
        updatePlaybackProgress(
            mediaId = mediaId,
            positionMillis = positionMillis,
            durationMillis = durationMillis,
            fallbackItemProvider = {
                val scoreVal = loadResponse.score?.toDouble(10)
                DesktopLibraryItem(
                    id = mediaId,
                    title = loadResponse.name,
                    url = loadResponse.url,
                    apiName = loadResponse.apiName,
                    tvType = loadResponse.type,
                    posterUrl = loadResponse.posterUrl,
                    year = loadResponse.year,
                    plot = loadResponse.plot,
                    rating = scoreVal,
                    status = DesktopWatchStatus.WATCHING
                )
            }
        )
    }

    fun resumePosition(id: String, episode: String?): Long {
        val record = getItem(id) ?: return 0
        val progress = if (episode != null) record.episodeProgress[episode]
            else record.progress.takeIf { record.lastEpisodeKey == null }
        return progress?.takeUnless { it.isEffectivelyCompleted() }?.positionMillis?.coerceAtLeast(0) ?: 0
    }

    // The title summary drives Continue Watching. Only the individual episode owns its resume point.
    suspend fun recordPlayback(
        id: String, episode: String?, position: Long, duration: Long,
        fallback: DesktopLibraryItem?, current: () -> Boolean
    ) = mutex.withLock {
        if (!current() || isClosed.get() || position <= 0 || duration <= 0) return@withLock
        val items = libraryState.value.items
        val now = System.currentTimeMillis()
        val base = items.find { it.id == id } ?: fallback?.takeIf { it.id == id }?.copy(addedAt = now)
            ?: return@withLock
        val progress = DesktopPlaybackProgress(position.coerceAtMost(duration), duration)
        if (base.progress == progress && base.lastEpisodeKey == episode) return@withLock
        val finished = progress.isEffectivelyCompleted()
        val updated = base.copy(
            progress = progress, lastEpisodeKey = episode,
            episodeProgress = if (episode == null) base.episodeProgress else base.episodeProgress + (episode to progress),
            watchedEpisodes = if (episode != null && finished && episode !in base.watchedEpisodes)
                base.watchedEpisodes + (episode to now) else base.watchedEpisodes,
            status = when {
                finished && (episode == null || base.tvType == TvType.Movie) -> DesktopWatchStatus.COMPLETED
                base.status == DesktopWatchStatus.COMPLETED && finished -> base.status
                else -> DesktopWatchStatus.WATCHING
            },
            updatedAt = now
        )
        val next = DesktopLibraryState(items.filterNot { it.id == id } + updated)
        persist(next)
        _libraryState.value = next
    }

    override fun close() {
        if (isClosed.compareAndSet(false, true)) {
            scope.cancel()
        }
    }
}
