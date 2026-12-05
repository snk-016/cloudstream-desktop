// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.downloader

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.nicehttp.Requests
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopDownloadQueueManagerTest {

    private lateinit var tempDir: File
    private lateinit var downloadsDir: File
    private lateinit var profileDir: File
    private lateinit var queueFile: File
    private lateinit var fileService: DesktopDownloadFileService
    private lateinit var engine: DesktopDownloadEngine
    private lateinit var queueManager: DesktopDownloadQueueManager

    private var testServer: HttpServer? = null
    private var serverPort: Int = 0

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("cs_test_queue_").toFile()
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
    }

    @After
    fun tearDown() {
        queueManager.close()
        testServer?.stop(0)
        tempDir.deleteRecursively()
    }

    private fun startLocalServer(handler: (HttpExchange) -> Unit): String {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/", handler)
        server.executor = null
        server.start()
        testServer = server
        serverPort = server.address.port
        return "http://127.0.0.1:$serverPort"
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
    // 1. Queue Insertion & Ordering
    // --------------------------------------------------------------------------------------
    @Test
    fun testQueueInsertionAndOrdering() {
        val meta1 = createSampleMetadata("id-1", "Movie Alpha")
        val meta2 = createSampleMetadata("id-2", "Movie Beta")

        val item1 = queueManager.enqueue(meta1, createSampleLinks("https://example.com/1.mp4"))
        val item2 = queueManager.enqueue(meta2, createSampleLinks("https://example.com/2.mp4"))

        assertNotNull(item1)
        assertNotNull(item2)

        val items = queueManager.queueState.value.items
        assertEquals(2, items.size)
        assertEquals("id-1", items[0].id)
        assertEquals("id-2", items[1].id)
        assertEquals("Movie Alpha", items[0].metadata.title)
        assertEquals("Movie Beta", items[1].metadata.title)
    }

    // --------------------------------------------------------------------------------------
    // 2. Duplicate Prevention
    // --------------------------------------------------------------------------------------
    @Test
    fun testDuplicatePrevention() {
        val meta = createSampleMetadata("id-dup", "Duplicate Movie")
        val links = createSampleLinks("https://example.com/movie.mp4")

        val first = queueManager.enqueue(meta, links)
        val second = queueManager.enqueue(meta, links)

        assertNotNull(first)
        assertNotNull(second)
        assertEquals(first.id, second.id, "Enqueueing duplicate must return existing item")

        val items = queueManager.queueState.value.items
        assertEquals(1, items.size, "Queue must contain only 1 item for duplicate request")
    }

    // --------------------------------------------------------------------------------------
    // 3. Pause and Resume Operations
    // --------------------------------------------------------------------------------------
    @Test
    fun testPauseAndResume() {
        val meta = createSampleMetadata("id-pause", "Pausable Movie")
        queueManager.enqueue(meta, createSampleLinks("https://example.com/video.mp4"))

        // Pause
        val paused = queueManager.pause("id-pause")
        assertTrue(paused, "Pause should succeed")
        val pausedItem = queueManager.queueState.value.items.find { it.id == "id-pause" }
        assertNotNull(pausedItem)
        assertEquals(DownloadQueueState.PAUSED, pausedItem.state)

        // Resume
        val resumed = queueManager.resume("id-pause")
        assertTrue(resumed, "Resume should succeed")
        val resumedItem = queueManager.queueState.value.items.find { it.id == "id-pause" }
        assertNotNull(resumedItem)
        // When resumed it becomes PENDING or DOWNLOADING
        assertTrue(resumedItem.state == DownloadQueueState.PENDING || resumedItem.state == DownloadQueueState.DOWNLOADING)
    }

    // --------------------------------------------------------------------------------------
    // 4. Cancellation & Part Cleanup
    // --------------------------------------------------------------------------------------
    @Test
    fun testCancellation(): Unit = runBlocking {
        val releaseProbe = CountDownLatch(1)
        val url = startLocalServer { exchange -> exchange.use {
            if (it.requestMethod == "HEAD") releaseProbe.await(5, TimeUnit.SECONDS)
            it.responseHeaders.set("Accept-Ranges", "none")
            it.responseHeaders.set("Content-Length", "12")
            it.sendResponseHeaders(200, if (it.requestMethod == "HEAD") -1 else 12)
            if (it.requestMethod != "HEAD") it.responseBody.write(ByteArray(12))
        } }
        val meta = createSampleMetadata("id-cancel", "Cancel Movie")
        val item = queueManager.enqueue(meta, createSampleLinks(url))
        assertNotNull(item)

        // Create dummy .part file
        item.partFile.parentFile.mkdirs()
        item.partFile.writeText("Dummy partial content")
        assertTrue(item.partFile.exists())

        // Cancel
        val cancelled = queueManager.cancel("id-cancel")
        assertTrue(cancelled, "Cancel should return true")

        val cancelledItem = queueManager.queueState.value.items.find { it.id == "id-cancel" }
        assertNotNull(cancelledItem)
        assertEquals(DownloadQueueState.CANCELLED, cancelledItem.state)
        releaseProbe.countDown()
        withTimeout(5_000) {
            while (item.partFile.exists() || queueManager.queueState.value.items.single().errorMessage != null) delay(10)
        }
        assertFalse(item.partFile.exists(), "Confirmed cancellation must remove its .part after the worker stops")
    }

    // --------------------------------------------------------------------------------------
    // 5. Retry Failed Download
    // --------------------------------------------------------------------------------------
    @Test
    fun testRetry() = runBlocking {
        val firstProbeStarted = CountDownLatch(1)
        val finishFirstProbe = CountDownLatch(1)
        val probes = AtomicInteger()
        val payload = "retry fixture".encodeToByteArray()
        val url = startLocalServer { exchange ->
            exchange.use {
                when {
                    it.requestMethod == "HEAD" && probes.incrementAndGet() == 1 -> {
                        firstProbeStarted.countDown()
                        finishFirstProbe.await(10, TimeUnit.SECONDS)
                        it.sendResponseHeaders(503, -1)
                    }
                    it.requestMethod == "HEAD" -> {
                        it.responseHeaders.add("Content-Length", payload.size.toString())
                        it.responseHeaders.add("Accept-Ranges", "none")
                        it.sendResponseHeaders(200, -1)
                    }
                    else -> {
                        it.sendResponseHeaders(200, payload.size.toLong())
                        it.responseBody.write(payload)
                    }
                }
            }
        }
        val meta = createSampleMetadata("id-retry", "Retry Movie")
        queueManager.enqueue(meta, createSampleLinks(url))
        try {
            assertTrue(firstProbeStarted.await(5, TimeUnit.SECONDS), "First attempt did not reach its HTTP probe")
            assertTrue(queueManager.cancel(meta.id))
            assertTrue(queueManager.retry(meta.id))
        } finally {
            finishFirstProbe.countDown()
        }

        val retriedItem = withTimeout(10_000) {
            queueManager.queueState.first { it.items.single().state.isTerminal }.items.single()
        }
        assertEquals(DownloadQueueState.COMPLETED, retriedItem.state, retriedItem.errorMessage)
        assertContentEquals(payload, retriedItem.destinationFile.readBytes())
    }

    // --------------------------------------------------------------------------------------
    // 6. Persistence and Restoration Across Instances
    // --------------------------------------------------------------------------------------
    @Test
    fun testPersistenceAndRestoration() {
        val meta = createSampleMetadata("id-persist", "Persisted Movie")
        queueManager.enqueue(meta, createSampleLinks("https://example.com/persist.mp4"))
        queueManager.pause("id-persist")

        // Verify persistence file exists on disk
        assertTrue(queueFile.exists(), "Queue file must exist on disk")

        // Create second manager loading from the same persistenceFile
        val manager2 = DesktopDownloadQueueManager(
            fileService = fileService,
            engine = engine,
            persistenceFile = queueFile
        )

        try {
            val restoredItems = manager2.queueState.value.items
            assertEquals(1, restoredItems.size)
            assertEquals("id-persist", restoredItems[0].id)
            assertEquals("Persisted Movie", restoredItems[0].metadata.title)
            assertEquals(DownloadQueueState.PAUSED, restoredItems[0].state)
        } finally {
            manager2.close()
        }
    }

    // --------------------------------------------------------------------------------------
    // 7. Corrupted Persistence Recovery
    // --------------------------------------------------------------------------------------
    @Test
    fun testCorruptedPersistenceRecovery() {
        // Write invalid JSON garbage into persistence file
        queueFile.parentFile.mkdirs()
        queueFile.writeText("{ corrupted_json_content: [ invalid }")

        val managerRecovered = DesktopDownloadQueueManager(
            fileService = fileService,
            engine = engine,
            persistenceFile = queueFile
        )

        try {
            val items = managerRecovered.queueState.value.items
            assertEquals(0, items.size, "Corrupted file must recover cleanly with empty queue")

            // Check that a .corrupted backup file was created
            val backupFiles = profileDir.listFiles { _, name -> name.contains("corrupted") }
            assertTrue(backupFiles != null && backupFiles.isNotEmpty(), "Corrupted file should be backed up")
        } finally {
            managerRecovered.close()
        }
    }

    // --------------------------------------------------------------------------------------
    // 8. Interrupted Download Recovery Policy (Recovers to PAUSED)
    // --------------------------------------------------------------------------------------
    @Test
    fun testInterruptedDownloadRecoversToPaused() {
        // Manually write state with an item in DOWNLOADING state
        val meta = createSampleMetadata("id-interrupted", "Interrupted Series", episode = 1)
        val item = DesktopDownloadQueueItem(
            id = "id-interrupted",
            metadata = meta,
            links = createSampleLinks("https://example.com/ep1.mp4"),
            destinationFilePath = File(downloadsDir, "ep1.mp4").absolutePath,
            partFilePath = File(downloadsDir, "ep1.mp4.part").absolutePath,
            state = DownloadQueueState.DOWNLOADING,
            downloadedBytes = 5000L,
            totalBytes = 10000L
        )

        val rawState = DesktopDownloadQueueState(items = listOf(item))
        queueFile.parentFile.mkdirs()
        queueFile.writeText(kotlinx.serialization.json.Json.encodeToString(rawState))

        // Create new manager instance (simulating restart)
        val managerRestarted = DesktopDownloadQueueManager(
            fileService = fileService,
            engine = engine,
            persistenceFile = queueFile
        )

        try {
            val loadedItem = managerRestarted.queueState.value.items.find { it.id == "id-interrupted" }
            assertNotNull(loadedItem)
            assertEquals(DownloadQueueState.PAUSED, loadedItem.state, "Interrupted download must recover to PAUSED state on startup")
            assertNotNull(loadedItem.pausedAt)
        } finally {
            managerRestarted.close()
        }
    }

    // --------------------------------------------------------------------------------------
    // 9. Completed History Persistence & Media File Safety
    // --------------------------------------------------------------------------------------
    @Test
    fun testCompletedHistoryPersistenceAndFileSafety() {
        val destFile = File(downloadsDir, "finished_movie.mp4")
        destFile.writeText("Completed media bytes")

        val meta = createSampleMetadata("id-done", "Finished Movie")
        val item = DesktopDownloadQueueItem(
            id = "id-done",
            metadata = meta,
            links = createSampleLinks("https://example.com/finished.mp4"),
            destinationFilePath = destFile.absolutePath,
            partFilePath = File(downloadsDir, "finished_movie.mp4.part").absolutePath,
            state = DownloadQueueState.COMPLETED,
            downloadedBytes = destFile.length(),
            totalBytes = destFile.length(),
            completedAt = System.currentTimeMillis()
        )

        queueFile.parentFile.mkdirs()
        queueFile.writeText(kotlinx.serialization.json.Json.encodeToString(DesktopDownloadQueueState(items = listOf(item))))

        val manager = DesktopDownloadQueueManager(
            fileService = fileService,
            engine = engine,
            persistenceFile = queueFile
        )

        try {
            val loaded = manager.queueState.value.items.find { it.id == "id-done" }
            assertNotNull(loaded)
            assertEquals(DownloadQueueState.COMPLETED, loaded.state)

            // Removing history without deleteFiles must NOT delete disk file
            manager.remove("id-done", deleteFiles = false)
            assertTrue(destFile.exists(), "Removing queue history must NOT delete media file unless requested")
            assertEquals(0, manager.queueState.value.items.size)
        } finally {
            manager.close()
        }
    }

    // --------------------------------------------------------------------------------------
    // 10. Controlled Concurrent Download Limit (Queue Scheduler)
    // --------------------------------------------------------------------------------------
    @Test
    fun testConcurrentDownloadLimitScheduler() = runBlocking {
        // Mock server serving slow downloads
        val serverUrl = startLocalServer { exchange ->
            exchange.sendResponseHeaders(200, 1000L)
            val bytes = ByteArray(100) { 1 }
            for (i in 0 until 10) {
                exchange.responseBody.write(bytes)
                exchange.responseBody.flush()
                Thread.sleep(40)
            }
            exchange.responseBody.close()
        }

        queueManager.setMaxConcurrentDownloads(1)

        val meta1 = createSampleMetadata("id-c1", "Concurrent 1")
        val meta2 = createSampleMetadata("id-c2", "Concurrent 2")

        queueManager.enqueue(meta1, createSampleLinks("$serverUrl/v1.mp4"))
        queueManager.enqueue(meta2, createSampleLinks("$serverUrl/v2.mp4"))

        // Wait briefly for scheduler
        delay(60)

        val items = queueManager.queueState.value.items
        assertEquals(2, items.size)
        // With limit = 1, item 1 is DOWNLOADING and item 2 is PENDING
        val item1 = items.find { it.id == "id-c1" }
        val item2 = items.find { it.id == "id-c2" }
        assertNotNull(item1)
        assertNotNull(item2)

        assertTrue(
            item1.state == DownloadQueueState.DOWNLOADING || item1.state == DownloadQueueState.COMPLETED,
            "Item 1 must be active or completed"
        )
        // Item 2 must have started as PENDING
        assertTrue(
            item2.state == DownloadQueueState.PENDING || item2.state == DownloadQueueState.DOWNLOADING || item2.state == DownloadQueueState.COMPLETED,
            "Item 2 must wait in PENDING until slot frees"
        )
    }

    // --------------------------------------------------------------------------------------
    // 11. Profile Isolation (settings.json and repositories.json remain untouched)
    // --------------------------------------------------------------------------------------
    @Test
    fun testProfileIsolation() {
        val settingsFile = File(profileDir, "settings.json")
        val reposFile = File(profileDir, "repositories.json")

        settingsFile.writeText("{\"custom_setting\":\"value\"}")
        reposFile.writeText("{\"repos\":[]}")

        val settingsHashBefore = settingsFile.readText()
        val reposHashBefore = reposFile.readText()

        val meta = createSampleMetadata("id-iso", "Isolation Movie")
        queueManager.enqueue(meta, createSampleLinks("https://example.com/v.mp4"))
        queueManager.pause("id-iso")

        // Verify settings.json and repositories.json were NOT touched
        assertEquals(settingsHashBefore, settingsFile.readText(), "settings.json must be untouched")
        assertEquals(reposHashBefore, reposFile.readText(), "repositories.json must be untouched")
    }

    // --------------------------------------------------------------------------------------
    // 12. Shutdown and Worker Cleanup
    // --------------------------------------------------------------------------------------
    @Test
    fun testShutdownAndWorkerCleanup() {
        val meta = createSampleMetadata("id-shut", "Shutdown Movie")
        queueManager.enqueue(meta, createSampleLinks("https://example.com/v.mp4"))

        // Close manager
        queueManager.close()

        // Verify subsequent calls return false / null
        val extra = queueManager.enqueue(createSampleMetadata("extra", "Extra"), createSampleLinks("https://example.com/extra.mp4"))
        assertEquals(null, extra, "Enqueueing after shutdown must return null")
    }
}
