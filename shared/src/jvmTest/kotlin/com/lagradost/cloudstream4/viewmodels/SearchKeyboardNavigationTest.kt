package com.lagradost.cloudstream4.viewmodels

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.Coroutines.atomicListOf
import com.lagradost.cloudstream4.library.DesktopLibrarySearchResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

open class MockSearchApi(
    override var name: String,
    override var mainUrl: String = "https://$name.org",
    override val hasMainPage: Boolean = true,
    private val cannedResponses: List<SearchResponse> = emptyList()
) : MainAPI() {
    var searchInvocationCount = 0
    var lastSearchedQuery: String? = null

    override suspend fun search(query: String): List<SearchResponse> {
        searchInvocationCount++
        lastSearchedQuery = query
        return cannedResponses
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SearchKeyboardNavigationTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        APIHolder.apis.withLock {
            APIHolder.apis = atomicListOf()
        }
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.clear()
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
        Dispatchers.resetMain()
    }

    private fun registerApi(api: MainAPI) {
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.add(api)
        }
        APIHolder.addPluginMapping(api)
    }

    private fun awaitSearch(vm: SearchViewModel, maxMs: Long = 3000) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < maxMs) {
            testDispatcher.scheduler.advanceUntilIdle()
            if (!vm.state.isSearching) break
            Thread.sleep(20)
        }
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun testExecuteSearchCancelsDebounceAndPreventsDuplicateExecutions() {
        val mockApi = MockSearchApi("SearchProvider1")
        registerApi(mockApi)

        val vm = SearchViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        // 1. User types query -> debounce timer starts (400ms)
        vm.onQueryChange("batman")
        testDispatcher.scheduler.advanceTimeBy(100)
        assertEquals(0, mockApi.searchInvocationCount, "Debounce must not execute before 400ms")

        // 2. User presses Enter -> executeSearch immediately cancels debounce and runs search
        vm.executeSearch("batman")
        // Rapid second Enter press while search is active -> should be ignored by duplicate guard
        vm.executeSearch("batman")

        awaitSearch(vm)

        assertEquals(1, mockApi.searchInvocationCount, "Search must execute on Enter and duplicate Enter while searching must be ignored")
        assertEquals("batman", mockApi.lastSearchedQuery)

        // 3. Advance past original 400ms debounce mark
        testDispatcher.scheduler.advanceTimeBy(500)
        awaitSearch(vm)

        // Debounced task must NOT fire a second time
        assertEquals(1, mockApi.searchInvocationCount, "Debounce timer must have been cancelled by Enter")

        vm.dispose()
    }

    @Test
    fun testEmptyOrBlankQuerySearchIsSafelySuppressed() {
        val mockApi = MockSearchApi("SearchProvider2")
        registerApi(mockApi)

        val vm = SearchViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.executeSearch("")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(0, mockApi.searchInvocationCount)

        vm.executeSearch("   ")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(0, mockApi.searchInvocationCount)
        assertFalse(vm.state.isSearching)

        vm.dispose()
    }

    @Test
    fun testClearQueryResetsResultsAndState() {
        val mockMovie = DesktopLibrarySearchResponse(name = "Dark Knight", url = "https://m.org/dk", apiName = "SearchProvider3", type = TvType.Movie)
        val mockApi = MockSearchApi("SearchProvider3", cannedResponses = listOf(mockMovie))
        registerApi(mockApi)

        val vm = SearchViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.executeSearch("dark")
        awaitSearch(vm)

        assertEquals(1, vm.state.results.size)
        assertEquals("dark", vm.state.query)

        // Clear query (e.g. Escape key or ✕ button)
        vm.clear()
        assertEquals("", vm.state.query)
        assertTrue(vm.state.results.isEmpty())
        assertTrue(vm.state.rawResults.isEmpty())
        assertFalse(vm.state.isSearching)
        assertNull(vm.state.errorMessage)

        vm.dispose()
    }

    @Test
    fun testFilterSelectionPreservesResultsAndUpdatesFilteredList() {
        val movie = DesktopLibrarySearchResponse(name = "Inception", url = "https://m.org/1", apiName = "MultiTypeApi", type = TvType.Movie)
        val series = DesktopLibrarySearchResponse(name = "Breaking Bad", url = "https://m.org/2", apiName = "MultiTypeApi", type = TvType.TvSeries)
        val anime = DesktopLibrarySearchResponse(name = "Attack on Titan", url = "https://m.org/3", apiName = "MultiTypeApi", type = TvType.Anime)

        val mockApi = MockSearchApi("MultiTypeApi", cannedResponses = listOf(movie, series, anime))
        registerApi(mockApi)

        val vm = SearchViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.executeSearch("content")
        awaitSearch(vm)

        // 1. ALL filter contains all 3
        assertEquals(SearchContentTypeFilter.ALL, vm.state.selectedTypeFilter)
        assertEquals(3, vm.state.results.size)

        // 2. Select MOVIES filter
        vm.selectTypeFilter(SearchContentTypeFilter.MOVIES)
        assertEquals(1, vm.state.results.size)
        assertEquals("Inception", vm.state.results.first().name)

        // 3. Select SERIES filter
        vm.selectTypeFilter(SearchContentTypeFilter.SERIES)
        assertEquals(1, vm.state.results.size)
        assertEquals("Breaking Bad", vm.state.results.first().name)

        // 4. Select ANIME filter
        vm.selectTypeFilter(SearchContentTypeFilter.ANIME)
        assertEquals(1, vm.state.results.size)
        assertEquals("Attack on Titan", vm.state.results.first().name)

        // 5. Restore ALL filter
        vm.selectTypeFilter(SearchContentTypeFilter.ALL)
        assertEquals(3, vm.state.results.size)

        vm.dispose()
    }

    @Test
    fun testSelectHistoryQueryExecutesSearchImmediately() {
        val mockApi = MockSearchApi("HistoryApi")
        registerApi(mockApi)

        val vm = SearchViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.selectHistoryQuery("Interstellar")
        awaitSearch(vm)

        assertEquals("Interstellar", vm.state.query)
        assertEquals(1, mockApi.searchInvocationCount)
        assertEquals("Interstellar", mockApi.lastSearchedQuery)

        vm.dispose()
    }

    @Test
    fun testProviderSelectionReExecutesSearchIfQueryActive() {
        val api1 = MockSearchApi("ProviderAlpha")
        val api2 = MockSearchApi("ProviderBeta")
        registerApi(api1)
        registerApi(api2)

        val vm = SearchViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.onQueryChange("matrix")
        vm.executeSearch("matrix")
        awaitSearch(vm)

        assertEquals(1, api1.searchInvocationCount)
        assertEquals(1, api2.searchInvocationCount)

        // Select specific provider
        vm.selectApi(api1)
        awaitSearch(vm)

        assertEquals(2, api1.searchInvocationCount)
        assertEquals(1, api2.searchInvocationCount)
        assertEquals("ProviderAlpha", vm.state.selectedApi?.name)

        vm.dispose()
    }

    @Test
    fun testNoProvidersAvailableProducesClearErrorMessageWithoutCrashing() {
        // Empty providers list
        val vm = SearchViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.executeSearch("star wars")
        awaitSearch(vm)

        assertFalse(vm.state.isSearching)
        assertTrue(vm.state.results.isEmpty())
        assertEquals("No providers available to search", vm.state.errorMessage)

        vm.dispose()
    }

    @Test
    fun testFocusRestorationSafetyUnderResultChanges() {
        val item1 = DesktopLibrarySearchResponse(name = "Item 1", url = "https://test.org/1", apiName = "TestApi", type = TvType.Movie)
        val item2 = DesktopLibrarySearchResponse(name = "Item 2", url = "https://test.org/2", apiName = "TestApi", type = TvType.Movie)
        val mockApi = MockSearchApi("TestApi", cannedResponses = listOf(item1, item2))
        registerApi(mockApi)

        val vm = SearchViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.executeSearch("item")
        awaitSearch(vm)

        assertEquals(2, vm.state.results.size)

        // Simulated focus state
        val lastFocusedUrl: String? = item1.url

        // Filter out item 1 (e.g. switch to SERIES where item 1 is not present)
        vm.selectTypeFilter(SearchContentTypeFilter.SERIES)
        assertEquals(0, vm.state.results.size)

        // Verify focus check logic handles missing lastFocusedUrl safely without exceptions
        val targetExists = vm.state.results.any { it.url == lastFocusedUrl }
        assertFalse(targetExists, "Item 1 is no longer in results")

        // Switch back to ALL -> item 1 reappears
        vm.selectTypeFilter(SearchContentTypeFilter.ALL)
        assertTrue(vm.state.results.any { it.url == lastFocusedUrl })

        vm.dispose()
    }
}
