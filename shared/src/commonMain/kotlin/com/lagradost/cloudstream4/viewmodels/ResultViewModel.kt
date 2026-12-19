package com.lagradost.cloudstream4.viewmodels

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.EpisodeResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SeasonData
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.ProviderType
import com.lagradost.cloudstream4.core.APIRepository
import com.lagradost.cloudstream4.utils.ProviderTitleMatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ProviderAvailabilityMatch(
    val providerName: String,
    val providerApiName: String,
    val searchResponse: SearchResponse,
    val status: String = "Possible match",
    val matchConfidence: Float = 1.0f,
    val matchedTitle: String = searchResponse.name,
    val year: Int? = null,
) {
    // Preserve ambiguous numeric suffixes. Only surface an explicit season marker.
    val seasonLabel: String?
        get() = seasonPattern.find(matchedTitle)?.groupValues?.get(1)?.let { "Season $it" }

    private companion object {
        val seasonPattern = Regex("""(?i)(?:^|[\s(\[-])(?:season|s|الموسم|موسم)\s*([0-9٠-٩]{1,3})(?![0-9٠-٩])""")
    }
}

data class SeasonItem(
    val season: Int,
    val name: String,
    val episodeCount: Int,
    val displaySeason: Int? = null,
)

data class ResultUiState(
    val currentResponse: LoadResponse? = null,
    val allEpisodes: List<Episode> = emptyList(),
    val availableSeasons: List<Int> = emptyList(),
    val availableSeasonItems: List<SeasonItem> = emptyList(),
    val selectedSeason: Int = 1,
    val filteredEpisodes: List<Episode> = emptyList(),
    val availableDubStatus: List<DubStatus> = emptyList(),
    val selectedDubStatus: DubStatus? = null,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,

    // Link extraction state
    val isExtractingLinks: Boolean = false,
    val extractedLinks: List<ExtractorLink> = emptyList(),
    val extractedSubs: List<SubtitleFile> = emptyList(),
    val selectedEpisodeForExtraction: Episode? = null,
    val linkExtractionError: String? = null,

    // TMDB Provider Availability state
    val isSearchingProviders: Boolean = false,
    val availableProviders: List<ProviderAvailabilityMatch> = emptyList(),
    val providerSearchError: String? = null,
    val isTmdbItem: Boolean = false,
)

class ResultViewModel(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
) {
    var state by mutableStateOf(ResultUiState())
        private set

    private var loadJob: Job? = null
    private var extractJob: Job? = null
    private var providerSearchJob: Job? = null
    private val responseCache = mutableMapOf<String, LoadResponse>()

    private data class ParsedEpisodesData(
        val episodes: List<Episode>,
        val availableDubs: List<DubStatus>,
        val selectedDub: DubStatus?,
    )

    private fun parseEpisodes(response: LoadResponse): ParsedEpisodesData {
        return when (response) {
            is TvSeriesLoadResponse -> ParsedEpisodesData(
                episodes = response.episodes,
                availableDubs = emptyList(),
                selectedDub = null
            )
            is AnimeLoadResponse -> {
                val dubMap = response.episodes
                val dubs = dubMap.keys.filter { (dubMap[it] ?: emptyList()).isNotEmpty() }
                val selDub = if (dubs.contains(DubStatus.Subbed)) DubStatus.Subbed else dubs.firstOrNull()
                val eps = if (selDub != null) dubMap[selDub] ?: emptyList() else emptyList()
                ParsedEpisodesData(
                    episodes = eps,
                    availableDubs = dubs,
                    selectedDub = selDub
                )
            }
            else -> ParsedEpisodesData(
                episodes = emptyList(),
                availableDubs = emptyList(),
                selectedDub = null
            )
        }
    }

    private fun buildSeasonItems(episodes: List<Episode>, response: LoadResponse?): List<SeasonItem> {
        val seasonNames = (response as? EpisodeResponse)?.seasonNames
        val distinctSeasons = if (episodes.isNotEmpty()) {
            episodes.map { it.season ?: 1 }.distinct().sorted()
        } else {
            seasonNames?.map { it.season }?.distinct()?.sorted()?.ifEmpty { listOf(1) } ?: listOf(1)
        }

        return distinctSeasons.map { seasonNum ->
            val seasonData = seasonNames?.firstOrNull { it.season == seasonNum }
            val count = episodes.count { (it.season ?: 1) == seasonNum }
            val customName = seasonData?.name?.trim()?.takeIf { it.isNotBlank() }
            val displayName = when {
                customName != null && seasonData.displaySeason == null -> customName
                customName != null -> "Season ${seasonData.displaySeason ?: seasonNum}: $customName"
                seasonNum == 0 -> "Specials"
                else -> "Season ${seasonData?.displaySeason ?: seasonNum}"
            }
            SeasonItem(
                season = seasonNum,
                name = displayName,
                episodeCount = count,
                displaySeason = seasonData?.displaySeason
            )
        }
    }

    fun dispose() {
        loadJob?.cancel()
        extractJob?.cancel()
        providerSearchJob?.cancel()
        responseCache.clear()
    }

    fun load(searchResponse: SearchResponse) {
        load(url = searchResponse.url, apiName = searchResponse.apiName)
    }

    fun load(url: String, apiName: String) {
        loadJob?.cancel()
        extractJob?.cancel()
        providerSearchJob?.cancel()

        val cached = responseCache[url]
        if (cached != null) {
            val parsed = parseEpisodes(cached)
            val episodesList = parsed.episodes
            val seasonItems = buildSeasonItems(episodesList, cached)
            val seasons = seasonItems.map { it.season }
            val defaultSeason = if (seasons.contains(1)) 1 else seasons.firstOrNull() ?: 1
            val isTmdb = cached.apiName.equals("TMDB", ignoreCase = true) ||
                    APIHolder.getApiFromNameNull(cached.apiName)?.providerType == ProviderType.MetaProvider

            state = state.copy(
                isLoading = false,
                errorMessage = null,
                currentResponse = cached,
                allEpisodes = episodesList,
                availableSeasons = seasons,
                availableSeasonItems = seasonItems,
                selectedSeason = defaultSeason,
                filteredEpisodes = if (seasons.isEmpty()) episodesList else episodesList.filter { (it.season ?: 1) == defaultSeason },
                availableDubStatus = parsed.availableDubs,
                selectedDubStatus = parsed.selectedDub,
                isExtractingLinks = false,
                extractedLinks = emptyList(),
                extractedSubs = emptyList(),
                isSearchingProviders = false,
                availableProviders = emptyList(),
                providerSearchError = null,
                isTmdbItem = isTmdb
            )
            if (isTmdb) {
                searchProviderAvailability(cached)
            }
            return
        }

        loadJob = scope.launch {
            state = state.copy(
                isLoading = true,
                errorMessage = null,
                currentResponse = null,
                allEpisodes = emptyList(),
                availableSeasons = emptyList(),
                availableSeasonItems = emptyList(),
                filteredEpisodes = emptyList(),
                availableDubStatus = emptyList(),
                selectedDubStatus = null,
                isExtractingLinks = false,
                extractedLinks = emptyList(),
                extractedSubs = emptyList(),
                isSearchingProviders = false,
                availableProviders = emptyList(),
                providerSearchError = null,
                isTmdbItem = false
            )

            val api = APIHolder.getApiFromNameNull(apiName)
            if (api == null) {
                state = state.copy(
                    isLoading = false,
                    errorMessage = "Provider '$apiName' is not registered or loaded"
                )
                return@launch
            }

            val repo = APIRepository(api)
            try {
                val result = withContext(Dispatchers.IO) {
                    repo.load(url)
                }

                when (result) {
                    is Resource.Success -> {
                        val response = result.value
                        println("[ResultViewModel] Successfully loaded: '${response.name}'")
                        val parsed = parseEpisodes(response)
                        val episodesList = parsed.episodes
                        val seasonItems = buildSeasonItems(episodesList, response)
                        val seasons = seasonItems.map { it.season }
                        val defaultSeason = if (seasons.contains(1)) 1 else seasons.firstOrNull() ?: 1
                        val filtered = episodesList.filter { (it.season ?: 1) == defaultSeason }
                        responseCache[url] = response
                        val isTmdb = response.apiName.equals("TMDB", ignoreCase = true) ||
                                api.providerType == ProviderType.MetaProvider

                        state = state.copy(
                            currentResponse = response,
                            allEpisodes = episodesList,
                            availableSeasons = seasons,
                            availableSeasonItems = seasonItems,
                            selectedSeason = defaultSeason,
                            filteredEpisodes = filtered,
                            availableDubStatus = parsed.availableDubs,
                            selectedDubStatus = parsed.selectedDub,
                            isLoading = false,
                            errorMessage = null,
                            isTmdbItem = isTmdb
                        )

                        if (isTmdb) {
                            searchProviderAvailability(response)
                        }
                    }
                    is Resource.Failure -> {
                        state = state.copy(
                            isLoading = false,
                            errorMessage = result.errorString ?: "Failed to load details from $apiName"
                        )
                    }
                    is Resource.Loading -> {
                        state = state.copy(isLoading = true)
                    }
                }
            } catch (t: Throwable) {
                state = state.copy(
                    isLoading = false,
                    errorMessage = t.message ?: "Failed to load item"
                )
            }
        }
    }

    fun selectDubStatus(status: DubStatus) {
        val anime = state.currentResponse as? AnimeLoadResponse ?: return
        val episodesForDub = anime.episodes[status] ?: return
        val seasonItems = buildSeasonItems(episodesForDub, anime)
        val seasons = seasonItems.map { it.season }
        val targetSeason = if (seasons.contains(state.selectedSeason)) {
            state.selectedSeason
        } else {
            if (seasons.contains(1)) 1 else seasons.firstOrNull() ?: 1
        }
        val filtered = episodesForDub.filter { (it.season ?: 1) == targetSeason }

        state = state.copy(
            selectedDubStatus = status,
            allEpisodes = episodesForDub,
            availableSeasons = seasons,
            availableSeasonItems = seasonItems,
            selectedSeason = targetSeason,
            filteredEpisodes = filtered
        )
    }

    fun selectSeason(season: Int) {
        val filtered = state.allEpisodes.filter { (it.season ?: 1) == season }
        state = state.copy(
            selectedSeason = season,
            filteredEpisodes = filtered
        )
    }

    fun extractLinks(
        episode: Episode? = null,
        onComplete: ((List<ExtractorLink>, List<SubtitleFile>) -> Unit)? = null
    ) {
        extractJob?.cancel()
        val response = state.currentResponse ?: return
        val api = APIHolder.getApiFromNameNull(response.apiName) ?: return
        val repo = APIRepository(api)

        val targetData = episode?.data ?: (response as? MovieLoadResponse)?.dataUrl ?: response.url

        extractJob = scope.launch {
            state = state.copy(
                isExtractingLinks = true,
                extractedLinks = emptyList(),
                extractedSubs = emptyList(),
                selectedEpisodeForExtraction = episode,
                linkExtractionError = null
            )

            val linksList = mutableListOf<ExtractorLink>()
            val subsList = mutableListOf<SubtitleFile>()

            try {
                withContext(Dispatchers.IO) {
                    repo.loadLinks(
                        data = targetData,
                        isCasting = false,
                        subtitleCallback = { sub ->
                            subsList.add(sub)
                            scope.launch(Dispatchers.Main) {
                                state = state.copy(extractedSubs = subsList.toList())
                            }
                        },
                        callback = { link ->
                            linksList.add(link)
                            scope.launch(Dispatchers.Main) {
                                state = state.copy(extractedLinks = linksList.toList())
                            }
                        }
                    )
                }

                state = state.copy(
                    isExtractingLinks = false,
                    extractedLinks = linksList.toList(),
                    extractedSubs = subsList.toList(),
                    linkExtractionError = if (linksList.isEmpty()) "No streamable links found" else null
                )

                onComplete?.invoke(linksList.toList(), subsList.toList())
            } catch (_: CancellationException) {
                state = state.copy(isExtractingLinks = false)
            } catch (t: Throwable) {
                state = state.copy(
                    isExtractingLinks = false,
                    linkExtractionError = t.message ?: "Failed to extract links"
                )
            }
        }
    }

    fun cancelLinkExtraction() {
        extractJob?.cancel()
        state = state.copy(isExtractingLinks = false)
    }

    fun recordExtraction(media: SearchResponse, child: ResultUiState) {
        val status = when {
            state.currentResponse is MovieLoadResponse && child.currentResponse is MovieLoadResponse &&
                ProviderTitleMatcher.likelyExcerpt(state.currentResponse?.duration, child.currentResponse.duration) -> "Possible excerpt"
            child.extractedLinks.isNotEmpty() -> "Sources Found"
            child.linkExtractionError != null || child.errorMessage != null -> "Failed"
            else -> return
        }
        state = state.copy(availableProviders = state.availableProviders.map {
            if (it.searchResponse.apiName == media.apiName && it.searchResponse.url == media.url)
                it.copy(status = status) else it
        })
    }

    fun searchProviderAvailability(response: LoadResponse) {
        providerSearchJob?.cancel()
        providerSearchJob = scope.launch {
            state = state.copy(
                isSearchingProviders = true,
                availableProviders = emptyList(),
                providerSearchError = null
            )

            val query = response.name
            if (query.isBlank()) {
                state = state.copy(isSearchingProviders = false)
                return@launch
            }

            val targetApis = APIHolder.apis.withLock {
                APIHolder.apis.filter { candidateApi ->
                    !candidateApi.name.equals("TMDB", ignoreCase = true) &&
                            candidateApi.providerType != ProviderType.MetaProvider
                }
            }

            if (targetApis.isEmpty()) {
                state = state.copy(
                    isSearchingProviders = false,
                    availableProviders = emptyList()
                )
                return@launch
            }

            try {
                val matches = withContext(Dispatchers.IO) {
                    targetApis.map { api ->
                        async {
                            try {
                                val repo = APIRepository(api)
                                val searchRes = repo.search(query, page = 1)
                                if (searchRes is Resource.Success) {
                                    val candidateItems = searchRes.value.items
                                    val anime = response as? AnimeLoadResponse
                                    val aliases = listOfNotNull(query, anime?.engName, anime?.japName)
                                        .filter { it.isNotBlank() }.distinct()
                                    val bestMatch = aliases.mapNotNull { title -> ProviderTitleMatcher.findBestMatch(
                                        targetTitle = title,
                                        targetYear = response.year,
                                        targetType = response.type,
                                        candidates = candidateItems
                                    ) }.maxByOrNull { it.confidence }
                                    if (bestMatch != null) {
                                        ProviderAvailabilityMatch(
                                            providerName = api.name,
                                            providerApiName = api.name,
                                            searchResponse = bestMatch.candidate,
                                            matchConfidence = bestMatch.confidence,
                                            matchedTitle = bestMatch.candidate.name,
                                            year = bestMatch.extractedYear
                                        )
                                    } else null
                                } else null
                            } catch (_: Throwable) {
                                null
                            }
                        }
                    }.awaitAll().filterNotNull().sortedByDescending { it.matchConfidence }
                }

                state = state.copy(
                    isSearchingProviders = false,
                    availableProviders = matches,
                    providerSearchError = null
                )
            } catch (_: CancellationException) {
                state = state.copy(isSearchingProviders = false)
            } catch (t: Throwable) {
                state = state.copy(
                    isSearchingProviders = false,
                    providerSearchError = t.message ?: "Failed searching providers"
                )
            }
        }
    }

    fun clear() {
        loadJob?.cancel()
        extractJob?.cancel()
        providerSearchJob?.cancel()
        state = ResultUiState()
    }
}
