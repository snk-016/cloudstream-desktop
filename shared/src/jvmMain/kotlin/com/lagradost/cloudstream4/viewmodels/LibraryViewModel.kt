// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.viewmodels

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream4.library.DesktopLibraryItem
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.library.DesktopLibrarySorting
import com.lagradost.cloudstream4.library.DesktopWatchStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.Closeable

/**
 * UI State for the Personal Media Library Screen.
 */
data class LibraryScreenState(
    val selectedFilter: DesktopWatchStatus? = null, // null = All
    val selectedSorting: DesktopLibrarySorting = DesktopLibrarySorting.RECENTLY_WATCHED,
    val items: List<DesktopLibraryItem> = emptyList(),
    val totalCount: Int = 0,
    val watchingCount: Int = 0,
    val planToWatchCount: Int = 0,
    val completedCount: Int = 0,
    val droppedCount: Int = 0
)

/**
 * ViewModel managing Personal Media Library interactions.
 */
class LibraryViewModel(
    val libraryManager: DesktopLibraryManager,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) : Closeable {

    private val _selectedFilter = MutableStateFlow<DesktopWatchStatus?>(null)
    val selectedFilter: StateFlow<DesktopWatchStatus?> = _selectedFilter.asStateFlow()

    private val _selectedSorting = MutableStateFlow(DesktopLibrarySorting.RECENTLY_WATCHED)
    val selectedSorting: StateFlow<DesktopLibrarySorting> = _selectedSorting.asStateFlow()

    val screenState: StateFlow<LibraryScreenState> = combine(
        libraryManager.libraryState,
        _selectedFilter,
        _selectedSorting
    ) { libState, filter, sorting ->
        val rawItems = libState.items
        val filtered = if (filter == null) {
            rawItems
        } else {
            rawItems.filter { it.status == filter }
        }
        val sorted = sorting.sort(filtered)

        LibraryScreenState(
            selectedFilter = filter,
            selectedSorting = sorting,
            items = sorted,
            totalCount = rawItems.size,
            watchingCount = rawItems.count { it.status == DesktopWatchStatus.WATCHING },
            planToWatchCount = rawItems.count { it.status == DesktopWatchStatus.PLAN_TO_WATCH },
            completedCount = rawItems.count { it.status == DesktopWatchStatus.COMPLETED },
            droppedCount = rawItems.count { it.status == DesktopWatchStatus.DROPPED }
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = LibraryScreenState()
    )

    fun setFilter(status: DesktopWatchStatus?) {
        _selectedFilter.value = status
    }

    fun setSorting(sorting: DesktopLibrarySorting) {
        _selectedSorting.value = sorting
    }

    fun setStatus(loadResponse: LoadResponse, status: DesktopWatchStatus) {
        scope.launch {
            libraryManager.setStatus(loadResponse, status)
        }
    }

    fun setStatus(searchResponse: SearchResponse, status: DesktopWatchStatus) {
        scope.launch {
            libraryManager.setStatus(searchResponse, status)
        }
    }

    fun setItemStatus(item: DesktopLibraryItem, status: DesktopWatchStatus) {
        scope.launch {
            libraryManager.setStatus(item, status)
        }
    }

    fun remove(id: String) {
        scope.launch {
            libraryManager.remove(id)
        }
    }

    fun remove(apiName: String, url: String) {
        scope.launch {
            libraryManager.remove(apiName, url)
        }
    }

    fun getStatus(apiName: String, url: String): DesktopWatchStatus? {
        return libraryManager.getStatus(apiName, url)
    }

    override fun close() {
        scope.cancel()
    }
}
