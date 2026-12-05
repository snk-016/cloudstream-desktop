// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.utils

import org.junit.Test
import kotlin.test.assertEquals

class CarouselNavigationHelperTest {

    @Test
    fun testDefaultStepIsThree() {
        assertEquals(3, CarouselNavigationHelper.CAROUSEL_STEP_ITEMS)
    }

    @Test
    fun testForwardMovementAdvancesExactlyThreePositions() {
        val total = 12
        var currentIndex = 0

        // 0 -> 3
        currentIndex = CarouselNavigationHelper.calculateTargetIndex(currentIndex, isForward = true, totalItems = total)
        assertEquals(3, currentIndex)

        // 3 -> 6
        currentIndex = CarouselNavigationHelper.calculateTargetIndex(currentIndex, isForward = true, totalItems = total)
        assertEquals(6, currentIndex)

        // 6 -> 9
        currentIndex = CarouselNavigationHelper.calculateTargetIndex(currentIndex, isForward = true, totalItems = total)
        assertEquals(9, currentIndex)

        // 9 -> 11 (clamped to totalItems - 1)
        currentIndex = CarouselNavigationHelper.calculateTargetIndex(currentIndex, isForward = true, totalItems = total)
        assertEquals(11, currentIndex)

        // 11 -> 11 (boundary preservation)
        currentIndex = CarouselNavigationHelper.calculateTargetIndex(currentIndex, isForward = true, totalItems = total)
        assertEquals(11, currentIndex)
    }

    @Test
    fun testBackwardMovementStepsBackExactlyThreePositions() {
        val total = 10
        var currentIndex = 9

        // 9 -> 6
        currentIndex = CarouselNavigationHelper.calculateTargetIndex(currentIndex, isForward = false, totalItems = total)
        assertEquals(6, currentIndex)

        // 6 -> 3
        currentIndex = CarouselNavigationHelper.calculateTargetIndex(currentIndex, isForward = false, totalItems = total)
        assertEquals(3, currentIndex)

        // 3 -> 0
        currentIndex = CarouselNavigationHelper.calculateTargetIndex(currentIndex, isForward = false, totalItems = total)
        assertEquals(0, currentIndex)

        // 0 -> 0 (boundary preservation)
        currentIndex = CarouselNavigationHelper.calculateTargetIndex(currentIndex, isForward = false, totalItems = total)
        assertEquals(0, currentIndex)
    }

    @Test
    fun testBoundaryClampingEdgeCases() {
        val total = 5

        // Near end: index 3 + 3 = 6 -> clamped to 4 (total - 1)
        val clampedEnd = CarouselNavigationHelper.calculateTargetIndex(3, isForward = true, totalItems = total)
        assertEquals(4, clampedEnd)

        // Near start: index 1 - 3 = -2 -> clamped to 0
        val clampedStart = CarouselNavigationHelper.calculateTargetIndex(1, isForward = false, totalItems = total)
        assertEquals(0, clampedStart)

        // Empty list safety
        val emptyForward = CarouselNavigationHelper.calculateTargetIndex(0, isForward = true, totalItems = 0)
        assertEquals(0, emptyForward)
        val emptyBackward = CarouselNavigationHelper.calculateTargetIndex(0, isForward = false, totalItems = 0)
        assertEquals(0, emptyBackward)

        // Single item list
        val singleForward = CarouselNavigationHelper.calculateTargetIndex(0, isForward = true, totalItems = 1)
        assertEquals(0, singleForward)
        val singleBackward = CarouselNavigationHelper.calculateTargetIndex(0, isForward = false, totalItems = 1)
        assertEquals(0, singleBackward)
    }

    @Test
    fun testCustomStepPreservation() {
        val total = 20
        val target = CarouselNavigationHelper.calculateTargetIndex(currentIndex = 5, isForward = true, totalItems = total, step = 5)
        assertEquals(10, target)

        val targetBack = CarouselNavigationHelper.calculateTargetIndex(currentIndex = 5, isForward = false, totalItems = total, step = 2)
        assertEquals(3, targetBack)
    }
}
