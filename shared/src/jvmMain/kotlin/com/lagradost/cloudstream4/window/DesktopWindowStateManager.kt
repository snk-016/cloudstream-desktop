// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.window

import com.lagradost.cloudstream4.storage.PlatformPaths
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Screen boundaries represented as a pure data structure, free of AWT native library dependencies.
 */
data class ScreenBounds(val x: Int, val y: Int, val width: Int, val height: Int) {
    fun intersects(other: ScreenBounds): Boolean {
        if (width <= 0 || height <= 0 || other.width <= 0 || other.height <= 0) return false
        val rMaxX = other.x + other.width
        val rMaxY = other.y + other.height
        val tMaxX = this.x + this.width
        val tMaxY = this.y + this.height
        return (rMaxX > this.x && rMaxY > this.y && other.x < tMaxX && other.y < tMaxY)
    }

    fun intersection(other: ScreenBounds): ScreenBounds? {
        val tx1 = this.x
        val ty1 = this.y
        val rx1 = other.x
        val ry1 = other.y
        val tx2 = tx1 + this.width
        val ty2 = ty1 + this.height
        val rx2 = rx1 + other.width
        val ry2 = ry1 + other.height
        val ix1 = maxOf(tx1, rx1)
        val iy1 = maxOf(ty1, ry1)
        val ix2 = minOf(tx2, rx2)
        val iy2 = minOf(ty2, ry2)
        val iw = ix2 - ix1
        val ih = iy2 - iy1
        if (iw <= 0 || ih <= 0) return null
        return ScreenBounds(ix1, iy1, iw, ih)
    }
}

/**
 * Persisted window dimensions, positioning, and maximized placement.
 */
@Serializable
data class DesktopSavedWindowState(
    val width: Int = 1280,
    val height: Int = 720,
    val x: Int? = null,
    val y: Int? = null,
    val isMaximized: Boolean = true
)

/**
 * Desktop Window State Persistence Manager.
 *
 * Responsibilities:
 * - Persists window size (width/height), coordinates (x/y), and maximized state across restarts.
 * - Restores previous state on startup with safe off-screen fallback.
 * - Multi-monitor resilience: verifies window intersects an active display device.
 * - Prevents startup failures, off-screen rendering, or infinite restart loops.
 */
object DesktopWindowStateManager {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    val stateFile: File
        get() = File(PlatformPaths.appDir, "window_state.json")

    fun load(
        file: File = stateFile,
        screenBoundsProvider: () -> List<ScreenBounds> = { getActiveScreenBounds() }
    ): DesktopSavedWindowState {
        return try {
            if (file.exists() && file.length() > 0) {
                val state = json.decodeFromString<DesktopSavedWindowState>(file.readText())
                validateBounds(state, screenBoundsProvider)
            } else {
                DesktopSavedWindowState(isMaximized = true)
            }
        } catch (t: Throwable) {
            println("[WindowState] Failed to read ${file.name}: ${t.message}. Using safe defaults.")
            DesktopSavedWindowState(isMaximized = true)
        }
    }

    fun save(
        state: DesktopSavedWindowState,
        file: File = stateFile,
        screenBoundsProvider: () -> List<ScreenBounds> = { getActiveScreenBounds() }
    ) {
        try {
            val valid = validateBounds(state, screenBoundsProvider)
            val parent = file.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val tempFile = File(file.absolutePath + ".tmp")
            tempFile.writeText(json.encodeToString(valid))
            Files.move(
                tempFile.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
            println("[WindowState] Successfully saved: $valid")
        } catch (t: Throwable) {
            println("[WindowState] Failed to save state: ${t.message}")
        }
    }

    fun validateBounds(
        saved: DesktopSavedWindowState,
        screenBoundsProvider: () -> List<ScreenBounds> = { getActiveScreenBounds() }
    ): DesktopSavedWindowState {
        // Enforce sane min/max boundaries
        val width = maxOf(800, minOf(3840, saved.width))
        val height = maxOf(600, minOf(2160, saved.height))

        val x = saved.x
        val y = saved.y

        // If maximized or no custom coordinates, return validated dimensions
        if (saved.isMaximized || x == null || y == null) {
            return saved.copy(width = width, height = height)
        }

        val screens = screenBoundsProvider()
        if (screens.isEmpty()) {
            return saved.copy(width = width, height = height)
        }

        val windowRect = ScreenBounds(x, y, width, height)
        // Check if window has at least 100x100 overlap with any active monitor
        val isVisible = screens.any { screen ->
            val intersection = screen.intersection(windowRect)
            intersection != null && intersection.width >= 100 && intersection.height >= 100
        }

        return if (isVisible) {
            saved.copy(width = width, height = height)
        } else {
            // Monitor was disconnected or coordinates became invalid; center on primary screen
            val primary = screens.first()
            val safeX = primary.x + maxOf(0, (primary.width - width) / 2)
            val safeY = primary.y + maxOf(0, (primary.height - height) / 2)
            println("[WindowState] Repositioning off-screen window from ($x, $y) to ($safeX, $safeY)")
            saved.copy(width = width, height = height, x = safeX, y = safeY)
        }
    }

    private fun getActiveScreenBounds(): List<ScreenBounds> {
        return try {
            if (java.awt.GraphicsEnvironment.isHeadless()) return emptyList()
            java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
                .screenDevices
                .map {
                    val b = it.defaultConfiguration.bounds
                    ScreenBounds(b.x, b.y, b.width, b.height)
                }
        } catch (_: Throwable) {
            emptyList()
        }
    }
}
