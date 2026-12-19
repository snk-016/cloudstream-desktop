package com.lagradost.cloudstream4.viewmodels

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream4.core.APIRepository
import com.lagradost.cloudstream4.plugins.PluginEventManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Built-in sentinel object representing the "None" provider option.
 * Strictly reproduces original CloudStream Android semantics:
 * Disables dynamic provider home feed while preserving Continue Watching and Bookmarks.
 */
object NoneApi : MainAPI() {
    override var name = "None"
    override val supportedTypes = emptySet<TvType>()
    override var lang = ""
    override var hasMainPage = false
}

/**
 * Built-in sentinel object representing the "Random" provider option.
 * Selects a random provider from currently available providers.
 */
object RandomApi : MainAPI() {
    override var name = "Random"
    override val supportedTypes = emptySet<TvType>()
    override var lang = ""
    override var hasMainPage = false
}

data class HomeUiState(
    val currentApi: MainAPI? = null,
    val availableApis: List<MainAPI> = emptyList(),
    val homeSections: List<HomePageList> = emptyList(),
    val featuredItem: SearchResponse? = null,
    val featuredItems: List<SearchResponse> = emptyList(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val pinnedProviders: Set<String> = emptySet(),
    val isNoneSelected: Boolean = false,
    val isRandomSelected: Boolean = false,
)

class HomeViewModel(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    private val settings: AppSettings? = null
) {
    var state by mutableStateOf(HomeUiState())
        private set

    private var currentJob: Job? = null
    private val pluginListener: () -> Unit = {
        refreshApisAndLoad(forceReload = false)
    }

    init {
        refreshApisAndLoad(forceReload = false)
        PluginEventManager.addListener(pluginListener)
    }

    fun dispose() {
        PluginEventManager.removeListener(pluginListener)
        currentJob?.cancel()
    }

    fun refreshApisAndLoad(forceReload: Boolean = false) {
        val apis = APIHolder.apis.withLock {
            APIHolder.apis
                .filter { it.hasMainPage && it.name != "None" && it.name != "Random" }
                .sortedWith(compareBy({ !it.name.equals("TMDB", ignoreCase = true) }, { it.name.lowercase() }))
        }

        val savedPref = settings?.provider?.currentHomePage?.get()?.trim() ?: ""
        val pinned = settings?.provider?.pinnedProviders?.get() ?: emptySet()

        var isNone = false
        var isRandom = false
        var targetApi: MainAPI? = null

        if (savedPref.equals("None", ignoreCase = true)) {
            isNone = true
            targetApi = NoneApi
        } else if (savedPref.equals("Random", ignoreCase = true)) {
            isRandom = true
            targetApi = if (apis.isNotEmpty()) apis.random() else null
        } else if (savedPref.isNotEmpty()) {
            targetApi = apis.firstOrNull { it.name.equals(savedPref, ignoreCase = true) }
                ?: apis.firstOrNull { it.name.equals("TMDB", ignoreCase = true) }
                ?: apis.firstOrNull()
        } else {
            if (state.isNoneSelected) {
                isNone = true
                targetApi = NoneApi
            } else if (state.isRandomSelected) {
                isRandom = true
                targetApi = if (state.currentApi != null && apis.any { it.name == state.currentApi?.name }) {
                    apis.firstOrNull { it.name == state.currentApi?.name }
                } else if (apis.isNotEmpty()) {
                    apis.random()
                } else {
                    null
                }
            } else if (state.currentApi != null) {
                val current = state.currentApi
                val exactMatch = apis.firstOrNull { it === current }
                val updatedMatch = apis.firstOrNull { it.name == current?.name || it.mainUrl == current?.mainUrl }
                targetApi = exactMatch ?: updatedMatch ?: apis.firstOrNull { it.name.equals("TMDB", ignoreCase = true) } ?: apis.firstOrNull()
            } else {
                targetApi = apis.firstOrNull { it.name.equals("TMDB", ignoreCase = true) } ?: apis.firstOrNull()
            }
        }

        val instanceChanged = (state.currentApi !== targetApi || state.isNoneSelected != isNone || state.isRandomSelected != isRandom)
        val shouldReload = forceReload || instanceChanged

        state = state.copy(
            availableApis = apis,
            currentApi = targetApi,
            pinnedProviders = pinned,
            isNoneSelected = isNone,
            isRandomSelected = isRandom,
            homeSections = if (targetApi == null || isNone) emptyList() else state.homeSections,
            featuredItem = if (targetApi == null || isNone) null else state.featuredItem,
            featuredItems = if (targetApi == null || isNone) emptyList() else state.featuredItems,
            isLoading = if (isNone || targetApi == null) false else state.isLoading,
            errorMessage = when {
                targetApi == null && apis.isEmpty() && !isNone -> "No providers available"
                isNone || targetApi == null || shouldReload -> null
                else -> state.errorMessage
            }
        )

        if (isNone || targetApi == null) {
            currentJob?.cancel()
        } else if (targetApi != null && shouldReload) {
            loadHome(targetApi)
        }
    }

    fun selectApi(api: MainAPI) {
        if (api === NoneApi || api.name.equals("None", ignoreCase = true)) {
            currentJob?.cancel()
            settings?.provider?.currentHomePage?.set("None")
            state = state.copy(
                currentApi = NoneApi,
                isNoneSelected = true,
                isRandomSelected = false,
                homeSections = emptyList(),
                featuredItem = null,
                featuredItems = emptyList(),
                isLoading = false,
                errorMessage = null
            )
        } else if (api === RandomApi || api.name.equals("Random", ignoreCase = true)) {
            settings?.provider?.currentHomePage?.set("Random")
            val randomTarget = if (state.availableApis.isNotEmpty()) state.availableApis.random() else null
            state = state.copy(
                currentApi = randomTarget,
                isNoneSelected = false,
                isRandomSelected = true,
                homeSections = emptyList(),
                featuredItem = null,
                featuredItems = emptyList(),
                isLoading = randomTarget != null,
                errorMessage = if (randomTarget == null) "No providers available" else null
            )
            if (randomTarget != null) {
                loadHome(randomTarget)
            } else {
                currentJob?.cancel()
            }
        } else {
            settings?.provider?.currentHomePage?.set(api.name)
            if (state.currentApi?.name == api.name && state.homeSections.isNotEmpty() && !state.isNoneSelected && !state.isRandomSelected) return
            state = state.copy(
                currentApi = api,
                isNoneSelected = false,
                isRandomSelected = false
            )
            loadHome(api)
        }
    }

    fun togglePinProvider(providerName: String) {
        val currentPinned = state.pinnedProviders.toMutableSet()
        if (currentPinned.contains(providerName)) {
            currentPinned.remove(providerName)
        } else {
            currentPinned.add(providerName)
        }
        state = state.copy(pinnedProviders = currentPinned)
        settings?.provider?.pinnedProviders?.set(currentPinned)
    }

    fun loadHome(api: MainAPI) {
        if (api === NoneApi || api.name.equals("None", ignoreCase = true)) {
            currentJob?.cancel()
            state = state.copy(
                homeSections = emptyList(),
                featuredItem = null,
                featuredItems = emptyList(),
                isLoading = false,
                errorMessage = null
            )
            return
        }

        currentJob?.cancel()
        state = state.copy(isLoading = true, errorMessage = null, homeSections = emptyList(),
            featuredItem = null, featuredItems = emptyList())
        currentJob = scope.launch {
            val repo = APIRepository(api)

            try {
                val result = withContext(Dispatchers.IO) {
                    repo.getMainPage(page = 1)
                }

                when (result) {
                    is Resource.Success -> {
                        val sections = mutableListOf<HomePageList>()
                        val homePages = result.value.filterNotNull()
                        for (hp in homePages) {
                            sections.addAll(hp.items.filter { it.list.isNotEmpty() })
                        }

                        val featuredCandidates = sections.flatMap { it.list }
                            .filter { !it.posterUrl.isNullOrBlank() }
                            .distinctBy { it.url }
                            .take(5)

                        val featured = featuredCandidates.firstOrNull()
                            ?: sections.firstOrNull()?.list?.firstOrNull()

                        state = state.copy(
                            homeSections = sections,
                            featuredItem = featured,
                            featuredItems = if (featuredCandidates.isNotEmpty()) featuredCandidates else listOfNotNull(featured),
                            isLoading = false,
                            errorMessage = null
                        )
                    }
                    is Resource.Failure -> {
                        state = state.copy(
                            isLoading = false,
                            errorMessage = "Provider catalog request failed."
                        )
                    }
                    is Resource.Loading -> {
                        state = state.copy(isLoading = true)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                state = state.copy(
                    isLoading = false,
                    errorMessage = "Could not load the provider catalog."
                )
            }
        }
    }

    fun getRandomItem(): SearchResponse? {
        val allItems = state.homeSections.flatMap { it.list }
        return if (allItems.isNotEmpty()) allItems.random() else null
    }
}
