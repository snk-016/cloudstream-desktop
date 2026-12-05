// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.downloader

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.getFolderPrefix
import com.lagradost.cloudstream3.isEpisodeBased
import com.lagradost.cloudstream4.storage.PlatformPaths
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * File management, Windows sanitization, and path traversal security
 * for CloudStream Desktop's JVM Download Engine.
 *
 * Adapted from upstream DownloadFileManagement.kt with:
 * - Native JVM java.io.File / java.nio.file.Path implementation (replacing Android SafeFile/DocumentFile)
 * - Complete Windows device name sanitization (CON, PRN, AUX, NUL, COM1-9, LPT1-9)
 * - Strict canonical path traversal security enforcement (Phase 6.5 security rules)
 * - Atomic .part promotion and disk-space pre-checks
 */
open class DesktopDownloadFileService(
    baseDir: File = PlatformPaths.downloadsDir
) {
    var baseDirectory: File = baseDir.canonicalFile.apply { mkdirs() }
        private set

    /**
     * Updates the active base download directory after validation.
     * Returns true if directory exists (or was created) and is writable.
     */
    fun setBaseDirectory(newDir: File): Boolean {
        return try {
            val canonical = newDir.canonicalFile
            if (!canonical.exists()) {
                canonical.mkdirs()
            }
            if (canonical.exists() && canonical.isDirectory && canonical.canWrite()) {
                baseDirectory = canonical
                true
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        // Windows illegal filename characters
        private const val RESERVED_CHARS = "|\\?*<\":>+[]/'"

        // Windows reserved device names (cannot be used as file/folder names, with or without extensions)
        private val WINDOWS_RESERVED_NAMES = setOf(
            "con", "prn", "aux", "nul",
            "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9",
            "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9"
        )

        // Safety margin for disk space check (50 MB)
        const val DISK_SAFETY_MARGIN_BYTES = 50L * 1024L * 1024L

        // Maximum component length in Windows NTFS (255 characters)
        private const val MAX_COMPONENT_LENGTH = 240

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }
    }

    /**
     * Metadata saved alongside an in-flight .part download to validate resume integrity.
     */
    @Serializable
    data class PartMetadata(
        val url: String,
        val totalBytes: Long?,
        val eTag: String? = null,
        val lastModified: String? = null,
        val linkHash: Int? = null,
        val isHls: Boolean = false,
        val hlsSegmentsDownloaded: Int = 0
    )

    /**
     * Sanitizes a filename or directory name for the Windows filesystem.
     * Strips reserved characters, replaces reserved device names, and trims trailing dots/spaces.
     */
    fun sanitizeFilename(name: String, removeSpaces: Boolean = false): String {
        var tempName = name
        for (c in RESERVED_CHARS) {
            tempName = tempName.replace(c, ' ')
        }

        // Collapse multiple spaces
        tempName = tempName.replace(Regex("\\s+"), " ").trim()

        // Strip trailing dots and spaces which Windows forbids
        tempName = tempName.trimEnd('.', ' ')

        if (removeSpaces) {
            tempName = tempName.replace(" ", "")
        }

        if (tempName.isBlank()) {
            tempName = "unnamed"
        }

        // Check Windows reserved names (e.g. CON, AUX, NUL, COM1)
        val baseName = tempName.substringBefore('.').lowercase(Locale.ROOT)
        if (WINDOWS_RESERVED_NAMES.contains(baseName)) {
            tempName = "cs_$tempName"
        }

        // Truncate to maximum component length
        if (tempName.length > MAX_COMPONENT_LENGTH) {
            val ext = tempName.substringAfterLast('.', "")
            tempName = if (ext.isNotEmpty() && ext.length < 10) {
                tempName.take(MAX_COMPONENT_LENGTH - ext.length - 1) + "." + ext
            } else {
                tempName.take(MAX_COMPONENT_LENGTH)
            }
        }

        return tempName
    }

    /**
     * Resolves the target relative folder for a media type and title name.
     * Matching upstream:
     * - Movies: "Movies" (or Movie title if grouped)
     * - TV/Anime: "TV Series/Title" or "Anime/Title"
     */
    fun getRelativeFolder(currentType: TvType, titleName: String): String {
        val sanitizedTitle = sanitizeFilename(titleName)
        return if (currentType.isEpisodeBased()) {
            val prefix = currentType.getFolderPrefix()
            "$prefix/$sanitizedTitle"
        } else {
            val prefix = currentType.getFolderPrefix()
            prefix
        }
    }

    /**
     * Builds canonical filename for a movie or episode.
     */
    fun getCanonicalFilename(
        mainTitle: String,
        epName: String?,
        episode: Int?,
        season: Int?,
        extension: String = "mp4"
    ): String {
        val safeExt = extension.trimStart('.').lowercase(Locale.ROOT)
        val namePart = if (epName == null) {
            if (season != null && episode != null) {
                "Season $season Episode $episode"
            } else if (episode != null) {
                "Episode $episode"
            } else {
                mainTitle
            }
        } else {
            if (episode != null) {
                if (season != null) {
                    "Season $season Episode $episode - $epName"
                } else {
                    "Episode $episode - $epName"
                }
            } else {
                epName
            }
        }

        val sanitized = sanitizeFilename(namePart)
        return "$sanitized.$safeExt"
    }

    /**
     * Resolves a target destination file inside the download directory,
     * verifying strict canonical path containment to prevent path traversal attacks.
     */
    @Throws(SecurityException::class, IOException::class)
    fun resolveDestinationFile(relativeFolder: String, fileName: String): File {
        if (relativeFolder.contains("..") || fileName.contains("..")) {
            throw SecurityException("Path traversal attempt detected: '$relativeFolder/$fileName'")
        }

        val sanitizedFolder = relativeFolder.split('/', '\\')
            .filter { it.isNotBlank() }
            .joinToString(File.separator) { sanitizeFilename(it) }

        val safeFileName = sanitizeFilename(fileName)
        val targetDir = if (sanitizedFolder.isBlank()) {
            baseDirectory
        } else {
            File(baseDirectory, sanitizedFolder)
        }

        val targetFile = File(targetDir, safeFileName)

        // Strict canonical containment check
        val canonicalBase = baseDirectory.canonicalPath
        val canonicalTarget = targetFile.canonicalPath

        if (!canonicalTarget.startsWith(canonicalBase + File.separator) && canonicalTarget != canonicalBase) {
            throw SecurityException("Path traversal attempt detected: '$relativeFolder/$fileName' escapes '$canonicalBase'")
        }

        return targetFile
    }

    /**
     * Gets the associated .part file for an in-flight download.
     */
    fun getPartFile(destinationFile: File): File {
        return File(destinationFile.parentFile, destinationFile.name + ".part")
    }

    /**
     * Gets the associated metadata file for an in-flight download.
     */
    fun getPartMetaFile(destinationFile: File): File {
        return File(destinationFile.parentFile, destinationFile.name + ".part.meta")
    }

    /**
     * Saves part metadata for resume verification.
     */
    fun writePartMetadata(destinationFile: File, meta: PartMetadata) {
        val metaFile = getPartMetaFile(destinationFile)
        metaFile.parentFile?.mkdirs()
        metaFile.writeText(json.encodeToString(meta))
    }

    /**
     * Reads part metadata if present.
     */
    fun readPartMetadata(destinationFile: File): PartMetadata? {
        val metaFile = getPartMetaFile(destinationFile)
        if (!metaFile.exists()) return null
        return try {
            json.decodeFromString<PartMetadata>(metaFile.readText())
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Deletes partial and metadata files for a given target.
     */
    fun deletePartFiles(destinationFile: File) {
        val part = getPartFile(destinationFile)
        val meta = getPartMetaFile(destinationFile)
        if (part.exists()) part.delete()
        if (meta.exists()) meta.delete()
    }

    /** Called only after the owning worker has closed every output handle. */
    internal fun deletePartFilesChecked(destinationFile: File): Boolean = try {
        val part = getPartFile(destinationFile)
        val meta = getPartMetaFile(destinationFile)
        Files.deleteIfExists(part.toPath())
        Files.deleteIfExists(meta.toPath())
        !part.exists() && !meta.exists()
    } catch (_: IOException) {
        false
    }

    /**
     * Atomically promotes a completed .part file to its canonical destination.
     * Removes the metadata file upon success.
     */
    @Throws(IOException::class)
    fun finalizePartFile(destinationFile: File) {
        val part = getPartFile(destinationFile)
        if (!part.exists()) {
            throw IOException("Part file does not exist: ${part.absolutePath}")
        }

        destinationFile.parentFile?.mkdirs()

        // Perform atomic rename if supported by file system, falling back to standard replace
        try {
            Files.move(
                part.toPath(),
                destinationFile.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } catch (_: Exception) {
            Files.move(
                part.toPath(),
                destinationFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }

        // Clean up metadata
        getPartMetaFile(destinationFile).delete()
    }

    /**
     * Checks if target directory has sufficient usable disk space.
     * Traverses up to the nearest existing directory to ensure usableSpace does not return 0 on uncreated subfolders.
     */
    open fun checkDiskSpace(requiredBytes: Long, targetFile: File): Boolean {
        if (requiredBytes <= 0) return true
        var dir: File? = targetFile.parentFile ?: baseDirectory
        while (dir != null && !dir.exists()) {
            dir = dir.parentFile
        }
        val existingDir = dir ?: baseDirectory
        val existingPartBytes = getPartFile(targetFile).let { if (it.exists()) it.length() else 0L }
        val neededAdditionalBytes = maxOf(0L, requiredBytes - existingPartBytes)
        val available = existingDir.usableSpace
        return available >= (neededAdditionalBytes + DISK_SAFETY_MARGIN_BYTES)
    }
}
