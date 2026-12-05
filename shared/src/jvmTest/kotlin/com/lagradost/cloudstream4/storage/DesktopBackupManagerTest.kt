// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.storage

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.library.DesktopLibraryItem
import com.lagradost.cloudstream4.library.DesktopLibraryState
import com.lagradost.cloudstream4.library.DesktopPlaybackProgress
import com.lagradost.cloudstream4.library.DesktopWatchStatus
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DesktopBackupManagerTest {

    private lateinit var tempDir: File
    private lateinit var sourceDir: File
    private lateinit var targetDir: File
    private lateinit var downloadsDir: File

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("cs_backup_test_").toFile()
        sourceDir = File(tempDir, "source").apply { mkdirs() }
        targetDir = File(tempDir, "target").apply { mkdirs() }
        downloadsDir = File(tempDir, "downloads").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun testDesktopBackupExportAndRestore() {
        // 1. Prepare source files
        File(sourceDir, "settings.json").writeText("{\"app_theme_key\":\"AmoledLight\"}")
        File(sourceDir, "library.json").writeText("{\"items\":[{\"id\":\"prov:url1\",\"title\":\"Movie 1\",\"url\":\"url1\",\"apiName\":\"prov\",\"tvType\":\"Movie\"}]}")
        File(sourceDir, "repositories.json").writeText("{\"repositories\":[]}")
        File(sourceDir, "player_config.json").writeText("{\"playerType\":\"EXTERNAL_MPV\"}")

        // 2. Export backup
        val backupResult = DesktopBackupManager.createBackup(sourceDir, downloadsDir)
        assertTrue(backupResult is BackupResult.Success)
        val backupFile = (backupResult as BackupResult.Success).file
        assertTrue(backupFile.exists())

        // 3. Restore to target directory
        val restoreResult = DesktopBackupManager.restoreBackup(backupFile, targetDir)
        assertTrue(restoreResult is RestoreResult.Success)

        // 4. Verify restored contents
        val restoredSettings = File(targetDir, "settings.json").readText()
        assertTrue(restoredSettings.contains("AmoledLight"))

        val restoredLibrary = File(targetDir, "library.json").readText()
        assertTrue(restoredLibrary.contains("Movie 1"))

        val restoredRepos = File(targetDir, "repositories.json").readText()
        assertTrue(restoredRepos.contains("repositories"))

        val restoredPlayer = File(targetDir, "player_config.json").readText()
        assertTrue(restoredPlayer.contains("EXTERNAL_MPV"))
    }

    @Test
    fun testAndroidBackupJsonImport() {
        // Prepare Android Backup payload JSON
        val androidBackupJson = """
        {
          "datastore": {
            "_String": {
              "0/result_watch_state_data/101": "{\"name\":\"Sousou no Frieren\",\"url\":\"https://example.com/frieren\",\"apiName\":\"AnimeProvider\",\"type\":\"Anime\",\"posterUrl\":\"https://example.com/poster.jpg\",\"year\":2023,\"plot\":\"Elf journey\"}",
              "0/video_pos_dur/101": "{\"position\":1200000,\"duration\":1440000}",
              "0/video_watch_state/101/s1e1": "1"
            },
            "_Int": {
              "0/result_watch_state/101": 1
            }
          },
          "settings": {
            "_String": {
              "app_theme_key": "AmoledLight",
              "download_path_key": "content://com.android.providers.downloads/tree"
            },
            "_Bool": {
              "autoplay_next_key": true,
              "biometric_key": false
            }
          }
        }
        """.trimIndent()

        val backupFile = File(downloadsDir, "CS3_Backup_2024_01_01.txt")
        backupFile.writeText(androidBackupJson)

        val result = DesktopBackupManager.restoreBackup(backupFile, targetDir)
        assertTrue("Expected AndroidImportSuccess, got: $result", result is RestoreResult.AndroidImportSuccess)

        val importSuccess = result as RestoreResult.AndroidImportSuccess
        assertEquals(1, importSuccess.libraryItemsCount)
        assertEquals(1, importSuccess.progressItemsCount)
        assertTrue(importSuccess.unsupportedSettingsCount >= 2) // download_path_key, biometric_key

        // Verify library.json was correctly populated
        val libraryFile = File(targetDir, "library.json")
        assertTrue(libraryFile.exists())
        val libraryState = json.decodeFromString<DesktopLibraryState>(libraryFile.readText())
        assertEquals(1, libraryState.items.size)

        val item = libraryState.items.first()
        assertEquals("Sousou no Frieren", item.title)
        assertEquals("https://example.com/frieren", item.url)
        assertEquals("AnimeProvider", item.apiName)
        assertEquals(TvType.Anime, item.tvType)
        assertEquals(DesktopWatchStatus.COMPLETED, item.status)
        assertNotNull(item.progress)
        assertEquals(1200000L, item.progress?.positionMillis)
        assertEquals(1440000L, item.progress?.durationMillis)
        assertTrue(item.watchedEpisodes.containsKey("s1e1"))
    }

    @Test
    fun testAndroidBackupZipImport() {
        val androidBackupJson = """
        {
          "datastore": {
            "_String": {
              "0/result_watch_state_data/202": "{\"name\":\"Breaking Bad\",\"url\":\"https://example.com/bb\",\"apiName\":\"SeriesProvider\",\"type\":\"TvSeries\",\"year\":2008}",
              "0/video_pos_dur/202": "{\"position\":50000,\"duration\":3000000}"
            },
            "_Int": {
              "0/result_watch_state/202": 0
            }
          },
          "settings": {
            "_String": {
              "primary_color_key": "Red"
            }
          }
        }
        """.trimIndent()

        // Create ZIP archive
        val zipFile = File(downloadsDir, "CS3_Backup_2024_05_10.zip")
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            val entry = ZipEntry("CS3_Backup_2024_05_10.txt")
            zos.putNextEntry(entry)
            zos.write(androidBackupJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        assertTrue(DesktopBackupManager.isZipArchive(zipFile))

        val result = DesktopBackupManager.restoreBackup(zipFile, targetDir)
        assertTrue("Expected AndroidImportSuccess, got: $result", result is RestoreResult.AndroidImportSuccess)

        val importSuccess = result as RestoreResult.AndroidImportSuccess
        assertEquals(1, importSuccess.libraryItemsCount)
        assertEquals(1, importSuccess.progressItemsCount)

        val libraryState = json.decodeFromString<DesktopLibraryState>(File(targetDir, "library.json").readText())
        val item = libraryState.items.first()
        assertEquals("Breaking Bad", item.title)
        assertEquals(DesktopWatchStatus.WATCHING, item.status)
        assertEquals(TvType.TvSeries, item.tvType)
    }

    @Test
    fun testZipPathTraversalRejection() {
        val zipFile = File(downloadsDir, "malicious_traversal.zip")
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            val evilEntry = ZipEntry("../../windows/system32/evil.txt")
            zos.putNextEntry(evilEntry)
            zos.write("payload".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val result = DesktopBackupManager.restoreBackup(zipFile, targetDir)
        assertTrue("Expected Error on traversal attempt, got: $result", result is RestoreResult.Error)
        val errorMessage = (result as RestoreResult.Error).message
        assertTrue(
            "Expected path traversal error message, got: $errorMessage",
            errorMessage.contains("path traversal", ignoreCase = true) ||
            errorMessage.contains("Security violation", ignoreCase = true)
        )
    }

    @Test
    fun testZipExecutableFilesIgnored() {
        val validPayload = """
        {
          "datastore": {
            "_String": {
              "0/result_watch_state_data/303": "{\"name\":\"Steins Gate\",\"url\":\"https://example.com/sg\",\"apiName\":\"AnimeHub\",\"type\":\"Anime\"}"
            }
          }
        }
        """.trimIndent()

        val zipFile = File(downloadsDir, "mixed_content.zip")
        ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
            // Add dangerous executable entries
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write("fake dex binary".toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            zos.putNextEntry(ZipEntry("libpayload.so"))
            zos.write("fake native library".toByteArray(Charsets.UTF_8))
            zos.closeEntry()

            // Add legitimate backup file
            zos.putNextEntry(ZipEntry("backup.json"))
            zos.write(validPayload.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val result = DesktopBackupManager.restoreBackup(zipFile, targetDir)
        assertTrue("Expected AndroidImportSuccess, got: $result", result is RestoreResult.AndroidImportSuccess)

        val libraryState = json.decodeFromString<DesktopLibraryState>(File(targetDir, "library.json").readText())
        assertEquals("Steins Gate", libraryState.items.first().title)
    }

    @Test
    fun testCorruptZipHandling() {
        val corruptZip = File(downloadsDir, "corrupted.zip")
        corruptZip.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00, 0x12, 0x34, 0x56, 0x78))

        val result = DesktopBackupManager.restoreBackup(corruptZip, targetDir)
        assertTrue(result is RestoreResult.Error)
    }

    @Test
    fun testMalformedJsonHandling() {
        val malformedFile = File(downloadsDir, "bad.json")
        malformedFile.writeText("{ this is definitely not valid json }")

        val result = DesktopBackupManager.restoreBackup(malformedFile, targetDir)
        assertTrue(result is RestoreResult.Error)
        val err = (result as RestoreResult.Error).message
        assertTrue(err.contains("Malformed JSON", ignoreCase = true))
    }

    @Test
    fun testNonDestructiveLibraryMerge() {
        // Pre-existing item in target library
        val existingItem = DesktopLibraryItem(
            id = "preexisting:url",
            title = "Existing Title",
            url = "url",
            apiName = "preexisting",
            status = DesktopWatchStatus.DROPPED
        )
        val initialState = DesktopLibraryState(items = listOf(existingItem))
        File(targetDir, "library.json").writeText(json.encodeToString(DesktopLibraryState.serializer(), initialState))

        // Incoming Android backup with new item
        val incomingBackup = """
        {
          "datastore": {
            "_String": {
              "0/result_watch_state_data/505": "{\"name\":\"New Incoming\",\"url\":\"https://example.com/new\",\"apiName\":\"NewProvider\",\"type\":\"Movie\"}"
            }
          }
        }
        """.trimIndent()

        val backupFile = File(downloadsDir, "incoming.json")
        backupFile.writeText(incomingBackup)

        val result = DesktopBackupManager.restoreBackup(backupFile, targetDir, mergeWithExisting = true)
        assertTrue(result is RestoreResult.AndroidImportSuccess)

        val finalLibrary = json.decodeFromString<DesktopLibraryState>(File(targetDir, "library.json").readText())
        assertEquals(2, finalLibrary.items.size)
        assertTrue(finalLibrary.items.any { it.title == "Existing Title" })
        assertTrue(finalLibrary.items.any { it.title == "New Incoming" })
    }

    @Test
    fun testUnsupportedAndroidSettingsCountReporting() {
        val backupWithAndroidSettings = """
        {
          "datastore": {
            "_String": {
              "0/result_watch_state_data/606": "{\"name\":\"Title\",\"url\":\"https://u\",\"apiName\":\"A\"}"
            }
          },
          "settings": {
            "_String": {
              "app_theme_key": "AmoledLight",
              "download_path_key": "content://custom/path",
              "backup_path_key": "/storage/emulated/0/CloudStream"
            },
            "_Bool": {
              "autoplay_next_key": true,
              "biometric_key": true,
              "battery_optimisation_key": false,
              "auto_rotate_video_key": true
            },
            "_Int": {
              "apk_installer_key": 2,
              "app_layout_key": 0
            }
          }
        }
        """.trimIndent()

        val backupFile = File(downloadsDir, "prefs.json")
        backupFile.writeText(backupWithAndroidSettings)

        val result = DesktopBackupManager.restoreBackup(backupFile, targetDir)
        assertTrue(result is RestoreResult.AndroidImportSuccess)

        val importSuccess = result as RestoreResult.AndroidImportSuccess
        // Unsupported: download_path_key, backup_path_key, biometric_key, battery_optimisation_key, auto_rotate_video_key, apk_installer_key, app_layout_key = 7
        assertTrue("Expected >= 7 unsupported settings, got: ${importSuccess.unsupportedSettingsCount}", importSuccess.unsupportedSettingsCount >= 7)
        assertTrue(importSuccess.message.contains("${importSuccess.unsupportedSettingsCount} Android-only settings skipped"))
    }
}
