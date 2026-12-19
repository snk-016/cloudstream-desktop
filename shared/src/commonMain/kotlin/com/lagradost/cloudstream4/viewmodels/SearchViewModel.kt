package com.lagradost.cloudstream4.viewmodels

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import java.net.SocketException
import com.lagradost.cloudstream4.core.APIRepository
import com.lagradost.cloudstream4.plugins.PluginEventManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class SearchUiState(
    val query: String = "",
    val selectedApi: MainAPI? = null,
    val selectedTypeFilter: SearchContentTypeFilter = SearchContentTypeFilter.ALL,
    val availableApis: List<MainAPI> = emptyList(),
    val rawResults: List<SearchResponse> = emptyList(),
    val results: List<SearchResponse> = emptyList(),
    val isSearching: Boolean = false,
    val partialMessage: String? = null,
    val errorMessage: String? = null,
    val searchHistory: List<SearchHistoryItem> = emptyList(),
)

class SearchViewModel(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    private val historyProvider: SearchHistoryProvider? = InMemorySearchHistoryProvider(),
    private val providerTimeoutMs: Long = DEFAULT_PROVIDER_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    companion object {
        const val DEFAULT_PROVIDER_TIMEOUT_MS = 10_000L
    }
    var state by mutableStateOf(SearchUiState())
        private set

    private var debounceJob: Job? = null
    private var generation = 0L
    private var searchJob: Job? = null
    private val pluginListener: () -> Unit = {
        refreshApis()
    }

    init {
        refreshApis()
        refreshHistory()
        PluginEventManager.addListener(pluginListener)
    }

    fun dispose() {
        PluginEventManager.removeListener(pluginListener)
        debounceJob?.cancel()
        searchJob?.cancel()
    }

    fun refreshHistory() {
        val history = historyProvider?.getHistory() ?: emptyList()
        state = state.copy(searchHistory = history)
    }

    fun addHistoryQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.length >= 2) {
            historyProvider?.addQuery(trimmed)
            refreshHistory()
        }
    }

    fun removeHistoryItem(query: String) {
        historyProvider?.removeQuery(query)
        refreshHistory()
    }

    fun clearHistory() {
        historyProvider?.clearHistory()
        refreshHistory()
    }

    fun selectHistoryQuery(query: String) {
        onQueryChange(query)
        executeSearch(query)
    }

    fun selectTypeFilter(filter: SearchContentTypeFilter) {
        if (state.selectedTypeFilter == filter) return
        val filtered = filterResults(state.rawResults, filter)
        state = state.copy(
            selectedTypeFilter = filter,
            results = filtered,
        )
    }

    private fun filterResults(list: List<SearchResponse>, filter: SearchContentTypeFilter): List<SearchResponse> {
        if (filter == SearchContentTypeFilter.ALL) return list
        return list.filter { filter.matches(it.type) }
    }

    fun refreshApis() {
        val apis = APIHolder.apis.withLock {
            APIHolder.apis.toList().sortedWith(compareBy({ !it.name.equals("TMDB", ignoreCase = true) }, { it.name.lowercase() }))
        }

        val currentSelected = state.selectedApi
        val newSelected = if (currentSelected == null) {
            null
        } else {
            // 1. Preserve exact same instance if still valid
            val exactMatch = apis.firstOrNull { it === currentSelected }
            if (exactMatch != null) {
                exactMatch
            } else {
                // 2. If updated/replaced, swap with new instance (same name or mainUrl); otherwise safely clear (null)
                apis.firstOrNull { it.name == currentSelected.name || it.mainUrl == currentSelected.mainUrl }
            }
        }

        val selectionChanged = (currentSelected !== newSelected)

        state = state.copy(
            availableApis = apis,
            selectedApi = newSelected
        )

        // Only re-execute search if the selection changed (e.g. was uninstalled or replaced) and a query was active
        if (selectionChanged && state.query.isNotBlank()) {
            executeSearch(state.query, force = true, recordHistory = false)
        }
    }

    fun selectApi(api: MainAPI?) {
        if (state.selectedApi === api) return
        state = state.copy(selectedApi = api)
        if (state.query.isNotBlank()) {
            executeSearch(force = true, recordHistory = false)
        }
    }

    fun onQueryChange(newQuery: String) {
        generation++
        debounceJob?.cancel()
        searchJob?.cancel()
        state = state.copy(query = newQuery, rawResults = emptyList(), results = emptyList(),
            isSearching = newQuery.isNotBlank(), errorMessage = null, partialMessage = null)
        if (newQuery.isBlank()) return
        val revision = generation
        debounceJob = scope.launch {
            delay(400)
            if (generation == revision) executeSearch(newQuery, force = true, recordHistory = false)
        }
    }

    fun executeSearch(query: String = state.query, force: Boolean = false, recordHistory: Boolean = true) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return
        if (recordHistory) addHistoryQuery(cleanQuery)
        if (!force && state.query == query && searchJob?.isActive == true) return
        val revision = ++generation
        debounceJob?.cancel()
        searchJob?.cancel()
        state = state.copy(query = query, isSearching = true, errorMessage = null,
            partialMessage = null, rawResults = emptyList(), results = emptyList())
        searchJob = scope.launch {
            if (revision != generation) return@launch
            val targets = if (state.selectedApi != null) {
                listOf(state.selectedApi!!)
            } else {
                APIHolder.apis.withLock { APIHolder.apis.toList() }
            }

            if (targets.isEmpty()) {
                state = state.copy(
                    isSearching = false,
                    rawResults = emptyList(),
                    results = emptyList(),
                    errorMessage = "No providers available to search"
                )
                return@launch
            }

            val accumulatedRaw = mutableListOf<SearchResponse>()
            val seenUrls = mutableSetOf<String>()

            var network = 0
            var failures = 0
            try {
                searchProvidersProgressive(targets, cleanQuery).collect { outcome ->
                    if (revision != generation) return@collect
                    if (outcome.failure != null) failures++
                    if (outcome.failure == Failure.NETWORK) network++
                    val providerItems = outcome.items
                    if (providerItems.isNotEmpty()) {
                        var added = false
                        for (item in providerItems) {
                            if (seenUrls.add(item.url)) {
                                accumulatedRaw.add(item)
                                added = true
                            }
                        }
                        if (added) {
                            val currentRaw = accumulatedRaw.toList()
                            val filtered = filterResults(currentRaw, state.selectedTypeFilter)
                            state = state.copy(
                                rawResults = currentRaw,
                                results = filtered,
                                errorMessage = null
                            )
                        }
                    }
                }

                if (revision != generation) return@launch
                val issue = when {
                    failures == 0 -> null
                    network == failures -> "Network request failed or timed out."
                    network > 0 -> "Network and provider requests failed."
                    else -> "Provider search failed."
                }
                val finalRaw = accumulatedRaw.toList()
                val filtered = filterResults(finalRaw, state.selectedTypeFilter)

                state = state.copy(
                    isSearching = false,
                    rawResults = finalRaw,
                    results = filtered,
                    errorMessage = issue.takeIf { failures == targets.size },
                    partialMessage = if (failures in 1 until targets.size)
                        "Partial results • $failures of ${targets.size} failed. $issue" else null
                )
            } catch (e: CancellationException) {
                // Cooperative cancellation when a new query arrives or user cancels
                throw e
            } catch (t: Throwable) {
                if (revision != generation) return@launch
                state = state.copy(
                    isSearching = false,
                    errorMessage = "Search failed"
                )
            }
        }
    }

    private enum class Failure { NETWORK, PROVIDER }
    private data class Outcome(val items: List<SearchResponse> = emptyList(), val failure: Failure? = null)

    private fun searchProvidersProgressive(targets: List<MainAPI>, query: String): Flow<Outcome> = channelFlow {
        for (api in targets) {
            launch(ioDispatcher) {
                // Inspect the original exception before safeApiCall flattens provider and transport errors.
                val outcome = try {
                    withTimeoutOrNull(minOf(providerTimeoutMs, APIRepository.getTimeout(api.searchTimeoutMs))) {
                        api.search(query, 1)?.let { Outcome(it.items) } ?: Outcome(failure = Failure.PROVIDER)
                    } ?: Outcome(failure = Failure.NETWORK)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    val network = e is SocketException || e is java.net.SocketTimeoutException ||
                        e is java.net.UnknownHostException || e is javax.net.ssl.SSLException
                    Outcome(failure = if (network) Failure.NETWORK else Failure.PROVIDER)
                }
                send(outcome)
            }
        }
    }

    fun clear() {
        generation++
        debounceJob?.cancel()
        searchJob?.cancel()
        state = state.copy(
            query = "",
            rawResults = emptyList(),
            results = emptyList(),
            isSearching = false,
            partialMessage = null, errorMessage = null
        )
    }
}
