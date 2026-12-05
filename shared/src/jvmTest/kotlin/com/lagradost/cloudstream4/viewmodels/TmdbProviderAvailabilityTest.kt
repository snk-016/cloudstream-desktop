// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

@file:Suppress("DEPRECATION_ERROR")
@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.lagradost.cloudstream4.viewmodels

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.ProviderType
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.toNewSearchResponseList
import com.lagradost.cloudstream3.utils.Coroutines.atomicListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TmdbProviderAvailabilityTest {

    private val originalApis = mutableListOf<MainAPI>()

    private class MockTmdbApi : MainAPI() {
        override var name = "TMDB"
        override var mainUrl = "https://api.themoviedb.org"
        override val providerType = ProviderType.MetaProvider
        override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)

        override suspend fun load(url: String) = newMovieLoadResponse("Inception", url, TvType.Movie, "meta:inception") {
            this.year = 2010
        }
    }

    private class MockStreamingApi(
        override var name: String = "MockStreamingProvider",
        private val searchResultNames: List<String> = listOf("Inception (2010)", "Batman Begins")
    ) : MainAPI() {
        override var mainUrl = "https://mockstream.example.com"
        override val supportedTypes = setOf(TvType.Movie)

        override suspend fun search(query: String, page: Int): SearchResponseList {
            val list = searchResultNames.map { title ->
                val movie = MovieSearchResponse(title, "$mainUrl/$title", name, TvType.Movie)
                if (title.contains("2010")) movie.year = 2010
                movie
            }
            return list.toNewSearchResponseList()
        }

        override suspend fun load(url: String) = newMovieLoadResponse("Inception", url, TvType.Movie, "stream:inception") {
            this.year = 2010
        }
    }

    private class FailingMockApi : MainAPI() {
        override var name = "FailingProvider"
        override var mainUrl = "https://failing.example.com"
        override val supportedTypes = setOf(TvType.Movie)

        override suspend fun search(query: String, page: Int): SearchResponseList {
            throw RuntimeException("Network timeout simulation")
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        APIHolder.apis.withLock {
            originalApis.clear()
            originalApis.addAll(APIHolder.apis.toList())
            APIHolder.apis = atomicListOf()
        }
    }

    @After
    fun tearDown() {
        APIHolder.apis.withLock {
            APIHolder.apis = atomicListOf()
            for (api in originalApis) {
                APIHolder.addPluginMapping(api)
            }
        }
        Dispatchers.resetMain()
    }

    private fun waitForState(viewModel: ResultViewModel, timeoutMs: Long = 3000) {
        val start = System.currentTimeMillis()
        Thread.sleep(50)
        while ((viewModel.state.isLoading || viewModel.state.isSearchingProviders) && (System.currentTimeMillis() - start) < timeoutMs) {
            Thread.sleep(25)
        }
    }

    @Test
    fun testTmdbItemDetectionAndAvailabilityMatching() = runBlocking {
        val tmdbApi = MockTmdbApi()
        val streamApi = MockStreamingApi()

        APIHolder.addPluginMapping(tmdbApi)
        APIHolder.addPluginMapping(streamApi)

        val viewModel = ResultViewModel()

        // Load TMDB item
        viewModel.load(url = "https://api.themoviedb.org/3/movie/27205", apiName = "TMDB")
        waitForState(viewModel)

        // 1. TMDB metadata load verification
        assertTrue(viewModel.state.isTmdbItem, "Should identify loaded item as TMDB item")
        assertEquals("Inception", viewModel.state.currentResponse?.name)

        // 2. Provider availability search verification
        assertFalse(viewModel.state.isSearchingProviders, "Provider search should be finished")
        assertEquals(1, viewModel.state.availableProviders.size, "Should find exactly 1 matching provider")

        val match = viewModel.state.availableProviders.first()
        assertEquals("MockStreamingProvider", match.providerName)
        assertEquals("Inception (2010)", match.matchedTitle)
        assertEquals(2010, match.year)
        assertTrue(match.matchConfidence >= 0.85f, "Match confidence should be high")

        viewModel.dispose()
    }

    @Test
    fun testNoMatchingProvidersFound() = runBlocking {
        val tmdbApi = MockTmdbApi()
        val unrelatedApi = MockStreamingApi(
            name = "AnimeProvider",
            searchResultNames = listOf("Naruto Shippuden", "One Piece")
        )

        APIHolder.addPluginMapping(tmdbApi)
        APIHolder.addPluginMapping(unrelatedApi)

        val viewModel = ResultViewModel()
        viewModel.load(url = "https://api.themoviedb.org/3/movie/27205", apiName = "TMDB")
        waitForState(viewModel)

        assertTrue(viewModel.state.isTmdbItem)
        assertFalse(viewModel.state.isSearchingProviders)
        assertTrue(viewModel.state.availableProviders.isEmpty(), "Available providers should be empty when no candidate matches")

        viewModel.dispose()
    }

    @Test
    fun testGracefulHandlingOfFailingProviders() = runBlocking {
        val tmdbApi = MockTmdbApi()
        val failingApi = FailingMockApi()
        val healthyApi = MockStreamingApi()

        APIHolder.addPluginMapping(tmdbApi)
        APIHolder.addPluginMapping(failingApi)
        APIHolder.addPluginMapping(healthyApi)

        val viewModel = ResultViewModel()
        viewModel.load(url = "https://api.themoviedb.org/3/movie/27205", apiName = "TMDB")
        waitForState(viewModel)

        assertTrue(viewModel.state.isTmdbItem)
        assertFalse(viewModel.state.isSearchingProviders)
        // Healthy provider should still succeed even though failing provider threw an exception
        assertEquals(1, viewModel.state.availableProviders.size)
        assertEquals("MockStreamingProvider", viewModel.state.availableProviders.first().providerName)

        viewModel.dispose()
    }
}
