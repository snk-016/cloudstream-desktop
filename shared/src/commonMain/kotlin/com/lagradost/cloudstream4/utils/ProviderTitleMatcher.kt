// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.utils

import com.lagradost.cloudstream3.MovieSearchResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvType
import kotlin.math.abs
import kotlin.math.max

data class TitleMatchResult(
    val candidate: SearchResponse,
    val confidence: Float,
    val extractedYear: Int? = null
)

/**
 * Robust title matching and normalization engine for cross-provider availability detection.
 * Accurately aligns TMDB movie/series metadata against installed provider catalogs
 * with full support for Arabic/English title variants, diacritics, release years,
 * and media type validation.
 */
object ProviderTitleMatcher {

    private val YEAR_REGEX = Regex("""\b(19\d\d|20\d\d)\b""")
    private val BRACKETED_REGEX = Regex("""[\(\[\{].*?[\)\]\}]""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val NON_WORD_REGEX = Regex("""[^\p{L}\p{N}\s]""")
    private val TASHKEEL_REGEX = Regex("""[\u064B-\u065F\u0670\u0640]""")
    private val TRAILING_DIGIT_REGEX = Regex("""\s+\d+\s*$""")

    private val ARABIC_NOISE_WORDS = setOf(
        "فيلم", "فلم", "مسلسل", "الموسم", "موسم", "الحلقة", "حلقة",
        "مترجم", "مدبلج", "كامل", "اون لاين", "اونلاين", "مشاهدة",
        "تحميل", "حصريا", "جودة", "نسخة", "سلسلة", "افلام", "مسلسلات",
        "الاول", "الاولى", "الثاني", "الثانيه", "الثالث", "الثالثه",
        "الرابع", "الرابعه", "الخامس", "الخامسه", "الاخير", "الاخيره"
    )

    private val ENGLISH_NOISE_WORDS = setOf(
        "the", "a", "an", "movie", "film", "series", "season", "tv",
        "part", "full", "hd", "bluray", "webrip", "complete", "stream"
    )

    private val CONFLICTING_SEQUEL_TOKENS = setOf(
        "2", "3", "4", "5", "6", "7", "8", "9",
        "ii", "iii", "iv", "v", "vi", "vii", "viii", "ix", "x",
        "rises", "returns", "forever", "revolutions", "reloaded",
        "awakens", "endgame", "war", "homecoming", "farfromhome",
        "nowayhome", "beginning", "legacy", "resurrections"
    )

    fun extractYear(title: String): Int? {
        return YEAR_REGEX.find(title)?.groupValues?.get(1)?.toIntOrNull()
    }

    fun normalizeTitle(rawTitle: String): String {
        var text = rawTitle.lowercase()

        // 1. Strip bracketed / parenthetical notes: e.g. (2008), [1080p], (مترجم)
        text = BRACKETED_REGEX.replace(text, " ")

        // 2. Strip explicit 4-digit years from normalized title text
        text = YEAR_REGEX.replace(text, " ")

        // 3. Normalize Arabic characters & strip diacritics
        text = text.replace('أ', 'ا')
            .replace('إ', 'ا')
            .replace('آ', 'ا')
            .replace('ٱ', 'ا')
            .replace('ة', 'ه')
            .replace('ى', 'ي')
        text = TASHKEEL_REGEX.replace(text, "")

        // 4. Replace punctuation & special symbols with spaces
        text = NON_WORD_REGEX.replace(text, " ")

        // 5. Remove known Arabic and English noise words
        val tokens = text.split(MULTI_SPACE_REGEX).filter { it.isNotBlank() }
        val filteredTokens = tokens.filter { token ->
            token !in ARABIC_NOISE_WORDS && token !in ENGLISH_NOISE_WORDS
        }

        var normalized = filteredTokens.joinToString(" ")
        // 6. Strip trailing season/part single digit if isolated
        normalized = TRAILING_DIGIT_REGEX.replace(normalized, " ").trim()
        return normalized
    }

    fun isTypeCompatible(targetType: TvType?, candidateType: TvType?): Boolean {
        if (targetType == null || candidateType == null) return true
        val isTargetMovie = targetType == TvType.Movie || targetType == TvType.AnimeMovie
        val isCandidateMovie = candidateType == TvType.Movie || candidateType == TvType.AnimeMovie
        val isTargetSeries = targetType == TvType.TvSeries || targetType == TvType.Anime || targetType == TvType.AsianDrama
        val isCandidateSeries = candidateType == TvType.TvSeries || candidateType == TvType.Anime || candidateType == TvType.AsianDrama

        if (isTargetMovie && isCandidateSeries) return false
        if (isTargetSeries && isCandidateMovie) return false
        return true
    }

    private val excerpt = Regex("""(?i)(?:^|[^\p{L}\p{N}])(?:trailer|teaser|clip|scene|recap|preview|part\s*\d+|فيلم قصير|مشهد|مقطع|إعلان|اعلان|ملخص|الجزء\s*\d+)(?![\p{L}\p{N}])""")

    // SearchResponse has no runtime. Compare only after the selected provider has loaded.
    fun likelyExcerpt(expectedMinutes: Int?, actualMinutes: Int?): Boolean =
        expectedMinutes != null && expectedMinutes >= 40 && actualMinutes != null &&
            actualMinutes > 0 && actualMinutes < expectedMinutes / 2

    fun calculateMatchScore(
        targetTitle: String,
        targetYear: Int?,
        targetType: TvType?,
        candidate: SearchResponse
    ): Float? {
        if (targetType == TvType.Movie || targetType == TvType.AnimeMovie) {
            // Preserve full titles such as "Part 2" while rejecting unrelated excerpts.
            if (excerpt.findAll(candidate.name).any {
                    !targetTitle.contains(it.value.trim(), ignoreCase = true)
                }) return null
        }
        // 1. Type compatibility validation
        if (!isTypeCompatible(targetType, candidate.type)) {
            return null
        }

        // 2. Year validation (year difference > 1 indicates a different movie/reboot)
        val candMovieYear = when (candidate) {
            is MovieSearchResponse -> candidate.year
            is com.lagradost.cloudstream3.AnimeSearchResponse -> candidate.year
            is com.lagradost.cloudstream3.TvSeriesSearchResponse -> candidate.year
            else -> null
        }
        val candidateYear = candMovieYear ?: extractYear(candidate.name)
        if (targetYear != null && candidateYear != null) {
            val yearDiff = abs(targetYear - candidateYear)
            if (yearDiff > 1) {
                return null
            }
        }

        val normTarget = normalizeTitle(targetTitle)
        val normCandidate = normalizeTitle(candidate.name)

        if (normTarget.isBlank() || normCandidate.isBlank()) {
            return null
        }

        // Exact normalized match
        if (normTarget == normCandidate) {
            return 1.0f
        }

        val targetTokens = normTarget.split(" ").filter { it.length >= 2 }.toSet()
        val candidateTokens = normCandidate.split(" ").filter { it.length >= 2 }.toSet()

        if (targetTokens.isEmpty() || candidateTokens.isEmpty()) {
            return null
        }

        val intersection = targetTokens.intersect(candidateTokens)
        if (intersection.isEmpty()) {
            return null
        }

        // Prevent false positives on sequels when target is the original film
        val extraCandidateTokens = candidateTokens - targetTokens
        val hasConflictingSequel = extraCandidateTokens.any { it in CONFLICTING_SEQUEL_TOKENS } &&
                !targetTokens.any { it in CONFLICTING_SEQUEL_TOKENS }
        if (hasConflictingSequel) {
            return null
        }

        // All target tokens contained in candidate
        if (targetTokens.all { it in candidateTokens }) {
            val ratio = intersection.size.toFloat() / max(targetTokens.size, candidateTokens.size)
            return (0.80f + 0.20f * ratio).coerceIn(0.80f, 1.0f)
        }

        // Jaccard token overlap for word-order variations
        val jaccard = intersection.size.toFloat() / (targetTokens.size + candidateTokens.size - intersection.size)
        if (jaccard >= 0.60f) {
            return jaccard
        }

        // Substring match for compound phrases
        if (normTarget.length >= 4 && (normCandidate.contains(normTarget) || normTarget.contains(normCandidate))) {
            return 0.75f
        }

        return null
    }

    fun findBestMatch(
        targetTitle: String,
        targetYear: Int?,
        targetType: TvType?,
        candidates: List<SearchResponse>,
        minConfidence: Float = 0.65f
    ): TitleMatchResult? {
        var bestMatch: TitleMatchResult? = null
        var maxScore = 0.0f

        for (cand in candidates) {
            val primary = calculateMatchScore(targetTitle, targetYear, targetType, cand)
            val alias = (cand as? com.lagradost.cloudstream3.AnimeSearchResponse)?.otherName
            val score = primary ?: if (!alias.isNullOrBlank() && cand is com.lagradost.cloudstream3.AnimeSearchResponse)
                calculateMatchScore(targetTitle, targetYear, targetType, cand.copy(name = alias)) ?: continue
            else continue
            if (score >= minConfidence && score > maxScore) {
                maxScore = score
                val year = (cand as? MovieSearchResponse)?.year ?: extractYear(cand.name)
                bestMatch = TitleMatchResult(
                    candidate = cand,
                    confidence = score,
                    extractedYear = year
                )
            }
        }

        return bestMatch
    }
}
