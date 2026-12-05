package com.lagradost.cloudstream3.extractors

import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class DailymotionTest {
    @Test
    fun emptySubtitleArrayPreservesHlsRendition() = runTest {
        val links = mutableListOf<ExtractorLink>()
        val subtitles = mutableListOf<SubtitleFile>()

        // Player metadata shape observed for Big Buck Bunny, with the signed URL replaced.
        Dailymotion().emitMetadata(
            """{
                "qualities": {"auto": [{"type": "application/x-mpegURL", "url": "$hlsUrl"}]},
                "subtitles": {"enable": false, "data": []}
            }""",
            subtitles::add,
            links::add,
        )

        assertEquals(hlsUrl, links.single().url)
        assertEquals(ExtractorLinkType.M3U8, links.single().type)
        assertEquals(emptyList(), subtitles)
    }

    @Test
    fun keyedSubtitlesStillAccompanyHls() = runTest {
        val links = mutableListOf<ExtractorLink>()
        val subtitles = mutableListOf<SubtitleFile>()
        val subtitleUrl = "https://media.example/subtitles/en.vtt"

        Dailymotion().emitMetadata(
            """{
                "qualities": {"auto": [{"type": "application/x-mpegURL", "url": "$hlsUrl"}]},
                "subtitles": {"enable": true, "data": {"en": {"label": "English", "urls": ["$subtitleUrl"]}}}
            }""",
            subtitles::add,
            links::add,
        )

        assertEquals(hlsUrl, links.single().url)
        assertEquals("English", subtitles.single().lang)
        assertEquals(subtitleUrl, subtitles.single().url)
    }

    private val hlsUrl = "https://media.example/auto.m3u8"
}
