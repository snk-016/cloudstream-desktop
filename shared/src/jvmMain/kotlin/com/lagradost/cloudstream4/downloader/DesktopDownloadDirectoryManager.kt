// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.downloader

import com.lagradost.cloudstream4.storage.PlatformPaths
import com.mihon.common.preference.PreferenceStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException

/**
 * Result of validating a potential download directory path.
 */
sealed class FolderValidationResult {
    data class Valid(
        val folder: File,
        val freeBytes: Long,
        val totalBytes: Long
    ) : FolderValidationResult()

    data class Error(
        val message: String,
        val fallbackFolder: File
    ) : FolderValidationResult()
}

/**
 * UI-observable state representing the currently active and configured download directory.
 */
data class DownloadDirectoryState(
    val configuredPath: String = "",
    val activeFolder: File = PlatformPaths.downloadsDir,
    val isUsingFallback: Boolean = false,
    val statusMessage: String = "",
    val isValid: Boolean = true,
    val freeSpaceBytes: Long = 0L,
    val totalSpaceBytes: Long = 0L
) {
    val formattedFreeSpace: String
        get() {
            val gb = freeSpaceBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
            return if (gb >= 1.0) "%.1f GB free".format(gb)
            else "%.0f MB free".format(freeSpaceBytes.toDouble() / (1024.0 * 1024.0))
        }
}

/**
 * Configurable Download Directory Manager for CloudStream Desktop.
 *
 * Responsibilities:
 * - Allows users to choose custom download storage on secondary or external drives.
 * - Validates folder existence, creation, and read/write permissions via probe files.
 * - Handles invalid paths, unavailable drives (e.g. disconnected USB drives), and permission errors gracefully.
 * - Provides immediate, safe fallback to [PlatformPaths.downloadsDir] if configured drive is missing.
 * - Persists configured path in [PreferenceStore] (settings.json).
 * - Synchronizes active directory with [DesktopDownloadFileService].
 * - Preserves existing completed and in-flight downloads in their original destination locations.
 */
class DesktopDownloadDirectoryManager(
    val preferenceStore: PreferenceStore,
    val fileService: DesktopDownloadFileService? = null,
    val defaultFallbackDir: File = PlatformPaths.downloadsDir
) {
    companion object {
        const val PREF_KEY_DOWNLOAD_DIR = "desktop_download_directory_v1"
    }

    private val pref = preferenceStore.getString(PREF_KEY_DOWNLOAD_DIR, "")

    private val _state = MutableStateFlow(
        DownloadDirectoryState(
            activeFolder = defaultFallbackDir.canonicalFile.apply { mkdirs() }
        )
    )
    val state: StateFlow<DownloadDirectoryState> = _state.asStateFlow()

    val currentDirectory: File
        get() = _state.value.activeFolder

    init {
        // Initialize directory from stored preference with fallback validation
        val savedPath = pref.get()
        if (savedPath.isNotBlank()) {
            when (val validation = validateFolder(savedPath)) {
                is FolderValidationResult.Valid -> {
                    fileService?.setBaseDirectory(validation.folder)
                    _state.value = DownloadDirectoryState(
                        configuredPath = savedPath,
                        activeFolder = validation.folder,
                        isUsingFallback = false,
                        statusMessage = "Active (${validation.folder.formattedFreeSpace()})",
                        isValid = true,
                        freeSpaceBytes = validation.freeBytes,
                        totalSpaceBytes = validation.totalBytes
                    )
                }
                is FolderValidationResult.Error -> {
                    // Stored folder is unavailable (e.g. disconnected drive or moved folder). Fall back safely.
                    val fallback = validation.fallbackFolder
                    fileService?.setBaseDirectory(fallback)
                    _state.value = DownloadDirectoryState(
                        configuredPath = savedPath,
                        activeFolder = fallback,
                        isUsingFallback = true,
                        statusMessage = "Configured drive unavailable. Using fallback: ${validation.message}",
                        isValid = false,
                        freeSpaceBytes = fallback.usableSpace,
                        totalSpaceBytes = fallback.totalSpace
                    )
                }
            }
        } else {
            val defaultDir = defaultFallbackDir.canonicalFile.apply { mkdirs() }
            fileService?.setBaseDirectory(defaultDir)
            _state.value = DownloadDirectoryState(
                configuredPath = "",
                activeFolder = defaultDir,
                isUsingFallback = false,
                statusMessage = "Default (${defaultDir.formattedFreeSpace()})",
                isValid = true,
                freeSpaceBytes = defaultDir.usableSpace,
                totalSpaceBytes = defaultDir.totalSpace
            )
        }
    }

    /**
     * Sets and persists a new custom download directory after strict validation.
     * Returns [FolderValidationResult] indicating success or failure.
     */
    fun setCustomDirectory(path: String): FolderValidationResult {
        val trimmed = path.trim()
        if (trimmed.isBlank()) {
            resetToDefault()
            return FolderValidationResult.Valid(
                folder = defaultFallbackDir,
                freeBytes = defaultFallbackDir.usableSpace,
                totalBytes = defaultFallbackDir.totalSpace
            )
        }

        val result = validateFolder(trimmed)
        when (result) {
            is FolderValidationResult.Valid -> {
                pref.set(result.folder.absolutePath)
                fileService?.setBaseDirectory(result.folder)

                _state.update {
                    it.copy(
                        configuredPath = result.folder.absolutePath,
                        activeFolder = result.folder,
                        isUsingFallback = false,
                        statusMessage = "Active (${result.folder.formattedFreeSpace()})",
                        isValid = true,
                        freeSpaceBytes = result.freeBytes,
                        totalSpaceBytes = result.totalBytes
                    )
                }
            }
            is FolderValidationResult.Error -> {
                // Keep default or fallback active; update UI with warning message
                val fallback = result.fallbackFolder
                fileService?.setBaseDirectory(fallback)

                _state.update {
                    it.copy(
                        configuredPath = trimmed,
                        activeFolder = fallback,
                        isUsingFallback = true,
                        statusMessage = result.message,
                        isValid = false,
                        freeSpaceBytes = fallback.usableSpace,
                        totalSpaceBytes = fallback.totalSpace
                    )
                }
            }
        }
        return result
    }

    /**
     * Resets download storage back to default [PlatformPaths.downloadsDir].
     */
    fun resetToDefault() {
        pref.set("")
        val defaultDir = defaultFallbackDir.canonicalFile.apply { mkdirs() }
        fileService?.setBaseDirectory(defaultDir)

        _state.update {
            it.copy(
                configuredPath = "",
                activeFolder = defaultDir,
                isUsingFallback = false,
                statusMessage = "Default (${defaultDir.formattedFreeSpace()})",
                isValid = true,
                freeSpaceBytes = defaultDir.usableSpace,
                totalSpaceBytes = defaultDir.totalSpace
            )
        }
    }

    /**
     * Validates a folder path for existence, drive availability, and read-write permissions.
     */
    fun validateFolder(path: String): FolderValidationResult {
        if (path.isBlank()) {
            return FolderValidationResult.Error(
                message = "Download directory path cannot be empty.",
                fallbackFolder = defaultFallbackDir
            )
        }

        val file = try {
            File(path).canonicalFile
        } catch (e: Exception) {
            return FolderValidationResult.Error(
                message = "Invalid path format: ${e.message}",
                fallbackFolder = defaultFallbackDir
            )
        }

        // Validate drive root on Windows (e.g. C:\ or D:\ must exist)
        val root = file.toPath().root?.toFile()
        if (root != null && !root.exists()) {
            return FolderValidationResult.Error(
                message = "Drive '${root.path}' is disconnected or does not exist.",
                fallbackFolder = defaultFallbackDir
            )
        }

        // Must not be a regular file
        if (file.exists() && !file.isDirectory) {
            return FolderValidationResult.Error(
                message = "Selected path '${file.name}' is a file, not a directory.",
                fallbackFolder = defaultFallbackDir
            )
        }

        // Create folder if not yet existing
        if (!file.exists()) {
            val created = try {
                file.mkdirs()
            } catch (_: Exception) {
                false
            }
            if (!created && !file.exists()) {
                return FolderValidationResult.Error(
                    message = "Could not create directory '${file.absolutePath}'. Access denied.",
                    fallbackFolder = defaultFallbackDir
                )
            }
        }

        // Writable verification via temporary probe file
        val isWritable = try {
            val probe = File(file, ".cs_probe_${System.currentTimeMillis()}.tmp")
            val created = probe.createNewFile()
            if (created) {
                probe.delete()
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }

        if (!isWritable || !file.canWrite()) {
            return FolderValidationResult.Error(
                message = "Directory '${file.absolutePath}' is read-only or permission was denied.",
                fallbackFolder = defaultFallbackDir
            )
        }

        return FolderValidationResult.Valid(
            folder = file,
            freeBytes = file.usableSpace,
            totalBytes = file.totalSpace
        )
    }

    /**
     * Refreshes the active folder status and free disk space.
     */
    fun refresh() {
        val current = _state.value.activeFolder
        if (current.exists() && current.canWrite()) {
            _state.update {
                it.copy(
                    freeSpaceBytes = current.usableSpace,
                    totalSpaceBytes = current.totalSpace,
                    isValid = true
                )
            }
        } else {
            // Re-validate configured path
            setCustomDirectory(_state.value.configuredPath)
        }
    }

    private fun File.formattedFreeSpace(): String {
        val free = this.usableSpace
        val gb = free.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return if (gb >= 1.0) "%.1f GB free".format(gb)
        else "%.0f MB free".format(free.toDouble() / (1024.0 * 1024.0))
    }
}
