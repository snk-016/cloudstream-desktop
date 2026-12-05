// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.window

import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopWindowStateTest {

    private lateinit var tempDir: File
    private lateinit var stateFile: File

    // Simulated dual-monitor setup:
    // Primary: 1920x1080 at (0, 0)
    // Secondary: 1920x1080 at (1920, 0)
    private val mockScreens = listOf(
        ScreenBounds(0, 0, 1920, 1080),
        ScreenBounds(1920, 0, 1920, 1080)
    )

    @Before
    fun setUp() {
        tempDir = File.createTempFile("cs_window_test_", "").apply {
            delete()
            mkdirs()
        }
        stateFile = File(tempDir, "window_state.json")
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun testMinimumDimensionsEnforcement() {
        val tinyState = DesktopSavedWindowState(
            width = 400,
            height = 300,
            x = 100,
            y = 100,
            isMaximized = false
        )

        val validated = DesktopWindowStateManager.validateBounds(tinyState) { mockScreens }
        assertEquals(800, validated.width, "Width must be clamped to minimum 800")
        assertEquals(600, validated.height, "Height must be clamped to minimum 600")
        assertEquals(100, validated.x)
        assertEquals(100, validated.y)
    }

    @Test
    fun testOffScreenRepositioningToPrimary() {
        // Window placed way off-screen (e.g. detached external monitor at -4000, -4000)
        val offScreenState = DesktopSavedWindowState(
            width = 1280,
            height = 720,
            x = -4000,
            y = -4000,
            isMaximized = false
        )

        val validated = DesktopWindowStateManager.validateBounds(offScreenState) { mockScreens }
        assertEquals(1280, validated.width)
        assertEquals(720, validated.height)

        // Must be repositioned within primary screen bounds (0..1920, 0..1080)
        assertTrue(validated.x != null && validated.x!! >= 0, "Repositioned X must be on-screen")
        assertTrue(validated.y != null && validated.y!! >= 0, "Repositioned Y must be on-screen")
        assertEquals(320, validated.x, "Expected centered X: (1920 - 1280) / 2")
        assertEquals(180, validated.y, "Expected centered Y: (1080 - 720) / 2")
    }

    @Test
    fun testSecondaryMonitorPreservation() {
        // Valid position located entirely on secondary display
        val secondaryState = DesktopSavedWindowState(
            width = 1400,
            height = 900,
            x = 2100,
            y = 50,
            isMaximized = false
        )

        val validated = DesktopWindowStateManager.validateBounds(secondaryState) { mockScreens }
        assertEquals(2100, validated.x, "Valid secondary monitor X coordinate must be preserved")
        assertEquals(50, validated.y, "Valid secondary monitor Y coordinate must be preserved")
        assertEquals(1400, validated.width)
        assertEquals(900, validated.height)
    }

    @Test
    fun testMaximizedPlacementPreserved() {
        val maxState = DesktopSavedWindowState(
            width = 1280,
            height = 720,
            x = null,
            y = null,
            isMaximized = true
        )

        val validated = DesktopWindowStateManager.validateBounds(maxState) { mockScreens }
        assertTrue(validated.isMaximized)
    }

    @Test
    fun testSaveAndReloadPersistence() {
        val state = DesktopSavedWindowState(
            width = 1600,
            height = 900,
            x = 100,
            y = 80,
            isMaximized = false
        )

        DesktopWindowStateManager.save(state, stateFile) { mockScreens }
        assertTrue(stateFile.exists(), "window_state.json must be written")

        val reloaded = DesktopWindowStateManager.load(stateFile) { mockScreens }
        assertEquals(1600, reloaded.width)
        assertEquals(900, reloaded.height)
        assertEquals(100, reloaded.x)
        assertEquals(80, reloaded.y)
        assertFalse(reloaded.isMaximized)
    }

    @Test
    fun testCorruptedFileFallback() {
        stateFile.writeText("{ corrupted_window_state: true, ... }")
        val fallback = DesktopWindowStateManager.load(stateFile) { mockScreens }
        assertTrue(fallback.isMaximized, "Must fallback to maximized default on corrupted file")
        assertEquals(1280, fallback.width)
        assertEquals(720, fallback.height)
    }
}
