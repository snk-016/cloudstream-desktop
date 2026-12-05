// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.viewmodels

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.Coroutines.atomicListOf
import com.lagradost.cloudstream4.library.DesktopLibraryItem
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.library.DesktopLibrarySearchResponse
import com.lagradost.cloudstream4.library.DesktopLibrarySorting
import com.lagradost.cloudstream4.library.DesktopWatchStatus
import com.lagradost.cloudstream4.utils.EpisodeDurationFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopUiFinalPolishTest {

    private var tempDir: File? = null

    @Before
    fun setup() {
        APIHolder.apis.withLock {
            APIHolder.apis = atomicListOf()
        }
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.clear()
        }
        tempDir = File.createTempFile("cs_polish_test_", "").apply {
            delete()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        APIHolder.apis.withLock {
            APIHolder.apis = atomicListOf()
        }
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.clear()
        }
        tempDir?.deleteRecursively()
    }

    // ==========================================
    // Task E: Long Episode Duration Formatting
    // ==========================================

    @Test
    fun testEpisodeDurationFormatting() {
        // Under 1 hour
        assertEquals("45m", EpisodeDurationFormatter.formatDurationMinutes(45))
        assertEquals("1m", EpisodeDurationFormatter.formatDurationMinutes(1))
        assertEquals("59m", EpisodeDurationFormatter.formatDurationMinutes(59))

        // Exact whole hours
        assertEquals("1h", EpisodeDurationFormatter.formatDurationMinutes(60))
        assertEquals("2h", EpisodeDurationFormatter.formatDurationMinutes(120))
        assertEquals("3h", EpisodeDurationFormatter.formatDurationMinutes(180))

        // Mixed hours and minutes
        assertEquals("1h 45m", EpisodeDurationFormatter.formatDurationMinutes(105))
        assertEquals("2h 5m", EpisodeDurationFormatter.formatDurationMinutes(125))
        assertEquals("1h 1m", EpisodeDurationFormatter.formatDurationMinutes(61))

        // Null, zero, and negative safety
        assertNull(EpisodeDurationFormatter.formatDurationMinutes(null))
        assertNull(EpisodeDurationFormatter.formatDurationMinutes(0))
        assertNull(EpisodeDurationFormatter.formatDurationMinutes(-1))
        assertNull(EpisodeDurationFormatter.formatDurationMinutes(-60))
    }

    // ==========================================
    // Task A: Search Result Count & Filter Sync
    // ==========================================

    @Test
    fun testSearchResultCountAndFilterSynchronization() = runBlocking {
        val cannedMovies = listOf(
            DesktopLibrarySearchResponse("Attack on Titan Movie", "https://mock.org/m1", "MockApi", TvType.Movie),
            DesktopLibrarySearchResponse("Batman Movie", "https://mock.org/m2", "MockApi", TvType.Movie)
        )
        val cannedSeries = listOf(
            DesktopLibrarySearchResponse("Breaking Bad", "https://mock.org/s1", "MockApi", TvType.TvSeries),
            DesktopLibrarySearchResponse("Better Call Saul", "https://mock.org/s2", "MockApi", TvType.TvSeries)
        )
        val cannedAnime = listOf(
            DesktopLibrarySearchResponse("Steins;Gate", "https://mock.org/a1", "MockApi", TvType.Anime)
        )
        val allCanned = cannedMovies + cannedSeries + cannedAnime

        val mockApi = MockSearchApi("MockApi", cannedResponses = allCanned)
        APIHolder.allProviders.withLock { APIHolder.allProviders.add(mockApi) }
        APIHolder.addPluginMapping(mockApi)

        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val vm = SearchViewModel(scope = testScope)

        vm.executeSearch("test")
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < 3000) {
            if (!vm.state.isSearching && vm.state.results.isNotEmpty()) break
            delay(20)
        }

        // 1. Initial ALL filter count
        assertEquals(SearchContentTypeFilter.ALL, vm.state.selectedTypeFilter)
        assertEquals(5, vm.state.results.size)
        assertEquals(5, vm.state.rawResults.size)

        // 2. Filter to MOVIES
        vm.selectTypeFilter(SearchContentTypeFilter.MOVIES)
        assertEquals(2, vm.state.results.size)
        assertTrue(vm.state.results.all { it.type == TvType.Movie })

        // 3. Filter to SERIES
        vm.selectTypeFilter(SearchContentTypeFilter.SERIES)
        assertEquals(2, vm.state.results.size)
        assertTrue(vm.state.results.all { it.type == TvType.TvSeries })

        // 4. Filter to ANIME
        vm.selectTypeFilter(SearchContentTypeFilter.ANIME)
        assertEquals(1, vm.state.results.size)
        assertEquals("Steins;Gate", vm.state.results.first().name)

        // 5. Return to ALL
        vm.selectTypeFilter(SearchContentTypeFilter.ALL)
        assertEquals(5, vm.state.results.size)

        // 6. Clear search resets results
        vm.clear()
        assertEquals(0, vm.state.results.size)
        assertEquals("", vm.state.query)

        vm.dispose()
        testScope.cancel()
    }

    // ==========================================
    // Task B: Library Sorting & Filter Retention
    // ==========================================

    @Test
    fun testLibrarySortingAlphabetical() {
        val items = listOf(
            DesktopLibraryItem("api:3", "Zootopia", "url3", "api", addedAt = 100L, updatedAt = 100L),
            DesktopLibraryItem("api:1", "Avatar", "url1", "api", addedAt = 300L, updatedAt = 300L),
            DesktopLibraryItem("api:2", "inception", "url2", "api", addedAt = 200L, updatedAt = 200L)
        )

        val sorted = DesktopLibrarySorting.ALPHABETICAL.sort(items)
        assertEquals(listOf("Avatar", "inception", "Zootopia"), sorted.map { it.title })
    }

    @Test
    fun testLibrarySortingRecentlyAdded() {
        val items = listOf(
            DesktopLibraryItem("api:1", "Title A", "url1", "api", addedAt = 1000L),
            DesktopLibraryItem("api:3", "Title C", "url3", "api", addedAt = 3000L),
            DesktopLibraryItem("api:2", "Title B", "url2", "api", addedAt = 2000L)
        )

        val sorted = DesktopLibrarySorting.RECENTLY_ADDED.sort(items)
        assertEquals(listOf("Title C", "Title B", "Title A"), sorted.map { it.title })
    }

    @Test
    fun testLibrarySortingRecentlyWatched() {
        val items = listOf(
            DesktopLibraryItem("api:1", "Show 1", "url1", "api", updatedAt = 500L, watchedEpisodes = mapOf("s1e1" to 1000L)),
            DesktopLibraryItem("api:2", "Show 2", "url2", "api", updatedAt = 2000L, watchedEpisodes = emptyMap()),
            DesktopLibraryItem("api:3", "Show 3", "url3", "api", updatedAt = 100L, watchedEpisodes = mapOf("s1e1" to 3000L))
        )

        val sorted = DesktopLibrarySorting.RECENTLY_WATCHED.sort(items)
        // Show 3 (ep watched at 3000L) > Show 2 (updated at 2000L) > Show 1 (ep watched at 1000L)
        assertEquals(listOf("Show 3", "Show 2", "Show 1"), sorted.map { it.title })
    }

    @Test
    fun testLibraryViewModelSortingIntegration() = runBlocking {
        val libFile = File(tempDir!!, "library.json")
        val manager = DesktopLibraryManager(persistenceFile = libFile)

        val itemA = DesktopLibraryItem(
            id = "mock:a",
            title = "Attack on Titan",
            url = "https://mock/a",
            apiName = "mock",
            status = DesktopWatchStatus.WATCHING,
            addedAt = 1000L,
            updatedAt = 1000L
        )
        val itemZ = DesktopLibraryItem(
            id = "mock:z",
            title = "Zeta Gundam",
            url = "https://mock/z",
            apiName = "mock",
            status = DesktopWatchStatus.WATCHING,
            addedAt = 3000L,
            updatedAt = 3000L
        )
        val itemB = DesktopLibraryItem(
            id = "mock:b",
            title = "Bleach",
            url = "https://mock/b",
            apiName = "mock",
            status = DesktopWatchStatus.COMPLETED,
            addedAt = 2000L,
            updatedAt = 5000L
        )

        manager.setStatus(itemA, itemA.status)
        manager.setStatus(itemZ, itemZ.status)
        manager.setStatus(itemB, itemB.status)

        val vm = LibraryViewModel(libraryManager = manager)

        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < 3000) {
            if (vm.screenState.value.totalCount == 3) break
            delay(20)
        }

        // 1. Default sorting is RECENTLY_WATCHED
        val initialState = vm.screenState.value
        assertEquals(DesktopLibrarySorting.RECENTLY_WATCHED, initialState.selectedSorting)
        assertEquals(3, initialState.totalCount)

        // 2. Change to Alphabetical
        vm.setSorting(DesktopLibrarySorting.ALPHABETICAL)
        delay(50)
        val alphaState = vm.screenState.value
        assertEquals(listOf("Attack on Titan", "Bleach", "Zeta Gundam"), alphaState.items.map { it.title })

        // 3. Alphabetical with category filter (WATCHING only)
        vm.setFilter(DesktopWatchStatus.WATCHING)
        delay(50)
        val watchingAlphaState = vm.screenState.value
        assertEquals(listOf("Attack on Titan", "Zeta Gundam"), watchingAlphaState.items.map { it.title })
        assertEquals(2, watchingAlphaState.watchingCount)
        assertEquals(1, watchingAlphaState.completedCount)

        // 4. Change sorting to RECENTLY_ADDED with filter
        vm.setSorting(DesktopLibrarySorting.RECENTLY_ADDED)
        delay(50)
        val addedState = vm.screenState.value
        assertEquals(listOf("Zeta Gundam", "Attack on Titan"), addedState.items.map { it.title })

        vm.close()
        manager.close()
    }

    // ==========================================
    // Task D: Transient Message Timeout Simulation
    // ==========================================

    @Test
    fun testTransientMessageTimeoutSimulation() = runBlocking {
        var currentStatusMessage: String? = null
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

        fun postMessage(msg: String) {
            currentStatusMessage = msg
        }

        // Simulate LaunchedEffect(lastStatusMessage) coroutine behavior
        var activeTimerJob = testScope.launch {
            // Idle initial state
        }

        fun onStatusMessageChanged(newMsg: String?) {
            activeTimerJob.cancel()
            if (newMsg != null) {
                activeTimerJob = testScope.launch {
                    delay(300L) // scaled for fast test execution
                    currentStatusMessage = null
                }
            }
        }

        // 1. Post a transient message
        postMessage("Playing 'Dune' in MPV")
        onStatusMessageChanged(currentStatusMessage)
        assertEquals("Playing 'Dune' in MPV", currentStatusMessage)

        // Advance 150ms - message should still be visible
        delay(150L)
        assertEquals("Playing 'Dune' in MPV", currentStatusMessage)

        // 2. Another message arrives at 150ms - resets the timer!
        postMessage("Streaming 'Inception' in VLC")
        onStatusMessageChanged(currentStatusMessage)
        assertEquals("Streaming 'Inception' in VLC", currentStatusMessage)

        // Advance 200ms (350ms from start, but only 200ms from second message) - still visible
        delay(200L)
        assertEquals("Streaming 'Inception' in VLC", currentStatusMessage)

        // Advance remaining 150ms (total >300ms from second message) - auto-dismissed!
        delay(150L)
        assertNull(currentStatusMessage)

        testScope.cancel()
    }
}
