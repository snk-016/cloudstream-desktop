// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.settings

import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream4.storage.DesktopBackupManager
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import com.lagradost.cloudstream4.storage.BackupResult
import com.lagradost.cloudstream4.storage.RestoreResult
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopSettingsPersistenceTest {

    private lateinit var tempDir: File
    private lateinit var settingsFile: File
    private lateinit var appSettings: AppSettings
    private lateinit var prefStore: JsonPreferenceStore

    @BeforeTest
    fun setUp() {
        tempDir = File(System.getProperty("java.io.tmpdir"), "cs_settings_test_${System.currentTimeMillis()}").apply { mkdirs() }
        settingsFile = File(tempDir, "settings.json")
        prefStore = JsonPreferenceStore(settingsFile)
        appSettings = AppSettings(prefStore)
    }

    @AfterTest
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun testPlayerSettingsPersistence() {
        // Defaults
        assertTrue(appSettings.player.autoPlayEnabled.get())
        assertTrue(appSettings.player.episodeSync.get())
        assertFalse(appSettings.player.startPaused.get())
        assertEquals("en", appSettings.player.subtitleLanguage.get())

        // Mutate
        appSettings.player.autoPlayEnabled.set(false)
        appSettings.player.episodeSync.set(false)
        appSettings.player.startPaused.set(true)
        appSettings.player.subtitleLanguage.set("ar")

        // Reload fresh from disk
        val reloadedStore = JsonPreferenceStore(settingsFile)
        val reloadedSettings = AppSettings(reloadedStore)

        assertFalse(reloadedSettings.player.autoPlayEnabled.get())
        assertFalse(reloadedSettings.player.episodeSync.get())
        assertTrue(reloadedSettings.player.startPaused.get())
        assertEquals("ar", reloadedSettings.player.subtitleLanguage.get())
    }

    @Test
    fun testGeneralAndNetworkSettingsPersistence() {
        // Defaults
        assertEquals(3, appSettings.general.parallelDownloads.get())
        assertEquals(3, appSettings.general.concurrentConnections.get())
        assertEquals(0, appSettings.general.dns.get())
        assertFalse(appSettings.general.jsdelivrProxy.get())

        // Mutate
        appSettings.general.parallelDownloads.set(5)
        appSettings.general.concurrentConnections.set(8)
        appSettings.general.dns.set(2) // Cloudflare 1.1.1.1
        appSettings.general.jsdelivrProxy.set(true)

        // Reload fresh from disk
        val reloadedStore = JsonPreferenceStore(settingsFile)
        val reloadedSettings = AppSettings(reloadedStore)

        assertEquals(5, reloadedSettings.general.parallelDownloads.get())
        assertEquals(8, reloadedSettings.general.concurrentConnections.get())
        assertEquals(2, reloadedSettings.general.dns.get())
        assertTrue(reloadedSettings.general.jsdelivrProxy.get())
    }

    @Test
    fun testUiAppearanceSettingsPersistence() {
        // Mutate
        appSettings.ui.primaryColor.set("Cyan")
        appSettings.ui.castEnabled.set(false)
        appSettings.ui.trailersEnabled.set(false)
        appSettings.ui.kitsuPostersEnabled.set(false)
        appSettings.ui.posterShowHd.set(false)

        // Reload fresh from disk
        val reloadedStore = JsonPreferenceStore(settingsFile)
        val reloadedSettings = AppSettings(reloadedStore)

        assertEquals("Cyan", reloadedSettings.ui.primaryColor.get())
        assertFalse(reloadedSettings.ui.castEnabled.get())
        assertFalse(reloadedSettings.ui.trailersEnabled.get())
        assertFalse(reloadedSettings.ui.kitsuPostersEnabled.get())
        assertFalse(reloadedSettings.ui.posterShowHd.get())
    }

    @Test
    fun testProviderLanguageAndSubDubPersistence() {
        appSettings.provider.extensionLanguages.set(setOf("en", "ar"))
        appSettings.provider.displayDubSub.set(setOf("Subbed"))

        val reloadedStore = JsonPreferenceStore(settingsFile)
        val reloadedSettings = AppSettings(reloadedStore)

        assertEquals(setOf("en", "ar"), reloadedSettings.provider.extensionLanguages.get())
        assertEquals(setOf("Subbed"), reloadedSettings.provider.displayDubSub.get())
    }

    @Test
    fun testDesktopBackupAndRestoreRoundTrip() {
        val configDir = File(tempDir, "config").apply { mkdirs() }
        val backupDir = File(tempDir, "backups").apply { mkdirs() }

        // Create sample config files
        File(configDir, "settings.json").writeText("""{"primary_color_key":"Purple","dns_key":4}""", Charsets.UTF_8)
        File(configDir, "library.json").writeText("""{"bookmarks":["item1","item2"]}""", Charsets.UTF_8)
        File(configDir, "repositories.json").writeText("""["https://example.com/repo.json"]""", Charsets.UTF_8)

        // Create backup
        val backupRes = DesktopBackupManager.createBackup(
            sourceDir = configDir,
            destinationDir = backupDir
        )
        assertTrue(backupRes is BackupResult.Success)
        val backupFile = (backupRes as BackupResult.Success).file
        assertTrue(backupFile.exists())
        assertTrue(backupFile.length() > 0)

        // Delete original config
        configDir.deleteRecursively()
        configDir.mkdirs()

        // Restore backup
        val restoreRes = DesktopBackupManager.restoreBackup(
            backupFile = backupFile,
            targetDir = configDir
        )
        assertTrue(restoreRes is RestoreResult.Success)

        // Verify restored content
        val restoredSettings = File(configDir, "settings.json").readText(Charsets.UTF_8)
        assertTrue(restoredSettings.contains("Purple"))
        assertTrue(restoredSettings.contains("4"))

        val restoredLibrary = File(configDir, "library.json").readText(Charsets.UTF_8)
        assertTrue(restoredLibrary.contains("item1"))

        val restoredRepos = File(configDir, "repositories.json").readText(Charsets.UTF_8)
        assertTrue(restoredRepos.contains("https://example.com/repo.json"))
    }

    @Test
    fun testDesktopBackupPartialFilesOnlySettings() {
        val configDir = File(tempDir, "config_partial").apply { mkdirs() }
        val backupDir = File(tempDir, "backups_partial").apply { mkdirs() }

        // Only settings.json exists (simulating fresh profile)
        File(configDir, "settings.json").writeText("""{"primary_color_key":"Cyan"}""", Charsets.UTF_8)

        val backupRes = DesktopBackupManager.createBackup(
            sourceDir = configDir,
            destinationDir = backupDir
        )
        assertTrue(backupRes is BackupResult.Success)
        val backupFile = (backupRes as BackupResult.Success).file
        val backupContent = backupFile.readText(Charsets.UTF_8)

        assertTrue(backupContent.contains("\"settings\""))
        assertFalse(backupContent.contains("\"library\""))
        assertFalse(backupContent.contains("\"repositories\""))

        // Restore into new directory
        val targetDir = File(tempDir, "restored_partial").apply { mkdirs() }
        val restoreRes = DesktopBackupManager.restoreBackup(backupFile, targetDir)
        assertTrue(restoreRes is RestoreResult.Success)
        assertTrue(File(targetDir, "settings.json").exists())
        assertFalse(File(targetDir, "library.json").exists())
    }

    @Test
    fun testDesktopRestoreRejectsCorruptedJson() {
        val corruptedFile = File(tempDir, "corrupted_backup.json").apply {
            writeText("{ not valid json at all ::: [[{", Charsets.UTF_8)
        }
        val targetDir = File(tempDir, "target_corrupt").apply { mkdirs() }

        val res = DesktopBackupManager.restoreBackup(corruptedFile, targetDir)
        assertTrue(res is RestoreResult.Error)
        val error = res as RestoreResult.Error
        assertTrue(error.message.contains("Failed to restore backup"))
    }

    @Test
    fun testDesktopRestoreRejectsMissingFile() {
        val missingFile = File(tempDir, "does_not_exist_backup.json")
        val targetDir = File(tempDir, "target_missing").apply { mkdirs() }

        val res = DesktopBackupManager.restoreBackup(missingFile, targetDir)
        assertTrue(res is RestoreResult.Error)
        val error = res as RestoreResult.Error
        assertTrue(error.message.contains("does not exist"))
    }

    @Test
    fun testDesktopRestoreRejectsEmptySectionsBackup() {
        val emptySectionsFile = File(tempDir, "empty_sections_backup.json").apply {
            writeText("""{"version": 1, "timestamp": 123456789}""", Charsets.UTF_8)
        }
        val targetDir = File(tempDir, "target_empty").apply { mkdirs() }

        val res = DesktopBackupManager.restoreBackup(emptySectionsFile, targetDir)
        assertTrue(res is RestoreResult.Error)
        val error = res as RestoreResult.Error
        assertTrue(error.message.contains("No valid configuration sections found"))
    }

    @Test
    fun testDesktopRestoreRejectsCorruptSettingsSection() {
        val corruptSectionFile = File(tempDir, "corrupt_section_backup.json").apply {
            writeText("""{"version": 1, "settings": "{ not valid json syntax ::: ["}""", Charsets.UTF_8)
        }
        val targetDir = File(tempDir, "target_corrupt_section").apply { mkdirs() }

        val res = DesktopBackupManager.restoreBackup(corruptSectionFile, targetDir)
        assertTrue(res is RestoreResult.Error)
        val error = res as RestoreResult.Error
        assertTrue(error.message.contains("Corrupt settings section"))
        // Target directory must not have had any settings.json written
        assertFalse(File(targetDir, "settings.json").exists())
    }

    @Test
    fun testDesktopRestoreRejectsCorruptLibrarySection() {
        val corruptLibFile = File(tempDir, "corrupt_lib_backup.json").apply {
            writeText("""{"version": 1, "library": "not a json string at all"}""", Charsets.UTF_8)
        }
        val targetDir = File(tempDir, "target_corrupt_lib").apply { mkdirs() }

        val res = DesktopBackupManager.restoreBackup(corruptLibFile, targetDir)
        assertTrue(res is RestoreResult.Error)
        val error = res as RestoreResult.Error
        assertTrue(error.message.contains("Corrupt library section"))
        assertFalse(File(targetDir, "library.json").exists())
    }
}
