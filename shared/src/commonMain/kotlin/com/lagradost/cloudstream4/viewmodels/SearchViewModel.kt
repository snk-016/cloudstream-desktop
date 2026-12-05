package com.lagradost.cloudstream4.viewmodels

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.mvvm.Resource
import com.lagradost.cloudstream4.core.APIRepository
import com.lagradost.cloudstream4.plugins.PluginEventManager
import com.lagradost.cloudstream4.verification.*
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
    val errorMessage: String? = null,
    val searchHistory: List<SearchHistoryItem> = emptyList(),
    val verification: List<ProviderVerification> = emptyList(),
    val verificationSummary: VerificationSummary? = null,
)

class SearchViewModel(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
    private val historyProvider: SearchHistoryProvider? = InMemorySearchHistoryProvider(),
    private val providerTimeoutMs: Long = DEFAULT_PROVIDER_TIMEOUT_MS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val verificationController: ProviderVerificationController? = null,
    private val originPolicy: VerificationOriginPolicy = VerificationOriginPolicy()
) {
    companion object {
        const val DEFAULT_PROVIDER_TIMEOUT_MS = 10_000L
    }
    var state by mutableStateOf(SearchUiState())
        private set

    private var debounceJob: Job? = null
    private var searchJob: Job? = null
    private var verificationJob: Job? = null
    private var operationEpoch = 0L
    private val pluginListener: () -> Unit = {
        searchJob?.cancel()
        state = state.copy(isSearching = false)
        cancelVerification()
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
        cancelVerification()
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
            errorMessage = if (filtered.isEmpty() && state.rawResults.isNotEmpty()) {
                "No ${filter.label} found for '${state.query}'"
            } else if (state.rawResults.isEmpty()) state.errorMessage else null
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
            executeSearch(state.query)
        }
    }

    fun selectApi(api: MainAPI?) {
        if (state.selectedApi === api) return
        cancelVerification()
        state = state.copy(selectedApi = api)
        if (state.query.isNotBlank()) {
            executeSearch(state.query)
        }
    }

    fun onQueryChange(newQuery: String) {
        if (newQuery != state.query) {
            searchJob?.cancel()
            state = state.copy(isSearching = false)
            cancelVerification()
        }
        state = state.copy(query = newQuery)
        debounceJob?.cancel()
        if (newQuery.isBlank()) {
            searchJob?.cancel()
            state = state.copy(
                rawResults = emptyList(),
                results = emptyList(),
                isSearching = false,
                errorMessage = null
            )
            return
        }

        debounceJob = scope.launch {
            delay(400) // Debounce typing
            executeSearch(newQuery)
        }
    }

    fun executeSearch(query: String = state.query, force: Boolean = false) {
        val cleanQuery = query.trim()
        if (cleanQuery.isBlank()) return
        debounceJob?.cancel()
        if (!force && state.isSearching && state.query == cleanQuery) return
        searchJob?.cancel()
        cancelVerification()
        val searchEpoch = operationEpoch
        searchJob = scope.launch {
            state = state.copy(
                query = cleanQuery,
                isSearching = true,
                errorMessage = null,
                rawResults = emptyList(),
                results = emptyList()
            )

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
            val issues = mutableListOf<String>()

            try {
                searchProvidersProgressive(targets, cleanQuery).collect { outcome ->
                    if (operationEpoch != searchEpoch || state.query.trim() != cleanQuery) return@collect
                    outcome.origin?.let { origin ->
                        state = state.copy(verification = state.verification + ProviderVerification(outcome.api, origin))
                    }
                    outcome.issue?.let { issues.add(it) }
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

                // Add to search history if query has at least 2 characters
                if (operationEpoch != searchEpoch) return@launch
                addHistoryQuery(cleanQuery)

                val finalRaw = accumulatedRaw.toList()
                val filtered = filterResults(finalRaw, state.selectedTypeFilter)

                state = state.copy(
                    isSearching = false,
                    rawResults = finalRaw,
                    results = filtered,
                    errorMessage = if (finalRaw.isEmpty()) {
                        if (state.verification.isNotEmpty()) null else issues.distinct().takeIf { it.isNotEmpty() }?.joinToString(". ")
                    } else if (filtered.isEmpty()) {
                        "No ${state.selectedTypeFilter.label} found for '$cleanQuery'"
                    } else null
                )
            } catch (e: CancellationException) {
                // Cooperative cancellation when a new query arrives or user cancels
                throw e
            } catch (t: Throwable) {
                state = state.copy(
                    isSearching = false,
                    errorMessage = "Provider request failed"
                )
            }
        }
    }

    private data class ProviderSearchOutcome(
        val api: MainAPI, val items: List<SearchResponse> = emptyList(),
        val origin: String? = null, val issue: String? = null
    )

    private fun searchProvidersProgressive(targets: List<MainAPI>, query: String): Flow<ProviderSearchOutcome> = channelFlow {
        for (api in targets) launch(ioDispatcher) {
            val outcome = try {
                withTimeoutOrNull(providerTimeoutMs) {
                    when (val res = APIRepository(api).search(query, page = 1)) {
                        is Resource.Success -> ProviderSearchOutcome(api, res.value.items)
                        is Resource.Failure -> {
                            val origin = originPolicy.signalOrigin(res.errorString, api.mainUrl)
                            val issue = when {
                                origin != null -> null
                                res.errorString.startsWith(VerificationOriginPolicy.REQUIRED) -> "Provider request failed"
                                originPolicy.signalOrigin(res.errorString, api.mainUrl, VerificationOriginPolicy.DENIED) != null -> "Access denied"
                                originPolicy.signalOrigin(res.errorString, api.mainUrl, VerificationOriginPolicy.NETWORK) != null || res.isNetworkError -> "Network request failed"
                                else -> "Provider request failed"
                            }
                            ProviderSearchOutcome(api, origin = origin, issue = issue)
                        }
                        else -> ProviderSearchOutcome(api, issue = "Provider request failed")
                    }
                } ?: ProviderSearchOutcome(api, issue = "Provider request timed out")
            } catch (e: CancellationException) { throw e }
            catch (_: Throwable) { ProviderSearchOutcome(api, issue = "Provider request failed") }
            send(outcome)
        }
    }

    fun cancelVerification() {
        operationEpoch++
        verificationJob?.cancel()
        verificationJob = null
        verificationController?.cancel()
        state = state.copy(verification = emptyList(), verificationSummary = null)
    }

    fun sessionOrigin(): String? {
        val api = state.selectedApi ?: return null
        if (verificationController == null || state.isSearching || state.query.isBlank() ||
            verificationJob?.isActive == true) return null
        return originPolicy.origin(api.mainUrl)?.takeIf { it.startsWith("https://") }
    }

    fun prepareSession() {
        val api = state.selectedApi ?: return
        val origin = sessionOrigin() ?: return
        state = state.copy(verification = listOf(ProviderVerification(api, origin, explicit = true)),
            verificationSummary = null)
    }

    fun verify(request: ProviderVerification, remember: Boolean) {
        val controller = verificationController ?: return
        if (verificationJob?.isActive == true || state.verification.none { it === request } ||
            originPolicy.origin(request.api.mainUrl) != request.origin) return
        val epoch = operationEpoch
        val query = state.query.trim()
        val selected = state.selectedApi
        fun current() = operationEpoch == epoch && state.query.trim() == query && state.selectedApi === selected &&
            originPolicy.origin(request.api.mainUrl) == request.origin &&
            APIHolder.apis.withLock { APIHolder.apis.any { it === request.api } }
        verificationJob = scope.launch {
            state = state.copy(verification = state.verification.map {
                if (it === request) ProviderVerification(it.api, it.origin, VerificationPhase.VERIFYING, it.explicit) else it
            })
            var accepted: List<SearchResponse> = emptyList()
            val result = controller.verify(request, remember, ::current) {
                val res = withTimeoutOrNull(providerTimeoutMs) { APIRepository(request.api).search(query, 1) }
                if (res is Resource.Success && current() && (!request.explicit || res.value.items.isNotEmpty())) { accepted = res.value.items; true } else false
            }
            if (!current()) return@launch
            val raw = if (result.phase == VerificationPhase.ACCEPTED)
                (state.rawResults + accepted).distinctBy { it.url } else state.rawResults
            state = state.copy(
                verification = state.verification.map {
                    if (it.api === request.api) ProviderVerification(it.api, it.origin, result.phase, it.explicit) else it
                },
                verificationSummary = result.summary,
                rawResults = raw, results = filterResults(raw, state.selectedTypeFilter),
                errorMessage = null
            )
        }
    }

    fun clear() {
        cancelVerification()
        debounceJob?.cancel()
        searchJob?.cancel()
        state = state.copy(
            query = "",
            rawResults = emptyList(),
            results = emptyList(),
            isSearching = false,
            errorMessage = null
        )
    }
}
