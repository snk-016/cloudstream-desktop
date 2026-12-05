// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.player

import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SubtitleCacheManagerTest {

    private lateinit var tempCacheDir: File

    @Before
    fun setUp() {
        tempCacheDir = File(System.getProperty("java.io.tmpdir"), "cs_sub_cache_test_${System.currentTimeMillis()}_${(1000..9999).random()}").apply {
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        tempCacheDir.deleteRecursively()
    }

    @Test
    fun testExpiredFileRemoval() {
        val manager = SubtitleCacheManager(
            cacheDir = tempCacheDir,
            maxSubtitleAgeMs = 1000L, // 1 second TTL for test
            cleanupThrottleMs = 0L // No throttle
        )

        // 1. Create a fresh file (0s old) and an expired file (2s old)
        val freshFile = File(tempCacheDir, "fresh_123.srt").apply {
            writeText("1\n00:00:01,000 --> 00:00:04,000\nFresh Subtitle")
            setLastModified(System.currentTimeMillis())
        }

        val expiredFile = File(tempCacheDir, "expired_456.srt").apply {
            writeText("1\n00:00:01,000 --> 00:00:04,000\nExpired Subtitle")
            setLastModified(System.currentTimeMillis() - 2500L) // 2.5s ago
        }

        assertEquals(2, tempCacheDir.listFiles()?.size)

        // 2. Run cleanup
        val deleted = manager.cleanCache(maxSizeBytes = 10_000_000L, maxAgeMs = 1000L, force = true)

        assertEquals(1, deleted, "Only the expired file should be deleted")
        assertFalse(expiredFile.exists(), "Expired file must be removed")
        assertTrue(freshFile.exists(), "Fresh file within TTL must be preserved")
    }

    @Test
    fun testMaximumCacheSizeEnforcementOldestFirst() {
        val manager = SubtitleCacheManager(
            cacheDir = tempCacheDir,
            maxCacheSizeBytes = 300L, // 300 bytes max
            maxSubtitleAgeMs = 100_000L, // Not expired
            cleanupThrottleMs = 0L
        )

        val now = System.currentTimeMillis()

        // Create 3 files of 150 bytes each (Total 450 bytes > 300 bytes limit)
        // File 1: oldest (30s ago)
        val file1 = File(tempCacheDir, "sub_old_1.srt").apply {
            writeBytes(ByteArray(150) { 1 })
            setLastModified(now - 30_000L)
        }

        // File 2: middle (20s ago)
        val file2 = File(tempCacheDir, "sub_mid_2.srt").apply {
            writeBytes(ByteArray(150) { 2 })
            setLastModified(now - 20_000L)
        }

        // File 3: newest (10s ago)
        val file3 = File(tempCacheDir, "sub_new_3.srt").apply {
            writeBytes(ByteArray(150) { 3 })
            setLastModified(now - 10_000L)
        }

        assertEquals(450L, tempCacheDir.listFiles()?.sumOf { it.length() })

        // Evict down to 300 bytes
        val deleted = manager.cleanCache(maxSizeBytes = 300L, maxAgeMs = 100_000L, force = true)

        // Should evict file1 (150 bytes), bringing total to 300 bytes (file2 + file3)
        assertEquals(1, deleted)
        assertFalse(file1.exists(), "Oldest file must be evicted first")
        assertTrue(file2.exists(), "Middle file must be preserved within capacity")
        assertTrue(file3.exists(), "Newest file must be preserved within capacity")
        assertEquals(300L, tempCacheDir.listFiles()?.sumOf { it.length() })
    }

    @Test
    fun testActiveFileProtectionPreventsEviction() {
        val manager = SubtitleCacheManager(
            cacheDir = tempCacheDir,
            maxCacheSizeBytes = 100L, // Very low limit to force eviction
            maxSubtitleAgeMs = 500L, // Expired TTL
            cleanupThrottleMs = 0L
        )

        // Create file that is both expired AND exceeds cache size, BUT is actively being played
        val activeFile = File(tempCacheDir, "active_playing_1.srt").apply {
            writeBytes(ByteArray(200) { 1 })
            setLastModified(System.currentTimeMillis() - 5000L) // 5s old (expired)
        }

        val normalExpiredFile = File(tempCacheDir, "normal_expired_2.srt").apply {
            writeBytes(ByteArray(200) { 2 })
            setLastModified(System.currentTimeMillis() - 5000L)
        }

        // Mark activeFile as in-use
        manager.markActive(activeFile)
        assertTrue(manager.isActive(activeFile))

        // Run cleanup
        val deleted = manager.cleanCache(maxSizeBytes = 100L, maxAgeMs = 500L, force = true)

        assertEquals(1, deleted)
        assertFalse(normalExpiredFile.exists(), "Inactive expired file must be evicted")
        assertTrue(activeFile.exists(), "Active file must NEVER be deleted during playback")

        // Unmark active and clean again
        manager.markInactive(activeFile)
        assertFalse(manager.isActive(activeFile))

        val deleted2 = manager.cleanCache(maxSizeBytes = 100L, maxAgeMs = 500L, force = true)
        assertEquals(1, deleted2)
        assertFalse(activeFile.exists(), "Once deactivated, file can be evicted")
    }

    @Test
    fun testInProgressDownloadProtection() {
        val manager = SubtitleCacheManager(
            cacheDir = tempCacheDir,
            cleanupThrottleMs = 0L
        )

        val now = System.currentTimeMillis()

        // 1. In-progress download (10 seconds old, newer than 5 min window)
        val inProgressFile = File(tempCacheDir, "stream_sub.srt.downloading").apply {
            writeBytes(ByteArray(100) { 1 })
            setLastModified(now - 10_000L)
        }

        // 2. Abandoned download from a crashed session (10 minutes old > 5 min window)
        val abandonedFile = File(tempCacheDir, "crashed_sub.srt.downloading").apply {
            writeBytes(ByteArray(100) { 2 })
            setLastModified(now - 600_000L)
        }

        // Run cleanup with low size threshold
        val deleted = manager.cleanCache(maxSizeBytes = 50L, maxAgeMs = 100_000L, force = true)

        assertEquals(1, deleted)
        assertFalse(abandonedFile.exists(), "Abandoned download file older than 5 min must be cleaned up")
        assertTrue(inProgressFile.exists(), "In-progress download file must be protected")
    }

    @Test
    fun testThrottlingPreventsFrequentScansUnlessForced() {
        val manager = SubtitleCacheManager(
            cacheDir = tempCacheDir,
            maxSubtitleAgeMs = 100L,
            cleanupThrottleMs = 60_000L // 1 minute throttle
        )

        val expiredFile = File(tempCacheDir, "exp_1.srt").apply {
            writeText("expired")
            setLastModified(System.currentTimeMillis() - 5000L)
        }

        // 1. First run executes and sets lastCleanupTimestamp
        val deleted1 = manager.cleanCache(maxSizeBytes = 1000L, maxAgeMs = 100L, force = false)
        assertEquals(1, deleted1)
        assertFalse(expiredFile.exists())

        // Create another expired file immediately
        val expiredFile2 = File(tempCacheDir, "exp_2.srt").apply {
            writeText("expired 2")
            setLastModified(System.currentTimeMillis() - 5000L)
        }

        // 2. Immediate second run without force -> throttled, returns 0 without deleting
        val deleted2 = manager.cleanCache(maxSizeBytes = 1000L, maxAgeMs = 100L, force = false)
        assertEquals(0, deleted2, "Immediate subsequent run should be throttled")
        assertTrue(expiredFile2.exists(), "File remains because cleanup was throttled")

        // 3. Third run WITH force=true -> bypasses throttle
        val deleted3 = manager.cleanCache(maxSizeBytes = 1000L, maxAgeMs = 100L, force = true)
        assertEquals(1, deleted3, "Forced run must bypass throttle")
        assertFalse(expiredFile2.exists(), "File should be evicted on forced cleanup")
    }

    @Test
    fun testSaveAndGetCachedSubtitleRoundTrip() {
        val manager = SubtitleCacheManager(cacheDir = tempCacheDir)

        assertNull(manager.getCachedSubtitle("Inception", "sub_en_1"))

        val content = "1\n00:00:01,000 --> 00:00:05,000\nDreaming inside a dream.".toByteArray()
        val saved = manager.saveSubtitle("Inception", "sub_en_1", content)

        assertTrue(saved.exists())
        assertEquals(content.size.toLong(), saved.length())

        val retrieved = manager.getCachedSubtitle("Inception", "sub_en_1")
        assertNotNull(retrieved)
        assertEquals(saved.absolutePath, retrieved.absolutePath)
        assertEquals(String(content), retrieved.readText())
    }

    @Test
    fun testForeignFilesAreIgnoredAndProtected() {
        val manager = SubtitleCacheManager(cacheDir = tempCacheDir, cleanupThrottleMs = 0L)

        // Place an unrelated file (e.g. .json or .txt or directory) in cache directory
        val foreignFile = File(tempCacheDir, "settings_backup.json").apply {
            writeText("{ \"safe\": true }")
            setLastModified(System.currentTimeMillis() - 100_000_000L) // Very old
        }

        manager.cleanCache(maxSizeBytes = 1L, maxAgeMs = 1L, force = true)

        assertTrue(foreignFile.exists(), "Non-subtitle files must NEVER be deleted by SubtitleCacheManager")
    }
}
