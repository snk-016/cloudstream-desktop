// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.utils

/**
 * Helper utility for CloudStream TV carousel navigation.
 * Governs the exact 3-step item scrolling behavior per arrow click.
 */
object CarouselNavigationHelper {
    const val CAROUSEL_STEP_ITEMS = 3

    /**
     * Calculates target list index for left/right arrow navigation in horizontal content carousels.
     * Moves exactly [step] items (default: 3) per click, respecting boundaries.
     */
    fun calculateTargetIndex(
        currentIndex: Int,
        isForward: Boolean,
        totalItems: Int,
        step: Int = CAROUSEL_STEP_ITEMS
    ): Int {
        if (totalItems <= 0) return 0
        return if (isForward) {
            (currentIndex + step).coerceAtMost(totalItems - 1)
        } else {
            (currentIndex - step).coerceAtLeast(0)
        }
    }
}
