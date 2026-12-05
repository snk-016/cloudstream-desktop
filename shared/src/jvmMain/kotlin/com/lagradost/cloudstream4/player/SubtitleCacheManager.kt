// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.player

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

/**
 * Manages local disk caching for downloaded subtitles.
 *
 * Enforces:
 * 1. Bounded disk footprint ([maxCacheSizeBytes], default 50 MB).
 * 2. TTL expiration policy ([maxSubtitleAgeMs], default 14 days).
 * 3. Expired-first removal, followed by oldest-first (LRU/FIFO) size eviction.
 * 4. Active playback & in-progress download protection.
 * 5. Throttled background cleanup execution.
 */
class SubtitleCacheManager(
    val cacheDir: File,
    val maxCacheSizeBytes: Long = DEFAULT_MAX_CACHE_SIZE_BYTES,
    val maxSubtitleAgeMs: Long = DEFAULT_MAX_AGE_MS,
    val cleanupThrottleMs: Long = DEFAULT_CLEANUP_THROTTLE_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {

    companion object {
        /** 50 MB maximum disk footprint (~500 - 1000 subtitle files). */
        const val DEFAULT_MAX_CACHE_SIZE_BYTES = 50 * 1024 * 1024L

        /** 14 days time-to-live before a subtitle file is considered expired. */
        const val DEFAULT_MAX_AGE_MS = 14 * 24 * 60 * 60 * 1000L

        /** Minimum time between non-forced cleanup sweeps (15 minutes). */
        const val DEFAULT_CLEANUP_THROTTLE_MS = 15 * 60 * 1000L

        /** In-progress download safety window (5 minutes). */
        const val DOWNLOADING_SAFETY_WINDOW_MS = 5 * 60 * 1000L

        const val DOWNLOADING_SUFFIX = ".downloading"
    }

    private val activePaths = Collections.synchronizedSet(mutableSetOf<String>())
    private val lastCleanupTimestamp = AtomicLong(0L)
    private val cleanupLock = Any()

    init {
        try {
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }
        } catch (_: Throwable) {
            // Ignored; directory creation will retry on write
        }
    }

    /**
     * Marks a subtitle file as actively in-use (either during download or playback).
     * Active files are protected from eviction during cleanup passes.
     */
    fun markActive(file: File) {
        try {
            activePaths.add(file.canonicalPath)
        } catch (_: Throwable) {
            activePaths.add(file.absolutePath)
        }
    }

    /**
     * Releases active protection on a subtitle file when playback closes or download aborts.
     */
    fun markInactive(file: File) {
        try {
            activePaths.remove(file.canonicalPath)
        } catch (_: Throwable) {
            activePaths.remove(file.absolutePath)
        }
    }

    /**
     * Checks if a file is currently active.
     */
    fun isActive(file: File): Boolean {
        return try {
            activePaths.contains(file.canonicalPath) || activePaths.contains(file.absolutePath)
        } catch (_: Throwable) {
            activePaths.contains(file.absolutePath)
        }
    }

    /**
     * Retrieves an existing cached subtitle file if it exists and has content.
     */
    fun getCachedSubtitle(safeTitle: String, subtitleId: String): File? {
        val file = File(cacheDir, "${safeTitle}_${subtitleId}.srt")
        return if (file.exists() && file.isFile && file.length() > 0) file else null
    }

    /**
     * Safely saves subtitle bytes to disk with in-progress download protection.
     */
    fun saveSubtitle(safeTitle: String, subtitleId: String, bytes: ByteArray): File {
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
        val targetFile = File(cacheDir, "${safeTitle}_${subtitleId}.srt")
        val tempDownloadFile = File(cacheDir, "${targetFile.name}$DOWNLOADING_SUFFIX")

        markActive(targetFile)
        try {
            FileOutputStream(tempDownloadFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                try {
                    fos.fd.sync()
                } catch (_: Throwable) {}
            }

            try {
                Files.move(
                    tempDownloadFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: Throwable) {
                // Fallback non-atomic replacement if atomic move is unsupported
                Files.move(
                    tempDownloadFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            return targetFile
        } finally {
            if (tempDownloadFile.exists()) {
                try {
                    tempDownloadFile.delete()
                } catch (_: Throwable) {}
            }
        }
    }

    /**
     * Runs a cleanup pass synchronously.
     *
     * @param maxSizeBytes Target size limit in bytes.
     * @param maxAgeMs Maximum age in milliseconds before a file is considered expired.
     * @param force If true, bypasses the [cleanupThrottleMs] check.
     * @return The number of deleted files.
     */
    fun cleanCache(
        maxSizeBytes: Long = maxCacheSizeBytes,
        maxAgeMs: Long = maxSubtitleAgeMs,
        force: Boolean = false
    ): Int {
        val now = System.currentTimeMillis()
        if (!force) {
            val last = lastCleanupTimestamp.get()
            if (now - last < cleanupThrottleMs) {
                // Throttled: skip expensive scan
                return 0
            }
        }

        synchronized(cleanupLock) {
            if (!force) {
                val last = lastCleanupTimestamp.get()
                if (now - last < cleanupThrottleMs) {
                    return 0
                }
            }
            lastCleanupTimestamp.set(now)

            if (!cacheDir.exists() || !cacheDir.isDirectory) return 0

            var deletedCount = 0
            try {
                val files = cacheDir.listFiles() ?: return 0

                val eligibleFiles = files.filter { file ->
                    file.isFile && isEligibleForEviction(file, now)
                }

                val unexpiredFiles = mutableListOf<File>()

                // Stage 1: Evict expired files first
                for (file in eligibleFiles) {
                    val age = now - file.lastModified()
                    if (age > maxAgeMs) {
                        try {
                            if (file.delete()) {
                                deletedCount++
                            } else {
                                unexpiredFiles.add(file)
                            }
                        } catch (_: Throwable) {
                            unexpiredFiles.add(file)
                        }
                    } else {
                        unexpiredFiles.add(file)
                    }
                }

                // Stage 2: Enforce max cache size (oldest first)
                var currentTotalSize = unexpiredFiles.sumOf { it.length() }
                if (currentTotalSize > maxSizeBytes) {
                    val sortedOldestFirst = unexpiredFiles.sortedBy { it.lastModified() }
                    for (file in sortedOldestFirst) {
                        if (currentTotalSize <= maxSizeBytes) break
                        val length = file.length()
                        try {
                            if (file.delete()) {
                                deletedCount++
                                currentTotalSize -= length
                            }
                        } catch (_: Throwable) {}
                    }
                }
            } catch (t: Throwable) {
                println("[SubtitleCacheManager] Non-fatal error during cache cleanup: ${t.message}")
            }
            return deletedCount
        }
    }

    /**
     * Asynchronously schedules cache cleanup on [ioDispatcher].
     */
    fun cleanCacheAsync(
        scope: CoroutineScope = CoroutineScope(ioDispatcher),
        force: Boolean = false
    ) {
        scope.launch {
            try {
                cleanCache(force = force)
            } catch (_: Throwable) {
                // Safeguard against unhandled exceptions in background coroutine
            }
        }
    }

    /**
     * Determines whether a file is a valid subtitle cache artifact and eligible for deletion.
     */
    private fun isEligibleForEviction(file: File, now: Long): Boolean {
        // Active files must NEVER be evicted
        if (isActive(file)) return false

        val name = file.name

        // In-progress download files: protect if recent, clean if abandoned (> 5 min)
        if (name.endsWith(DOWNLOADING_SUFFIX)) {
            val age = now - file.lastModified()
            return age > DOWNLOADING_SAFETY_WINDOW_MS
        }

        // Only manage recognized subtitle file extensions
        return name.endsWith(".srt", ignoreCase = true) || name.endsWith(".vtt", ignoreCase = true)
    }
}
