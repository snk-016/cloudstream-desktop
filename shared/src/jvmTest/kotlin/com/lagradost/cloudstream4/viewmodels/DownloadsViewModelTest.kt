// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.viewmodels

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.downloader.DesktopDownloadEngine
import com.lagradost.cloudstream4.downloader.DesktopDownloadFileService
import com.lagradost.cloudstream4.downloader.DesktopDownloadQueueItem
import com.lagradost.cloudstream4.downloader.DesktopDownloadQueueManager
import com.lagradost.cloudstream4.downloader.DesktopDownloadQueueState
import com.lagradost.cloudstream4.downloader.DownloadItemMetadata
import com.lagradost.cloudstream4.downloader.DownloadLinkMetadata
import com.lagradost.cloudstream4.downloader.DownloadQueueState
import com.lagradost.nicehttp.Requests
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DownloadsViewModelTest {

    private lateinit var tempDir: File
    private lateinit var downloadsDir: File
    private lateinit var profileDir: File
    private lateinit var queueFile: File
    private lateinit var fileService: DesktopDownloadFileService
    private lateinit var engine: DesktopDownloadEngine
    private lateinit var queueManager: DesktopDownloadQueueManager
    private lateinit var viewModel: DownloadsViewModel
    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("cs_test_vm_").toFile()
        downloadsDir = File(tempDir, "downloads").apply { mkdirs() }
        profileDir = File(tempDir, "profile").apply { mkdirs() }
        queueFile = File(profileDir, "downloads_queue.json")

        fileService = DesktopDownloadFileService(baseDir = downloadsDir)
        engine = DesktopDownloadEngine(fileService = fileService, requestClient = Requests())
        queueManager = DesktopDownloadQueueManager(
            fileService = fileService,
            engine = engine,
            persistenceFile = queueFile
        )
        viewModel = DownloadsViewModel(
            queueManager = queueManager,
            coroutineScope = testScope
        )
    }

    @After
    fun tearDown() {
        viewModel.close()
        queueManager.close()
        tempDir.deleteRecursively()
    }

    private fun createSampleMetadata(id: String, title: String, episode: Int? = null): DownloadItemMetadata {
        return DownloadItemMetadata(
            id = id,
            title = title,
            episodeName = episode?.let { "Episode $it" },
            season = if (episode != null) 1 else null,
            episode = episode,
            posterUrl = "https://example.com/poster.jpg",
            tvType = if (episode != null) TvType.TvSeries else TvType.Movie,
            apiName = "TestAPI",
            url = "https://example.com/show/$id"
        )
    }

    private fun createSampleLinks(url: String): List<DownloadLinkMetadata> {
        return listOf(
            DownloadLinkMetadata(
                source = "Server1",
                name = "1080p",
                url = url,
                referer = "https://example.com",
                quality = 1080
            )
        )
    }

    // --------------------------------------------------------------------------------------
    // 1. Initial State
    // --------------------------------------------------------------------------------------
    @Test
    fun testInitialStateEmpty() {
        val state = viewModel.state
        assertTrue(state.activeDownloads.isEmpty())
        assertTrue(state.completedDownloads.isEmpty())
        assertEquals(0, state.totalActiveCount)
        assertEquals(0, state.totalCompletedCount)
        assertEquals(0, state.totalCount)
        assertFalse(state.isLoading)
        assertNull(state.errorMessage)
    }

    // --------------------------------------------------------------------------------------
    // 2. Active vs Completed State Mapping
    // --------------------------------------------------------------------------------------
    @Test
    fun testStateMappingActiveAndCompleted() = runBlocking {
        // Enqueue active item
        val meta1 = createSampleMetadata("id-active", "Active Movie")
        queueManager.enqueue(meta1, createSampleLinks("https://example.com/movie1.mp4"))
        queueManager.pause("id-active")

        // Wait briefly for state propagation
        delay(50)

        var state = viewModel.uiState.value
        assertEquals(1, state.totalActiveCount)
        assertEquals(0, state.totalCompletedCount)
        assertEquals(1, state.totalCount)
        assertEquals("Active Movie", state.activeDownloads[0].title)
        assertEquals(DownloadQueueState.PAUSED, state.activeDownloads[0].state)
        assertTrue(state.activeDownloads[0].isPaused)
        assertFalse(state.activeDownloads[0].isCompleted)

        // Add completed item directly by creating destination file
        val destFile = File(downloadsDir, "Completed.mp4").apply { writeText("Sample video data") }
        val completedItem = DesktopDownloadQueueItem(
            id = "id-completed",
            metadata = createSampleMetadata("id-completed", "Completed Movie"),
            links = createSampleLinks("https://example.com/completed.mp4"),
            destinationFilePath = destFile.absolutePath,
            partFilePath = File(downloadsDir, "Completed.mp4.part").absolutePath,
            state = DownloadQueueState.COMPLETED,
            downloadedBytes = 1024L * 1024L * 500L,
            totalBytes = 1024L * 1024L * 500L
        )

        // Manually save and reload in manager
        val queueStateWithCompleted = DesktopDownloadQueueState(
            items = queueManager.queueState.value.items + completedItem
        )
        queueFile.writeText(kotlinx.serialization.json.Json.encodeToString(
            DesktopDownloadQueueState.serializer(),
            queueStateWithCompleted
        ))

        // Create new manager and VM loading persisted completed item
        val manager2 = DesktopDownloadQueueManager(
            fileService = fileService,
            engine = engine,
            persistenceFile = queueFile
        )
        val vm2 = DownloadsViewModel(queueManager = manager2, coroutineScope = testScope)

        try {
            delay(50)
            val vm2State = vm2.uiState.value
            assertEquals(1, vm2State.totalActiveCount)
            assertEquals(1, vm2State.totalCompletedCount)
            assertEquals(2, vm2State.totalCount)
            assertEquals("Completed Movie", vm2State.completedDownloads[0].title)
            assertTrue(vm2State.completedDownloads[0].isCompleted)
            assertEquals("500.0 MB / 500.0 MB", vm2State.completedDownloads[0].sizeText)
        } finally {
            vm2.close()
            manager2.close()
        }
    }

    // --------------------------------------------------------------------------------------
    // 3. Progress and Size Formatting (Known vs Unknown total size)
    // --------------------------------------------------------------------------------------
    @Test
    fun testProgressAndSpeedFormatting() {
        // Test byte formatting
        assertEquals("0 B", DownloadFormatUtils.formatBytes(0L))
        assertEquals("500 B", DownloadFormatUtils.formatBytes(500L))
        assertEquals("1.5 KB", DownloadFormatUtils.formatBytes(1536L))
        assertEquals("2.0 MB", DownloadFormatUtils.formatBytes(2L * 1024L * 1024L))
        assertEquals("1.50 GB", DownloadFormatUtils.formatBytes((1.5 * 1024.0 * 1024.0 * 1024.0).toLong()))

        // Test speed formatting
        assertEquals("0 B/s", DownloadFormatUtils.formatSpeed(0L))
        assertEquals("2.0 MB/s", DownloadFormatUtils.formatSpeed(2L * 1024L * 1024L))

        // Test episode formatting
        val epMeta = createSampleMetadata("ep-1", "Series Title", episode = 3)
        assertEquals("S1:E3 • Episode 3", DownloadFormatUtils.formatEpisodeInfo(epMeta))

        val movieMeta = createSampleMetadata("mov-1", "Movie Title")
        assertNull(DownloadFormatUtils.formatEpisodeInfo(movieMeta))
    }

    // --------------------------------------------------------------------------------------
    // 4. Pause, Resume, Cancel, Retry Actions
    // --------------------------------------------------------------------------------------
    @Test
    fun testLifecycleActions() = runBlocking {
        val meta = createSampleMetadata("id-actions", "Action Movie")
        queueManager.enqueue(meta, createSampleLinks("https://example.com/action.mp4"))

        // 1. Pause
        assertTrue(viewModel.pause("id-actions"))
        delay(50)
        assertEquals(DownloadQueueState.PAUSED, viewModel.state.activeDownloads[0].state)

        // 2. Resume
        assertTrue(viewModel.resume("id-actions"))
        delay(50)
        assertTrue(
            viewModel.state.activeDownloads[0].state == DownloadQueueState.PENDING ||
            viewModel.state.activeDownloads[0].state == DownloadQueueState.DOWNLOADING
        )

        // 3. Cancel
        assertTrue(viewModel.cancel("id-actions"))
        delay(50)
        assertEquals(DownloadQueueState.CANCELLED, viewModel.state.activeDownloads[0].state)

        // 4. Retry
        assertTrue(viewModel.retry("id-actions"))
        delay(50)
        val retryState = viewModel.state.activeDownloads[0].state
        assertTrue(
            retryState == DownloadQueueState.PENDING ||
            retryState == DownloadQueueState.DOWNLOADING ||
            retryState == DownloadQueueState.FAILED,
            "Retried item should transition from CANCELLED to PENDING/DOWNLOADING/FAILED, but got $retryState"
        )
    }

    // --------------------------------------------------------------------------------------
    // 5. Remove from History MUST NOT Delete Media
    // --------------------------------------------------------------------------------------
    @Test
    fun testRemoveFromHistoryDoesNotDeleteMedia() = runBlocking {
        val destFile = File(downloadsDir, "PreservedMovie.mp4").apply {
            writeText("Essential movie data that must NOT be deleted")
        }
        assertTrue(destFile.exists())

        val completedItem = DesktopDownloadQueueItem(
            id = "id-preserve",
            metadata = createSampleMetadata("id-preserve", "Preserved Movie"),
            links = createSampleLinks("https://example.com/preserve.mp4"),
            destinationFilePath = destFile.absolutePath,
            partFilePath = File(downloadsDir, "PreservedMovie.mp4.part").absolutePath,
            state = DownloadQueueState.COMPLETED,
            downloadedBytes = destFile.length(),
            totalBytes = destFile.length()
        )

        val queueState = DesktopDownloadQueueState(items = listOf(completedItem))
        queueFile.writeText(kotlinx.serialization.json.Json.encodeToString(
            DesktopDownloadQueueState.serializer(),
            queueState
        ))

        val manager2 = DesktopDownloadQueueManager(
            fileService = fileService,
            engine = engine,
            persistenceFile = queueFile
        )
        val vm2 = DownloadsViewModel(queueManager = manager2, coroutineScope = testScope)

        try {
            delay(50)
            assertEquals(1, vm2.state.totalCompletedCount)

            // Remove from history
            val removed = vm2.removeFromHistory("id-preserve")
            assertTrue(removed)
            delay(50)

            // Queue should now be empty
            assertEquals(0, vm2.state.totalCount)

            // CRITICAL VERIFICATION: Media file MUST still exist!
            assertTrue(destFile.exists(), "Removing from download history MUST NOT delete the media file on disk!")
            assertEquals("Essential movie data that must NOT be deleted", destFile.readText())
        } finally {
            vm2.close()
            manager2.close()
        }
    }

    // --------------------------------------------------------------------------------------
    // 6. Clear Completed History MUST NOT Delete Media
    // --------------------------------------------------------------------------------------
    @Test
    fun testClearCompletedDoesNotDeleteMedia() = runBlocking {
        val file1 = File(downloadsDir, "MovieA.mp4").apply { writeText("Movie A Content") }
        val file2 = File(downloadsDir, "MovieB.mp4").apply { writeText("Movie B Content") }

        val item1 = DesktopDownloadQueueItem(
            id = "id-a",
            metadata = createSampleMetadata("id-a", "Movie A"),
            links = createSampleLinks("https://example.com/a.mp4"),
            destinationFilePath = file1.absolutePath,
            partFilePath = File(downloadsDir, "MovieA.mp4.part").absolutePath,
            state = DownloadQueueState.COMPLETED
        )
        val item2 = DesktopDownloadQueueItem(
            id = "id-b",
            metadata = createSampleMetadata("id-b", "Movie B"),
            links = createSampleLinks("https://example.com/b.mp4"),
            destinationFilePath = file2.absolutePath,
            partFilePath = File(downloadsDir, "MovieB.mp4.part").absolutePath,
            state = DownloadQueueState.COMPLETED
        )

        val queueState = DesktopDownloadQueueState(items = listOf(item1, item2))
        queueFile.writeText(kotlinx.serialization.json.Json.encodeToString(
            DesktopDownloadQueueState.serializer(),
            queueState
        ))

        val manager2 = DesktopDownloadQueueManager(
            fileService = fileService,
            engine = engine,
            persistenceFile = queueFile
        )
        val vm2 = DownloadsViewModel(queueManager = manager2, coroutineScope = testScope)

        try {
            delay(50)
            assertEquals(2, vm2.state.totalCompletedCount)

            // Clear completed
            vm2.clearCompletedHistory()
            delay(50)

            assertEquals(0, vm2.state.totalCompletedCount)

            // Files MUST still exist
            assertTrue(file1.exists(), "Clear completed MUST NOT delete file1")
            assertTrue(file2.exists(), "Clear completed MUST NOT delete file2")
        } finally {
            vm2.close()
            manager2.close()
        }
    }

    // --------------------------------------------------------------------------------------
    // 7. Disposal & Coroutine Cleanup
    // --------------------------------------------------------------------------------------
    @Test
    fun testDisposalAndCoroutineCancellation() {
        viewModel.dispose()
        // Calling actions after disposal should not throw crashes
        val result = viewModel.pause("non-existent")
        assertFalse(result)
    }
}
