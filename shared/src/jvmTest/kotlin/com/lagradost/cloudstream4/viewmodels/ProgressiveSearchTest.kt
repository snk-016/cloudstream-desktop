// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.viewmodels

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.Coroutines.atomicListOf
import com.lagradost.cloudstream4.library.DesktopLibrarySearchResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ControlledDelaySearchApi(
    override var name: String,
    override var mainUrl: String = "https://$name.org",
    override val hasMainPage: Boolean = true,
    private val delayMs: Long = 0L,
    private val signal: CompletableDeferred<Unit>? = null,
    private val cannedResponses: List<SearchResponse> = emptyList(),
    private val shouldThrow: Boolean = false,
    private val exceptionToThrow: Throwable = RuntimeException("Simulated provider network failure")
) : MainAPI() {
    var searchCount = 0
    var wasCancelled = false

    override suspend fun search(query: String): List<SearchResponse> {
        searchCount++
        if (signal != null) {
            try {
                signal.await()
            } catch (e: CancellationException) {
                wasCancelled = true
                throw e
            }
        }
        if (delayMs > 0) {
            try {
                delay(delayMs)
            } catch (e: CancellationException) {
                wasCancelled = true
                throw e
            }
        }
        if (shouldThrow) {
            throw exceptionToThrow
        }
        return cannedResponses
    }
}

class ProgressiveSearchTest {

    private lateinit var scope: CoroutineScope

    @Before
    fun setup() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        APIHolder.apis.withLock {
            APIHolder.apis = atomicListOf()
        }
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.clear()
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
        APIHolder.apis.withLock {
            APIHolder.apis = atomicListOf()
        }
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.clear()
        }
    }

    private fun registerApi(api: MainAPI) {
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.add(api)
        }
        APIHolder.addPluginMapping(api)
    }

    private fun awaitCondition(timeoutMs: Long = 4000, condition: () -> Boolean) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (condition()) return
            Thread.sleep(10)
        }
        assertTrue(condition(), "Condition was not met within ${timeoutMs}ms")
    }

    @Test
    fun testFastProviderResultAppearsBeforeSlowProviderFinishes() {
        val fastMovie = DesktopLibrarySearchResponse(name = "Fast Movie", url = "https://fast.org/1", apiName = "FastProvider", type = TvType.Movie)
        val slowMovie = DesktopLibrarySearchResponse(name = "Slow Movie", url = "https://slow.org/2", apiName = "SlowProvider", type = TvType.Movie)

        // Slow provider is deterministically gated by a CompletableDeferred
        val slowGate = CompletableDeferred<Unit>()

        val fastApi = ControlledDelaySearchApi("FastProvider", delayMs = 10, cannedResponses = listOf(fastMovie))
        val slowApi = ControlledDelaySearchApi("SlowProvider", signal = slowGate, cannedResponses = listOf(slowMovie))

        registerApi(fastApi)
        registerApi(slowApi)

        val vm = SearchViewModel(scope = scope, ioDispatcher = Dispatchers.Default)
        vm.executeSearch("hero")

        // 1. Wait for fast provider to deliver results
        awaitCondition { vm.state.results.any { it.name == "Fast Movie" } }

        // Fast result is ALREADY visible while slow provider is deterministically still held at gate!
        assertTrue(vm.state.isSearching, "isSearching must remain true while slow provider is still running")
        assertEquals(1, vm.state.results.size, "Fast provider results must appear immediately")
        assertEquals("Fast Movie", vm.state.results.first().name)

        // 2. Release slow provider gate
        slowGate.complete(Unit)

        // 3. Wait for slow provider to complete
        awaitCondition { !vm.state.isSearching && vm.state.results.size == 2 }

        assertFalse(vm.state.isSearching, "isSearching must become false when all providers finish")
        assertEquals(2, vm.state.results.size, "Both fast and slow provider results must be present")
        assertTrue(vm.state.results.any { it.name == "Fast Movie" })
        assertTrue(vm.state.results.any { it.name == "Slow Movie" })

        vm.dispose()
    }

    @Test
    fun testSlowProviderDoesNotDelayOtherSuccessfulProviders() {
        val itemA = DesktopLibrarySearchResponse(name = "Item A", url = "https://a.org/1", apiName = "ApiA", type = TvType.Movie)
        val itemB = DesktopLibrarySearchResponse(name = "Item B", url = "https://b.org/2", apiName = "ApiB", type = TvType.Movie)
        val itemC = DesktopLibrarySearchResponse(name = "Item C", url = "https://c.org/3", apiName = "ApiC", type = TvType.Movie)

        val gateB = CompletableDeferred<Unit>()

        val apiA = ControlledDelaySearchApi("ApiA", delayMs = 20, cannedResponses = listOf(itemA))
        val apiB = ControlledDelaySearchApi("ApiB", signal = gateB, cannedResponses = listOf(itemB))
        val apiC = ControlledDelaySearchApi("ApiC", delayMs = 40, cannedResponses = listOf(itemC))

        registerApi(apiA)
        registerApi(apiB)
        registerApi(apiC)

        val vm = SearchViewModel(scope = scope, ioDispatcher = Dispatchers.Default)
        vm.executeSearch("action")

        // Wait until both A and C have emitted while B is still gated
        awaitCondition { vm.state.results.size == 2 }

        assertTrue(vm.state.isSearching, "Searching must still be active for slow ApiB")
        val names = vm.state.results.map { it.name }.toSet()
        assertTrue(names.contains("Item A"), "Item A must be visible")
        assertTrue(names.contains("Item C"), "Item C must be visible")
        assertFalse(names.contains("Item B"), "Item B must not be visible yet")

        // Release gate and wait until all finish
        gateB.complete(Unit)
        awaitCondition { !vm.state.isSearching && vm.state.results.size == 3 }
        assertEquals(3, vm.state.results.size)

        vm.dispose()
    }

    @Test
    fun testOneProviderTimeoutDoesNotCancelOtherProviders() {
        val fastItem = DesktopLibrarySearchResponse(name = "Available Item", url = "https://fast.org/item", apiName = "FastSuccessApi", type = TvType.Movie)
        val hangingItem = DesktopLibrarySearchResponse(name = "Never Returned", url = "https://hang.org/item", apiName = "HangingApi", type = TvType.Movie)

        val fastApi = ControlledDelaySearchApi("FastSuccessApi", delayMs = 20, cannedResponses = listOf(fastItem))
        // Hanging API takes 3000ms, but timeout is set to 200ms
        val hangingApi = ControlledDelaySearchApi("HangingApi", delayMs = 3000, cannedResponses = listOf(hangingItem))

        registerApi(fastApi)
        registerApi(hangingApi)

        val vm = SearchViewModel(
            scope = scope,
            providerTimeoutMs = 200,
            ioDispatcher = Dispatchers.Default
        )

        vm.executeSearch("speed")

        // Wait for fast provider first, then wait for timeout
        awaitCondition { vm.state.results.any { it.name == "Available Item" } }
        awaitCondition(timeoutMs = 1500) { !vm.state.isSearching }

        assertFalse(vm.state.isSearching)
        assertEquals(1, vm.state.results.size, "Fast provider results must survive the slow provider's timeout")
        assertEquals("Available Item", vm.state.results.first().name)
        assertNull(vm.state.errorMessage, "ErrorMessage should be null because valid results were returned")

        vm.dispose()
    }

    @Test
    fun testOneProviderExceptionDoesNotCancelOtherProviders() {
        val goodItem = DesktopLibrarySearchResponse(name = "Good Item", url = "https://good.org/item", apiName = "GoodApi", type = TvType.Movie)

        val failingApi = ControlledDelaySearchApi("FailingApi", delayMs = 20, shouldThrow = true)
        val goodApi = ControlledDelaySearchApi("GoodApi", delayMs = 40, cannedResponses = listOf(goodItem))

        registerApi(failingApi)
        registerApi(goodApi)

        val vm = SearchViewModel(scope = scope, ioDispatcher = Dispatchers.Default)
        vm.executeSearch("resilience")

        awaitCondition { vm.state.results.any { it.name == "Good Item" } }
        awaitCondition { !vm.state.isSearching }

        assertFalse(vm.state.isSearching)
        assertEquals(1, vm.state.results.size, "Successful provider's results must be preserved despite other provider crashing")
        assertEquals("Good Item", vm.state.results.first().name)

        vm.dispose()
    }

    @Test
    fun testQueryCancellationStopsPreviousWork() {
        val slowGate = CompletableDeferred<Unit>()
        val slowItem = DesktopLibrarySearchResponse(name = "Slow Item", url = "https://slow.org/1", apiName = "CancelApi", type = TvType.Movie)
        val slowApi = ControlledDelaySearchApi("CancelApi", signal = slowGate, cannedResponses = listOf(slowItem))
        registerApi(slowApi)

        val vm = SearchViewModel(scope = scope, ioDispatcher = Dispatchers.Default)
        vm.executeSearch("first_query")

        awaitCondition { vm.state.isSearching }

        // Cancel via clear
        vm.clear()

        assertEquals("", vm.state.query)
        assertFalse(vm.state.isSearching)
        assertTrue(vm.state.results.isEmpty())

        // Release gate after cancellation
        slowGate.complete(Unit)
        Thread.sleep(100)

        // Stale results must never appear
        assertTrue(vm.state.results.isEmpty(), "Cancelled search must not emit results after clear")

        vm.dispose()
    }

    @Test
    fun testStaleResultsFromPreviousQueryAreRejected() {
        val oldItem = DesktopLibrarySearchResponse(name = "Old Batman", url = "https://old.org/1", apiName = "StaleApi", type = TvType.Movie)
        val newItem = DesktopLibrarySearchResponse(name = "New Superman", url = "https://new.org/1", apiName = "StaleApi", type = TvType.Movie)

        val batmanGate = CompletableDeferred<Unit>()

        val api = object : MainAPI() {
            override var name: String = "StaleApi"
            override var mainUrl: String = "https://stale.org"
            override val hasMainPage: Boolean = true

            override suspend fun search(query: String): List<SearchResponse> {
                if (query == "batman") {
                    batmanGate.await()
                    return listOf(oldItem)
                } else {
                    delay(20)
                    return listOf(newItem)
                }
            }
        }
        registerApi(api)

        val vm = SearchViewModel(scope = scope, ioDispatcher = Dispatchers.Default)

        // 1. Search "batman" (held at gate)
        vm.executeSearch("batman")
        awaitCondition { vm.state.isSearching }

        // 2. Quickly replace with "superman" (fast: 20ms)
        vm.executeSearch("superman")

        // Wait for superman to complete
        awaitCondition { vm.state.results.any { it.name == "New Superman" } }
        assertEquals("superman", vm.state.query)
        assertEquals(1, vm.state.results.size)
        assertEquals("New Superman", vm.state.results.first().name)

        // 3. Release batman gate
        batmanGate.complete(Unit)
        Thread.sleep(100)

        assertEquals("superman", vm.state.query)
        assertEquals(1, vm.state.results.size, "Results must strictly belong to current query")
        assertEquals("New Superman", vm.state.results.first().name)

        vm.dispose()
    }

    @Test
    fun testEmptyResultsHandledCorrectly() {
        val emptyApi1 = ControlledDelaySearchApi("EmptyApi1", delayMs = 20, cannedResponses = emptyList())
        val emptyApi2 = ControlledDelaySearchApi("EmptyApi2", delayMs = 30, cannedResponses = emptyList())

        registerApi(emptyApi1)
        registerApi(emptyApi2)

        val vm = SearchViewModel(scope = scope, ioDispatcher = Dispatchers.Default)
        vm.executeSearch("nonexistent_title")

        awaitCondition { vm.state.isSearching }
        awaitCondition { !vm.state.isSearching }

        assertFalse(vm.state.isSearching)
        assertTrue(vm.state.results.isEmpty())
        assertEquals(null, vm.state.errorMessage)

        vm.dispose()
    }

    @Test
    fun testProviderAttributionRemainsCorrect() {
        val item1 = DesktopLibrarySearchResponse(name = "Movie 1", url = "https://p1.org/1", apiName = "ProviderAlpha", type = TvType.Movie)
        val item2 = DesktopLibrarySearchResponse(name = "Movie 2", url = "https://p2.org/2", apiName = "ProviderBeta", type = TvType.Movie)

        val api1 = ControlledDelaySearchApi("ProviderAlpha", delayMs = 20, cannedResponses = listOf(item1))
        val api2 = ControlledDelaySearchApi("ProviderBeta", delayMs = 40, cannedResponses = listOf(item2))

        registerApi(api1)
        registerApi(api2)

        val vm = SearchViewModel(scope = scope, ioDispatcher = Dispatchers.Default)
        vm.executeSearch("movies")

        awaitCondition { vm.state.results.size == 2 && !vm.state.isSearching }

        val r1 = vm.state.results.find { it.name == "Movie 1" }
        val r2 = vm.state.results.find { it.name == "Movie 2" }

        assertNotNull(r1)
        assertEquals("ProviderAlpha", r1.apiName, "Provider attribution for ProviderAlpha must be preserved")

        assertNotNull(r2)
        assertEquals("ProviderBeta", r2.apiName, "Provider attribution for ProviderBeta must be preserved")

        vm.dispose()
    }

    @Test
    fun testExistingSearchFiltersContinueToWork() {
        val movie = DesktopLibrarySearchResponse(name = "Film", url = "https://f.org/1", apiName = "MultiApi", type = TvType.Movie)
        val series = DesktopLibrarySearchResponse(name = "Show", url = "https://s.org/2", apiName = "MultiApi", type = TvType.TvSeries)
        val anime = DesktopLibrarySearchResponse(name = "Anime", url = "https://a.org/3", apiName = "MultiApi", type = TvType.Anime)

        val api = ControlledDelaySearchApi("MultiApi", delayMs = 30, cannedResponses = listOf(movie, series, anime))
        registerApi(api)

        val vm = SearchViewModel(scope = scope, ioDispatcher = Dispatchers.Default)
        vm.executeSearch("all_types")

        awaitCondition { vm.state.results.size == 3 && !vm.state.isSearching }
        assertEquals(3, vm.state.results.size)

        // Select MOVIES
        vm.selectTypeFilter(SearchContentTypeFilter.MOVIES)
        assertEquals(1, vm.state.results.size)
        assertEquals("Film", vm.state.results.first().name)

        // Select SERIES
        vm.selectTypeFilter(SearchContentTypeFilter.SERIES)
        assertEquals(1, vm.state.results.size)
        assertEquals("Show", vm.state.results.first().name)

        // Select ANIME
        vm.selectTypeFilter(SearchContentTypeFilter.ANIME)
        assertEquals(1, vm.state.results.size)
        assertEquals("Anime", vm.state.results.first().name)

        // Back to ALL
        vm.selectTypeFilter(SearchContentTypeFilter.ALL)
        assertEquals(3, vm.state.results.size)

        vm.dispose()
    }

    @Test
    fun historyRequiresIntent() {
        val api = ControlledDelaySearchApi("History")
        registerApi(api)
        val vm = SearchViewModel(scope = scope, ioDispatcher = Dispatchers.Default)
        vm.onQueryChange("te")
        awaitCondition { !vm.state.isSearching }
        vm.onQueryChange("test")
        vm.onQueryChange("tes")
        vm.onQueryChange("  فيلم  Movie ")
        awaitCondition { !vm.state.isSearching }
        assertTrue(vm.state.searchHistory.isEmpty())
        assertEquals("  فيلم  Movie ", vm.state.query)
        vm.executeSearch()
        vm.addHistoryQuery("فيلم  movie")
        assertEquals(1, vm.state.searchHistory.size)
        vm.onQueryChange("")
        assertTrue(vm.state.results.isEmpty())
        vm.dispose()
    }

    @Test
    fun failuresAreDistinctFromSuccessfulEmptyAndPartialSearches() {
        val offline = ControlledDelaySearchApi("Offline", shouldThrow = true,
            exceptionToThrow = java.net.ConnectException("sensitive"))
        val broken = ControlledDelaySearchApi("Broken", shouldThrow = true)
        listOf(offline, broken, ControlledDelaySearchApi("Empty")).forEach(::registerApi)
        val vm = SearchViewModel(scope = scope, ioDispatcher = Dispatchers.Default)
        vm.executeSearch("query")
        awaitCondition { !vm.state.isSearching }
        assertTrue(vm.state.partialMessage?.contains("2 of 3") == true)
        assertEquals(null, vm.state.errorMessage)
        vm.selectApi(offline)
        awaitCondition { !vm.state.isSearching }
        assertEquals("Network request failed or timed out.", vm.state.errorMessage)
        vm.selectApi(broken)
        awaitCondition { !vm.state.isSearching }
        assertEquals("Provider search failed.", vm.state.errorMessage)
        vm.clear()
        assertEquals(null, vm.state.partialMessage)
        vm.dispose()
    }

    @Test
    fun onlyExplicitSeasonMarkersScopeMatches() {
        fun season(title: String) = ProviderAvailabilityMatch("Lab", "Lab",
            DesktopLibrarySearchResponse(name = title, url = "fixture", apiName = "Lab", type = TvType.TvSeries)).seasonLabel
        assertEquals(null, season("Movie 2"))
        assertEquals("Season 2", season("Series الموسم 2"))
        assertEquals("Season 03", season("Series S03"))
    }
}
