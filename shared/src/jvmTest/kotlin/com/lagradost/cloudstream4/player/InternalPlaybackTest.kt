package com.lagradost.cloudstream4.player

import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream4.library.DesktopLibraryItem
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InternalPlaybackTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun preferenceCompatibility() {
        for (type in ExternalPlayerType.entries) {
            val store = JsonPreferenceStore(temp.newFile())
            store.getString(ExternalPlayerConfig.PREF_KEY, "").set("""{"playerType":"$type"}""")
            val manager = ExternalPlayerManager(store)
            try {
                val config = manager.config.value
                assertEquals(type, config.playerType)
                assertFalse(config.useInternal)
                manager.updateConfig(config.copy(internalWindows = true))
                assertEquals(type, manager.config.value.playerType)
                assertEquals(System.getProperty("os.name").startsWith("Windows"), manager.config.value.useInternal)
            } finally { manager.close() }
        }
    }

    @Test fun protectedAdaptiveAndUnsupportedSourcesFailClosed() {
        val manager = ExternalPlayerManager(JsonPreferenceStore(temp.newFile()))
        try {
            for (type in listOf(ExtractorLinkType.M3U8, ExtractorLinkType.DASH)) {
                for (header in listOf("Cookie" to "test=1", "Authorization" to "synthetic", "X-Other" to "1")) {
                    val item = MediaItem("https://example.invalid/test", mapOf(header))
                    if (type == ExtractorLinkType.M3U8 && header.first != "X-Other") {
                        manager.prepareInternal(item, type).use {
                            assertTrue(it.item.url.startsWith("http://127.0.0.1:"))
                            assertTrue(it.item.headers.isEmpty())
                        }
                        continue
                    }
                    val rejection = assertThrows(UnsupportedPlayback::class.java) { manager.prepareInternal(item, type) }
                    if (header.first != "X-Other") assertEquals(PlaybackFailure.PROTECTED, rejection.reason)
                }
            }
            assertThrows(UnsupportedPlayback::class.java) {
                manager.prepareInternal(MediaItem("file:///test"), ExtractorLinkType.VIDEO)
            }
        } finally { manager.close() }
    }

    @Test fun confirmedEpisodePositionsSurviveReopen() = runBlocking {
        val file = temp.newFile()
        val library = DesktopLibraryManager(file)
        val manager = ExternalPlayerManager(JsonPreferenceStore(temp.newFile()), library)
        val show = DesktopLibraryItem("show", "Series", "https://example.invalid/show", "Test")
        val item = MediaItem(temp.newFile().absolutePath, mediaId = show.id, episodeKey = "1", libraryItem = show)
        val state = PlayerState(PlaybackState.PLAYING, 4000, 10000)
        try {
            manager.prepareInternal(item, null).use { first ->
                first.confirm(state.copy(playbackState = PlaybackState.BUFFERING))
                assertNull(library.getItem(show.id))
                first.confirm(state)
                manager.prepareInternal(item.copy(episodeKey = "2"), null).use { second ->
                    assertEquals(0L, second.item.startPositionMs)
                    first.confirm(state.copy(currentPositionMs = 9000))
                    second.confirm(state.copy(currentPositionMs = 9900))
                }
            }
            manager.prepareInternal(item, null).use { assertEquals(4000L, it.item.startPositionMs) }
        } finally { manager.close(); library.close() }
        DesktopLibraryManager(file).use {
            assertEquals(4000L, it.resumePosition(show.id, "1"))
            assertEquals(0L, it.resumePosition(show.id, "2"))
            assertTrue("2" in it.getItem(show.id)!!.watchedEpisodes)
        }
    }
}
