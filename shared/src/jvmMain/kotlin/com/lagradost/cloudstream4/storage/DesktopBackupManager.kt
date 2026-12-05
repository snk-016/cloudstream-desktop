// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.storage

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.library.DesktopLibraryItem
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.library.DesktopLibraryState
import com.lagradost.cloudstream4.library.DesktopPlaybackProgress
import com.lagradost.cloudstream4.library.DesktopWatchStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipInputStream

sealed class BackupResult {
    data class Success(val file: File, val message: String) : BackupResult()
    data class Error(val message: String) : BackupResult()
}

sealed class RestoreResult {
    open class Success(open val message: String) : RestoreResult()
    data class AndroidImportSuccess(
        override val message: String,
        val libraryItemsCount: Int,
        val progressItemsCount: Int,
        val unsupportedSettingsCount: Int
    ) : Success(message)
    data class Error(val message: String) : RestoreResult()
}

/**
 * Manages configuration and user library state backup and restore for CloudStream Desktop.
 * Provides bidirectional support for:
 * 1. Native CloudStream Desktop JSON backups (settings.json, library.json, repositories.json, player_config.json).
 * 2. Legacy CloudStream Android backups (.zip archives, .txt, .json containing Android BackupFile datastore/settings).
 */
object DesktopBackupManager {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    private const val MAX_ZIP_ENTRIES = 100
    private const val MAX_TOTAL_UNCOMPRESSED_BYTES = 50L * 1024L * 1024L // 50 MB
    private const val MAX_SINGLE_ENTRY_BYTES = 50L * 1024L * 1024L // 50 MB

    /**
     * Shared preference keys recognized and supported by Desktop AppSettings.
     * All other Android-specific preferences are skipped and reported.
     */
    private val SUPPORTED_DESKTOP_SETTING_KEYS = setOf(
        "app_theme_key",
        "primary_color_key",
        "player_subtitles_language_key",
        "autoplay_next_key",
        "start_paused_key",
        "advanced_search",
        "search_suggestions_enabled",
        "show_kitsu_posters_key",
        "show_trailers_key",
        "show_cast_in_details_key",
        "show_fillers_key",
        "show_player_metadata_key",
        "show_hd_key",
        "show_dub_key",
        "show_sub_key",
        "show_rating_key",
        "show_title_key",
        "show_episode_text_key",
        "episode_sync_enabled_key",
        "prefer_media_type_key_2",
        "provider_lang_key",
        "display_sub_key",
        "current_homepage_api",
        "user_pinned_providers",
        "download_parallel_key",
        "download_concurrent_key",
        "dns_key",
        "jsdelivr_proxy_key",
        "auto_update"
    )

    /**
     * Exports settings.json, library.json, repositories.json, and player_config.json into a single backup JSON.
     */
    fun createBackup(
        sourceDir: File = PlatformPaths.configDir,
        destinationDir: File = PlatformPaths.downloadsDir
    ): BackupResult {
        return try {
            val timestamp = System.currentTimeMillis()
            val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT)
            val dateStr = dateFormat.format(Date(timestamp))
            val backupFileName = "cloudstream_backup_$dateStr.json"
            destinationDir.mkdirs()
            val targetFile = File(destinationDir, backupFileName)

            val settingsFile = File(sourceDir, "settings.json")
            val libraryFile = File(sourceDir, "library.json")
            val repositoriesFile = File(sourceDir, "repositories.json")
            val playerConfigFile = File(sourceDir, "player_config.json")

            val backupObject = buildJsonObject {
                put("version", JsonPrimitive(1))
                put("timestamp", JsonPrimitive(timestamp))
                put("date", JsonPrimitive(dateStr))
                if (settingsFile.exists()) {
                    put("settings", JsonPrimitive(settingsFile.readText(Charsets.UTF_8)))
                }
                if (libraryFile.exists()) {
                    put("library", JsonPrimitive(libraryFile.readText(Charsets.UTF_8)))
                }
                if (repositoriesFile.exists()) {
                    put("repositories", JsonPrimitive(repositoriesFile.readText(Charsets.UTF_8)))
                }
                if (playerConfigFile.exists()) {
                    put("player_config", JsonPrimitive(playerConfigFile.readText(Charsets.UTF_8)))
                }
            }

            targetFile.writeText(json.encodeToString(JsonObject.serializer(), backupObject), Charsets.UTF_8)
            BackupResult.Success(targetFile, "Backup saved to: ${targetFile.name}")
        } catch (t: Throwable) {
            BackupResult.Error("Failed to create backup: ${t.message}")
        }
    }

    /**
     * Checks if a file is a ZIP archive by extension or PK magic number header.
     */
    fun isZipArchive(file: File): Boolean {
        if (file.extension.equals("zip", ignoreCase = true)) return true
        if (!file.exists() || file.length() < 4) return false
        return try {
            FileInputStream(file).use { fis ->
                val b = ByteArray(4)
                if (fis.read(b) == 4) {
                    b[0] == 0x50.toByte() && b[1] == 0x4B.toByte() &&
                        (b[2] == 0x03.toByte() || b[2] == 0x05.toByte())
                } else false
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Safely inspects a ZIP archive, strictly preventing path traversal, zip bombs, and code execution.
     * Extracts and returns the primary CloudStream backup text/JSON payload.
     */
    @Throws(SecurityException::class, Exception::class)
    private fun extractBackupPayloadFromZip(zipFile: File): Pair<String, String>? {
        ZipInputStream(BufferedInputStream(FileInputStream(zipFile))).use { zis ->
            var totalBytes = 0L
            var entryCount = 0
            var candidatePayload: Pair<String, String>? = null

            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw SecurityException("ZIP archive exceeds maximum entry limit ($MAX_ZIP_ENTRIES entries).")
                }

                val name = entry.name
                // Security check 1: Path traversal protection
                if (name.contains("..") || name.startsWith("/") || name.startsWith("\\") || name.contains(":\\")) {
                    throw SecurityException("Security violation: path traversal detected in ZIP entry '$name'.")
                }

                val lowerName = name.lowercase()
                // Security check 2: Executable code rejection
                if (lowerName.endsWith(".dex") || lowerName.endsWith(".jar") || lowerName.endsWith(".so") ||
                    lowerName.endsWith(".apk") || lowerName.endsWith(".exe") || lowerName.endsWith(".dll") ||
                    lowerName.endsWith(".sh") || lowerName.endsWith(".bat") || lowerName.endsWith(".cmd") ||
                    lowerName.endsWith(".class")) {
                    zis.closeEntry()
                    continue
                }

                // Security check 3: Zip bomb / size limits
                if (lowerName.endsWith(".json") || lowerName.endsWith(".txt")) {
                    val baos = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var bytesRead: Int
                    var entryBytes = 0L

                    while (zis.read(buffer).also { bytesRead = it } != -1) {
                        entryBytes += bytesRead
                        totalBytes += bytesRead
                        if (entryBytes > MAX_SINGLE_ENTRY_BYTES || totalBytes > MAX_TOTAL_UNCOMPRESSED_BYTES) {
                            throw SecurityException("ZIP archive exceeds maximum uncompressed size limit (50 MB).")
                        }
                        baos.write(buffer, 0, bytesRead)
                    }

                    val text = baos.toString(Charsets.UTF_8.name())
                    if (candidatePayload == null || lowerName.contains("cs3_backup") || lowerName == "backup.json") {
                        candidatePayload = Pair(name, text)
                    }
                }
                zis.closeEntry()
            }
            return candidatePayload
        }
    }

    /**
     * Unified restore function.
     * Automatically detects whether the file is a Native Desktop backup JSON or an Android ZIP/TXT/JSON backup.
     */
    fun restoreBackup(
        backupFile: File,
        targetDir: File = PlatformPaths.configDir,
        mergeWithExisting: Boolean = true
    ): RestoreResult {
        return try {
            if (!backupFile.exists() || !backupFile.canRead()) {
                return RestoreResult.Error("Backup file does not exist or is unreadable: ${backupFile.absolutePath}")
            }

            val (sourceName, rawContent) = if (isZipArchive(backupFile)) {
                val payload = extractBackupPayloadFromZip(backupFile)
                    ?: return RestoreResult.Error("No valid CloudStream backup payload found inside ZIP archive: ${backupFile.name}")
                payload
            } else {
                Pair(backupFile.name, backupFile.readText(Charsets.UTF_8))
            }

            val content = if (rawContent.startsWith("\uFEFF")) rawContent.substring(1).trim() else rawContent.trim()
            if (content.isBlank()) {
                return RestoreResult.Error("Backup file content is empty.")
            }

            val rootElement = try {
                json.parseToJsonElement(content)
            } catch (e: Exception) {
                return RestoreResult.Error("Failed to restore backup: Malformed JSON in backup file ($sourceName): ${e.message}")
            }

            if (rootElement !is JsonObject) {
                return RestoreResult.Error("Backup root must be a valid JSON object.")
            }

            // Check if Android backup: contains "datastore" or "settings" with typed maps (_String, _Int, etc.)
            val hasAndroidDatastore = rootElement["datastore"]?.let {
                it is JsonObject && (it.containsKey("_String") || it.containsKey("_Int") || it.containsKey("_Bool"))
            } == true
            val hasAndroidSettings = rootElement["settings"]?.let {
                it is JsonObject && (it.containsKey("_String") || it.containsKey("_Int") || it.containsKey("_Bool"))
            } == true

            if (hasAndroidDatastore || hasAndroidSettings) {
                importAndroidBackup(rootElement, targetDir, mergeWithExisting)
            } else {
                restoreDesktopBackup(rootElement, targetDir)
            }
        } catch (s: SecurityException) {
            RestoreResult.Error(s.message ?: "Security violation detected.")
        } catch (t: Throwable) {
            RestoreResult.Error("Failed to restore backup: ${t.message}")
        }
    }

    /**
     * Restores configuration and library from an exported Desktop backup into target configDir.
     */
    private fun restoreDesktopBackup(root: JsonObject, targetDir: File): RestoreResult {
        val settingsContent = root["settings"]?.jsonPrimitive?.content
        val libraryContent = root["library"]?.jsonPrimitive?.content
        val repositoriesContent = root["repositories"]?.jsonPrimitive?.content
        val playerConfigContent = root["player_config"]?.jsonPrimitive?.content

        if (settingsContent.isNullOrBlank() && libraryContent.isNullOrBlank() &&
            repositoriesContent.isNullOrBlank() && playerConfigContent.isNullOrBlank()) {
            return RestoreResult.Error("No valid configuration sections found in backup file.")
        }

        // Validate payload sections
        if (!settingsContent.isNullOrBlank()) {
            try { json.parseToJsonElement(settingsContent) } catch (e: Exception) {
                return RestoreResult.Error("Corrupt settings section in backup file: ${e.message}")
            }
        }
        if (!libraryContent.isNullOrBlank()) {
            try { json.parseToJsonElement(libraryContent) } catch (e: Exception) {
                return RestoreResult.Error("Corrupt library section in backup file: ${e.message}")
            }
        }
        if (!repositoriesContent.isNullOrBlank()) {
            try { json.parseToJsonElement(repositoriesContent) } catch (e: Exception) {
                return RestoreResult.Error("Corrupt repositories section in backup file: ${e.message}")
            }
        }
        if (!playerConfigContent.isNullOrBlank()) {
            try { json.parseToJsonElement(playerConfigContent) } catch (e: Exception) {
                return RestoreResult.Error("Corrupt player config section in backup file: ${e.message}")
            }
        }

        targetDir.mkdirs()
        if (!targetDir.exists() || !targetDir.canWrite()) {
            return RestoreResult.Error("Target directory '${targetDir.absolutePath}' is not writable.")
        }

        var restoredCount = 0
        if (!settingsContent.isNullOrBlank()) {
            File(targetDir, "settings.json").writeText(settingsContent, Charsets.UTF_8)
            restoredCount++
        }
        if (!libraryContent.isNullOrBlank()) {
            File(targetDir, "library.json").writeText(libraryContent, Charsets.UTF_8)
            restoredCount++
        }
        if (!repositoriesContent.isNullOrBlank()) {
            File(targetDir, "repositories.json").writeText(repositoriesContent, Charsets.UTF_8)
            restoredCount++
        }
        if (!playerConfigContent.isNullOrBlank()) {
            File(targetDir, "player_config.json").writeText(playerConfigContent, Charsets.UTF_8)
            restoredCount++
        }

        return RestoreResult.Success("Successfully restored $restoredCount components.")
    }

    /**
     * Imports Android CloudStream backup data into Desktop format.
     * Maps:
     * - result_watch_state_data, result_favorites_state_data, result_subscribed_state_data -> DesktopLibraryItem
     * - result_watch_state -> DesktopWatchStatus
     * - video_pos_dur -> DesktopPlaybackProgress
     * - video_watch_state -> DesktopLibraryItem.watchedEpisodes
     * - Supported preferences -> settings.json
     * - Transparently reports unsupported Android-only settings.
     */
    private fun importAndroidBackup(root: JsonObject, targetDir: File, mergeWithExisting: Boolean): RestoreResult {
        val datastoreObj = root["datastore"]?.jsonObject
        val settingsObj = root["settings"]?.jsonObject

        val dataStrings = datastoreObj?.get("_String")?.jsonObject ?: emptyMap()
        val dataInts = datastoreObj?.get("_Int")?.jsonObject ?: emptyMap()

        // 1. Extract and map Library items
        val importedItems = mutableListOf<DesktopLibraryItem>()
        var progressCount = 0

        // Look for bookmarks / library items across datastore strings
        for ((key, rawVal) in dataStrings) {
            val isBookmarkData = key.contains("result_watch_state_data") ||
                key.contains("result_favorites_state_data") ||
                key.contains("result_subscribed_state_data")

            if (!isBookmarkData) continue

            val bookmarkObj = try {
                when (rawVal) {
                    is JsonPrimitive -> json.parseToJsonElement(rawVal.content).jsonObject
                    is JsonObject -> rawVal
                    else -> null
                }
            } catch (_: Exception) {
                null
            } ?: continue

            val name = bookmarkObj["name"]?.jsonPrimitive?.content
            val url = bookmarkObj["url"]?.jsonPrimitive?.content
            val apiName = bookmarkObj["apiName"]?.jsonPrimitive?.content

            if (name.isNullOrBlank() || url.isNullOrBlank() || apiName.isNullOrBlank()) {
                continue
            }

            val rawType = bookmarkObj["type"]?.jsonPrimitive?.content
            val tvType = rawType?.let { t ->
                TvType.entries.firstOrNull { it.name.equals(t, ignoreCase = true) }
            } ?: TvType.Movie

            val posterUrl = bookmarkObj["posterUrl"]?.jsonPrimitive?.content
            val year = bookmarkObj["year"]?.jsonPrimitive?.intOrNull
            val plot = bookmarkObj["plot"]?.jsonPrimitive?.content
            val rating = bookmarkObj["rating"]?.jsonPrimitive?.doubleOrNull
                ?: bookmarkObj["score"]?.let { scoreEl ->
                    (scoreEl as? JsonObject)?.get("score")?.jsonPrimitive?.doubleOrNull
                }
            val timeAdded = bookmarkObj["bookmarkedTime"]?.jsonPrimitive?.longOrNull
                ?: bookmarkObj["favoritesTime"]?.jsonPrimitive?.longOrNull
                ?: bookmarkObj["subscribedTime"]?.jsonPrimitive?.longOrNull
                ?: bookmarkObj["latestUpdatedTime"]?.jsonPrimitive?.longOrNull
                ?: System.currentTimeMillis()

            // Extract matching Android ID suffix (e.g. from "0/result_watch_state_data/12345" -> "12345")
            val idSuffix = when {
                key.contains("result_watch_state_data/") -> key.substringAfter("result_watch_state_data/")
                key.contains("result_favorites_state_data/") -> key.substringAfter("result_favorites_state_data/")
                key.contains("result_subscribed_state_data/") -> key.substringAfter("result_subscribed_state_data/")
                else -> key.substringAfterLast("/")
            }

            // Map Watch Status from dataInts
            val watchStateInt = dataInts.entries.firstOrNull { (k, _) ->
                k.contains("result_watch_state") && (k.endsWith("/$idSuffix") || k.endsWith(idSuffix))
            }?.value?.jsonPrimitive?.intOrNull

            val status = when (watchStateInt) {
                0 -> DesktopWatchStatus.WATCHING
                1 -> DesktopWatchStatus.COMPLETED
                2 -> DesktopWatchStatus.WATCHING // OnHold
                3 -> DesktopWatchStatus.DROPPED
                4 -> DesktopWatchStatus.PLAN_TO_WATCH
                else -> DesktopWatchStatus.WATCHING
            }

            // Map Playback Progress from video_pos_dur
            val posDurElement = dataStrings.entries.firstOrNull { (k, _) ->
                k.contains("video_pos_dur") && (k.endsWith("/$idSuffix") || k.endsWith(idSuffix))
            }?.value

            val progress = try {
                val posDurObj = when (posDurElement) {
                    is JsonPrimitive -> json.parseToJsonElement(posDurElement.content).jsonObject
                    is JsonObject -> posDurElement
                    else -> null
                }
                if (posDurObj != null) {
                    val pos = posDurObj["position"]?.jsonPrimitive?.longOrNull ?: 0L
                    val dur = posDurObj["duration"]?.jsonPrimitive?.longOrNull ?: 0L
                    if (pos >= 0L && dur > 0L) {
                        progressCount++
                        DesktopPlaybackProgress(positionMillis = pos, durationMillis = dur)
                    } else null
                } else null
            } catch (_: Exception) {
                null
            }

            // Map Watched Episodes from video_watch_state
            val watchedEpisodes = mutableMapOf<String, Long>()
            dataStrings.entries.filter { (k, _) ->
                k.contains("video_watch_state") && k.contains(idSuffix)
            }.forEach { (k, _) ->
                val epKey = k.substringAfterLast("/")
                watchedEpisodes[epKey] = timeAdded
            }
            dataInts.entries.filter { (k, v) ->
                k.contains("video_watch_state") && k.contains(idSuffix) && v.jsonPrimitive.intOrNull == 1
            }.forEach { (k, _) ->
                val epKey = k.substringAfterLast("/")
                watchedEpisodes[epKey] = timeAdded
            }

            val stableId = DesktopLibraryManager.generateId(apiName, url)
            importedItems.add(
                DesktopLibraryItem(
                    id = stableId,
                    title = name,
                    url = url,
                    apiName = apiName,
                    tvType = tvType,
                    posterUrl = posterUrl,
                    year = year,
                    plot = plot,
                    status = status,
                    rating = rating,
                    addedAt = timeAdded,
                    updatedAt = timeAdded,
                    watchedEpisodes = watchedEpisodes,
                    progress = progress
                )
            )
        }

        // 2. Identify and separate Supported vs Unsupported Android Settings
        var unsupportedSettingsCount = 0
        val compatibleSettings = mutableMapOf<String, JsonElement>()

        fun processSettingsMap(map: Map<String, JsonElement>) {
            for ((key, value) in map) {
                if (SUPPORTED_DESKTOP_SETTING_KEYS.contains(key)) {
                    compatibleSettings[key] = value
                } else {
                    unsupportedSettingsCount++
                }
            }
        }

        settingsObj?.let { s ->
            s["_String"]?.jsonObject?.let { processSettingsMap(it) }
            s["_Int"]?.jsonObject?.let { processSettingsMap(it) }
            s["_Bool"]?.jsonObject?.let { processSettingsMap(it) }
            s["_Float"]?.jsonObject?.let { processSettingsMap(it) }
            s["_Long"]?.jsonObject?.let { processSettingsMap(it) }
            s["_StringSet"]?.jsonObject?.let { processSettingsMap(it) }
        }

        // Count non-transferable or Android-specific datastore keys (e.g. download queues, local plugins)
        datastoreObj?.let { d ->
            d["_String"]?.jsonObject?.forEach { (k, _) ->
                if (k.contains("download") || k.contains("plugin") || k.contains("token") || k.contains("account")) {
                    unsupportedSettingsCount++
                }
            }
        }

        if (importedItems.isEmpty() && compatibleSettings.isEmpty() && unsupportedSettingsCount == 0) {
            return RestoreResult.Error("No valid library or configuration data found in Android backup.")
        }

        targetDir.mkdirs()
        if (!targetDir.exists() || !targetDir.canWrite()) {
            return RestoreResult.Error("Target directory '${targetDir.absolutePath}' is not writable.")
        }

        // 3. Persist Library Items safely with atomic write
        var totalLibraryItems = 0
        if (importedItems.isNotEmpty()) {
            val libraryFile = File(targetDir, "library.json")
            val finalItemsMap = LinkedHashMap<String, DesktopLibraryItem>()

            if (mergeWithExisting && libraryFile.exists()) {
                try {
                    val existingState = json.decodeFromString<DesktopLibraryState>(libraryFile.readText(Charsets.UTF_8))
                    for (item in existingState.items) {
                        finalItemsMap[item.id] = item
                    }
                } catch (_: Exception) {}
            }

            for (imported in importedItems) {
                val existing = finalItemsMap[imported.id]
                if (existing != null && mergeWithExisting) {
                    val mergedEpisodes = existing.watchedEpisodes + imported.watchedEpisodes
                    val mergedProgress = imported.progress ?: existing.progress
                    val mergedStatus = if (existing.status != DesktopWatchStatus.WATCHING) existing.status else imported.status
                    finalItemsMap[imported.id] = existing.copy(
                        watchedEpisodes = mergedEpisodes,
                        progress = mergedProgress,
                        status = mergedStatus,
                        posterUrl = existing.posterUrl ?: imported.posterUrl,
                        plot = existing.plot ?: imported.plot,
                        year = existing.year ?: imported.year,
                        updatedAt = maxOf(existing.updatedAt, imported.updatedAt)
                    )
                } else {
                    finalItemsMap[imported.id] = imported
                }
            }

            totalLibraryItems = finalItemsMap.size
            val newState = DesktopLibraryState(items = finalItemsMap.values.toList())
            val tempFile = File.createTempFile("library_", ".tmp", targetDir)
            tempFile.writeText(json.encodeToString(DesktopLibraryState.serializer(), newState), Charsets.UTF_8)
            if (!tempFile.renameTo(libraryFile)) {
                libraryFile.delete()
                tempFile.renameTo(libraryFile)
            }
        }

        // 4. Safely merge compatible preferences into settings.json without overwriting desktop paths
        if (compatibleSettings.isNotEmpty()) {
            val settingsFile = File(targetDir, "settings.json")
            val currentSettings = mutableMapOf<String, JsonElement>()
            if (settingsFile.exists()) {
                try {
                    val parsed = json.parseToJsonElement(settingsFile.readText(Charsets.UTF_8)).jsonObject
                    currentSettings.putAll(parsed)
                } catch (_: Exception) {}
            }
            // Put compatible settings into settings map
            currentSettings.putAll(compatibleSettings)
            val updatedJson = buildJsonObject {
                for ((k, v) in currentSettings) {
                    put(k, v)
                }
            }
            val tempSettings = File.createTempFile("settings_", ".tmp", targetDir)
            tempSettings.writeText(json.encodeToString(JsonObject.serializer(), updatedJson), Charsets.UTF_8)
            if (!tempSettings.renameTo(settingsFile)) {
                settingsFile.delete()
                tempSettings.renameTo(settingsFile)
            }
        }

        val message = "✓ Imported ${importedItems.size} library items ($progressCount continue-watching records), $unsupportedSettingsCount Android-only settings skipped."
        return RestoreResult.AndroidImportSuccess(
            message = message,
            libraryItemsCount = importedItems.size,
            progressItemsCount = progressCount,
            unsupportedSettingsCount = unsupportedSettingsCount
        )
    }
}
