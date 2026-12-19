// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

@file:Suppress("DEPRECATION_ERROR")

package com.lagradost.cloudstream4.utils

import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesSearchResponse
import com.lagradost.cloudstream3.TvType
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProviderTitleMatcherTest {
    @Test fun excludesExcerptButAllowsAnActualSequel() {
        for (extra in listOf("Movie Clip","Part 1","Trailer","مقطع")) {
            assertNull(ProviderTitleMatcher.calculateMatchScore("Sintel", 2010, TvType.Movie, mockMovie("Sintel $extra")))
        }
        assertNotNull(ProviderTitleMatcher.calculateMatchScore("Dune Part 2", 2024, TvType.Movie, mockMovie("Dune Part 2")))
    }


    private fun mockMovie(
        name: String,
        year: Int? = null,
        url: String = "https://example.com/movie",
        apiName: String = "MockProvider"
    ): MovieSearchResponse {
        val res = MovieSearchResponse(
            name = name,
            url = url,
            apiName = apiName,
            type = TvType.Movie
        )
        res.year = year
        return res
    }

    private fun mockSeries(
        name: String,
        url: String = "https://example.com/series",
        apiName: String = "MockProvider"
    ): TvSeriesSearchResponse {
        return TvSeriesSearchResponse(
            name = name,
            url = url,
            apiName = apiName,
            type = TvType.TvSeries,
            posterUrl = null,
            id = null
        )
    }

    @Test
    fun testTitleNormalizationArabicAndEnglish() {
        // Arabic prefixes, noise words, diacritics
        val arabicNormalized = ProviderTitleMatcher.normalizeTitle("فيلم The Dark Knight 2008 مترجم")
        assertEquals("dark knight", arabicNormalized)

        val seriesNormalized = ProviderTitleMatcher.normalizeTitle("مسلسل Breaking Bad الموسم الأول")
        assertEquals("breaking bad", seriesNormalized)

        // English noise words and parenthetical years
        val englishNormalized = ProviderTitleMatcher.normalizeTitle("The Inception (2010) [1080p] Bluray")
        assertEquals("inception", englishNormalized)
    }

    @Test
    fun testExactAndNormalizedMatches() {
        val candidate = mockMovie(name = "فيلم The Dark Knight 2008 مترجم", year = 2008)
        val score = ProviderTitleMatcher.calculateMatchScore(
            targetTitle = "The Dark Knight",
            targetYear = 2008,
            targetType = TvType.Movie,
            candidate = candidate
        )
        assertNotNull(score)
        assertTrue(score >= 0.90f, "Expected high confidence score for exact normalized match, got $score")
    }

    @Test
    fun testYearMismatchRejection() {
        // "Batman" (1989) vs "The Batman" (2022)
        val candidate = mockMovie(name = "The Batman", year = 2022)
        val score = ProviderTitleMatcher.calculateMatchScore(
            targetTitle = "Batman",
            targetYear = 1989,
            targetType = TvType.Movie,
            candidate = candidate
        )
        assertNull(score, "Should reject candidate when release year difference > 1")
    }

    @Test
    fun testYearToleranceWithinOneYear() {
        // International release date skew: target 2019, provider metadata says 2020
        val candidate = mockMovie(name = "Parasite", year = 2020)
        val score = ProviderTitleMatcher.calculateMatchScore(
            targetTitle = "Parasite",
            targetYear = 2019,
            targetType = TvType.Movie,
            candidate = candidate
        )
        assertNotNull(score, "Should allow candidate when release year difference is <= 1")
    }

    @Test
    fun testConflictingSequelRejection() {
        // Target is original "The Dark Knight", candidate is sequel "The Dark Knight Rises"
        val candidate = mockMovie(name = "The Dark Knight Rises", year = 2012)
        val score = ProviderTitleMatcher.calculateMatchScore(
            targetTitle = "The Dark Knight",
            targetYear = 2008,
            targetType = TvType.Movie,
            candidate = candidate
        )
        assertNull(score, "Should reject sequel candidate when target is original title")
    }

    @Test
    fun testTypeIncompatibilityRejection() {
        // Target is Movie, candidate is TV Series
        val candidate = mockSeries(name = "The Movie Show")
        val score = ProviderTitleMatcher.calculateMatchScore(
            targetTitle = "The Movie Show",
            targetYear = null,
            targetType = TvType.Movie,
            candidate = candidate
        )
        assertNull(score, "Should reject TV Series candidate when target is Movie")
    }

    @Test
    fun testFindBestMatchAmongCandidates() {
        val candidates = listOf(
            mockMovie(name = "The Dark Knight Rises", year = 2012),
            mockMovie(name = "Batman Begins", year = 2005),
            mockMovie(name = "فيلم The Dark Knight 2008 مترجم", year = 2008),
            mockMovie(name = "Batman v Superman", year = 2016)
        )

        val bestMatch = ProviderTitleMatcher.findBestMatch(
            targetTitle = "The Dark Knight",
            targetYear = 2008,
            targetType = TvType.Movie,
            candidates = candidates
        )

        assertNotNull(bestMatch)
        assertEquals("فيلم The Dark Knight 2008 مترجم", bestMatch.candidate.name)
        assertTrue(bestMatch.confidence >= 0.90f)
    }

    @Test
    fun testFindBestMatchReturnsNullWhenNoMatch() {
        val candidates = listOf(
            mockMovie(name = "Iron Man", year = 2008),
            mockMovie(name = "Spider-Man", year = 2002)
        )

        val bestMatch = ProviderTitleMatcher.findBestMatch(
            targetTitle = "Inception",
            targetYear = 2010,
            targetType = TvType.Movie,
            candidates = candidates
        )

        assertNull(bestMatch, "Should return null when no candidate matches the target")
    }
}
