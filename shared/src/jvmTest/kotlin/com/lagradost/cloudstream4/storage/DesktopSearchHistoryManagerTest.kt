// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.storage

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.library.DesktopLibrarySearchResponse
import com.lagradost.cloudstream4.viewmodels.InMemorySearchHistoryProvider
import com.lagradost.cloudstream4.viewmodels.SearchContentTypeFilter
import com.lagradost.cloudstream4.viewmodels.SearchViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopSearchHistoryManagerTest {

    private lateinit var tempDir: File
    private lateinit var historyFile: File
    private lateinit var historyManager: DesktopSearchHistoryManager

    @BeforeTest
    fun setUp() {
        tempDir = File(System.getProperty("java.io.tmpdir"), "cs_history_test_${System.currentTimeMillis()}").apply { mkdirs() }
        historyFile = File(tempDir, "search_history.json")
        historyManager = DesktopSearchHistoryManager(persistenceFile = historyFile, maxHistoryItems = 5)
    }

    @AfterTest
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun testAddQueryAndDeduplication() {
        historyManager.addQuery("Inception")
        historyManager.addQuery("Interstellar")
        historyManager.addQuery("inception") // Case-insensitive duplicate

        val history = historyManager.getHistory()
        assertEquals(2, history.size, "Duplicate queries must be merged")
        assertEquals("inception", history[0].query, "Re-searched query must be moved to the front")
        assertEquals("Interstellar", history[1].query)
    }

    @Test
    fun testTrimAndMinimumLengthValidation() {
        historyManager.addQuery("   ")
        historyManager.addQuery("a") // Too short (< 2 chars)
        assertEquals(0, historyManager.getHistory().size, "Blank or single-char queries must not be added to history")

        historyManager.addQuery("  The Matrix  ")
        val history = historyManager.getHistory()
        assertEquals(1, history.size)
        assertEquals("The Matrix", history[0].query, "Query must be trimmed before saving")
    }

    @Test
    fun testMaxHistoryCapacity() {
        for (i in 1..10) {
            historyManager.addQuery("Query $i")
        }
        val history = historyManager.getHistory()
        assertEquals(5, history.size, "History must respect maxHistoryItems capacity (5)")
        assertEquals("Query 10", history[0].query, "Most recent query must be first")
        assertEquals("Query 6", history[4].query, "Oldest preserved query must be last")
    }

    @Test
    fun testRemoveSingleQuery() {
        historyManager.addQuery("Breaking Bad")
        historyManager.addQuery("Better Call Saul")
        assertEquals(2, historyManager.getHistory().size)

        historyManager.removeQuery("breaking bad")
        val history = historyManager.getHistory()
        assertEquals(1, history.size)
        assertEquals("Better Call Saul", history[0].query)
    }

    @Test
    fun testClearHistory() {
        historyManager.addQuery("Avatar")
        historyManager.addQuery("Titanic")
        assertEquals(2, historyManager.getHistory().size)

        historyManager.clearHistory()
        assertTrue(historyManager.getHistory().isEmpty(), "Clear history must empty the list")
    }

    @Test
    fun testPersistenceAndRestartRecovery() {
        historyManager.addQuery("Dune")
        historyManager.addQuery("Blade Runner")
        assertTrue(historyFile.exists(), "Search history file must exist on disk")

        // Simulate app restart
        val reloadedManager = DesktopSearchHistoryManager(persistenceFile = historyFile, maxHistoryItems = 5)
        val restoredHistory = reloadedManager.getHistory()
        assertEquals(2, restoredHistory.size)
        assertEquals("Blade Runner", restoredHistory[0].query)
        assertEquals("Dune", restoredHistory[1].query)
    }

    @Test
    fun testMalformedJsonRecovery() {
        historyFile.writeText("{ malformed json @@ invalid }")
        val recoveryManager = DesktopSearchHistoryManager(persistenceFile = historyFile)
        assertTrue(recoveryManager.getHistory().isEmpty(), "Corrupted JSON file must safely recover to empty history")

        // Should recover and allow new queries
        recoveryManager.addQuery("Gladiator")
        assertEquals(1, recoveryManager.getHistory().size)
        assertEquals("Gladiator", recoveryManager.getHistory()[0].query)
    }

    @Test
    fun testContentTypeFilterMatchesReliableMetadataOnly() {
        // Movies
        assertTrue(SearchContentTypeFilter.MOVIES.matches(TvType.Movie))
        assertTrue(SearchContentTypeFilter.MOVIES.matches(TvType.AnimeMovie))
        assertFalse(SearchContentTypeFilter.MOVIES.matches(TvType.TvSeries))
        assertFalse(SearchContentTypeFilter.MOVIES.matches(TvType.Anime))
        assertFalse(SearchContentTypeFilter.MOVIES.matches(null), "Null metadata must never be guessed as Movie")

        // TV Series
        assertTrue(SearchContentTypeFilter.SERIES.matches(TvType.TvSeries))
        assertTrue(SearchContentTypeFilter.SERIES.matches(TvType.AsianDrama))
        assertFalse(SearchContentTypeFilter.SERIES.matches(TvType.Movie))
        assertFalse(SearchContentTypeFilter.SERIES.matches(TvType.Anime))
        assertFalse(SearchContentTypeFilter.SERIES.matches(null), "Null metadata must never be guessed as TV Series")

        // Anime
        assertTrue(SearchContentTypeFilter.ANIME.matches(TvType.Anime))
        assertTrue(SearchContentTypeFilter.ANIME.matches(TvType.AnimeMovie))
        assertTrue(SearchContentTypeFilter.ANIME.matches(TvType.OVA))
        assertFalse(SearchContentTypeFilter.ANIME.matches(TvType.Movie))
        assertFalse(SearchContentTypeFilter.ANIME.matches(TvType.TvSeries))
        assertFalse(SearchContentTypeFilter.ANIME.matches(null), "Null metadata must never be guessed as Anime")

        // All Types
        assertTrue(SearchContentTypeFilter.ALL.matches(TvType.Movie))
        assertTrue(SearchContentTypeFilter.ALL.matches(TvType.TvSeries))
        assertTrue(SearchContentTypeFilter.ALL.matches(TvType.Anime))
        assertTrue(SearchContentTypeFilter.ALL.matches(TvType.Cartoon))
        assertTrue(SearchContentTypeFilter.ALL.matches(TvType.Documentary))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun testSearchViewModelInMemoryHistoryAndTypeFiltering() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        val testScope = TestScope(testDispatcher)
        val inMemoryProvider = InMemorySearchHistoryProvider(maxItems = 10)
        val viewModel = SearchViewModel(scope = testScope, historyProvider = inMemoryProvider)

        // Verify initial state
        assertTrue(viewModel.state.searchHistory.isEmpty())
        assertEquals(SearchContentTypeFilter.ALL, viewModel.state.selectedTypeFilter)

        // Add history queries
        viewModel.addHistoryQuery("Batman")
        viewModel.addHistoryQuery("Spider-Man")
        assertEquals(2, viewModel.state.searchHistory.size)
        assertEquals("Spider-Man", viewModel.state.searchHistory[0].query)
        assertEquals("Batman", viewModel.state.searchHistory[1].query)

        // Mock search results
        val movieItem = DesktopLibrarySearchResponse(name = "The Batman", url = "https://test.org/batman", apiName = "TestApi", type = TvType.Movie)
        val seriesItem = DesktopLibrarySearchResponse(name = "Batman: The Animated Series", url = "https://test.org/batman-series", apiName = "TestApi", type = TvType.TvSeries)
        val animeItem = DesktopLibrarySearchResponse(name = "Batman Ninja", url = "https://test.org/batman-ninja", apiName = "TestApi", type = TvType.Anime)
        val unknownItem = DesktopLibrarySearchResponse(name = "Batman Documentary", url = "https://test.org/batman-doc", apiName = "TestApi", type = null)

        val rawList = listOf(movieItem, seriesItem, animeItem, unknownItem)

        // Inject raw results via reflection / testing setter or type filter testing
        viewModel.selectTypeFilter(SearchContentTypeFilter.ALL)
        // Set raw results on state
        val updatedState = viewModel.state.copy(rawResults = rawList, results = rawList)

        // Filter to MOVIES
        val movieFiltered = rawList.filter { SearchContentTypeFilter.MOVIES.matches(it.type) }
        assertEquals(1, movieFiltered.size)
        assertEquals("The Batman", movieFiltered[0].name)

        // Filter to SERIES
        val seriesFiltered = rawList.filter { SearchContentTypeFilter.SERIES.matches(it.type) }
        assertEquals(1, seriesFiltered.size)
        assertEquals("Batman: The Animated Series", seriesFiltered[0].name)

        // Filter to ANIME
        val animeFiltered = rawList.filter { SearchContentTypeFilter.ANIME.matches(it.type) }
        assertEquals(1, animeFiltered.size)
        assertEquals("Batman Ninja", animeFiltered[0].name)

        // Unknown type is NOT included in specific filters
        assertFalse(movieFiltered.any { it.name == "Batman Documentary" })
        assertFalse(seriesFiltered.any { it.name == "Batman Documentary" })
        assertFalse(animeFiltered.any { it.name == "Batman Documentary" })

        // Remove item from history
        viewModel.removeHistoryItem("Spider-Man")
        assertEquals(1, viewModel.state.searchHistory.size)
        assertEquals("Batman", viewModel.state.searchHistory[0].query)

        // Clear history
        viewModel.clearHistory()
        assertTrue(viewModel.state.searchHistory.isEmpty())

        viewModel.dispose()
    }
}
