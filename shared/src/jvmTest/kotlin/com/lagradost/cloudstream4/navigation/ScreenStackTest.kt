// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.navigation

import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.TvType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScreenStackTest {

    @Suppress("DEPRECATION_ERROR")
    private fun sampleMovie(name: String, url: String = "https://example.com/$name"): MovieSearchResponse {
        return MovieSearchResponse(
            name = name,
            url = url,
            apiName = "TestApi",
            type = TvType.Movie,
            posterUrl = "https://example.com/poster.jpg"
        )
    }

    @Test
    fun testInitialStateIsHome() {
        val stack = ScreenStack()
        assertEquals(NavDestination.Tab(DesktopNavTab.HOME), stack.currentDestination)
        assertEquals(DesktopNavTab.HOME, stack.currentTab)
        assertNull(stack.currentMedia)
        assertFalse(stack.canGoBack)
        assertEquals(1, stack.depth)
    }

    @Test
    fun testSwitchTabPolicy() {
        val stack = ScreenStack()

        // Switch to SEARCH
        stack.switchTab(DesktopNavTab.SEARCH)
        assertEquals(DesktopNavTab.SEARCH, stack.currentTab)
        assertEquals(2, stack.depth)
        assertTrue(stack.canGoBack)

        // Switch to LIBRARY: replaces previous top tab, keeps HOME base
        stack.switchTab(DesktopNavTab.LIBRARY)
        assertEquals(DesktopNavTab.LIBRARY, stack.currentTab)
        assertEquals(2, stack.depth)

        // Switch to DOWNLOADS: replaces previous top tab, keeps HOME base
        stack.switchTab(DesktopNavTab.DOWNLOADS)
        assertEquals(DesktopNavTab.DOWNLOADS, stack.currentTab)
        assertEquals(2, stack.depth)

        // Switch back to HOME
        stack.switchTab(DesktopNavTab.HOME)
        assertEquals(DesktopNavTab.HOME, stack.currentTab)
        assertEquals(1, stack.depth)
        assertFalse(stack.canGoBack)
    }

    @Test
    fun testPushMediaAndPop() {
        val stack = ScreenStack()
        stack.switchTab(DesktopNavTab.SEARCH)

        val movie = sampleMovie("Inception")
        stack.pushMedia(movie)

        assertEquals(3, stack.depth)
        assertEquals(DesktopNavTab.SEARCH, stack.currentTab)
        assertNotNull(stack.currentMedia)
        assertEquals("Inception", stack.currentMedia?.name)

        // Pop back to Search
        val popped1 = stack.pop()
        assertTrue(popped1)
        assertEquals(DesktopNavTab.SEARCH, stack.currentTab)
        assertNull(stack.currentMedia)
        assertEquals(2, stack.depth)

        // Pop back to Home
        val popped2 = stack.pop(ignoreDebounce = true)
        assertTrue(popped2)
        assertEquals(DesktopNavTab.HOME, stack.currentTab)
        assertEquals(1, stack.depth)

        // Cannot pop beyond root Home
        val popped3 = stack.pop(ignoreDebounce = true)
        assertFalse(popped3)
        assertEquals(DesktopNavTab.HOME, stack.currentTab)
        assertEquals(1, stack.depth)
    }

    @Test
    fun testDeepDrillingJourney() {
        val stack = ScreenStack()

        // 1. Home -> Search
        stack.switchTab(DesktopNavTab.SEARCH)

        // 2. Search -> Details (Batman Begins)
        val batman = sampleMovie("Batman Begins")
        stack.pushMedia(batman)
        assertEquals("Batman Begins", stack.currentMedia?.name)

        // 3. Details -> Recommendation (The Dark Knight)
        val darkKnight = sampleMovie("The Dark Knight")
        stack.pushMedia(darkKnight)
        assertEquals("The Dark Knight", stack.currentMedia?.name)
        assertEquals(4, stack.depth)

        // 4. Recommendation -> Recommendation (The Dark Knight Rises)
        val rises = sampleMovie("The Dark Knight Rises")
        stack.pushMedia(rises)
        assertEquals("The Dark Knight Rises", stack.currentMedia?.name)
        assertEquals(5, stack.depth)

        // Unwind back stack
        assertTrue(stack.pop())
        assertEquals("The Dark Knight", stack.currentMedia?.name)

        Thread.sleep(160) // respect debounce
        assertTrue(stack.pop())
        assertEquals("Batman Begins", stack.currentMedia?.name)

        Thread.sleep(160)
        assertTrue(stack.pop())
        assertNull(stack.currentMedia)
        assertEquals(DesktopNavTab.SEARCH, stack.currentTab)

        Thread.sleep(160)
        assertTrue(stack.pop())
        assertEquals(DesktopNavTab.HOME, stack.currentTab)
        assertFalse(stack.canGoBack)
    }

    @Test
    fun testTabSwitchClearsDetails() {
        val stack = ScreenStack()
        stack.switchTab(DesktopNavTab.HOME)

        val movie = sampleMovie("Interstellar")
        stack.pushMedia(movie)
        assertNotNull(stack.currentMedia)

        // User clicks Settings tab
        stack.switchTab(DesktopNavTab.SETTINGS)
        assertNull(stack.currentMedia)
        assertEquals(DesktopNavTab.SETTINGS, stack.currentTab)
        assertEquals(2, stack.depth)

        // Back from Settings returns to Home
        assertTrue(stack.pop())
        assertEquals(DesktopNavTab.HOME, stack.currentTab)
        assertFalse(stack.canGoBack)
    }

    @Test
    fun testPopDebouncePreventsDoublePops() {
        val stack = ScreenStack()
        stack.switchTab(DesktopNavTab.SEARCH)
        stack.pushMedia(sampleMovie("Dune"))

        assertEquals(3, stack.depth)
        val pop1 = stack.pop()
        val pop2 = stack.pop() // immediately without delay

        assertTrue(pop1)
        assertFalse(pop2, "Immediate second pop should be debounced")
        assertEquals(2, stack.depth)
        assertEquals(DesktopNavTab.SEARCH, stack.currentTab)
    }
}
