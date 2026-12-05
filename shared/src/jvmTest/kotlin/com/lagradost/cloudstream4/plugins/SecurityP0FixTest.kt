package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.viewmodels.DigestPair
import com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility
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
import java.security.MessageDigest
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry

open class TestSecurityPluginStub : com.lagradost.cloudstream3.plugins.BasePlugin() {
    override fun load() {}
}

/**
 * Phase 6.5 Step 1 — P0 Security Fixes Verification Test Suite.
 * Covers:
 * 1. SHA-256 bare 64-char hex, prefixed formats, case-insensitivity, and safe malformed hash rejection.
 * 2. Missing/invalid expected hash rejection (preventing silent bypass when metadata specifies a hash).
 * 3. Hash mismatch rejection and temp file cleanup during download.
 * 4. Successful installation when valid digest matches file content.
 * 5. Path traversal rejection in internalName (.., separators, absolute paths, Windows illegal chars, reserved device names).
 * 6. Canonical path containment enforcement inside plugins directory.
 * 7. Acceptance of valid plugin names.
 * 8. Protection against arbitrary file deletion in deletePlugin.
 */
class SecurityP0FixTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createValidJvmJar(file: File, pluginName: String = "TestPlugin", version: Int = 1): ByteArray {
        val stubClassName = TestSecurityPluginStub::class.java.name
        val resourcePath = stubClassName.replace('.', '/') + ".class"
        val classBytes = TestSecurityPluginStub::class.java.classLoader.getResourceAsStream(resourcePath)?.readBytes()
            ?: byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte())

        JarOutputStream(FileOutputStream(file)).use { jos ->
            val manifestJson = """
                {
                    "name": "$pluginName",
                    "pluginClassName": "$stubClassName",
                    "version": $version
                }
            """.trimIndent()
            jos.putNextEntry(ZipEntry("manifest.json"))
            jos.write(manifestJson.toByteArray())
            jos.closeEntry()

            jos.putNextEntry(ZipEntry(resourcePath))
            jos.write(classBytes)
            jos.closeEntry()
        }
        return file.readBytes()
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    // ==========================================
    // 1. SHA-256 Hash Parsing & Validation Tests
    // ==========================================

    @Test
    fun testValidSha256FormatsAreParsedSuccessfully() {
        val bareLower = "4bdbc1b6de85e8f9e1eb9f1698c2b312962f7031a75cc38c2e043da5320a96ff"
        val bareUpper = bareLower.uppercase()

        // 1. Bare 64 hex characters (lowercase)
        val p1 = DigestPair.parse(bareLower)
        assertNotNull("Bare lowercase 64-char hex must be parsed", p1)
        assertEquals("sha256", p1?.algorithm)
        assertEquals(32, p1?.digest?.size)

        // 2. Bare 64 hex characters (uppercase)
        val p2 = DigestPair.parse(bareUpper)
        assertNotNull("Bare uppercase 64-char hex must be parsed", p2)
        assertEquals("sha256", p2?.algorithm)
        assertEquals(32, p2?.digest?.size)
        assertTrue("Digest byte arrays must match", p1!!.digest.contentEquals(p2!!.digest))

        // 3. With whitespace
        val p3 = DigestPair.parse("   $bareLower   ")
        assertNotNull("Whitespace-padded hash must be trimmed and parsed", p3)
        assertEquals("sha256", p3?.algorithm)

        // 4. Prefixed formats
        val prefixes = listOf("sha256:", "sha256-", "SHA256:", "SHA256-", "sha-256:", "sha-256-", "SHA-256:", "SHA-256-")
        for (prefix in prefixes) {
            val parsed = DigestPair.parse("$prefix$bareLower")
            assertNotNull("Prefix '$prefix' must be parsed successfully", parsed)
            assertEquals("sha256", parsed?.algorithm)
            assertEquals(32, parsed?.digest?.size)
        }
    }

    @Test
    fun testMalformedAndInvalidHashesAreRejectedSafely() {
        val invalidInputs = listOf(
            null,
            "",
            "   ",
            "not_a_hash",
            "4bdbc1b6de85e8f9e1eb9f1698c2b312962f7031a75cc38c2e043da5320a96f", // 63 chars
            "4bdbc1b6de85e8f9e1eb9f1698c2b312962f7031a75cc38c2e043da5320a96ff0", // 65 chars
            "4bdbc1b6de85e8f9e1eb9f1698c2b312962f7031a75cc38c2e043da5320a96zz", // non-hex chars
            "sha256:",
            "sha256-",
            "sha256:123", // odd length
            "sha256:010203", // only 3 bytes instead of 32
            "sha256:4bdbc1b6de85e8f9e1eb9f1698c2b312962f7031a75cc38c2e043da5320a96zz", // non-hex in value
            "unknown:4bdbc1b6de85e8f9e1eb9f1698c2b312962f7031a75cc38c2e043da5320a96ff", // unsupported algo
            ":4bdbc1b6de85e8f9e1eb9f1698c2b312962f7031a75cc38c2e043da5320a96ff", // empty algo
            "-4bdbc1b6de85e8f9e1eb9f1698c2b312962f7031a75cc38c2e043da5320a96ff",
            "../../payload"
        )

        for (input in invalidInputs) {
            val parsed = DigestPair.parse(input)
            assertNull("Malformed or invalid hash input '$input' must return null safely", parsed)
        }
    }

    // ==========================================
    // 2. Download Path & Integrity Enforcement Tests
    // ==========================================

    @Test
    fun testMissingOrInvalidExpectedHashRefusesDownloadWhenMetadataHasHash() = runBlocking {
        val testConfigDir = tempFolder.newFolder("cfg_hash_fail")
        val testPluginsDir = tempFolder.newFolder("plg_hash_fail")
        val testCacheDir = tempFolder.newFolder("cch_hash_fail")

        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val sourceWithMalformedHash = PluginDownloadSource(
            size = 1000L,
            internalName = "TestPlugin",
            pluginUrl = "https://example.com/TestPlugin.jar",
            repositoryUrl = "https://example.com/repo.json",
            digest = null, // Parsing failed because rawHash is malformed
            rawHash = "malformed_not_hex_checksum"
        )

        try {
            manager.downloadPlugin(sourceWithMalformedHash) { _, _ -> }
            fail("downloadPlugin must reject package when repository metadata specifies a malformed hash")
        } catch (e: IllegalArgumentException) {
            assertTrue("Exception must mention invalid/malformed repository digest", e.message?.contains("invalid or malformed") == true)
        }

        // Verify that no stray temp file is left in cacheDir
        val cacheFiles = testCacheDir.listFiles() ?: emptyArray()
        assertEquals("Cache dir must be clean after download rejection", 0, cacheFiles.size)
    }

    @Test
    fun testSha256MismatchRejectsInstallationAndDeletesTempFile() = runBlocking {
        val testConfigDir = tempFolder.newFolder("cfg_mismatch")
        val testPluginsDir = tempFolder.newFolder("plg_mismatch")
        val testCacheDir = tempFolder.newFolder("cch_mismatch")

        // Create a real valid JAR on disk and serve via lightweight local HTTP server
        val dummyJar = tempFolder.newFile("dummy.jar")
        val jarBytes = createValidJvmJar(dummyJar, pluginName = "MismatchPlugin")

        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/MismatchPlugin.jar") { exchange ->
            exchange.sendResponseHeaders(200, jarBytes.size.toLong())
            exchange.responseBody.use { it.write(jarBytes) }
        }
        server.start()

        val port = server.address.port
        val serverUrl = "http://127.0.0.1:$port/MismatchPlugin.jar"

        try {
            val manager = DesktopRepositoryManager(
                configDir = testConfigDir,
                pluginsDir = testPluginsDir,
                cacheDir = testCacheDir
            )

            // Expected hash is intentionally wrong
            val wrongHash = "0000000000000000000000000000000000000000000000000000000000000000"
            val source = PluginDownloadSource(
                size = jarBytes.size.toLong(),
                internalName = "MismatchPlugin",
                pluginUrl = serverUrl,
                repositoryUrl = "https://example.com/repo.json",
                digest = DigestPair.parse(wrongHash),
                rawHash = wrongHash
            )

            try {
                manager.downloadPlugin(source) { _, _ -> }
                fail("downloadPlugin must reject installation when SHA-256 digest mismatches")
            } catch (e: IllegalStateException) {
                assertTrue("Exception must mention digest mismatch", e.message?.contains("Extension digest mismatch") == true)
            }

            // Ensure target plugin was NOT installed
            assertFalse(File(testPluginsDir, "MismatchPlugin.jar").exists())

            // Ensure temp file was cleaned up
            val cacheFiles = testCacheDir.listFiles() ?: emptyArray()
            assertEquals("Cache directory must not leak temp files on hash mismatch", 0, cacheFiles.size)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun testValidBareSha256SuccessfullyInstallsPlugin() = runBlocking {
        val testConfigDir = tempFolder.newFolder("cfg_valid_install")
        val testPluginsDir = tempFolder.newFolder("plg_valid_install")
        val testCacheDir = tempFolder.newFolder("cch_valid_install")

        val sourceJar = tempFolder.newFile("ValidPluginSource.jar")
        val jarBytes = createValidJvmJar(sourceJar, pluginName = "ValidPlugin")
        val validSha256 = sha256Hex(jarBytes)

        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/ValidPlugin.jar") { exchange ->
            exchange.sendResponseHeaders(200, jarBytes.size.toLong())
            exchange.responseBody.use { it.write(jarBytes) }
        }
        server.start()

        val port = server.address.port
        val serverUrl = "http://127.0.0.1:$port/ValidPlugin.jar"

        try {
            val manager = DesktopRepositoryManager(
                configDir = testConfigDir,
                pluginsDir = testPluginsDir,
                cacheDir = testCacheDir
            )

            val source = PluginDownloadSource(
                size = jarBytes.size.toLong(),
                internalName = "ValidPlugin",
                pluginUrl = serverUrl,
                repositoryUrl = "https://example.com/repo.json",
                digest = DigestPair.parse(validSha256), // Valid bare 64-char hex hash
                rawHash = validSha256
            )

            val installedPath = manager.downloadPlugin(source) { _, _ -> }
            val installedFile = File(installedPath)
            assertTrue("Installed JAR must exist in plugins directory", installedFile.exists())
            assertEquals("Installed file must match source size", jarBytes.size.toLong(), installedFile.length())
            assertEquals("Installed file parent must be plugins directory", testPluginsDir.canonicalFile, installedFile.canonicalFile.parentFile)
        } finally {
            server.stop(0)
        }
    }

    // ==========================================
    // 3. Path Traversal & Containment Tests
    // ==========================================

    @Test
    fun testPathTraversalInInternalNameIsRejected() {
        val maliciousNames = listOf(
            "../../evil",
            "..\\..\\evil",
            "../payload",
            "..\\payload",
            "/etc/passwd",
            "\\Windows\\System32\\cmd",
            "C:\\Windows\\System32\\cmd",
            "C:payload",
            "evil:name",
            "evil<name>",
            "evil\"name",
            "evil|pipe",
            "evil?question",
            "evil*star",
            "CON",
            "con",
            "NUL",
            "nul",
            "PRN",
            "AUX",
            "COM1",
            "LPT1",
            "name.",
            "name ",
            "",
            "   "
        )

        for (malicious in maliciousNames) {
            try {
                DesktopRepositoryManager.validateInternalName(malicious)
                fail("validateInternalName must reject dangerous or illegal internalName: '$malicious'")
            } catch (e: IllegalArgumentException) {
                // Expected
            }
        }
    }

    @Test
    fun testValidPluginNamesAreAccepted() {
        val validNames = listOf(
            "AkwamProvider",
            "re-3arabi",
            "arabseed",
            "my_plugin_123",
            "Plugin-V2",
            "provider.movie"
        )

        for (valid in validNames) {
            val validated = DesktopRepositoryManager.validateInternalName(valid)
            assertEquals("Valid plugin name must be preserved", valid, validated)
        }
    }

    @Test
    fun testDownloadPluginRejectsPathTraversalBeforeFileCreation() = runBlocking {
        val testConfigDir = tempFolder.newFolder("cfg_traversal")
        val testPluginsDir = tempFolder.newFolder("plg_traversal")
        val testCacheDir = tempFolder.newFolder("cch_traversal")

        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val traversalSource = PluginDownloadSource(
            size = 1000L,
            internalName = "../../escaped_evil",
            pluginUrl = "https://example.com/test.jar",
            repositoryUrl = "https://example.com/repo.json",
            digest = null
        )

        try {
            manager.downloadPlugin(traversalSource) { _, _ -> }
            fail("downloadPlugin must reject internalName with path traversal sequences")
        } catch (e: IllegalArgumentException) {
            assertTrue("Exception message must describe forbidden traversal", e.message?.contains("forbidden") == true || e.message?.contains("separators") == true)
        }

        // Verify that no file was created in parent directories
        assertFalse(File(testPluginsDir.parentFile, "escaped_evil.jar").exists())
    }

    @Test
    fun testDeletePluginRefusesToDeleteFilesOutsidePluginsDir() = runBlocking {
        val testConfigDir = tempFolder.newFolder("cfg_del_sec")
        val testPluginsDir = tempFolder.newFolder("plg_del_sec")
        val testCacheDir = tempFolder.newFolder("cch_del_sec")

        val outsideFile = tempFolder.newFile("do_not_delete.txt")
        assertTrue("Outside file must exist initially", outsideFile.exists())

        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        try {
            manager.deletePlugin(outsideFile.absolutePath)
            fail("deletePlugin must throw SecurityException when attempting to delete a file outside plugins directory")
        } catch (e: SecurityException) {
            assertTrue("Exception must state refusal to delete file outside plugins directory", e.message?.contains("outside plugins directory") == true)
        }

        assertTrue("Outside file must remain untouched after deletion refusal", outsideFile.exists())
    }
}
