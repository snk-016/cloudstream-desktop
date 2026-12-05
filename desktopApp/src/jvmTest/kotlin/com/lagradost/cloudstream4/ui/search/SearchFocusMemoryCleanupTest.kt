// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.ui.search

import androidx.compose.ui.focus.FocusRequester
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchFocusMemoryCleanupTest {

    @Test
    fun testRemovalOfObsoleteResultReferencesAcrossQueryChanges() {
        val map = mutableMapOf<String, FocusRequester>()

        // 1. First search for "Batman" returns 5 results
        val query1Urls = (1..5).map { "https://provider.org/batman_$it" }
        query1Urls.forEach { map[it] = FocusRequester() }
        assertEquals(5, map.size)

        // 2. Second search for "Superman" returns 3 results
        val query2Urls = (1..3).map { "https://provider.org/superman_$it" }
        query2Urls.forEach { map[it] = FocusRequester() }
        assertEquals(8, map.size, "Map temporarily holds both until pruned")

        // 3. Prune obsolete requesters for query2 (no focused item)
        val prunedCount = pruneObsoleteFocusRequesters(map, query2Urls.toSet(), lastFocusedUrl = null)

        assertEquals(5, prunedCount, "All 5 Batman URLs must be pruned")
        assertEquals(3, map.size, "Only 3 Superman URLs should remain")
        query2Urls.forEach { url ->
            assertNotNull(map[url], "Current Superman URL $url must be preserved")
        }
        query1Urls.forEach { url ->
            assertNull(map[url], "Obsolete Batman URL $url must be removed")
        }
    }

    @Test
    fun testPreservationOfCurrentlyDisplayedResultFocus() {
        val map = mutableMapOf<String, FocusRequester>()
        val urls = listOf("https://a.org/1", "https://a.org/2", "https://a.org/3")
        val req1 = FocusRequester()
        val req2 = FocusRequester()
        val req3 = FocusRequester()
        map[urls[0]] = req1
        map[urls[1]] = req2
        map[urls[2]] = req3

        // Prune with same visible URLs
        val pruned = pruneObsoleteFocusRequesters(map, urls.toSet(), lastFocusedUrl = urls[1])

        assertEquals(0, pruned, "No visible URLs should be pruned")
        assertEquals(3, map.size)
        // Ensure same instances are retained without resetting focus
        assertTrue(map[urls[0]] === req1)
        assertTrue(map[urls[1]] === req2)
        assertTrue(map[urls[2]] === req3)
    }

    @Test
    fun testPreservesLastFocusedUrlEvenIfTemporarilyAbsent() {
        val map = mutableMapOf<String, FocusRequester>()
        val urlDetails = "https://media.org/active_playing"
        val activeReq = FocusRequester()
        map[urlDetails] = activeReq

        // User clicked details, results temporarily empty or updated
        val newVisible = setOf("https://media.org/other_1", "https://media.org/other_2")
        newVisible.forEach { map[it] = FocusRequester() }

        // Pruning must explicitly protect lastFocusedUrl so user returning from details can restore focus
        val pruned = pruneObsoleteFocusRequesters(map, newVisible, lastFocusedUrl = urlDetails)

        assertEquals(0, pruned, "lastFocusedUrl must not be pruned")
        assertEquals(3, map.size)
        assertTrue(map.containsKey(urlDetails), "lastFocusedUrl must remain in the map for focus restoration")
    }

    @Test
    fun testProgressiveResultArrivalDoesNotPrematurelyPrune() {
        val map = mutableMapOf<String, FocusRequester>()

        // Provider 1 arrives with 3 items
        val batch1 = setOf("https://p1.org/1", "https://p1.org/2", "https://p1.org/3")
        batch1.forEach { map[it] = FocusRequester() }

        pruneObsoleteFocusRequesters(map, batch1, null)
        assertEquals(3, map.size)

        // Provider 2 arrives with 2 more items (cumulative results are now 5)
        val batch2 = batch1 + setOf("https://p2.org/4", "https://p2.org/5")
        batch2.forEach { map.getOrPut(it) { FocusRequester() } }

        val pruned = pruneObsoleteFocusRequesters(map, batch2, null)

        assertEquals(0, pruned, "Progressive arrival must not prune previous provider's items")
        assertEquals(5, map.size)
        batch2.forEach { url ->
            assertTrue(map.containsKey(url))
        }
    }

    @Test
    fun testRapidSuccessiveSearchesMemoryCap() {
        val map = mutableMapOf<String, FocusRequester>()

        // Simulate 50 successive searches each returning 20 items
        for (searchIndex in 1..50) {
            val queryUrls = (1..20).map { "https://media.org/q${searchIndex}_item$it" }
            queryUrls.forEach { map.getOrPut(it) { FocusRequester() } }

            // Prune on each emission
            pruneObsoleteFocusRequesters(map, queryUrls.toSet(), lastFocusedUrl = null)
        }

        // Without pruning, map would have accumulated 50 * 20 = 1000 items!
        assertEquals(20, map.size, "Map must remain strictly bounded to the currently visible item count (20), preventing leak")
    }

    @Test
    fun testClearSearchPrunesAllEntriesWhenNoFocusPending() {
        val map = mutableMapOf<String, FocusRequester>()
        (1..10).forEach { map["https://media.org/item$it"] = FocusRequester() }
        assertEquals(10, map.size)

        // When search is cleared, visibleUrls is empty and lastFocusedUrl is null
        val pruned = pruneObsoleteFocusRequesters(map, emptySet(), lastFocusedUrl = null)

        assertEquals(10, pruned)
        assertEquals(0, map.size, "All entries must be cleaned up on search clear")
    }
}
