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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DownloadsOrganizationTest {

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
        tempDir = Files.createTempDirectory("cs_test_org_").toFile()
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

    private fun createEpisodeMetadata(
        id: String,
        seriesTitle: String,
        season: Int? = 1,
        episode: Int? = 1,
        episodeName: String? = "Episode $episode",
        tvType: TvType = TvType.TvSeries
    ): DownloadItemMetadata {
        return DownloadItemMetadata(
            id = id,
            title = seriesTitle,
            episodeName = episodeName,
            season = season,
            episode = episode,
            posterUrl = "https://example.com/poster.jpg",
            tvType = tvType,
            apiName = "TestAPI",
            url = "https://example.com/show/$id"
        )
    }

    private fun createMovieMetadata(
        id: String,
        title: String
    ): DownloadItemMetadata {
        return DownloadItemMetadata(
            id = id,
            title = title,
            episodeName = null,
            season = null,
            episode = null,
            posterUrl = "https://example.com/movie_poster.jpg",
            tvType = TvType.Movie,
            apiName = "TestAPI",
            url = "https://example.com/movie/$id"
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

    @Test
    fun tvEpisodes_withSameSeriesTitle_groupedIntoSingleSeriesGroup() = runBlocking {
        queueManager.enqueue(createEpisodeMetadata("ep1", "Breaking Bad", season = 1, episode = 1), createSampleLinks("http://localhost/ep1.mp4"))
        queueManager.enqueue(createEpisodeMetadata("ep2", "Breaking Bad", season = 1, episode = 2), createSampleLinks("http://localhost/ep2.mp4"))
        delay(200)

        val activeEntries = viewModel.uiState.value.activeEntries
        assertEquals(1, activeEntries.size, "Should group episodes of the same show into a single entry")

        val group = activeEntries.first() as DownloadEntryUiState.SeriesGroup
        assertEquals("Breaking Bad", group.seriesTitle)
        assertEquals(2, group.totalEpisodes)
        assertTrue(group.isExpanded, "Series groups should be expanded by default")
        assertEquals(1, group.seasons.size)
        assertEquals(1, group.seasons[0].seasonNumber)
        assertEquals(2, group.seasons[0].episodes.size)
    }

    @Test
    fun movies_withNullSeasonEpisode_remainStandalone() = runBlocking {
        queueManager.enqueue(createMovieMetadata("m1", "Inception"), createSampleLinks("http://localhost/inception.mp4"))
        delay(200)

        val activeEntries = viewModel.uiState.value.activeEntries
        assertEquals(1, activeEntries.size)

        val standalone = activeEntries.first() as DownloadEntryUiState.Standalone
        assertEquals("Inception", standalone.item.title)
        assertEquals(TvType.Movie, standalone.item.tvType)
    }

    @Test
    fun mixedEntries_moviesAndSeries_correctlySegmented() = runBlocking {
        queueManager.enqueue(createMovieMetadata("m1", "Inception"), createSampleLinks("http://localhost/m1.mp4"))
        queueManager.enqueue(createEpisodeMetadata("ep1", "Stranger Things", season = 1, episode = 1), createSampleLinks("http://localhost/st1.mp4"))
        queueManager.enqueue(createEpisodeMetadata("ep2", "Stranger Things", season = 1, episode = 2), createSampleLinks("http://localhost/st2.mp4"))
        queueManager.enqueue(createMovieMetadata("m2", "Interstellar"), createSampleLinks("http://localhost/m2.mp4"))
        delay(200)

        val activeEntries = viewModel.uiState.value.activeEntries
        assertEquals(3, activeEntries.size, "Should contain 2 Standalone movies and 1 SeriesGroup")

        val movieTitles = activeEntries.filterIsInstance<DownloadEntryUiState.Standalone>().map { it.item.title }
        assertTrue(movieTitles.contains("Inception"))
        assertTrue(movieTitles.contains("Interstellar"))

        val seriesGroup = activeEntries.filterIsInstance<DownloadEntryUiState.SeriesGroup>().firstOrNull()
        assertNotNull(seriesGroup)
        assertEquals("Stranger Things", seriesGroup.seriesTitle)
        assertEquals(2, seriesGroup.totalEpisodes)
    }

    @Test
    fun multiSeasonOrganization_episodesSortedBySeasonAndEpisode() = runBlocking {
        queueManager.enqueue(createEpisodeMetadata("ep2_3", "Game of Thrones", season = 2, episode = 3), createSampleLinks("http://localhost/e23.mp4"))
        queueManager.enqueue(createEpisodeMetadata("ep1_2", "Game of Thrones", season = 1, episode = 2), createSampleLinks("http://localhost/e12.mp4"))
        queueManager.enqueue(createEpisodeMetadata("ep1_1", "Game of Thrones", season = 1, episode = 1), createSampleLinks("http://localhost/e11.mp4"))
        queueManager.enqueue(createEpisodeMetadata("ep2_1", "Game of Thrones", season = 2, episode = 1), createSampleLinks("http://localhost/e21.mp4"))
        delay(200)

        val activeEntries = viewModel.uiState.value.activeEntries
        assertEquals(1, activeEntries.size)

        val group = activeEntries.first() as DownloadEntryUiState.SeriesGroup
        assertEquals(2, group.seasons.size, "Should have 2 season groups")

        val s1 = group.seasons.find { it.seasonNumber == 1 }
        assertNotNull(s1)
        assertEquals(2, s1.episodes.size)
        assertEquals(1, s1.episodes[0].episode)
        assertEquals(2, s1.episodes[1].episode)

        val s2 = group.seasons.find { it.seasonNumber == 2 }
        assertNotNull(s2)
        assertEquals(2, s2.episodes.size)
        assertEquals(1, s2.episodes[0].episode)
        assertEquals(3, s2.episodes[1].episode)
    }

    @Test
    fun missingMetadata_gracefullyHandled() = runBlocking {
        val missingMeta = DownloadItemMetadata(
            id = "null_meta_1",
            title = "Unknown Series",
            episodeName = null,
            season = null,
            episode = null,
            posterUrl = null,
            tvType = TvType.TvSeries,
            apiName = "TestAPI",
            url = "http://example.com/unknown"
        )
        queueManager.enqueue(missingMeta, createSampleLinks("http://localhost/unknown.mp4"))
        delay(200)

        val activeEntries = viewModel.uiState.value.activeEntries
        assertEquals(1, activeEntries.size)

        val group = activeEntries.first() as DownloadEntryUiState.SeriesGroup
        assertEquals("Unknown Series", group.seriesTitle)
        assertEquals(1, group.totalEpisodes)
        assertEquals(1, group.seasons.size)
        assertEquals(1, group.seasons[0].seasonNumber, "Fallback season should be 1")
    }

    @Test
    fun expandCollapse_toggleUpdatesIsExpandedFlag() = runBlocking {
        queueManager.enqueue(createEpisodeMetadata("ep1", "Better Call Saul", season = 1, episode = 1), createSampleLinks("http://localhost/bcs1.mp4"))
        delay(200)

        var group = viewModel.uiState.value.activeEntries.first() as DownloadEntryUiState.SeriesGroup
        assertTrue(group.isExpanded, "Initially expanded")

        // Collapse
        viewModel.toggleSeriesExpanded(group.id)
        delay(100)

        group = viewModel.uiState.value.activeEntries.first() as DownloadEntryUiState.SeriesGroup
        assertFalse(group.isExpanded, "Should be collapsed after toggle")
        assertFalse(viewModel.isSeriesExpanded(group.id))

        // Expand again
        viewModel.toggleSeriesExpanded(group.id)
        delay(100)

        group = viewModel.uiState.value.activeEntries.first() as DownloadEntryUiState.SeriesGroup
        assertTrue(group.isExpanded, "Should be expanded again after second toggle")
        assertTrue(viewModel.isSeriesExpanded(group.id))

        // Collapse directly
        viewModel.collapseSeries(group.id)
        delay(100)
        assertFalse(viewModel.isSeriesExpanded(group.id))

        // Expand all
        viewModel.expandAllSeries()
        delay(100)
        assertTrue(viewModel.isSeriesExpanded(group.id))
    }

    @Test
    fun aggregateMetrics_correctlyCalculated() = runBlocking {
        val destFile1 = File(downloadsDir, "Dark_S1E1.mp4")
        val destFile2 = File(downloadsDir, "Dark_S1E2.mp4")

        val item1 = DesktopDownloadQueueItem(
            id = "ep1",
            metadata = createEpisodeMetadata("ep1", "Dark", season = 1, episode = 1),
            links = createSampleLinks("https://example.com/dark1.mp4"),
            destinationFilePath = destFile1.absolutePath,
            partFilePath = File(downloadsDir, "Dark_S1E1.mp4.part").absolutePath,
            state = DownloadQueueState.PAUSED,
            downloadedBytes = 1000L,
            totalBytes = 2000L
        )
        val item2 = DesktopDownloadQueueItem(
            id = "ep2",
            metadata = createEpisodeMetadata("ep2", "Dark", season = 1, episode = 2),
            links = createSampleLinks("https://example.com/dark2.mp4"),
            destinationFilePath = destFile2.absolutePath,
            partFilePath = File(downloadsDir, "Dark_S1E2.mp4.part").absolutePath,
            state = DownloadQueueState.PAUSED,
            downloadedBytes = 500L,
            totalBytes = 2000L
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
            delay(100)
            val group = vm2.uiState.value.activeEntries.first() as DownloadEntryUiState.SeriesGroup
            assertEquals(2, group.totalEpisodes)
            assertEquals(2, group.pausedCount)
            assertEquals(0, group.completedCount)
            assertEquals(1500L, group.downloadedBytes)
            assertEquals(4000L, group.totalBytes)
            assertEquals(37.5f, group.aggregateProgressPercentage)
        } finally {
            vm2.close()
            manager2.close()
        }
    }

    @Test
    fun individualControls_forwardToQueueManager() = runBlocking {
        val destFile = File(downloadsDir, "Fargo_S1E1.mp4")
        val item = DesktopDownloadQueueItem(
            id = "ep1",
            metadata = createEpisodeMetadata("ep1", "Fargo", season = 1, episode = 1),
            links = createSampleLinks("https://example.com/fargo1.mp4"),
            destinationFilePath = destFile.absolutePath,
            partFilePath = File(downloadsDir, "Fargo_S1E1.mp4.part").absolutePath,
            state = DownloadQueueState.PAUSED,
            downloadedBytes = 500L,
            totalBytes = 1000L
        )

        val queueState = DesktopDownloadQueueState(items = listOf(item))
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
            delay(100)
            val group = vm2.uiState.value.activeEntries.first() as DownloadEntryUiState.SeriesGroup
            val epItem = group.episodes.first()
            assertEquals(DownloadQueueState.PAUSED, epItem.state)

            // Cancel
            vm2.cancel(epItem.id)
            delay(100)
            val cancelledItem = manager2.queueState.value.items.find { it.id == epItem.id }
            assertEquals(DownloadQueueState.CANCELLED, cancelledItem?.state)

            // Retry
            vm2.retry(epItem.id)
            delay(100)
            val retriedItem = manager2.queueState.value.items.find { it.id == epItem.id }
            assertTrue(retriedItem?.state == DownloadQueueState.PENDING || retriedItem?.state == DownloadQueueState.DOWNLOADING || retriedItem?.state == DownloadQueueState.FAILED)
        } finally {
            vm2.close()
            manager2.close()
        }
    }
}
