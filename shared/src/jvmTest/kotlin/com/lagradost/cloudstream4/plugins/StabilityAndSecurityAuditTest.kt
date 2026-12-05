package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.metaproviders.TmdbProvider
import com.lagradost.cloudstream4.viewmodels.DigestPair
import com.lagradost.cloudstream4.viewmodels.PluginDownloadSource
import com.lagradost.cloudstream4.viewmodels.SearchViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry

/**
 * Empirical audit test suite for Phase 6.5 Production Readiness & Stability.
 * Evaluates edge cases, security vulnerabilities, classloader leaks, and lifecycle invariants.
 */
class StabilityAndSecurityAuditTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createValidJvmJar(file: File, pluginName: String = "TestPlugin", version: Int = 1) {
        JarOutputStream(FileOutputStream(file)).use { jos ->
            val manifestJson = """
                {
                    "name": "$pluginName",
                    "pluginClassName": "com.test.TestPlugin",
                    "version": $version
                }
            """.trimIndent()
            jos.putNextEntry(ZipEntry("manifest.json"))
            jos.write(manifestJson.toByteArray())
            jos.closeEntry()

            jos.putNextEntry(ZipEntry("com/test/TestPlugin.class"))
            jos.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
            jos.closeEntry()
        }
    }

    @Test
    fun audit_bareHexHashParsingFailsInDigestPair() {
        val bareSha256 = "4bdbc1b6de85e8f9e1eb9f1698c2b312962f7031a75cc38c2e043da5320a96ff"
        val parsed = DigestPair.parse(bareSha256)
        // FIXED: Bare 64-character SHA-256 hex strings are now successfully parsed!
        assertNotNull("DigestPair.parse must succeed for bare 64-char SHA256 hex strings", parsed)
        assertEquals("sha256", parsed?.algorithm)
        assertEquals(32, parsed?.digest?.size)

        // With prefix it also succeeds
        val withPrefix = DigestPair.parse("sha256:$bareSha256")
        assertNotNull("DigestPair.parse succeeds with sha256: prefix", withPrefix)
        assertEquals("sha256", withPrefix?.algorithm)
    }

    @Test
    fun audit_shortPluginNameThrowsOnCreateTempFile() {
        val cacheDir = tempFolder.newFolder("cache")
        val shortNames = listOf("TV", "C", "4K", "1", "cs")

        for (shortName in shortNames) {
            // FIXED: DesktopRepositoryManager.createPluginTempFile guarantees prefix >= 3 chars
            val tempFile = DesktopRepositoryManager.createPluginTempFile(shortName, cacheDir)
            assertTrue("Temp file must exist", tempFile.exists())
            assertTrue("Temp file must be inside cacheDir", tempFile.canonicalFile.parentFile == cacheDir.canonicalFile)
            tempFile.delete()
        }
    }

    @Test
    fun audit_pathTraversalInInternalNameEscapesPluginsDir() {
        val testPluginsDir = tempFolder.newFolder("plugins")
        val maliciousInternalName = "../escaped_payload"

        val resolved = File(testPluginsDir, "$maliciousInternalName.jar")
        assertFalse(
            "Resolved file escapes pluginsDir when internalName contains relative path traversal!",
            resolved.canonicalFile.parentFile == testPluginsDir.canonicalFile
        )
    }

    @Test
    fun audit_duplicateTmdbRegistrationOnMultipleManagerInstances() {
        val testConfigDir = tempFolder.newFolder("config")
        val testPluginsDir = tempFolder.newFolder("plugins")
        val testCacheDir = tempFolder.newFolder("cache")

        // Creating first manager instance
        DesktopRepositoryManager(configDir = testConfigDir, pluginsDir = testPluginsDir, cacheDir = testCacheDir)
        val countAfterFirst = APIHolder.allProviders.withLock { APIHolder.allProviders.count { it is TmdbProvider } }
        assertEquals("Exactly 1 TMDB provider should be registered", 1, countAfterFirst)

        // Creating second manager instance
        DesktopRepositoryManager(configDir = testConfigDir, pluginsDir = testPluginsDir, cacheDir = testCacheDir)
        val countAfterSecond = APIHolder.allProviders.withLock { APIHolder.allProviders.count { it is TmdbProvider } }

        // FIXED: Count does not increase on repeated manager instances
        assertEquals("TMDB provider must be deduplicated across manager instances", countAfterFirst, countAfterSecond)
        
        // FIXED: TmdbProvider display name is properly set to "TMDB"
        val tmdb = APIHolder.allProviders.withLock { APIHolder.allProviders.first { it is TmdbProvider } }
        assertEquals("TmdbProvider display name must be TMDB", "TMDB", tmdb.name)
    }

    @Test
    fun audit_searchViewModelRetainsUninstalledPluginReference() {
        val dummyApi = object : MainAPI() {
            override var name = "AuditDummyProvider"
            override var mainUrl = "https://example.com"
        }

        APIHolder.allProviders.add(dummyApi)
        APIHolder.addPluginMapping(dummyApi)

        val vm = SearchViewModel()
        vm.refreshApis()
        assertTrue(vm.state.availableApis.any { it.name == "AuditDummyProvider" })

        // Select the dummy provider
        vm.selectApi(dummyApi)
        assertEquals("AuditDummyProvider", vm.state.selectedApi?.name)

        // Simulate uninstall: remove from APIHolder
        APIHolder.removePluginMapping(dummyApi)
        APIHolder.allProviders.withLock { APIHolder.allProviders.remove(dummyApi) }

        // Refresh APIs in SearchViewModel
        vm.refreshApis()
        assertFalse(vm.state.availableApis.any { it.name == "AuditDummyProvider" })

        // FIXED (Phase 6.6 Step 1): selectedApi is safely cleared when provider is uninstalled!
        assertNull("SearchViewModel must clear uninstalled provider from selectedApi", vm.state.selectedApi)
    }

    @Test
    fun audit_failedPluginLoadLeavesClassLoaderUnclosed() = runBlocking {
        val testPluginsDir = tempFolder.newFolder("loader_leak")
        val crashFile = File(testPluginsDir, "CrashingPlugin.jar")
        
        // Create a JAR whose plugin class does not exist (ClassNotFoundException)
        JarOutputStream(FileOutputStream(crashFile)).use { jos ->
            val manifestJson = """
                {
                    "name": "CrashingPlugin",
                    "pluginClassName": "com.test.NonExistentPlugin",
                    "version": 1
                }
            """.trimIndent()
            jos.putNextEntry(ZipEntry("manifest.json"))
            jos.write(manifestJson.toByteArray())
            jos.closeEntry()
            
            // Dummy class so pre-flight check passes
            jos.putNextEntry(ZipEntry("com/test/Dummy.class"))
            jos.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
            jos.closeEntry()
        }

        val loader = DesktopPluginLoader()
        val result = loader.loadPlugin(crashFile)
        assertTrue("Loading non-existent class fails", result.isFailure)

        // FIXED: The classloader was closed on failure, allowing the JAR file to be deleted immediately
        assertTrue("Crash file must be deletable immediately after failure, proving file lock is released", crashFile.delete())
    }
}
