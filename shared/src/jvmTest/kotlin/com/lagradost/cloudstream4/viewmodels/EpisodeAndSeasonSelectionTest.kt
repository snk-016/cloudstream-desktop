@file:Suppress("DEPRECATION_ERROR")

package com.lagradost.cloudstream4.viewmodels

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SeasonData
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.Coroutines.atomicListOf
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

open class MockResultApi(
    override var name: String,
    override var mainUrl: String = "https://$name.org",
    override val hasMainPage: Boolean = true,
    private val cannedResponse: LoadResponse? = null
) : MainAPI() {
    override suspend fun load(url: String): LoadResponse? {
        return cannedResponse
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class EpisodeAndSeasonSelectionTest {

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

    private fun awaitLoad(vm: ResultViewModel, maxMs: Long = 3000) {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < maxMs) {
            testDispatcher.scheduler.advanceUntilIdle()
            if (!vm.state.isLoading && vm.state.currentResponse != null) break
            Thread.sleep(20)
        }
        testDispatcher.scheduler.advanceUntilIdle()
    }

    @Test
    fun testCustomSeasonNamesFromSeasonData() {
        @Suppress("DEPRECATION_ERROR")
        val series = TvSeriesLoadResponse(
            name = "Attack on Titan",
            url = "https://titan.org/series",
            apiName = "TitanApi",
            type = TvType.TvSeries,
            episodes = listOf(
                Episode(data = "ep1", name = "To You", season = 1, episode = 1),
                Episode(data = "ep2", name = "That Day", season = 1, episode = 2),
                Episode(data = "ep3", name = "Beast Titan", season = 2, episode = 1)
            ),
            seasonNames = listOf(
                SeasonData(season = 1, name = "Fall of Shiganshina", displaySeason = 1),
                SeasonData(season = 2, name = "Clash of the Titans", displaySeason = 2)
            )
        )
        val api = MockResultApi("TitanApi", cannedResponse = series)
        registerApi(api)

        val vm = ResultViewModel(testScope)
        vm.load("https://titan.org/series", "TitanApi")
        awaitLoad(vm)

        val seasonItems = vm.state.availableSeasonItems
        assertEquals(2, seasonItems.size)
        assertEquals("Season 1: Fall of Shiganshina", seasonItems.first { it.season == 1 }.name)
        assertEquals("Season 2: Clash of the Titans", seasonItems.first { it.season == 2 }.name)
        assertEquals(2, seasonItems.first { it.season == 1 }.episodeCount)
        assertEquals(1, seasonItems.first { it.season == 2 }.episodeCount)

        vm.dispose()
    }

    @Test
    fun testSeasonDataWithNullDisplaySeasonUsesCustomNameAlone() {
        @Suppress("DEPRECATION_ERROR")
        val series = TvSeriesLoadResponse(
            name = "Demon Slayer",
            url = "https://ds.org/series",
            apiName = "DsApi",
            type = TvType.TvSeries,
            episodes = listOf(
                Episode(data = "spec1", name = "OVA 1", season = 0, episode = 1),
                Episode(data = "ep1", name = "Cruelty", season = 1, episode = 1)
            ),
            seasonNames = listOf(
                SeasonData(season = 0, name = "Specials & OVAs", displaySeason = null),
                SeasonData(season = 1, name = "Tanjiro Kamado, Unwavering Resolve Arc", displaySeason = null)
            )
        )
        val api = MockResultApi("DsApi", cannedResponse = series)
        registerApi(api)

        val vm = ResultViewModel(testScope)
        vm.load("https://ds.org/series", "DsApi")
        awaitLoad(vm)

        val seasonItems = vm.state.availableSeasonItems
        assertEquals("Specials & OVAs", seasonItems.first { it.season == 0 }.name)
        assertEquals("Tanjiro Kamado, Unwavering Resolve Arc", seasonItems.first { it.season == 1 }.name)

        vm.dispose()
    }

    @Test
    fun testSeasonZeroWithoutCustomNameDefaultsToSpecials() {
        @Suppress("DEPRECATION_ERROR")
        val series = TvSeriesLoadResponse(
            name = "Classic Show",
            url = "https://classic.org/show",
            apiName = "ClassicApi",
            type = TvType.TvSeries,
            episodes = listOf(
                Episode(data = "spec1", name = "Bloopers", season = 0, episode = 1),
                Episode(data = "ep1", name = "Pilot", season = 1, episode = 1)
            ),
            seasonNames = null
        )
        val api = MockResultApi("ClassicApi", cannedResponse = series)
        registerApi(api)

        val vm = ResultViewModel(testScope)
        vm.load("https://classic.org/show", "ClassicApi")
        awaitLoad(vm)

        val season0 = vm.state.availableSeasonItems.first { it.season == 0 }
        val season1 = vm.state.availableSeasonItems.first { it.season == 1 }
        assertEquals("Specials", season0.name)
        assertEquals("Season 1", season1.name)

        vm.dispose()
    }

    @Test
    fun testEpisodeCountsPerSeasonAreAccuratelyCalculated() {
        val eps = (1..7).map { Episode(data = "s1e$it", name = "Ep $it", season = 1, episode = it) } +
                (1..3).map { Episode(data = "s2e$it", name = "Ep $it", season = 2, episode = it) }

        @Suppress("DEPRECATION_ERROR")
        val series = TvSeriesLoadResponse(
            name = "Counts Test",
            url = "https://counts.org/series",
            apiName = "CountsApi",
            type = TvType.TvSeries,
            episodes = eps
        )
        val api = MockResultApi("CountsApi", cannedResponse = series)
        registerApi(api)

        val vm = ResultViewModel(testScope)
        vm.load("https://counts.org/series", "CountsApi")
        awaitLoad(vm)

        val s1 = vm.state.availableSeasonItems.first { it.season == 1 }
        val s2 = vm.state.availableSeasonItems.first { it.season == 2 }
        assertEquals(7, s1.episodeCount)
        assertEquals(3, s2.episodeCount)
        assertEquals(10, vm.state.allEpisodes.size)

        vm.dispose()
    }

    @Test
    fun testSelectSeasonUpdatesFilteredEpisodesAndSelectedSeason() {
        val s1Eps = (1..3).map { Episode(data = "s1e$it", name = "Ep 1-$it", season = 1, episode = it) }
        val s2Eps = (1..4).map { Episode(data = "s2e$it", name = "Ep 2-$it", season = 2, episode = it) }

        @Suppress("DEPRECATION_ERROR")
        val series = TvSeriesLoadResponse(
            name = "Selection Test",
            url = "https://sel.org/series",
            apiName = "SelectionApi",
            type = TvType.TvSeries,
            episodes = s1Eps + s2Eps
        )
        val api = MockResultApi("SelectionApi", cannedResponse = series)
        registerApi(api)

        val vm = ResultViewModel(testScope)
        vm.load("https://sel.org/series", "SelectionApi")
        awaitLoad(vm)

        assertEquals(1, vm.state.selectedSeason)
        assertEquals(3, vm.state.filteredEpisodes.size)

        // Select season 2
        vm.selectSeason(2)
        assertEquals(2, vm.state.selectedSeason)
        assertEquals(4, vm.state.filteredEpisodes.size)
        assertTrue(vm.state.filteredEpisodes.all { it.season == 2 })

        vm.dispose()
    }

    @Test
    fun testAnimeLoadResponseWithDubStatusPopulatesDubStatusesAndEpisodes() {
        val subEps = listOf(
            Episode(data = "sub1", name = "Subbed Ep 1", season = 1, episode = 1),
            Episode(data = "sub2", name = "Subbed Ep 2", season = 1, episode = 2)
        )
        val dubEps = listOf(
            Episode(data = "dub1", name = "Dubbed Ep 1", season = 1, episode = 1),
            Episode(data = "dub2", name = "Dubbed Ep 2", season = 1, episode = 2)
        )

        @Suppress("DEPRECATION_ERROR")
        val anime = AnimeLoadResponse(
            name = "Jujutsu Kaisen",
            url = "https://jjk.org/anime",
            apiName = "AnimeApi",
            type = TvType.Anime,
            episodes = mutableMapOf(
                DubStatus.Subbed to subEps,
                DubStatus.Dubbed to dubEps
            )
        )
        val api = MockResultApi("AnimeApi", cannedResponse = anime)
        registerApi(api)

        val vm = ResultViewModel(testScope)
        vm.load("https://jjk.org/anime", "AnimeApi")
        awaitLoad(vm)

        assertEquals(2, vm.state.availableDubStatus.size)
        assertTrue(vm.state.availableDubStatus.contains(DubStatus.Subbed))
        assertTrue(vm.state.availableDubStatus.contains(DubStatus.Dubbed))
        assertEquals(DubStatus.Subbed, vm.state.selectedDubStatus)
        assertEquals(2, vm.state.filteredEpisodes.size)
        assertEquals("Subbed Ep 1", vm.state.filteredEpisodes.first().name)

        // Switch to Dubbed
        vm.selectDubStatus(DubStatus.Dubbed)
        assertEquals(DubStatus.Dubbed, vm.state.selectedDubStatus)
        assertEquals("Dubbed Ep 1", vm.state.filteredEpisodes.first().name)

        vm.dispose()
    }

    @Test
    fun testDefaultSeasonSelectsSeasonOneOverSpecialsSeasonZero() {
        val eps = listOf(
            Episode(data = "spec1", name = "Special 1", season = 0, episode = 1),
            Episode(data = "s1e1", name = "Episode 1", season = 1, episode = 1)
        )

        @Suppress("DEPRECATION_ERROR")
        val series = TvSeriesLoadResponse(
            name = "Zero Preference Test",
            url = "https://zero.org/series",
            apiName = "ZeroApi",
            type = TvType.TvSeries,
            episodes = eps
        )
        val api = MockResultApi("ZeroApi", cannedResponse = series)
        registerApi(api)

        val vm = ResultViewModel(testScope)
        vm.load("https://zero.org/series", "ZeroApi")
        awaitLoad(vm)

        // Default season must be 1, not Specials (0)
        assertEquals(1, vm.state.selectedSeason)
        assertEquals(1, vm.state.filteredEpisodes.size)
        assertEquals("Episode 1", vm.state.filteredEpisodes.first().name)

        vm.dispose()
    }

    @Test
    fun testEpisodeMetadataMissingFieldsFallbackSafely() {
        val sparseEpisode = Episode(
            data = "sparse_data",
            name = null,
            season = null,
            episode = null,
            posterUrl = null,
            score = null,
            description = null,
            date = null,
            runTime = null
        )

        @Suppress("DEPRECATION_ERROR")
        val series = TvSeriesLoadResponse(
            name = "Sparse Test",
            url = "https://sparse.org/series",
            apiName = "SparseApi",
            type = TvType.TvSeries,
            episodes = listOf(sparseEpisode)
        )
        val api = MockResultApi("SparseApi", cannedResponse = series)
        registerApi(api)

        val vm = ResultViewModel(testScope)
        vm.load("https://sparse.org/series", "SparseApi")
        awaitLoad(vm)

        assertEquals(1, vm.state.filteredEpisodes.size)
        val loadedEp = vm.state.filteredEpisodes.first()
        assertNull(loadedEp.name)
        assertNull(loadedEp.description)
        assertNull(loadedEp.score)
        assertNull(loadedEp.posterUrl)
        assertEquals("sparse_data", loadedEp.data)

        vm.dispose()
    }

    @Test
    fun testMalformedSeasonDataHandledGracefully() {
        @Suppress("DEPRECATION_ERROR")
        val series = TvSeriesLoadResponse(
            name = "Malformed Test",
            url = "https://malformed.org/series",
            apiName = "MalformedApi",
            type = TvType.TvSeries,
            episodes = listOf(
                Episode(data = "ep1", name = "Episode 1", season = 1, episode = 1)
            ),
            seasonNames = listOf(
                SeasonData(season = 1, name = "   ") // Blank name
            )
        )
        val api = MockResultApi("MalformedApi", cannedResponse = series)
        registerApi(api)

        val vm = ResultViewModel(testScope)
        vm.load("https://malformed.org/series", "MalformedApi")
        awaitLoad(vm)

        val item = vm.state.availableSeasonItems.first { it.season == 1 }
        // Blank name must fall back safely to "Season 1"
        assertEquals("Season 1", item.name)

        vm.dispose()
    }

    @Test
    fun testWatchedEpisodeSynchronizationKeyGeneration() {
        val key1 = DesktopLibraryManager.generateEpisodeKey(1, 5, "https://provider.org/watch?ep=5")
        val key2 = DesktopLibraryManager.generateEpisodeKey(1, 5, "https://provider.org/watch?ep=5")
        val key3 = DesktopLibraryManager.generateEpisodeKey(2, 5, "https://provider.org/watch?ep=5")

        assertEquals(key1, key2, "Same episode metadata must generate deterministic identical key")
        assertTrue(key1 != key3, "Different seasons must produce distinct episode keys")
        assertEquals("s1e5", key1, "Key must encode season and episode clearly")
        assertEquals("s2e5", key3, "Season 2 must encode as s2e5")
    }
}
