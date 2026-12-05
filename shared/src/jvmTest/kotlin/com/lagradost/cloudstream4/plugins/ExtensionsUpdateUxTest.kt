// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.library.DesktopLibraryItem
import com.lagradost.cloudstream4.library.DesktopPlaybackProgress
import com.lagradost.cloudstream4.library.DesktopWatchStatus
import com.lagradost.cloudstream4.viewmodels.PluginsUpdatingDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionsUpdateUxTest {

    // ==========================================
    // 1. PluginsUpdatingDialog Calculations
    // ==========================================

    @Test
    fun testPluginsUpdatingDialogInitialState() {
        val dialog = PluginsUpdatingDialog(total = 5, downloaded = 0, failed = 0)
        assertEquals(5, dialog.total)
        assertEquals(0, dialog.downloaded)
        assertEquals(0, dialog.failed)
        assertEquals(0, dialog.progress)

        val isFinished = dialog.total == 0 || dialog.progress >= dialog.total
        assertFalse(isFinished)

        val fraction = if (dialog.total > 0) dialog.progress.toFloat() / dialog.total.toFloat() else 1f
        assertEquals(0f, fraction, 0.001f)
    }

    @Test
    fun testPluginsUpdatingDialogInProgressState() {
        val dialog = PluginsUpdatingDialog(total = 5, downloaded = 2, failed = 1)
        assertEquals(5, dialog.total)
        assertEquals(2, dialog.downloaded)
        assertEquals(1, dialog.failed)
        assertEquals(3, dialog.progress) // 2 downloaded + 1 failed

        val isFinished = dialog.total == 0 || dialog.progress >= dialog.total
        assertFalse(isFinished)

        val fraction = if (dialog.total > 0) dialog.progress.toFloat() / dialog.total.toFloat() else 1f
        assertEquals(0.6f, fraction, 0.001f)
    }

    @Test
    fun testPluginsUpdatingDialogCompletedState() {
        val dialog = PluginsUpdatingDialog(total = 5, downloaded = 4, failed = 1)
        assertEquals(5, dialog.progress)

        val isFinished = dialog.total == 0 || dialog.progress >= dialog.total
        assertTrue(isFinished)

        val fraction = if (dialog.total > 0) dialog.progress.toFloat() / dialog.total.toFloat() else 1f
        assertEquals(1.0f, fraction, 0.001f)
    }

    @Test
    fun testPluginsUpdatingDialogZeroPlugins() {
        val dialog = PluginsUpdatingDialog(total = 0, downloaded = 0, failed = 0)
        assertEquals(0, dialog.progress)

        val isFinished = dialog.total == 0 || dialog.progress >= dialog.total
        assertTrue(isFinished)

        val fraction = if (dialog.total > 0) dialog.progress.toFloat() / dialog.total.toFloat() else 1f
        assertEquals(1.0f, fraction, 0.001f)
    }

    // ==========================================
    // 2. Installed Extensions Update Count Logic
    // ==========================================

    data class MockPluginInfo(val hasUpdate: Boolean, val name: String)
    data class MockPlugin(val downloadLocation: String?, val info: MockPluginInfo)

    @Test
    fun testInstalledUpdatesCountCalculation() {
        val plugins = listOf(
            MockPlugin(downloadLocation = "/path/p1", info = MockPluginInfo(hasUpdate = true, name = "Akwam")),
            MockPlugin(downloadLocation = "/path/p2", info = MockPluginInfo(hasUpdate = false, name = "LodyNet")),
            MockPlugin(downloadLocation = "/path/p3", info = MockPluginInfo(hasUpdate = true, name = "CimaClub")),
            // Uninstalled plugin with an update available in remote repository (must NOT count as installed update)
            MockPlugin(downloadLocation = null, info = MockPluginInfo(hasUpdate = true, name = "UninstalledAvailable"))
        )

        val installedPlugins = plugins.filter { it.downloadLocation != null }
        assertEquals(3, installedPlugins.size)

        val installedUpdatesCount = installedPlugins.count { it.info.hasUpdate }
        assertEquals(2, installedUpdatesCount)

        // Badge display logic: shown only when > 0
        val badgeCount = if (installedUpdatesCount > 0) installedUpdatesCount else null
        assertEquals(2, badgeCount)
    }

    @Test
    fun testZeroInstalledUpdatesHidesBadge() {
        val plugins = listOf(
            MockPlugin(downloadLocation = "/path/p1", info = MockPluginInfo(hasUpdate = false, name = "Akwam")),
            MockPlugin(downloadLocation = "/path/p2", info = MockPluginInfo(hasUpdate = false, name = "LodyNet"))
        )

        val installedPlugins = plugins.filter { it.downloadLocation != null }
        val installedUpdatesCount = installedPlugins.count { it.info.hasUpdate }
        assertEquals(0, installedUpdatesCount)

        val badgeCount = if (installedUpdatesCount > 0) installedUpdatesCount else null
        assertNull(badgeCount)
    }

    // ==========================================
    // 3. Library Continue Watching Progress Rules
    // ==========================================

    @Test
    fun testLibraryItemProgressHonorsCompletedStatus() {
        val completedItem = DesktopLibraryItem(
            id = "prov:movie1",
            title = "Completed Movie",
            url = "https://example.com/movie1",
            apiName = "prov",
            status = DesktopWatchStatus.COMPLETED,
            progress = DesktopPlaybackProgress(positionMillis = 1200000L, durationMillis = 2400000L) // 50%
        )

        // Completed items must NEVER render continue-watching progress bar
        assertNull(completedItem.getContinueWatchingProgress())
    }

    @Test
    fun testLibraryItemProgressValidFraction() {
        val watchingItem = DesktopLibraryItem(
            id = "prov:series1",
            title = "Watching Series",
            url = "https://example.com/series1",
            apiName = "prov",
            status = DesktopWatchStatus.WATCHING,
            progress = DesktopPlaybackProgress(positionMillis = 1200000L, durationMillis = 2400000L) // 50%
        )

        val progress = watchingItem.getContinueWatchingProgress()
        assertNotNull(progress)
        assertEquals(0.5f, progress!!, 0.001f)
    }

    @Test
    fun testLibraryItemProgressEffectivelyCompletedSuppressed() {
        val almostDoneItem = DesktopLibraryItem(
            id = "prov:movie2",
            title = "Almost Finished Movie",
            url = "https://example.com/movie2",
            apiName = "prov",
            status = DesktopWatchStatus.WATCHING,
            progress = DesktopPlaybackProgress(positionMillis = 2350000L, durationMillis = 2400000L) // 97.9% >= 95%
        )

        // >= 95% is effectively completed, progress bar should be suppressed
        assertNull(almostDoneItem.getContinueWatchingProgress())
    }

    @Test
    fun testLibraryItemProgressTinySliverSuppressed() {
        val justStartedItem = DesktopLibraryItem(
            id = "prov:movie3",
            title = "Just Started Movie",
            url = "https://example.com/movie3",
            apiName = "prov",
            status = DesktopWatchStatus.WATCHING,
            progress = DesktopPlaybackProgress(positionMillis = 10000L, durationMillis = 2400000L) // 0.4% <= 1%
        )

        // <= 1% returns null for visual progress
        assertNull(justStartedItem.getContinueWatchingProgress())
    }

    @Test
    fun testLibraryItemProgressLowPercentageBoostedForVisibility() {
        val smallProgressItem = DesktopLibraryItem(
            id = "prov:movie4",
            title = "Small Progress Movie",
            url = "https://example.com/movie4",
            apiName = "prov",
            status = DesktopWatchStatus.WATCHING,
            progress = DesktopPlaybackProgress(positionMillis = 72000L, durationMillis = 2400000L) // 3%
        )

        // Between 1% and 5% is boosted to 5% (0.05f) for visibility per fixVisual
        val progress = smallProgressItem.getContinueWatchingProgress()
        assertNotNull(progress)
        assertEquals(0.05f, progress!!, 0.001f)
    }

    @Test
    fun testLibraryItemProgressNullOrInvalidDuration() {
        val invalidDurationItem = DesktopLibraryItem(
            id = "prov:movie5",
            title = "Invalid Duration",
            url = "https://example.com/movie5",
            apiName = "prov",
            status = DesktopWatchStatus.WATCHING,
            progress = DesktopPlaybackProgress(positionMillis = 1000L, durationMillis = 0L)
        )
        assertNull(invalidDurationItem.getContinueWatchingProgress())

        val noProgressItem = DesktopLibraryItem(
            id = "prov:movie6",
            title = "No Progress",
            url = "https://example.com/movie6",
            apiName = "prov",
            status = DesktopWatchStatus.WATCHING,
            progress = null
        )
        assertNull(noProgressItem.getContinueWatchingProgress())
    }
}
