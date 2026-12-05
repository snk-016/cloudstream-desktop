// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.library

import com.lagradost.cloudstream3.TvType
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopLibraryManagerTest {

    private lateinit var tempDir: File
    private lateinit var persistenceFile: File
    private lateinit var libraryManager: DesktopLibraryManager

    @Before
    fun setUp() {
        tempDir = File.createTempFile("cs_lib_test_", "").apply {
            delete()
            mkdirs()
        }
        persistenceFile = File(tempDir, "library.json")
        libraryManager = DesktopLibraryManager(persistenceFile = persistenceFile)
    }

    @After
    fun tearDown() {
        libraryManager.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun testAddItemAndQueryStatus() = runBlocking {
        val item = DesktopLibraryItem(
            id = DesktopLibraryManager.generateId("Akwam", "https://akwam.to/movie/123"),
            title = "Inception",
            url = "https://akwam.to/movie/123",
            apiName = "Akwam",
            tvType = TvType.Movie,
            posterUrl = "https://akwam.to/posters/inception.jpg",
            year = 2010,
            status = DesktopWatchStatus.WATCHING
        )

        libraryManager.setStatus(item, DesktopWatchStatus.WATCHING)

        val retrievedStatus = libraryManager.getStatus("Akwam", "https://akwam.to/movie/123")
        assertEquals(DesktopWatchStatus.WATCHING, retrievedStatus)

        val retrievedItem = libraryManager.getItem("Akwam", "https://akwam.to/movie/123")
        assertNotNull(retrievedItem)
        assertEquals("Inception", retrievedItem.title)
        assertEquals(2010, retrievedItem.year)
        assertEquals(1, libraryManager.libraryState.value.items.size)
    }

    @Test
    fun testUpdateWatchStatus() = runBlocking {
        val item = DesktopLibraryItem(
            id = DesktopLibraryManager.generateId("Akwam", "https://akwam.to/series/456"),
            title = "Breaking Bad",
            url = "https://akwam.to/series/456",
            apiName = "Akwam",
            tvType = TvType.TvSeries,
            status = DesktopWatchStatus.PLAN_TO_WATCH
        )

        libraryManager.setStatus(item, DesktopWatchStatus.PLAN_TO_WATCH)
        assertEquals(DesktopWatchStatus.PLAN_TO_WATCH, libraryManager.getStatus("Akwam", "https://akwam.to/series/456"))

        // Update to Watching
        libraryManager.setStatus(item, DesktopWatchStatus.WATCHING)
        assertEquals(DesktopWatchStatus.WATCHING, libraryManager.getStatus("Akwam", "https://akwam.to/series/456"))
        assertEquals(1, libraryManager.libraryState.value.items.size)

        // Update to Completed
        libraryManager.setStatus(item, DesktopWatchStatus.COMPLETED)
        assertEquals(DesktopWatchStatus.COMPLETED, libraryManager.getStatus("Akwam", "https://akwam.to/series/456"))
        assertEquals(1, libraryManager.libraryState.value.items.size)
    }

    @Test
    fun testDuplicatePrevention() = runBlocking {
        val item1 = DesktopLibraryItem(
            id = DesktopLibraryManager.generateId("akwam", "https://akwam.to/movie/999"),
            title = "Interstellar",
            url = "https://akwam.to/movie/999",
            apiName = "Akwam",
            tvType = TvType.Movie,
            status = DesktopWatchStatus.WATCHING
        )

        val item2 = DesktopLibraryItem(
            id = DesktopLibraryManager.generateId("AKWAM ", "https://akwam.to/movie/999"),
            title = "Interstellar (Enhanced)",
            url = "https://akwam.to/movie/999",
            apiName = "akwam",
            tvType = TvType.Movie,
            status = DesktopWatchStatus.COMPLETED
        )

        libraryManager.setStatus(item1, DesktopWatchStatus.WATCHING)
        libraryManager.setStatus(item2, DesktopWatchStatus.COMPLETED)

        assertEquals(1, libraryManager.libraryState.value.items.size, "Duplicate entries must be prevented")
        val saved = libraryManager.libraryState.value.items.first()
        assertEquals("Interstellar (Enhanced)", saved.title)
        assertEquals(DesktopWatchStatus.COMPLETED, saved.status)
    }

    @Test
    fun testPersistenceReloadAcrossRestarts() = runBlocking {
        val item = DesktopLibraryItem(
            id = DesktopLibraryManager.generateId("Akwam", "https://akwam.to/movie/777"),
            title = "The Dark Knight",
            url = "https://akwam.to/movie/777",
            apiName = "Akwam",
            tvType = TvType.Movie,
            year = 2008,
            rating = 9.0,
            status = DesktopWatchStatus.COMPLETED
        )

        libraryManager.setStatus(item, DesktopWatchStatus.COMPLETED)
        assertTrue(persistenceFile.exists(), "library.json must be written to disk")

        // Simulate app restart by instantiating new manager pointing to the same file
        val restartedManager = DesktopLibraryManager(persistenceFile = persistenceFile)
        try {
            val restoredItem = restartedManager.getItem("Akwam", "https://akwam.to/movie/777")
            assertNotNull(restoredItem)
            assertEquals("The Dark Knight", restoredItem.title)
            assertEquals(2008, restoredItem.year)
            assertEquals(9.0, restoredItem.rating)
            assertEquals(DesktopWatchStatus.COMPLETED, restoredItem.status)
        } finally {
            restartedManager.close()
        }
    }

    @Test
    fun testRemoveItem() = runBlocking {
        val item = DesktopLibraryItem(
            id = DesktopLibraryManager.generateId("Akwam", "https://akwam.to/movie/111"),
            title = "Memento",
            url = "https://akwam.to/movie/111",
            apiName = "Akwam",
            status = DesktopWatchStatus.DROPPED
        )

        libraryManager.setStatus(item, DesktopWatchStatus.DROPPED)
        assertEquals(1, libraryManager.libraryState.value.items.size)

        libraryManager.remove("Akwam", "https://akwam.to/movie/111")
        assertEquals(0, libraryManager.libraryState.value.items.size)
        assertNull(libraryManager.getStatus("Akwam", "https://akwam.to/movie/111"))
    }

    @Test
    fun testCorruptedFileGracefulRecovery() {
        persistenceFile.writeText("{ corrupted_invalid_json: true, ... ]")
        val recoveryManager = DesktopLibraryManager(persistenceFile = persistenceFile)
        try {
            assertEquals(0, recoveryManager.libraryState.value.items.size)
        } finally {
            recoveryManager.close()
        }
    }

    @Test
    fun testMarkEpisodeWatchedAndQuery() = runBlocking {
        val seriesId = DesktopLibraryManager.generateId("Akwam", "https://akwam.to/series/100")
        val item = DesktopLibraryItem(
            id = seriesId,
            title = "Test Series",
            url = "https://akwam.to/series/100",
            apiName = "Akwam",
            tvType = TvType.TvSeries,
            status = DesktopWatchStatus.WATCHING
        )
        libraryManager.setStatus(item, DesktopWatchStatus.WATCHING)

        val epKey = DesktopLibraryManager.generateEpisodeKey(season = 1, episode = 1)
        assertEquals("s1e1", epKey)
        assertFalse(libraryManager.isEpisodeWatched(seriesId, epKey))

        // Mark watched
        libraryManager.setEpisodeWatched(seriesId, epKey, isWatched = true)
        assertTrue(libraryManager.isEpisodeWatched(seriesId, epKey))
        assertEquals(1, libraryManager.getItem(seriesId)?.watchedEpisodeCount())
        val timestamp = libraryManager.getItem(seriesId)?.watchedEpisodes?.get(epKey)
        assertNotNull(timestamp)
        assertTrue(timestamp > 0)
    }

    @Test
    fun testToggleEpisodeWatched() = runBlocking {
        val seriesId = DesktopLibraryManager.generateId("Asia2tv", "https://asia2tv.com/drama/200")
        val item = DesktopLibraryItem(
            id = seriesId,
            title = "K-Drama Series",
            url = "https://asia2tv.com/drama/200",
            apiName = "Asia2tv",
            tvType = TvType.AsianDrama,
            status = DesktopWatchStatus.WATCHING
        )
        libraryManager.setStatus(item, DesktopWatchStatus.WATCHING)

        val epKey = DesktopLibraryManager.generateEpisodeKey(season = 1, episode = 5)

        // Mark as watched
        libraryManager.setEpisodeWatched(seriesId, epKey, isWatched = true)
        assertTrue(libraryManager.isEpisodeWatched(seriesId, epKey))

        // Unmark
        libraryManager.setEpisodeWatched(seriesId, epKey, isWatched = false)
        assertFalse(libraryManager.isEpisodeWatched(seriesId, epKey))
        assertEquals(0, libraryManager.getItem(seriesId)?.watchedEpisodeCount())
    }

    @Test
    fun testPersistenceAndRestartRestoreWatchedEpisodes() = runBlocking {
        val seriesId = DesktopLibraryManager.generateId("Carateen", "https://carateen.tv/anime/300")
        val item = DesktopLibraryItem(
            id = seriesId,
            title = "Detective Conan",
            url = "https://carateen.tv/anime/300",
            apiName = "Carateen",
            tvType = TvType.Anime,
            status = DesktopWatchStatus.WATCHING
        )
        libraryManager.setStatus(item, DesktopWatchStatus.WATCHING)

        val ep1 = DesktopLibraryManager.generateEpisodeKey(season = 1, episode = 1)
        val ep2 = DesktopLibraryManager.generateEpisodeKey(season = 1, episode = 2)

        libraryManager.setEpisodeWatched(seriesId, ep1, isWatched = true)
        libraryManager.setEpisodeWatched(seriesId, ep2, isWatched = true)

        // Simulate application restart
        val restartedManager = DesktopLibraryManager(persistenceFile = persistenceFile)
        try {
            assertTrue(restartedManager.isEpisodeWatched(seriesId, ep1))
            assertTrue(restartedManager.isEpisodeWatched(seriesId, ep2))
            assertEquals(2, restartedManager.getItem(seriesId)?.watchedEpisodeCount())
        } finally {
            restartedManager.close()
        }
    }

    @Test
    fun testCrossSeriesEpisodeIsolation() = runBlocking {
        val seriesA = DesktopLibraryManager.generateId("Akwam", "https://akwam.to/series/A")
        val seriesB = DesktopLibraryManager.generateId("Topcinema", "https://topcinema.top/series/B")

        libraryManager.setStatus(
            DesktopLibraryItem(id = seriesA, title = "Series A", url = "https://akwam.to/series/A", apiName = "Akwam", tvType = TvType.TvSeries),
            DesktopWatchStatus.WATCHING
        )
        libraryManager.setStatus(
            DesktopLibraryItem(id = seriesB, title = "Series B", url = "https://topcinema.top/series/B", apiName = "Topcinema", tvType = TvType.TvSeries),
            DesktopWatchStatus.WATCHING
        )

        val epKey = DesktopLibraryManager.generateEpisodeKey(season = 1, episode = 1)

        // Mark only Series A episode 1 watched
        libraryManager.setEpisodeWatched(seriesA, epKey, isWatched = true)

        assertTrue(libraryManager.isEpisodeWatched(seriesA, epKey), "Series A episode 1 must be watched")
        assertFalse(libraryManager.isEpisodeWatched(seriesB, epKey), "Series B episode 1 must remain unwatched")
    }

    @Test
    fun testSeasonDifferentiation() = runBlocking {
        val seriesId = DesktopLibraryManager.generateId("Akwam", "https://akwam.to/series/seasons")
        libraryManager.setStatus(
            DesktopLibraryItem(id = seriesId, title = "Multi-Season Series", url = "https://akwam.to/series/seasons", apiName = "Akwam", tvType = TvType.TvSeries),
            DesktopWatchStatus.WATCHING
        )

        val s1e1 = DesktopLibraryManager.generateEpisodeKey(season = 1, episode = 1)
        val s2e1 = DesktopLibraryManager.generateEpisodeKey(season = 2, episode = 1)

        assertEquals("s1e1", s1e1)
        assertEquals("s2e1", s2e1)

        libraryManager.setEpisodeWatched(seriesId, s1e1, isWatched = true)

        assertTrue(libraryManager.isEpisodeWatched(seriesId, s1e1))
        assertFalse(libraryManager.isEpisodeWatched(seriesId, s2e1), "Season 2 Episode 1 must NOT be marked watched when Season 1 Episode 1 is marked")
    }

    @Test
    fun testBackwardCompatibilityWithoutWatchedEpisodesField() {
        // Raw JSON representing a legacy library.json export from prior to Phase 8.6.1
        val legacyJson = """
            {
              "items": [
                {
                  "id": "akwam:https://akwam.to/movie/legacy",
                  "title": "Legacy Movie",
                  "url": "https://akwam.to/movie/legacy",
                  "apiName": "Akwam",
                  "tvType": "Movie",
                  "status": "COMPLETED",
                  "addedAt": 1700000000000,
                  "updatedAt": 1700000000000
                }
              ]
            }
        """.trimIndent()
        persistenceFile.writeText(legacyJson)

        val legacyManager = DesktopLibraryManager(persistenceFile = persistenceFile)
        try {
            assertEquals(1, legacyManager.libraryState.value.items.size)
            val item = legacyManager.getItem("akwam:https://akwam.to/movie/legacy")
            assertNotNull(item)
            assertEquals("Legacy Movie", item.title)
            assertEquals(DesktopWatchStatus.COMPLETED, item.status)
            assertEquals(emptyMap(), item.watchedEpisodes, "Legacy entries without watchedEpisodes must deserialize to emptyMap without crashing")
        } finally {
            legacyManager.close()
        }
    }

    @Test
    fun testMalformedOrMissingEpisodeMetadataSafety() {
        // Safe key generation for edge cases
        assertEquals("s0e0", DesktopLibraryManager.generateEpisodeKey(null, null, null))
        assertEquals("s1e0", DesktopLibraryManager.generateEpisodeKey(1, null, null))
        assertEquals("s0e5", DesktopLibraryManager.generateEpisodeKey(null, 5, null))
        assertEquals("data:https://stream.org/video/99", DesktopLibraryManager.generateEpisodeKey(null, null, "  https://stream.org/video/99  "))
    }

    @Test
    fun testMovieLibraryEntriesPreserved() = runBlocking {
        val movie = DesktopLibraryItem(
            id = DesktopLibraryManager.generateId("Topcinema", "https://topcinema.top/movie/555"),
            title = "Oppenheimer",
            url = "https://topcinema.top/movie/555",
            apiName = "Topcinema",
            tvType = TvType.Movie,
            status = DesktopWatchStatus.COMPLETED
        )
        libraryManager.setStatus(movie, DesktopWatchStatus.COMPLETED)

        val seriesId = DesktopLibraryManager.generateId("Akwam", "https://akwam.to/series/888")
        val series = DesktopLibraryItem(
            id = seriesId,
            title = "Succession",
            url = "https://akwam.to/series/888",
            apiName = "Akwam",
            tvType = TvType.TvSeries,
            status = DesktopWatchStatus.WATCHING
        )
        libraryManager.setStatus(series, DesktopWatchStatus.WATCHING)

        val epKey = DesktopLibraryManager.generateEpisodeKey(season = 1, episode = 1)
        libraryManager.setEpisodeWatched(seriesId, epKey, isWatched = true)

        assertEquals(2, libraryManager.libraryState.value.items.size)
        val retrievedMovie = libraryManager.getItem("Topcinema", "https://topcinema.top/movie/555")
        assertNotNull(retrievedMovie)
        assertEquals("Oppenheimer", retrievedMovie.title)
        assertEquals(DesktopWatchStatus.COMPLETED, retrievedMovie.status)
        assertEquals(emptyMap(), retrievedMovie.watchedEpisodes)
    }

    @Test
    fun testRepeatedMarkingIdempotency() = runBlocking {
        val seriesId = DesktopLibraryManager.generateId("Akwam", "https://akwam.to/series/idempotent")
        libraryManager.setStatus(
            DesktopLibraryItem(id = seriesId, title = "Idempotent Series", url = "https://akwam.to/series/idempotent", apiName = "Akwam", tvType = TvType.TvSeries),
            DesktopWatchStatus.WATCHING
        )

        val epKey = DesktopLibraryManager.generateEpisodeKey(season = 1, episode = 1)

        // Repeated calls
        libraryManager.setEpisodeWatched(seriesId, epKey, isWatched = true)
        libraryManager.setEpisodeWatched(seriesId, epKey, isWatched = true)
        libraryManager.setEpisodeWatched(seriesId, epKey, isWatched = true)

        assertEquals(1, libraryManager.getItem(seriesId)?.watchedEpisodeCount(), "Repeated marking must not duplicate episode entries")
        assertTrue(libraryManager.isEpisodeWatched(seriesId, epKey))
    }

    // ==========================================
    // Phase 8.6.1 Batch 2 — Continue Watching Progress Tests
    // ==========================================

    @Test
    fun testProgressCalculationNormal() {
        val progress = DesktopPlaybackProgress(positionMillis = 1200000L, durationMillis = 2400000L)
        val ratio = progress.calculateProgressRatio()
        assertNotNull(ratio)
        assertEquals(0.5f, ratio, 0.001f)
        assertFalse(progress.isEffectivelyCompleted())
        assertEquals(0.5f, progress.toVisualProgressFraction() ?: 0.0f, 0.001f)
    }

    @Test
    fun testProgressCalculationZero() {
        val progress = DesktopPlaybackProgress(positionMillis = 0L, durationMillis = 2400000L)
        val ratio = progress.calculateProgressRatio()
        assertNotNull(ratio)
        assertEquals(0.0f, ratio, 0.001f)
        assertFalse(progress.isEffectivelyCompleted())
        assertEquals(0.0f, progress.toVisualProgressFraction() ?: -1f, 0.001f)

        // Item level Continue Watching progress hides 0.0f progress
        val item = DesktopLibraryItem(
            id = "akwam:zero",
            title = "Zero Title",
            url = "https://akwam.to/zero",
            apiName = "Akwam",
            status = DesktopWatchStatus.WATCHING,
            progress = progress
        )
        assertNull(item.getContinueWatchingProgress(), "Zero progress must return null to avoid rendering empty bar")
    }

    @Test
    fun testProgressCalculationUnknownOrZeroDurationDivisionByZero() {
        // Duration 0 -> division by zero prevention
        val zeroDuration = DesktopPlaybackProgress(positionMillis = 1000L, durationMillis = 0L)
        assertNull(zeroDuration.calculateProgressRatio())
        assertFalse(zeroDuration.isEffectivelyCompleted())
        assertNull(zeroDuration.toVisualProgressFraction())

        // Negative duration -> unknown
        val negativeDuration = DesktopPlaybackProgress(positionMillis = 1000L, durationMillis = -5000L)
        assertNull(negativeDuration.calculateProgressRatio())
        assertFalse(negativeDuration.isEffectivelyCompleted())
        assertNull(negativeDuration.toVisualProgressFraction())
    }

    @Test
    fun testProgressCalculationNegativePosition() {
        // Negative position -> invalid
        val negativePos = DesktopPlaybackProgress(positionMillis = -100L, durationMillis = 2400000L)
        assertNull(negativePos.calculateProgressRatio())
        assertFalse(negativePos.isEffectivelyCompleted())
        assertNull(negativePos.toVisualProgressFraction())
    }

    @Test
    fun testProgressCalculationEffectivelyCompleted() {
        // >= 95% is considered completed
        val nearEnd = DesktopPlaybackProgress(positionMillis = 2300000L, durationMillis = 2400000L) // 95.83%
        assertTrue(nearEnd.isEffectivelyCompleted())
        assertEquals(1.0f, nearEnd.toVisualProgressFraction() ?: 0f, 0.001f)

        val watchingItem = DesktopLibraryItem(
            id = "akwam:near_end",
            title = "Near End Title",
            url = "https://akwam.to/near_end",
            apiName = "Akwam",
            status = DesktopWatchStatus.WATCHING,
            progress = nearEnd
        )
        // Completed items must not show in-progress bars
        assertNull(watchingItem.getContinueWatchingProgress(), "Effectively completed progress must return null to avoid misleading unfinished progress")
    }

    @Test
    fun testCompletedLibraryStatusHidesProgress() {
        val midProgress = DesktopPlaybackProgress(positionMillis = 1200000L, durationMillis = 2400000L)
        val completedItem = DesktopLibraryItem(
            id = "akwam:completed",
            title = "Completed Title",
            url = "https://akwam.to/completed",
            apiName = "Akwam",
            status = DesktopWatchStatus.COMPLETED,
            progress = midProgress
        )
        assertNull(completedItem.getContinueWatchingProgress(), "Items marked COMPLETED must never show an in-progress bar")
    }

    @Test
    fun testProgressVisualBoostForTinySlivers() {
        // Between 1% and 5% -> boosted to 5% visual fraction (CloudStream fixVisual rule)
        val smallProgress = DesktopPlaybackProgress(positionMillis = 72000L, durationMillis = 2400000L) // 3%
        assertEquals(0.03f, smallProgress.calculateProgressRatio() ?: 0f, 0.001f)
        assertEquals(0.05f, smallProgress.toVisualProgressFraction() ?: 0f, 0.001f)

        // <= 1% -> returns 0.0f
        val sliver = DesktopPlaybackProgress(positionMillis = 10000L, durationMillis = 2400000L) // 0.41%
        assertEquals(0.0f, sliver.toVisualProgressFraction() ?: -1f, 0.001f)
    }

    @Test
    fun testUpdatePlaybackProgressAndPersistence() = runBlocking {
        val mediaId = DesktopLibraryManager.generateId("Akwam", "https://akwam.to/movie/progress_test")
        val item = DesktopLibraryItem(
            id = mediaId,
            title = "Progress Movie",
            url = "https://akwam.to/movie/progress_test",
            apiName = "Akwam",
            status = DesktopWatchStatus.WATCHING
        )
        libraryManager.setStatus(item, DesktopWatchStatus.WATCHING)

        // Update progress to 40%
        libraryManager.updatePlaybackProgress(
            mediaId = mediaId,
            positionMillis = 960000L,
            durationMillis = 2400000L
        )

        val updated = libraryManager.getItem(mediaId)
        assertNotNull(updated)
        assertNotNull(updated.progress)
        assertEquals(960000L, updated.progress?.positionMillis)
        assertEquals(2400000L, updated.progress?.durationMillis)
        assertEquals(0.4f, updated.getContinueWatchingProgress() ?: 0f, 0.001f)

        // Simulate app restart / reload from disk
        val reloadedManager = DesktopLibraryManager(persistenceFile = persistenceFile)
        try {
            val restoredItem = reloadedManager.getItem(mediaId)
            assertNotNull(restoredItem)
            assertNotNull(restoredItem.progress)
            assertEquals(960000L, restoredItem.progress?.positionMillis)
            assertEquals(2400000L, restoredItem.progress?.durationMillis)
            assertEquals(0.4f, restoredItem.getContinueWatchingProgress() ?: 0f, 0.001f)
        } finally {
            reloadedManager.close()
        }
    }

    @Test
    fun testUpdatePlaybackProgressAutoComplete() = runBlocking {
        val mediaId = DesktopLibraryManager.generateId("Akwam", "https://akwam.to/movie/auto_complete")
        val item = DesktopLibraryItem(
            id = mediaId,
            title = "Auto Complete Movie",
            url = "https://akwam.to/movie/auto_complete",
            apiName = "Akwam",
            status = DesktopWatchStatus.WATCHING
        )
        libraryManager.setStatus(item, DesktopWatchStatus.WATCHING)

        // Update progress to 98%
        libraryManager.updatePlaybackProgress(
            mediaId = mediaId,
            positionMillis = 2352000L,
            durationMillis = 2400000L
        )

        val completedItem = libraryManager.getItem(mediaId)
        assertNotNull(completedItem)
        assertEquals(DesktopWatchStatus.COMPLETED, completedItem.status, "Updating playback progress past completion threshold must automatically transition status to COMPLETED")
        assertNull(completedItem.getContinueWatchingProgress(), "Completed item must have null continue watching progress")
    }

    @Test
    fun testBatch1WatchHistoryRemainsIntactWithProgress() = runBlocking {
        val seriesId = DesktopLibraryManager.generateId("Akwam", "https://akwam.to/series/combined")
        val series = DesktopLibraryItem(
            id = seriesId,
            title = "Combined Series",
            url = "https://akwam.to/series/combined",
            apiName = "Akwam",
            tvType = TvType.TvSeries,
            status = DesktopWatchStatus.WATCHING
        )
        libraryManager.setStatus(series, DesktopWatchStatus.WATCHING)

        // Batch 1: Episode watch history
        val ep1Key = DesktopLibraryManager.generateEpisodeKey(1, 1)
        val ep2Key = DesktopLibraryManager.generateEpisodeKey(1, 2)
        libraryManager.setEpisodeWatched(seriesId, ep1Key, isWatched = true)
        libraryManager.setEpisodeWatched(seriesId, ep2Key, isWatched = true)

        // Batch 2: Progress update
        libraryManager.updatePlaybackProgress(
            mediaId = seriesId,
            positionMillis = 600000L,
            durationMillis = 2400000L
        )

        val retrieved = libraryManager.getItem(seriesId)
        assertNotNull(retrieved)
        // Verify Batch 1 indicators
        assertEquals(2, retrieved.watchedEpisodeCount())
        assertTrue(retrieved.isEpisodeWatched(ep1Key))
        assertTrue(retrieved.isEpisodeWatched(ep2Key))
        // Verify Batch 2 progress
        assertNotNull(retrieved.progress)
        assertEquals(0.25f, retrieved.getContinueWatchingProgress() ?: 0f, 0.001f)
    }
}
