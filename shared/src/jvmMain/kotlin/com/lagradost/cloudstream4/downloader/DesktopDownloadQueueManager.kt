// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.downloader

import com.lagradost.cloudstream4.storage.PlatformPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Desktop Download Queue and State Persistence Manager for CloudStream Desktop.
 *
 * Coordinates asynchronous download lifecycle across DesktopDownloadEngine and DesktopDownloadFileService:
 * - Thread-safe StateFlow-driven state for UI observers
 * - Atomic persistence in isolated 'downloads_queue.json' (protecting settings.json and repositories.json)
 * - Safe restart recovery (in-flight interrupted downloads transition to PAUSED with resume verification)
 * - Strict duplicate prevention across active media items
 * - Controlled concurrency with configurable parallel worker limit
 * - Clean shutdown lifecycle eliminating orphaned background workers and process restart loops
 */
class DesktopDownloadQueueManager(
    val fileService: DesktopDownloadFileService = DesktopDownloadFileService(),
    val engine: DesktopDownloadEngine = DesktopDownloadEngine(fileService = fileService),
    val persistenceFile: File = File(PlatformPaths.appDir, "downloads_queue.json"),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
) : Closeable {

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }
    }

    private val isShutdown = AtomicBoolean(false)
    private val queueMutex = Mutex()
    private val lifecycleLock = Any()
    private val cancellationCleanup = ConcurrentHashMap<String, DesktopDownloadQueueItem>()
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val cancellationFlags = ConcurrentHashMap<String, AtomicBoolean>()

    private val _queueState = MutableStateFlow(loadOrRecoverState())
    val queueState: StateFlow<DesktopDownloadQueueState> = _queueState.asStateFlow()

    init {
        // Recover state after loading
        recoverInterruptedDownloads()
    }

    /**
     * Loads persisted queue state or recovers cleanly from corruption.
     */
    private fun loadOrRecoverState(): DesktopDownloadQueueState {
        if (!persistenceFile.exists() || persistenceFile.length() == 0L) {
            return DesktopDownloadQueueState()
        }

        return try {
            val raw = persistenceFile.readText()
            val content = if (raw.startsWith("\uFEFF")) raw.substring(1) else raw
            json.decodeFromString<DesktopDownloadQueueState>(content)
        } catch (e: Exception) {
            // Backup corrupted file for diagnostics
            try {
                val backupFile = File(persistenceFile.parentFile, "${persistenceFile.name}.corrupted.${System.currentTimeMillis()}")
                persistenceFile.copyTo(backupFile, overwrite = true)
            } catch (_: Exception) {}

            DesktopDownloadQueueState()
        }
    }

    /**
     * Recovery policy on startup:
     * Interrupted in-flight downloads (DOWNLOADING) recover to PAUSED.
     * Partial .part file lengths are checked and synchronized to downloadedBytes.
     * Prevents unexpected background bandwidth consumption upon application startup.
     */
    private fun recoverInterruptedDownloads() {
        _queueState.update { current ->
            val recoveredItems = current.items.map { item ->
                when (item.state) {
                    DownloadQueueState.DOWNLOADING -> {
                        val partFile = item.partFile
                        val existingBytes = if (partFile.exists()) partFile.length() else 0L
                        item.copy(
                            state = DownloadQueueState.PAUSED,
                            downloadedBytes = existingBytes,
                            bytesPerSecond = 0L,
                            pausedAt = System.currentTimeMillis()
                        )
                    }
                    DownloadQueueState.CANCELLED -> {
                        val clean = runCatching { cleanupCancelledFiles(item) }.getOrDefault(false)
                        item.copy(downloadedBytes = if (clean) 0L else item.downloadedBytes,
                            errorMessage = if (clean) null else "Cancelled temporary-file cleanup failed")
                    }
                    DownloadQueueState.COMPLETED -> {
                        // Verify destination file still exists
                        if (!item.destinationFile.exists()) {
                            item.copy(
                                state = DownloadQueueState.FAILED,
                                errorMessage = "Completed file missing on disk"
                            )
                        } else {
                            item
                        }
                    }
                    else -> item
                }
            }
            current.copy(items = recoveredItems)
        }
        persistState()
    }

    /**
     * Atomically writes current queue state to persistenceFile via temp file rename.
     */
    private fun persistState() {
        if (isShutdown.get()) return

        try {
            val stateSnapshot = _queueState.value
            val content = json.encodeToString(stateSnapshot)
            val parent = persistenceFile.parentFile ?: PlatformPaths.appDir
            parent.mkdirs()

            val tempFile = File(parent, "${persistenceFile.name}.tmp")
            tempFile.writeText(content)

            try {
                Files.move(
                    tempFile.toPath(),
                    persistenceFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: Exception) {
                Files.move(
                    tempFile.toPath(),
                    persistenceFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (_: Exception) {
            // Persistence failures should not crash active downloads
        }
    }

    /**
     * Adds content to download queue with duplicate prevention and automatic start.
     * Returns the created or existing queue item.
     */
    fun enqueue(
        metadata: DownloadItemMetadata,
        links: List<DownloadLinkMetadata>,
        customDestinationFolder: String? = null
    ): DesktopDownloadQueueItem? {
        if (isShutdown.get() || links.isEmpty()) return null

        val targetFolder = customDestinationFolder
            ?: fileService.getRelativeFolder(metadata.tvType, metadata.title)

        val targetFileName = fileService.getCanonicalFilename(
            mainTitle = metadata.title,
            epName = metadata.episodeName,
            episode = metadata.episode,
            season = metadata.season
        )

        val destinationFile = fileService.resolveDestinationFile(targetFolder, targetFileName)
        val partFile = fileService.getPartFile(destinationFile)

        var createdItem: DesktopDownloadQueueItem? = null

        _queueState.update { current ->
            // Duplicate prevention: check for non-terminal matching duplicateKey
            val existing = current.items.find {
                it.metadata.duplicateKey == metadata.duplicateKey && !it.state.isTerminal
            }
            if (existing != null) {
                createdItem = existing
                return@update current
            }

            val newItem = DesktopDownloadQueueItem(
                id = metadata.id.ifBlank { UUID.randomUUID().toString() },
                metadata = metadata,
                links = links,
                destinationFilePath = destinationFile.absolutePath,
                partFilePath = partFile.absolutePath,
                state = DownloadQueueState.PENDING,
                downloadedBytes = if (partFile.exists()) partFile.length() else 0L
            )
            createdItem = newItem
            current.copy(items = current.items + newItem)
        }

        persistState()
        triggerQueueProcessing()
        return createdItem
    }

    /**
     * Pauses an active or pending download.
     */
    fun pause(id: String): Boolean {
        var didPause = false
        _queueState.update { current ->
            val updated = current.items.map { item ->
                if (item.id == id && item.state.isPausable) {
                    didPause = true
                    // Signal cancellation to in-flight worker
                    cancellationFlags[id]?.set(true)
                    item.copy(
                        state = DownloadQueueState.PAUSED,
                        bytesPerSecond = 0L,
                        pausedAt = System.currentTimeMillis()
                    )
                } else {
                    item
                }
            }
            current.copy(items = updated)
        }

        if (didPause) {
            persistState()
            triggerQueueProcessing()
        }
        return didPause
    }

    /**
     * Resumes a paused or failed download.
     */
    fun resume(id: String): Boolean {
        var didResume = false
        _queueState.update { current ->
            val updated = current.items.map { item ->
                if (item.id == id && item.state.isResumable) {
                    didResume = true
                    item.copy(
                        state = DownloadQueueState.PENDING,
                        errorMessage = null,
                        bytesPerSecond = 0L,
                        pausedAt = null
                    )
                } else {
                    item
                }
            }
            current.copy(items = updated)
        }

        if (didResume) {
            persistState()
            triggerQueueProcessing()
        }
        return didResume
    }

    /**
     * Cancels an active, pending, or paused download.
     * Deletes in-flight .part files without touching completed media.
     */
    fun cancel(id: String): Boolean = synchronized(lifecycleLock) {
        if (isShutdown.get()) return@synchronized false
        var cancelled: DesktopDownloadQueueItem? = null
        _queueState.update { current ->
            current.copy(items = current.items.map { item ->
                if (item.id == id && !item.state.isTerminal) {
                    cancellationFlags[id]?.set(true)
                    cancelled = item
                    item.copy(state = DownloadQueueState.CANCELLED, bytesPerSecond = 0L,
                        errorMessage = "Cancellation cleanup pending")
                } else item
            })
        }
        val item = cancelled ?: return@synchronized false
        cancellationCleanup[id] = item
        // A worker owns its handles until completion, even after the UI shows CANCELLED.
        if (!activeJobs.containsKey(id)) finishCancellation(item)
        persistState()
        triggerQueueProcessing()
        true
    }

    private fun cleanupCancelledFiles(item: DesktopDownloadQueueItem): Boolean {
        val destination = item.destinationFile
        // Do not delete a different recorded part path or another queue entry's resumable data.
        if (item.partFile.canonicalFile != fileService.getPartFile(destination).canonicalFile) return false
        if (_queueState.value.items.any { it.id != item.id &&
                it.destinationFile.canonicalFile == destination.canonicalFile }) return false
        return fileService.deletePartFilesChecked(destination)
    }

    private fun finishCancellation(item: DesktopDownloadQueueItem) {
        val clean = runCatching { cleanupCancelledFiles(item) }.getOrDefault(false)
        _queueState.update { current ->
            current.copy(items = current.items.map {
                if (it.id == item.id && it.state == DownloadQueueState.CANCELLED)
                    it.copy(downloadedBytes = if (clean) 0L else it.downloadedBytes,
                        bytesPerSecond = 0L,
                        errorMessage = if (clean) null else "Cancelled temporary-file cleanup failed")
                else it
            })
        }
        cancellationCleanup.remove(item.id, item)
        persistState()
    }

    /**
     * Retries a failed or cancelled download, resetting state to PENDING.
     */
    fun retry(id: String): Boolean {
        var didRetry = false
        _queueState.update { current ->
            val updated = current.items.map { item ->
                if (item.id == id && (item.state == DownloadQueueState.FAILED || item.state == DownloadQueueState.CANCELLED)) {
                    didRetry = true
                    item.copy(
                        state = DownloadQueueState.PENDING,
                        errorMessage = null,
                        bytesPerSecond = 0L,
                        pausedAt = null
                    )
                } else {
                    item
                }
            }
            current.copy(items = updated)
        }

        if (didRetry) {
            persistState()
            triggerQueueProcessing()
        }
        return didRetry
    }

    /**
     * Removes an entry from the queue history.
     * Only deletes media files if explicitly requested.
     */
    fun remove(id: String, deleteFiles: Boolean = false): Boolean {
        var itemToRemove: DesktopDownloadQueueItem? = null

        _queueState.update { current ->
            itemToRemove = current.items.find { it.id == id }
            current.copy(items = current.items.filterNot { it.id == id })
        }

        val item = itemToRemove ?: return false

        // Cancel worker if actively running
        if (item.state == DownloadQueueState.DOWNLOADING) {
            cancellationFlags[id]?.set(true)
            activeJobs[id]?.cancel()
        }

        if (deleteFiles) {
            fileService.deletePartFiles(item.destinationFile)
            if (item.destinationFile.exists()) {
                item.destinationFile.delete()
            }
        }

        persistState()
        triggerQueueProcessing()
        return true
    }

    /**
     * Clears completed download history entries without deleting disk files.
     */
    fun clearCompleted(deleteFiles: Boolean = false) {
        val completedItems = _queueState.value.items.filter { it.state == DownloadQueueState.COMPLETED }
        _queueState.update { current ->
            current.copy(items = current.items.filterNot { it.state == DownloadQueueState.COMPLETED })
        }

        if (deleteFiles) {
            completedItems.forEach { item ->
                if (item.destinationFile.exists()) {
                    item.destinationFile.delete()
                }
            }
        }

        persistState()
    }

    /**
     * Reorders an item to a new priority index in the queue.
     */
    fun reorder(id: String, targetIndex: Int) {
        _queueState.update { current ->
            val list = current.items.toMutableList()
            val currentIndex = list.indexOfFirst { it.id == id }
            if (currentIndex == -1) return@update current

            val item = list.removeAt(currentIndex)
            val safeIndex = targetIndex.coerceIn(0, list.size)
            list.add(safeIndex, item)
            current.copy(items = list)
        }

        persistState()
        triggerQueueProcessing()
    }

    /**
     * Updates maximum concurrent active downloads.
     */
    fun setMaxConcurrentDownloads(limit: Int) {
        val safeLimit = limit.coerceAtLeast(1)
        _queueState.update { it.copy(maxConcurrentDownloads = safeLimit) }
        persistState()
        triggerQueueProcessing()
    }

    /**
     * Main queue scheduler: evaluates slots and launches pending downloads.
     */
    private fun triggerQueueProcessing() {
        if (isShutdown.get()) return

        scope.launch {
            queueMutex.withLock {
                val current = _queueState.value
                val availableSlots = current.maxConcurrentDownloads - activeJobs.size

                if (availableSlots <= 0) return@withLock

                val nextPending = current.items.filter {
                    it.state == DownloadQueueState.PENDING && !activeJobs.containsKey(it.id)
                }
                    .take(availableSlots)

                for (pendingItem in nextPending) {
                    launchDownloadWorker(pendingItem)
                }
            }
        }
    }

    /**
     * Spawns worker coroutine for a single download item.
     */
    private fun launchDownloadWorker(item: DesktopDownloadQueueItem) {
        synchronized(lifecycleLock) {
            val itemId = item.id
            val cancelFlag = AtomicBoolean(false)
            // Register cancellation before publishing DOWNLOADING to callers.
            cancellationFlags[itemId] = cancelFlag

            val previous = _queueState.getAndUpdate { current ->
                val updated = current.items.map {
                    if (it.id == itemId && it.state == DownloadQueueState.PENDING) {
                        it.copy(state = DownloadQueueState.DOWNLOADING, errorMessage = null)
                    } else {
                        it
                    }
                }
                current.copy(items = updated)
            }

            if (previous.items.none { it.id == itemId && it.state == DownloadQueueState.PENDING }) {
                cancellationFlags.remove(itemId, cancelFlag)
                return
            }

            persistState()

            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val links = item.links.map { it.toExtractorLink() }
                    val destination = item.destinationFile

                    val result = engine.downloadControlled(
                        links = links,
                        destinationFile = destination,
                        isCancelled = { cancelFlag.get() || isShutdown.get() },
                        progressCallback = { downloaded, total, speed ->
                            updateProgress(itemId, downloaded, total, speed)
                        },
                        commit = { target -> synchronized(lifecycleLock) {
                            if (cancelFlag.get() || isShutdown.get() ||
                                _queueState.value.items.none { it.id == itemId && it.state == DownloadQueueState.DOWNLOADING }) {
                                false
                            } else {
                                fileService.finalizePartFile(target)
                                // Promotion and COMPLETED publication share the cancellation lock.
                                _queueState.update { current -> current.copy(items = current.items.map {
                                    if (it.id == itemId) it.copy(state = DownloadQueueState.COMPLETED,
                                        downloadedBytes = target.length(), totalBytes = target.length(),
                                        bytesPerSecond = 0L, completedAt = System.currentTimeMillis()) else it
                                }) }
                                persistState()
                                true
                            }
                        } }
                    )

                    queueMutex.withLock {
                        _queueState.update { current ->
                            val updated = current.items.map { itm ->
                                if (itm.id == itemId && itm.state == DownloadQueueState.DOWNLOADING && !cancelFlag.get()) {
                                    when {
                                        result.success -> {
                                            itm.copy(
                                                state = DownloadQueueState.COMPLETED,
                                                downloadedBytes = result.bytesDownloaded,
                                                totalBytes = result.totalBytes,
                                                bytesPerSecond = 0L,
                                                completedAt = System.currentTimeMillis()
                                            )
                                        }
                                        result.isCancelled -> {
                                            itm.copy(
                                                state = DownloadQueueState.CANCELLED,
                                                bytesPerSecond = 0L
                                            )
                                        }
                                        else -> {
                                            itm.copy(
                                                state = DownloadQueueState.FAILED,
                                                bytesPerSecond = 0L,
                                                errorMessage = result.errorReason ?: "Download failed"
                                            )
                                        }
                                    }
                                } else {
                                    itm
                                }
                            }
                            current.copy(items = updated)
                        }
                        persistState()
                    }
                } catch (e: CancellationException) {
                    // Expected when job cancelled
                } catch (t: Throwable) {
                    queueMutex.withLock {
                        _queueState.update { current ->
                            val updated = current.items.map {
                                if (it.id == itemId && it.state == DownloadQueueState.DOWNLOADING && !cancelFlag.get()) {
                                    it.copy(state = DownloadQueueState.FAILED, errorMessage = t.message)
                                } else {
                                    it
                                }
                            }
                            current.copy(items = updated)
                        }
                        persistState()
                    }
                }
            }

            activeJobs[itemId] = job
            job.invokeOnCompletion {
                synchronized(lifecycleLock) {
                    // Structured worker completion happens only after streams and parallel children close.
                    cancellationCleanup[itemId]?.let { finishCancellation(it) }
                    cancellationFlags.remove(itemId, cancelFlag)
                    activeJobs.remove(itemId, job)
                    triggerQueueProcessing()
                }
            }
            job.start()
        }
    }

    /**
     * Throttled progress update for StateFlow.
     */
    private fun updateProgress(id: String, downloaded: Long, total: Long, speed: Long) {
        _queueState.update { current ->
            val updated = current.items.map {
                if (it.id == id && it.state == DownloadQueueState.DOWNLOADING) {
                    it.copy(
                        downloadedBytes = downloaded,
                        totalBytes = if (total > 0L) total else it.totalBytes,
                        bytesPerSecond = speed
                    )
                } else {
                    it
                }
            }
            current.copy(items = updated)
        }
    }

    /**
     * Clean shutdown: cooperatively cancels all workers, saves queue state,
     * and releases coroutine scope. Prevents application hang and restart loops.
     */
    override fun close() {
        if (!isShutdown.compareAndSet(false, true)) return

        // Set all cancellation flags
        cancellationFlags.values.forEach { it.set(true) }

        // Cancel running jobs
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        cancellationFlags.clear()

        // Transition in-flight to PAUSED for safe restart
        _queueState.update { current ->
            val updated = current.items.map {
                if (it.state == DownloadQueueState.DOWNLOADING) {
                    it.copy(state = DownloadQueueState.PAUSED, bytesPerSecond = 0L)
                } else {
                    it
                }
            }
            current.copy(items = updated)
        }

        persistState()
        scope.cancel()
    }
}
