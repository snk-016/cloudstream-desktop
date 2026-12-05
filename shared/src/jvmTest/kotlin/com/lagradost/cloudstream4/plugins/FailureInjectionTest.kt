package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream4.viewmodels.DigestPair
import com.lagradost.cloudstream4.viewmodels.PluginDownloadSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry

/**
 * Phase 6.5 Step 3 — Security Failure-Injection Test Suite.
 * Directly exercises the 7 security failure scenarios specified in Phase 6.5 Step 3:
 * 1. Invalid SHA-256 metadata.
 * 2. Valid metadata with a mismatching downloaded file.
 * 3. Malicious internalName attempting path traversal.
 * 4. Corrupted JAR files (DEX-only or no JVM classes).
 * 5. A plugin that fails during class loading.
 * 6. A plugin that registers partially and then throws an exception.
 * 7. Updating a plugin when the download fails (atomic rollback).
 */
class FailureInjectionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sha256(bytes: ByteArray): String {
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    private fun writeJar(file: File, entries: Map<String, ByteArray>) {
        JarOutputStream(FileOutputStream(file)).use { jos ->
            for ((name, bytes) in entries) {
                jos.putNextEntry(ZipEntry(name))
                jos.write(bytes)
                jos.closeEntry()
            }
        }
    }

    // 1. Invalid SHA-256 metadata
    @Test
    fun failureInjection_1_invalidSha256MetadataRejected() = runBlocking {
        val testConfigDir = tempFolder.newFolder("fi_cfg_1")
        val testPluginsDir = tempFolder.newFolder("fi_plg_1")
        val testCacheDir = tempFolder.newFolder("fi_cch_1")

        val manager = DesktopRepositoryManager(configDir = testConfigDir, pluginsDir = testPluginsDir, cacheDir = testCacheDir)

        val malformedSource = PluginDownloadSource(
            size = 1000L,
            internalName = "MalformedHashPlugin",
            pluginUrl = "https://example.com/plugin.jar",
            repositoryUrl = "https://example.com/repo.json",
            digest = null,
            rawHash = "malformed_not_hex_hash_string"
        )

        try {
            manager.downloadPlugin(malformedSource) { _, _ -> }
            fail("Download must be rejected when repository metadata specifies invalid hash")
        } catch (e: IllegalArgumentException) {
            assertTrue("Exception message indicates malformed hash", e.message?.contains("invalid or malformed") == true)
        }
        assertEquals("Cache dir must remain clean", 0, testCacheDir.listFiles()?.size ?: 0)
        assertFalse(File(testPluginsDir, "MalformedHashPlugin.jar").exists())
    }

    // 2. Valid metadata with a mismatching downloaded file
    @Test
    fun failureInjection_2_mismatchingHashRejectsAndCleansTempFile() = runBlocking {
        val testConfigDir = tempFolder.newFolder("fi_cfg_2")
        val testPluginsDir = tempFolder.newFolder("fi_plg_2")
        val testCacheDir = tempFolder.newFolder("fi_cch_2")

        val jarBytes = "dummy_jar_payload_bytes".toByteArray()
        val server = com.sun.net.httpserver.HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/mismatch.jar") { ex ->
            ex.sendResponseHeaders(200, jarBytes.size.toLong())
            ex.responseBody.use { it.write(jarBytes) }
        }
        server.start()

        val port = server.address.port
        val url = "http://127.0.0.1:$port/mismatch.jar"

        try {
            val manager = DesktopRepositoryManager(configDir = testConfigDir, pluginsDir = testPluginsDir, cacheDir = testCacheDir)
            // Metadata specifies expected hash A, but server serves content with hash B
            val expectedHash = "1111111111111111111111111111111111111111111111111111111111111111"
            val source = PluginDownloadSource(
                size = jarBytes.size.toLong(),
                internalName = "MismatchPlugin",
                pluginUrl = url,
                repositoryUrl = "https://example.com/repo.json",
                digest = DigestPair.parse(expectedHash),
                rawHash = expectedHash
            )

            try {
                manager.downloadPlugin(source) { _, _ -> }
                fail("Download must throw IllegalStateException on hash mismatch")
            } catch (e: IllegalStateException) {
                assertTrue(e.message?.contains("Extension digest mismatch") == true)
            }

            assertEquals("Temp files must be deleted immediately upon mismatch", 0, testCacheDir.listFiles()?.size ?: 0)
            assertFalse(File(testPluginsDir, "MismatchPlugin.jar").exists())
        } finally {
            server.stop(0)
        }
    }

    // 3. Malicious internalName attempting path traversal
    @Test
    fun failureInjection_3_maliciousInternalNameTraversalsRejected() = runBlocking {
        val testConfigDir = tempFolder.newFolder("fi_cfg_3")
        val testPluginsDir = tempFolder.newFolder("fi_plg_3")
        val testCacheDir = tempFolder.newFolder("fi_cch_3")

        val manager = DesktopRepositoryManager(configDir = testConfigDir, pluginsDir = testPluginsDir, cacheDir = testCacheDir)

        val traversalNames = listOf(
            "../../escaped_evil",
            "..\\..\\escaped_evil",
            "/etc/shadow",
            "C:\\Windows\\System32\\cmd",
            "payload:evil",
            "CON",
            "NUL"
        )

        for (malicious in traversalNames) {
            val source = PluginDownloadSource(
                size = 1000L,
                internalName = malicious,
                pluginUrl = "https://example.com/test.jar",
                repositoryUrl = "https://example.com/repo.json",
                digest = null
            )
            try {
                manager.downloadPlugin(source) { _, _ -> }
                fail("downloadPlugin must reject traversal internalName '$malicious'")
            } catch (e: IllegalArgumentException) {
                // Expected
            }
        }
        // Verify no files created in parent directories
        assertFalse(File(testPluginsDir.parentFile, "escaped_evil.jar").exists())
    }

    // 4. Corrupted JAR files (DEX-only or no JVM classes)
    @Test
    fun failureInjection_4_corruptedOrDexOnlyJarRejected() = runBlocking {
        val testConfigDir = tempFolder.newFolder("fi_cfg_4")
        val testPluginsDir = tempFolder.newFolder("fi_plg_4")
        val testCacheDir = tempFolder.newFolder("fi_cch_4")

        // Build a DEX-only JAR
        val dexFile = tempFolder.newFile("dex_only.jar")
        writeJar(dexFile, mapOf("classes.dex" to "dex\n035\u0000".toByteArray()))
        val dexBytes = dexFile.readBytes()
        val dexHash = sha256(dexBytes)

        val server = com.sun.net.httpserver.HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/dex.jar") { ex ->
            ex.sendResponseHeaders(200, dexBytes.size.toLong())
            ex.responseBody.use { it.write(dexBytes) }
        }
        server.start()

        val port = server.address.port
        val url = "http://127.0.0.1:$port/dex.jar"

        try {
            val manager = DesktopRepositoryManager(configDir = testConfigDir, pluginsDir = testPluginsDir, cacheDir = testCacheDir)
            val source = PluginDownloadSource(
                size = dexBytes.size.toLong(),
                internalName = "DexOnlyPlugin",
                pluginUrl = url,
                repositoryUrl = "https://example.com/repo.json",
                digest = DigestPair.parse(dexHash),
                rawHash = dexHash
            )

            try {
                manager.downloadPlugin(source) { _, _ -> }
                fail("Pre-flight check must reject Dalvik DEX archive")
            } catch (e: IllegalArgumentException) {
                assertTrue("Exception mentions DEX refusal", e.message?.contains("Android Dalvik DEX") == true)
            }
            assertFalse(File(testPluginsDir, "DexOnlyPlugin.jar").exists())
            assertEquals("Temp files deleted after rejection", 0, testCacheDir.listFiles()?.size ?: 0)
        } finally {
            server.stop(0)
        }
    }

    // 5. A plugin that fails during class loading
    @Test
    fun failureInjection_5_classLoadingFailureReleasesJarLock() = runBlocking {
        val testPluginsDir = tempFolder.newFolder("fi_plg_5")
        val jarFile = File(testPluginsDir, "MissingClassPlugin.jar")

        val manifestJson = """
            {
                "name": "MissingClassPlugin",
                "pluginClassName": "com.missing.ClassDoesNotExist",
                "version": 1
            }
        """.trimIndent()
        writeJar(jarFile, mapOf("manifest.json" to manifestJson.toByteArray(), "dummy/Dummy.class" to byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte())))

        val loader = DesktopPluginLoader()
        val result = loader.loadPlugin(jarFile)
        assertTrue("Loading missing class must fail", result.isFailure)

        // Verify classloader closed and file lock released: file can be deleted immediately
        assertTrue("JAR file lock must be released immediately allowing deletion", jarFile.delete())
        assertFalse(jarFile.exists())
    }

    // 6. A plugin that registers partially and then throws an exception
    @Test
    fun failureInjection_6_partialRegistrationRollbackOnLoadException() = runBlocking {
        val testPluginsDir = tempFolder.newFolder("fi_plg_6")
        val jarFile = File(testPluginsDir, "PartialCrashPlugin.jar")

        val stubClass = CrashingLoadPluginStub::class.java
        val stubPath = stubClass.name.replace('.', '/') + ".class"
        val classBytes = stubClass.classLoader.getResourceAsStream(stubPath)!!.readBytes()
        val manifestJson = """
            {
                "name": "PartialCrashPlugin",
                "pluginClassName": "${stubClass.name}",
                "version": 1
            }
        """.trimIndent()
        writeJar(jarFile, mapOf("manifest.json" to manifestJson.toByteArray(), stubPath to classBytes))

        val loader = DesktopPluginLoader()
        val result = loader.loadPlugin(jarFile)
        assertTrue("Plugin load() throwing exception must report failure", result.isFailure)

        // Verify partial API was rolled back and unmapped
        assertNull("Partial API mapping must be removed from APIHolder.apis", APIHolder.apis.firstOrNull { it.name == "PartialLeakedApi" })
        val inAll = APIHolder.allProviders.withLock { APIHolder.allProviders.firstOrNull { it.name == "PartialLeakedApi" } }
        assertNull("Partial API mapping must be removed from allProviders", inAll)

        // Verify classloader closed and file lock released
        assertTrue("JAR file lock must be released allowing deletion", jarFile.delete())
        assertFalse(jarFile.exists())
    }

    // 7. Updating a plugin when the download fails (atomic rollback)
    @Test
    fun failureInjection_7_atomicRollbackPreservesOriginalOnFailedUpdate() = runBlocking {
        val testConfigDir = tempFolder.newFolder("fi_cfg_7")
        val testPluginsDir = tempFolder.newFolder("fi_plg_7")
        val testCacheDir = tempFolder.newFolder("fi_cch_7")

        // 1. Establish an existing installed plugin
        val targetFile = File(testPluginsDir, "OriginalPlugin.jar")
        targetFile.writeText("original_plugin_v1_payload_content")
        val originalLength = targetFile.length()
        val originalContent = targetFile.readText()

        val manager = DesktopRepositoryManager(configDir = testConfigDir, pluginsDir = testPluginsDir, cacheDir = testCacheDir)

        // 2. Attempt an update from an unreachable or failing URL
        val updateSource = PluginDownloadSource(
            size = 5000L,
            internalName = "OriginalPlugin",
            pluginUrl = "http://127.0.0.1:59999/unreachable_update.jar",
            repositoryUrl = "https://example.com/repo.json",
            digest = null
        )

        try {
            manager.downloadPlugin(updateSource) { _, _ -> }
            fail("Download from unreachable host must fail")
        } catch (_: Throwable) {
            // Expected
        }

        // 3. Verify original plugin file is preserved exactly as it was
        assertTrue("Original plugin file must exist after failed update", targetFile.exists())
        assertEquals("Original plugin length must be preserved", originalLength, targetFile.length())
        assertEquals("Original plugin content must be preserved", originalContent, targetFile.readText())

        // 4. Verify no lingering .bak file remains
        assertFalse(File(testPluginsDir, "OriginalPlugin.jar.bak").exists())
    }
}

// Test stub that throws during load() and partially registers an API
open class CrashingLoadPluginStub : BasePlugin() {
    override fun load() {
        val dummy = object : MainAPI() {
            override var name = "PartialLeakedApi"
            override var mainUrl = "https://example.com"
        }
        dummy.sourcePlugin = filename
        APIHolder.allProviders.add(dummy)
        APIHolder.addPluginMapping(dummy)
        throw RuntimeException("Intentional crash during plugin load() execution")
    }
}
