// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.player

import android.webkit.CookieManager
import com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExternalPlayerSessionPropagationTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun structuredBrowserSessionIsResolvedBeforeManagedPlayerPolicy() = runBlocking {
        val host = "session.integration.example"
        val cookie = CookieManager.CookieEntry("session", "synthetic", host, path = "/media", hostOnly = true)
        val manager = ExternalPlayerManager(JsonPreferenceStore(temp.newFile()))
        try {
            WindowsWebViewSessionResolver.cacheSession(host,
                WindowsWebViewSessionResolver.CfSession(mapOf("session" to "synthetic"), "Test UA", cookieEntries = listOf(cookie)))
            val media = MediaItem("https://$host/media/stream.mp4")
            assertEquals("session=synthetic", manager.resolvePlaybackCookieHeader(media))
            assertEquals("", manager.resolvePlaybackCookieHeader(media.copy(url = "https://$host/other/stream.mp4")))
            for (player in listOf(ExternalPlayerType.MPV_NET, ExternalPlayerType.VLC)) {
                val config = ExternalPlayerConfig(playerType = player)
                manager.updateConfig(config)
                val error = assertIs<ExternalPlayerLaunchResult.Error>(manager.launch(media, ExtractorLinkType.DASH))
                assertTrue(error.message.contains("supported progressive"))
                assertNull(manager.currentProcess)
                val args = manager.buildExecutionTokens(temp.root.resolve(player.executableName), config, media)
                assertTrue(args.any { it.endsWith("http-user-agent=Test UA") || it == "--user-agent=Test UA" })
                assertTrue(args.none { it.contains("session=synthetic") })
            }
        } finally {
            manager.close()
            WindowsWebViewSessionResolver.invalidateSession(host)
        }
        assertEquals("", manager.resolvePlaybackCookieHeader(MediaItem("https://$host/media/stream.mp4")))
    }

    @Test
    fun oldFlatSessionStillSuppliesUserAgentWithoutProducingCookies() {
        val host = "legacy.integration.example"
        val manager = ExternalPlayerManager(JsonPreferenceStore(temp.newFile()))
        try {
            WindowsWebViewSessionResolver.cacheSession(host,
                WindowsWebViewSessionResolver.CfSession(mapOf("old" to "synthetic"), "Legacy UA"))
            val media = MediaItem("https://$host/media/stream.mp4")
            val config = ExternalPlayerConfig(playerType = ExternalPlayerType.MPV_NET)
            assertEquals("", manager.resolvePlaybackCookieHeader(media))
            val args = manager.buildExecutionTokens(temp.root.resolve("mpvnet.exe"), config, media)
            assertTrue("--user-agent=Legacy UA" in args)
            assertTrue(args.none { it.contains("old=synthetic") })
        } finally {
            manager.close()
            WindowsWebViewSessionResolver.invalidateSession(host)
        }
    }
}
