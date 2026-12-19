// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4.ui.player.windows

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.downloader.DownloadItemMetadata
import com.lagradost.cloudstream4.library.DesktopLibraryItem
import com.lagradost.cloudstream4.player.MediaItem
import com.lagradost.cloudstream4.player.localMedia
import java.io.File
import kotlin.test.*

class OpeningSkipTest {
    private val duration = 300_000L
    private fun policy(type: TvType?, vararg chapters: Pair<String,String>): OpeningSkip {
        val values = mutableMapOf("chapter-list/count" to chapters.size.toString())
        chapters.forEachIndexed { i, (time, title) ->
            values["chapter-list/$i/time"] = time
            values["chapter-list/$i/title"] = title
        }
        return OpeningSkip(type, duration) { values[it].orEmpty() }
    }

    @Test fun onlyAnimeAndAnimeMovieAllowManualSkip() {
        for (type in TvType.entries + null) {
            val skip = policy(type)
            val allowed = type == TvType.Anime || type == TvType.AnimeMovie
            assertEquals(if (allowed) 95_000L else null, skip.manualTarget(10_000, duration), "$type")
            assertNull(skip.stamp(299_000, duration))
        }
    }

    @Test fun boundedRelativeSeek() {
        val skip = policy(TvType.Anime)
        assertEquals(duration, skip.manualTarget(299_999, duration))
        assertEquals(Long.MAX_VALUE, skip.manualTarget(Long.MAX_VALUE - 5, Long.MAX_VALUE))
        assertNull(skip.manualTarget(-1, duration))
        assertNull(skip.manualTarget(duration, duration))
        assertNull(skip.manualTarget(0, 0))
    }

    @Test fun explicitChaptersOverrideFallbackForEveryType() {
        for (type in TvType.entries + null) {
            val skip = policy(type, "5" to "OP", "24" to "Main", "275" to "End Credits")
            assertNull(skip.manualTarget(0, duration))
            assertEquals(OpeningSkip.Stamp(5000, 24000, "Intro"), skip.stamp(5000, duration))
            assertNull(skip.manualTarget(6000, duration))
            assertNull(skip.stamp(24000, duration))
            assertEquals(OpeningSkip.Stamp(275000, duration, "Outro"), skip.stamp(275000, duration))
            assertNull(skip.stamp(duration, duration))
        }
    }

    @Test fun outroOnlySuppressesFallbackWhileActive() {
        val skip = policy(TvType.AnimeMovie, "260" to "ED")
        assertEquals(85_000L, skip.manualTarget(0, duration))
        assertNull(skip.manualTarget(260_000, duration))
        assertNull(skip.stamp(260_000, 270_000))
    }

    @Test fun invalidChaptersCannotCreateOutro() {
        for (time in listOf("NaN", "Infinity", "-0.0001", "0", "300", "350", "invalid")) {
            val skip = policy(TvType.Movie, "0" to "Ending", time to "Outro")
            assertNull(skip.stamp(0, duration), time)
        }
        assertNull(policy(TvType.Anime, "0" to "Main").stamp(295000, duration))
    }

    @Test fun metadataSurvivesEpisodeMirrorResumeAndLegacyDownloads() {
        for (type in listOf(TvType.Anime, TvType.AnimeMovie, TvType.Movie, TvType.TvSeries, TvType.AsianDrama)) {
            val library = DesktopLibraryItem("id", "Anime", "title", "Anime", type)
            val media = MediaItem("one", libraryItem = library)
            val resumed = media.copy(episodeKey = "s1e2").copy(url = "two").copy(startPositionMs = 7000)
            assertEquals(type, resumed.contentType)
            val row = DownloadItemMetadata("id", "Anime", episode = 2, tvType = type)
            for (parent in listOf(null, "title")) {
                val local = row.copy(parentUrl = parent).localMedia(File("local.mkv"))
                assertEquals(type, local.copy(startPositionMs = 7000).contentType)
            }
        }
        assertNull(MediaItem("anime", title = "Anime", apiName = "Anime").contentType)
    }
}
