// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.navigation

import androidx.compose.runtime.mutableStateListOf
import com.lagradost.cloudstream3.SearchResponse

/**
 * Primary navigation tabs matching the CloudStream TV Navigation Rail.
 */
enum class DesktopNavTab(val label: String) {
    HOME("Home"),
    SEARCH("Search"),
    LIBRARY("Library"),
    DOWNLOADS("Downloads"),
    EXTENSIONS("Extensions"),
    SETTINGS("Settings"),
}

/**
 * Represents a distinct view destination in the desktop navigation hierarchy.
 */
sealed class NavDestination {
    data class Tab(val tab: DesktopNavTab) : NavDestination()

    data class MediaDetails(
        val searchResponse: SearchResponse,
        val originTab: DesktopNavTab = DesktopNavTab.HOME
    ) : NavDestination()
}

/**
 * Lightweight, state-preserving navigation backstack for CloudStream Desktop.
 *
 * Backstack Policy:
 * 1. Root destination is always Tab(HOME).
 * 2. Tab switches clear open MediaDetails and replace the top tab, keeping Tab(HOME) as base.
 *    (e.g., Home -> Search gives [Home, Search]; switching to Downloads gives [Home, Downloads]).
 * 3. Media selection pushes MediaDetails(item) on top of the current tab.
 * 4. Recommendation selection pushes a new MediaDetails(item) on top of the current details,
 *    enabling arbitrary drilling (Home -> Search -> Details -> Details ...).
 * 5. Back navigation (Escape key / Mouse Back button / UI Back button):
 *    - If inside a Details screen, pops to the previous Details screen or the origin tab.
 *    - If on a secondary tab (Search, Downloads, etc.), pops back to Tab(HOME).
 *    - If on Tab(HOME), does not pop further (returns false to signal root level).
 */
class ScreenStack(
    initialDestination: NavDestination = NavDestination.Tab(DesktopNavTab.HOME)
) {
    private val _stack = mutableStateListOf<NavDestination>(initialDestination)
    val stack: List<NavDestination> get() = _stack

    val currentDestination: NavDestination
        get() = _stack.lastOrNull() ?: NavDestination.Tab(DesktopNavTab.HOME)

    val currentTab: DesktopNavTab
        get() = when (val current = currentDestination) {
            is NavDestination.Tab -> current.tab
            is NavDestination.MediaDetails -> current.originTab
        }

    val currentMedia: SearchResponse?
        get() = when (val current = currentDestination) {
            is NavDestination.MediaDetails -> current.searchResponse
            is NavDestination.Tab -> null
        }

    val canGoBack: Boolean
        get() = _stack.size > 1

    val depth: Int
        get() = _stack.size

    private var lastPopTime = 0L

    /**
     * Pushes a media details destination onto the stack.
     */
    fun pushMedia(searchResponse: SearchResponse) {
        val origin = currentTab
        _stack.add(NavDestination.MediaDetails(searchResponse = searchResponse, originTab = origin))
    }

    /**
     * Switches tab using the documented tab backstack policy:
     * Clears open MediaDetails, and ensures back navigation returns to HOME.
     * Prevents infinite tab stack accumulation.
     */
    fun switchTab(tab: DesktopNavTab) {
        // If already on this tab and no details open, no-op
        if (_stack.size == 1 && currentDestination == NavDestination.Tab(tab)) return

        _stack.clear()
        _stack.add(NavDestination.Tab(DesktopNavTab.HOME))
        if (tab != DesktopNavTab.HOME) {
            _stack.add(NavDestination.Tab(tab))
        }
    }

    /**
     * Navigates back one level.
     * Returns true if back navigation was performed, false if already at root.
     * Includes 150ms debounce to prevent duplicate pops from overlapping event sources.
     * Set [ignoreDebounce] to true for programmatic / synchronous pop sequences.
     */
    fun pop(ignoreDebounce: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        if (!ignoreDebounce && now - lastPopTime < 150L) return false

        if (_stack.size > 1) {
            _stack.removeAt(_stack.lastIndex)
            lastPopTime = now
            return true
        }
        return false
    }

    /**
     * Resets navigation state directly to Home root.
     */
    fun resetToHome() {
        _stack.clear()
        _stack.add(NavDestination.Tab(DesktopNavTab.HOME))
    }
}
