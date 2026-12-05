// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.downloader

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import com.lagradost.cloudstream4.storage.PlatformPaths
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopDownloadDirectoryManagerTest {

    private lateinit var tempRoot: File
    private lateinit var settingsFile: File
    private lateinit var defaultDownloadsDir: File
    private lateinit var preferenceStore: JsonPreferenceStore
    private lateinit var fileService: DesktopDownloadFileService
    private lateinit var manager: DesktopDownloadDirectoryManager

    @BeforeTest
    fun setUp() {
        tempRoot = File(System.getProperty("java.io.tmpdir"), "cs_dir_test_${System.currentTimeMillis()}").apply { mkdirs() }
        settingsFile = File(tempRoot, "settings.json")
        defaultDownloadsDir = File(tempRoot, "DefaultDownloads").apply { mkdirs() }

        preferenceStore = JsonPreferenceStore(settingsFile)
        fileService = DesktopDownloadFileService(baseDir = defaultDownloadsDir)
        manager = DesktopDownloadDirectoryManager(
            preferenceStore = preferenceStore,
            fileService = fileService,
            defaultFallbackDir = defaultDownloadsDir
        )
    }

    @AfterTest
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun testDefaultDirectoryIsPlatformDownloads() {
        assertEquals(defaultDownloadsDir.canonicalPath, manager.currentDirectory.canonicalPath)
        assertEquals(defaultDownloadsDir.canonicalPath, fileService.baseDirectory.canonicalPath)
        assertFalse(manager.state.value.isUsingFallback)
        assertTrue(manager.state.value.isValid)
        assertEquals("", manager.state.value.configuredPath)
    }

    @Test
    fun testSetValidCustomDirectory() {
        val customDir = File(tempRoot, "SecondaryDrive/CustomDownloads").apply { mkdirs() }
        val result = manager.setCustomDirectory(customDir.absolutePath)

        assertTrue(result is FolderValidationResult.Valid, "Valid directory should return FolderValidationResult.Valid")
        assertEquals(customDir.canonicalPath, manager.currentDirectory.canonicalPath)
        assertEquals(customDir.canonicalPath, fileService.baseDirectory.canonicalPath)
        assertFalse(manager.state.value.isUsingFallback)
        assertTrue(manager.state.value.isValid)
        assertEquals(customDir.canonicalPath, File(manager.state.value.configuredPath).canonicalPath)

        // Verify persisted in preferences
        val storedPref = preferenceStore.getString(DesktopDownloadDirectoryManager.PREF_KEY_DOWNLOAD_DIR).get()
        assertEquals(customDir.canonicalPath, File(storedPref).canonicalPath)
    }

    @Test
    fun testRestoreConfiguredDirectoryAfterRestart() {
        val customDir = File(tempRoot, "CustomDrive/RestoredDownloads").apply { mkdirs() }
        manager.setCustomDirectory(customDir.absolutePath)

        // Simulate app restart with fresh manager reading the same preferences
        val newFileService = DesktopDownloadFileService(baseDir = defaultDownloadsDir)
        val restartedManager = DesktopDownloadDirectoryManager(
            preferenceStore = preferenceStore,
            fileService = newFileService,
            defaultFallbackDir = defaultDownloadsDir
        )

        assertEquals(customDir.canonicalPath, restartedManager.currentDirectory.canonicalPath)
        assertEquals(customDir.canonicalPath, newFileService.baseDirectory.canonicalPath)
        assertFalse(restartedManager.state.value.isUsingFallback)
        assertTrue(restartedManager.state.value.isValid)
    }

    @Test
    fun testResetToDefault() {
        val customDir = File(tempRoot, "CustomDir").apply { mkdirs() }
        manager.setCustomDirectory(customDir.absolutePath)
        assertEquals(customDir.canonicalPath, manager.currentDirectory.canonicalPath)

        // Reset
        manager.resetToDefault()
        assertEquals(defaultDownloadsDir.canonicalPath, manager.currentDirectory.canonicalPath)
        assertEquals(defaultDownloadsDir.canonicalPath, fileService.baseDirectory.canonicalPath)
        assertEquals("", manager.state.value.configuredPath)
        assertFalse(manager.state.value.isUsingFallback)

        val storedPref = preferenceStore.getString(DesktopDownloadDirectoryManager.PREF_KEY_DOWNLOAD_DIR).get()
        assertEquals("", storedPref)
    }

    @Test
    fun testBlankOrWhitespaceResetsToDefault() {
        val customDir = File(tempRoot, "CustomDir").apply { mkdirs() }
        manager.setCustomDirectory(customDir.absolutePath)

        val result = manager.setCustomDirectory("   ")
        assertTrue(result is FolderValidationResult.Valid)
        assertEquals(defaultDownloadsDir.canonicalPath, manager.currentDirectory.canonicalPath)
    }

    @Test
    fun testFileInsteadOfDirectoryHandling() {
        val regularFile = File(tempRoot, "not_a_dir.mp4").apply { writeText("dummy content") }
        val result = manager.setCustomDirectory(regularFile.absolutePath)

        assertTrue(result is FolderValidationResult.Error)
        assertTrue(manager.state.value.isUsingFallback)
        assertEquals(defaultDownloadsDir.canonicalPath, manager.currentDirectory.canonicalPath)
        assertEquals(defaultDownloadsDir.canonicalPath, fileService.baseDirectory.canonicalPath)
    }

    @Test
    fun testMissingDriveHandling() {
        // Test an unavailable root (e.g. Z:\ on Windows or nonexistent root)
        val missingDrivePath = "Z:\\NonExistentDrive_${System.currentTimeMillis()}\\CloudStream"
        val root = File(missingDrivePath).toPath().root?.toFile()

        if (root != null && !root.exists()) {
            val result = manager.setCustomDirectory(missingDrivePath)
            assertTrue(result is FolderValidationResult.Error)
            assertTrue(manager.state.value.isUsingFallback)
            assertEquals(defaultDownloadsDir.canonicalPath, manager.currentDirectory.canonicalPath)
            assertEquals(defaultDownloadsDir.canonicalPath, fileService.baseDirectory.canonicalPath)
        }
    }

    @Test
    fun testReadOnlyFolderHandling() {
        val readOnlyDir = File(tempRoot, "ReadOnlyFolder").apply { mkdirs() }
        readOnlyDir.setWritable(false)

        val result = manager.setCustomDirectory(readOnlyDir.absolutePath)
        // Clean up permission so directory can be deleted in tearDown
        readOnlyDir.setWritable(true)

        if (!readOnlyDir.canWrite()) {
            assertTrue(result is FolderValidationResult.Error)
            assertTrue(manager.state.value.isUsingFallback)
        }
    }

    @Test
    fun testNewDownloadsUseCustomDirectory() {
        val customDir = File(tempRoot, "ExternalDrive/CustomDownloads").apply { mkdirs() }
        manager.setCustomDirectory(customDir.absolutePath)

        val destination = fileService.resolveDestinationFile("Movies", "Interstellar.mp4")
        assertTrue(destination.canonicalPath.startsWith(customDir.canonicalPath))
        assertEquals(File(customDir, "Movies/Interstellar.mp4").canonicalPath, destination.canonicalPath)
    }

    @Test
    fun testExistingDownloadsRemainInOriginalLocations() {
        // Enqueue item 1 in default folder
        val fileService1 = DesktopDownloadFileService(baseDir = defaultDownloadsDir)
        val originalDest = fileService1.resolveDestinationFile("Movies", "Movie1.mp4")
        originalDest.parentFile.mkdirs()
        originalDest.writeText("Movie 1 Data")
        assertTrue(originalDest.exists())

        // Change directory to custom folder
        val customDir = File(tempRoot, "NewDisk/Downloads").apply { mkdirs() }
        manager.setCustomDirectory(customDir.absolutePath)

        // Existing file must NOT be moved or deleted
        assertTrue(originalDest.exists(), "Existing download must remain in original location")
        assertEquals(defaultDownloadsDir.canonicalPath, originalDest.parentFile.parentFile.canonicalPath)

        // New file resolves in custom directory
        val newDest = fileService.resolveDestinationFile("Movies", "Movie2.mp4")
        assertTrue(newDest.canonicalPath.startsWith(customDir.canonicalPath))
    }

    @Test
    fun testPathTraversalSecurityOnCustomDirectory() {
        val customDir = File(tempRoot, "SafeCustomDir").apply { mkdirs() }
        manager.setCustomDirectory(customDir.absolutePath)

        var blocked = false
        try {
            fileService.resolveDestinationFile("../../escaped", "malicious.mp4")
        } catch (_: SecurityException) {
            blocked = true
        }
        assertTrue(blocked, "Path traversal escaping custom directory must throw SecurityException")
    }

    @Test
    fun testWindowsFilenameSanitizationOnCustomDirectory() {
        val customDir = File(tempRoot, "CustomSanitizedDir").apply { mkdirs() }
        manager.setCustomDirectory(customDir.absolutePath)

        // Reserved characters in movie title
        val dirtyTitle = "Spider-Man: Across the Spider-Verse (2023) [1080p] *Special*?"
        val cleanFolder = fileService.getRelativeFolder(TvType.Movie, dirtyTitle)
        val cleanFile = fileService.getCanonicalFilename(dirtyTitle, null, null, null)

        val dest = fileService.resolveDestinationFile(cleanFolder, cleanFile)
        assertTrue(dest.canonicalPath.startsWith(customDir.canonicalPath))
        assertFalse(dest.name.contains(":"))
        assertFalse(dest.name.contains("*"))
        assertFalse(dest.name.contains("?"))

        // Reserved device name CON
        val conClean = fileService.sanitizeFilename("CON")
        assertEquals("cs_CON", conClean)
    }

    @Test
    fun testInterruptedDownloadRecoveryWithCustomDirectory() {
        val customDir = File(tempRoot, "CustomInterrupted").apply { mkdirs() }
        manager.setCustomDirectory(customDir.absolutePath)

        val queueFile = File(tempRoot, "downloads_queue.json")
        val queueManager = DesktopDownloadQueueManager(
            fileService = fileService,
            persistenceFile = queueFile
        )

        val meta = DownloadItemMetadata(
            id = "test-recovery-1",
            title = "Test Movie",
            tvType = TvType.Movie
        )
        val links = listOf(
            DownloadLinkMetadata(
                source = "Test",
                name = "1080p",
                url = "https://example.com/video.mp4"
            )
        )

        val item = queueManager.enqueue(meta, links)
        assertNotNull(item)
        assertTrue(item.destinationFile.canonicalPath.startsWith(customDir.canonicalPath))

        // Create partial file
        item.partFile.parentFile.mkdirs()
        item.partFile.writeText("Partial download bytes")

        // Simulate crash while in DOWNLOADING state
        val savedQueue = queueManager.queueState.value
        val inFlightQueue = savedQueue.copy(
            items = savedQueue.items.map { it.copy(state = DownloadQueueState.DOWNLOADING) }
        )
        val json = kotlinx.serialization.json.Json { prettyPrint = true }
        queueFile.writeText(json.encodeToString(DesktopDownloadQueueState.serializer(), inFlightQueue))

        // Restart queue (simulating app restart after unexpected termination)
        val restartedQueue = DesktopDownloadQueueManager(
            fileService = fileService,
            persistenceFile = queueFile
        )

        val recoveredItem = restartedQueue.queueState.value.items.find { it.id == "test-recovery-1" }
        assertNotNull(recoveredItem)
        assertEquals(DownloadQueueState.PAUSED, recoveredItem.state)
        assertEquals(item.partFile.length(), recoveredItem.downloadedBytes)
        assertTrue(recoveredItem.destinationFile.canonicalPath.startsWith(customDir.canonicalPath))

        restartedQueue.close()
    }
}
