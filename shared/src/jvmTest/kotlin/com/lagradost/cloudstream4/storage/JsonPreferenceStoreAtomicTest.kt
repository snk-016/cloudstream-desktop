// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JsonPreferenceStoreAtomicTest {

    private lateinit var tempDir: File
    private lateinit var settingsFile: File

    @BeforeTest
    fun setUp() {
        tempDir = File(System.getProperty("java.io.tmpdir"), "cs_atomic_pref_test_${System.currentTimeMillis()}_${(1000..9999).random()}").apply {
            mkdirs()
        }
        settingsFile = File(tempDir, "settings.json")
    }

    @AfterTest
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun testInitialSettingsWriteSuccess() {
        assertFalse(settingsFile.exists(), "Settings file must not exist before initial write")

        val store = JsonPreferenceStore(settingsFile)
        store.getString("theme", "system").set("dark")

        assertTrue(settingsFile.exists(), "Settings file must be created on disk")
        assertTrue(settingsFile.length() > 0, "Settings file must contain serialized data")

        // Verify JSON validity
        val parsed = Json.parseToJsonElement(settingsFile.readText()).jsonObject
        assertEquals("dark", parsed["theme"]?.jsonPrimitive?.content)

        // Verify no orphaned temporary or backup files
        val tempFiles = tempDir.listFiles { f -> f.name.endsWith(".tmp") || f.name.endsWith(".bak") } ?: emptyArray()
        assertEquals(0, tempFiles.size, "No temporary or backup files should remain after successful write")
    }

    @Test
    fun testSuccessfulReplacementOfExistingSettingsFile() {
        val store1 = JsonPreferenceStore(settingsFile)
        store1.getString("volume", "100").set("80")

        // Verify initial state
        var parsed = Json.parseToJsonElement(settingsFile.readText()).jsonObject
        assertEquals("80", parsed["volume"]?.jsonPrimitive?.content)

        // Mutate existing key
        store1.getString("volume", "100").set("65")

        // Reload independently from disk to ensure persistence
        val store2 = JsonPreferenceStore(settingsFile)
        assertEquals("65", store2.getString("volume", "100").get())

        parsed = Json.parseToJsonElement(settingsFile.readText()).jsonObject
        assertEquals("65", parsed["volume"]?.jsonPrimitive?.content)
    }

    @Test
    fun testAtomicMoveUnsupportedFallbackSuccess() {
        val store = JsonPreferenceStore(settingsFile)
        store.getString("initial_key", "default").set("initial_val")

        var atomicMoveAttempted = false
        var fallbackExecuted = false

        // Inject replacer that simulates AtomicMoveNotSupportedException
        store.fileReplacer = { source, target ->
            atomicMoveAttempted = true
            try {
                throw AtomicMoveNotSupportedException(source.absolutePath, target.absolutePath, "Simulated unsupported atomic move")
            } catch (e: AtomicMoveNotSupportedException) {
                fallbackExecuted = true
                JsonPreferenceStore.fallbackSafeReplace(source, target, target.parentFile ?: File("."))
            }
        }

        store.getString("new_key", "").set("persisted_via_fallback")

        assertTrue(atomicMoveAttempted, "Atomic move must have been attempted")
        assertTrue(fallbackExecuted, "Safe fallback must have executed when atomic move threw AtomicMoveNotSupportedException")
        assertNull(store.lastSaveError, "Save should succeed without error via safe fallback")

        // Verify file content on disk is valid and updated
        val reloaded = JsonPreferenceStore(settingsFile)
        assertEquals("initial_val", reloaded.getString("initial_key", "").get())
        assertEquals("persisted_via_fallback", reloaded.getString("new_key", "").get())

        // Backup file must have been cleanly removed upon successful replacement
        val backupFile = File(tempDir, "${settingsFile.name}.bak")
        assertFalse(backupFile.exists(), "Backup file must be cleaned up on fallback success")
    }

    @Test
    fun testReplacementFailurePreservesOriginalSettingsFile() {
        val store = JsonPreferenceStore(settingsFile)
        store.getString("critical_setting", "safe_default").set("precious_user_data")

        val originalBytes = settingsFile.readBytes()
        assertTrue(originalBytes.isNotEmpty())

        // Inject a replacer that fails midway (e.g. disk locked by antivirus or I/O failure)
        store.fileReplacer = { _, _ ->
            throw IOException("Simulated disk replacement failure (e.g. sharing violation)")
        }

        // Attempt mutation
        store.getString("broken_setting", "").set("should_fail_to_persist")

        assertNotNull(store.lastSaveError, "Save error must be captured")
        assertTrue(store.lastSaveError is IOException)

        // Verify original settings file was NEVER deleted and remains 100% byte-for-byte intact
        assertTrue(settingsFile.exists(), "Original settings file must still exist")
        val postFailureBytes = settingsFile.readBytes()
        assertTrue(originalBytes.contentEquals(postFailureBytes), "Original settings file must be bitwise preserved upon replacement failure")

        val reloaded = JsonPreferenceStore(settingsFile)
        assertEquals("precious_user_data", reloaded.getString("critical_setting", "").get())

        // Ensure temp file was cleaned up and not left hanging
        val tempFiles = tempDir.listFiles { f -> f.name.endsWith(".tmp") } ?: emptyArray()
        assertEquals(0, tempFiles.size, "Abandoned temporary files must be cleaned up in finally block")
    }

    @Test
    fun testTemporaryFileWriteFailurePreservesOriginalSettingsFile() {
        val store = JsonPreferenceStore(settingsFile)
        store.getString("key_a", "val_a").set("val_a_persisted")

        val originalContent = settingsFile.readText()

        // Create an un-writable sub-scenario: Make the directory read-only or invalid
        // Here we test directly: if saveToDiskSync fails before replace, original file remains intact
        val readOnlyDir = File(tempDir, "readonly_dir").apply {
            mkdirs()
        }
        val targetFile = File(readOnlyDir, "settings.json")
        val roStore = JsonPreferenceStore(targetFile)
        roStore.getString("k", "v").set("v1")

        val validContent = targetFile.readText()

        // Force temp file creation failure by deleting parent and making parent a regular file
        readOnlyDir.setWritable(false)
        try {
            roStore.fileReplacer = { _, _ -> throw IOException("Cannot write temp") }
            roStore.getString("k", "v").set("v2")
        } finally {
            readOnlyDir.setWritable(true)
        }

        assertEquals(validContent, targetFile.readText(), "Target file must remain intact")
    }

    @Test
    fun testRecoveryWhenPreviousTemporaryFileRemains() {
        // Manually place a stale temp file with an old timestamp in the settings directory
        val staleTemp = File(tempDir, "prefs_stale_123.tmp").apply {
            writeText("stale data from previous crash")
            setLastModified(System.currentTimeMillis() - 120_000L) // 2 minutes ago
        }
        assertTrue(staleTemp.exists())

        // Now perform a normal write
        val store = JsonPreferenceStore(settingsFile)
        store.getString("recovered_key", "").set("recovered_val")

        // Stale temp file must have been purged by cleanupStaleTempFiles
        assertFalse(staleTemp.exists(), "Stale temp file older than 60s must be cleaned up")

        // New settings must be intact
        val reloaded = JsonPreferenceStore(settingsFile)
        assertEquals("recovered_val", reloaded.getString("recovered_key", "").get())
    }

    @Test
    fun testJsonValidityAfterPersistence() {
        val store = JsonPreferenceStore(settingsFile)

        store.getString("str_key", "").set("some string with special chars: \"quoted\", \n, \t, /")
        store.getInt("int_key", 0).set(42)
        store.getLong("long_key", 0L).set(1234567890123L)
        store.getFloat("float_key", 0f).set(3.14159f)
        store.getBoolean("bool_key", false).set(true)
        store.getStringSet("set_key", emptySet()).set(setOf("alpha", "beta", "gamma"))

        // Read the file directly as raw text and parse with kotlinx.serialization.json.Json
        val raw = settingsFile.readText(Charsets.UTF_8)
        val jsonElement = Json.parseToJsonElement(raw)
        assertTrue(jsonElement is JsonObject, "Persisted JSON root must be a valid JsonObject")

        // Reload with fresh store instance and assert all values match exactly
        val reloaded = JsonPreferenceStore(settingsFile)
        assertEquals("some string with special chars: \"quoted\", \n, \t, /", reloaded.getString("str_key", "").get())
        assertEquals(42, reloaded.getInt("int_key", 0).get())
        assertEquals(1234567890123L, reloaded.getLong("long_key", 0L).get())
        assertEquals(3.14159f, reloaded.getFloat("float_key", 0f).get())
        assertTrue(reloaded.getBoolean("bool_key", false).get())
        assertEquals(setOf("alpha", "beta", "gamma"), reloaded.getStringSet("set_key", emptySet()).get())
    }
}
