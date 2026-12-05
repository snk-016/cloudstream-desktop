// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.utils

/**
 * Authentic CloudStream episode duration formatting utility.
 * Formats episode runtime values in minutes into human-readable strings.
 *
 * Rules:
 * - null or <= 0: returns null (safe fallback)
 * - Under 60 minutes: "${minutes}m" (e.g. 45 -> "45m")
 * - Exactly whole hours: "${hours}h" (e.g. 60 -> "1h", 120 -> "2h")
 * - Mixed hours and minutes: "${hours}h ${minutes}m" (e.g. 105 -> "1h 45m", 125 -> "2h 5m")
 */
object EpisodeDurationFormatter {

    fun formatDurationMinutes(durationMinutes: Int?): String? {
        if (durationMinutes == null || durationMinutes <= 0) return null

        val hours = durationMinutes / 60
        val minutes = durationMinutes % 60

        return when {
            hours == 0 -> "${minutes}m"
            minutes == 0 -> "${hours}h"
            else -> "${hours}h ${minutes}m"
        }
    }
}
