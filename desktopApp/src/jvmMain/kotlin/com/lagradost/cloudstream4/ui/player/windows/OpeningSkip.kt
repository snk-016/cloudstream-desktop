// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4.ui.player.windows

import com.lagradost.cloudstream3.TvType

/** One source's ordered chapter intervals. Never infer an outro from duration. */
internal class OpeningSkip(private val type: TvType?, duration: Long, property: (String) -> String) {
    data class Stamp(val start: Long, val end: Long, val kind: String)

    private val stamps = readChapters(duration, property)
    private val fallback = (type == TvType.Anime || type == TvType.AnimeMovie) &&
        stamps.none { it.kind == "Intro" }

    private fun readChapters(duration: Long, property: (String) -> String): List<Stamp> {
        val count = property("chapter-list/count").toIntOrNull()?.takeIf { it in 1..256 }
            ?: return emptyList()
        val starts = (0 until count).map {
            val seconds = property("chapter-list/$it/time").toDoubleOrNull() ?: return emptyList()
            if (!seconds.isFinite() || seconds < 0) return emptyList()
            (seconds * 1000).toLong()
        } + duration
        if (starts.zipWithNext().any { (start, end) -> start >= end }) return emptyList()
        return (0 until count).mapNotNull {
            val kind = when (property("chapter-list/$it/title").trim().lowercase()) {
                "opening", "intro", "op" -> "Intro"
                "ending", "outro", "ed", "end credits" -> "Outro"
                else -> return@mapNotNull null
            }
            Stamp(starts[it], starts[it + 1], kind)
        }
    }

    fun stamp(position: Long, duration: Long) = stamps.firstOrNull {
        it.end <= duration && position in it.start until it.end
    }

    // Only an explicit menu command may seek to this target.
    fun manualTarget(position: Long, duration: Long): Long? {
        if (!fallback || position !in 0L until duration || stamp(position, duration) != null) return null
        return position + minOf(85_000L, duration - position)
    }
}
