package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.viewmodels.DigestPair
import com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility
import com.lagradost.cloudstream4.viewmodels.RepositoryInfo
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlin.uuid.Uuid

/**
 * Phase 8.5 Automated Test Suite:
 * First-Run Repository UX, Empty-Core Architecture Validation & Onboarding Lifecycle.
 */
class Phase8Step5FirstRunOnboardingTest {

    private lateinit var testConfigDir: File
    private lateinit var testPluginsDir: File
    private lateinit var testCacheDir: File
    private var httpServer: HttpServer? = null
    private var serverPort: Int = 0

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Before
    fun setUp() {
        testConfigDir = Files.createTempDirectory("cs_test_config_").toFile()
        testPluginsDir = Files.createTempDirectory("cs_test_plugins_").toFile()
        testCacheDir = Files.createTempDirectory("cs_test_cache_").toFile()
    }

    @After
    fun tearDown() {
        httpServer?.stop(0)
        testConfigDir.deleteRecursively()
        testPluginsDir.deleteRecursively()
        testCacheDir.deleteRecursively()
    }

    private fun startLocalRepositoryServer(stagedDistDir: File): String {
        httpServer = HttpServer.create(InetSocketAddress(0), 0)
        serverPort = httpServer!!.address.port

        httpServer!!.createContext("/") { exchange: HttpExchange ->
            val path = exchange.requestURI.path.removePrefix("/")
            val targetFile = if (path.isEmpty() || path == "repo.json") {
                File(stagedDistDir, "repo.json")
            } else {
                File(stagedDistDir, path)
            }

            if (targetFile.exists() && targetFile.isFile) {
                val bytes = targetFile.readBytes()
                val contentType = if (targetFile.name.endsWith(".json")) "application/json" else "application/java-archive"
                exchange.responseHeaders.set("Content-Type", contentType)
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            } else {
                val notFound = "404 Not Found".toByteArray()
                exchange.sendResponseHeaders(404, notFound.size.toLong())
                exchange.responseBody.use { it.write(notFound) }
            }
        }
        httpServer!!.start()
        return "http://127.0.0.1:$serverPort/repo.json"
    }

    @Test
    fun testFreshProfileZeroRepositoriesEmptyCore() {
        println("=== TEST 1: Fresh Profile Zero-Repositories Empty-Core Validation ===")
        val repoConfigFile = File(testConfigDir, "repositories.json")
        assertFalse("repositories.json must NOT exist prior to launch", repoConfigFile.exists())

        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        // Empty core invariant: zero repositories silently injected
        val repos = manager.getRepositories()
        assertEquals("Fresh profile must have exactly 0 repositories configured", 0, repos.size)
        assertFalse("repositories.json must NOT be generated with phantom repositories on boot", repoConfigFile.exists())

        // Suggested repositories must exist as optional recommendations, not mandatory injected repos
        assertTrue("Suggested repositories must be defined in companion", DesktopRepositoryManager.SUGGESTED_REPOSITORIES.isNotEmpty())
        for (suggested in DesktopRepositoryManager.SUGGESTED_REPOSITORIES) {
            assertTrue("Suggested URL must start with https://", suggested.url.startsWith("https://"))
            assertFalse("Suggested repo must NOT be automatically added", repos.any { it.url == suggested.url })
        }
    }

    private fun findStagedDistDir(): File {
        val candidates = listOf(
            File("tools/provider-builder/dist/release-v8.4.0"),
            File("../tools/provider-builder/dist/release-v8.4.0"),
            File(System.getProperty("user.dir"), "tools/provider-builder/dist/release-v8.4.0"),
            File(System.getProperty("user.dir"), "../tools/provider-builder/dist/release-v8.4.0")
        )
        return candidates.firstOrNull { it.exists() && it.isDirectory }
            ?: File("tools/provider-builder/dist/release-v8.4.0")
    }

    @Test
    fun testAddValidRepositoryLifecycle() = runBlocking {
        println("=== TEST 2: Add Valid Repository Lifecycle & Discovery ===")
        val stagedDistDir = findStagedDistDir()
        assertTrue("tools/provider-builder/dist/release-v8.4.0 must exist", stagedDistDir.exists())

        val repoUrl = startLocalRepositoryServer(stagedDistDir)
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val repoUuid = Uuid.random()
        val initialRepoInfo = RepositoryInfo(
            iconUrl = null,
            name = "Pending",
            url = repoUrl,
            description = null
        )

        val (updatedRepoInfo, plugins) = manager.getPlugins(initialRepoInfo, repoUuid)

        assertEquals("Re-3arabi Community Desktop Repository", updatedRepoInfo.name)
        assertEquals("Catalog must discover exactly 8 verified desktop plugins", 8, plugins.size)

        for (plugin in plugins) {
            assertEquals(
                "Plugin ${plugin.info.name} must be detected as DesktopCompatible",
                ExtensionPlatformCompatibility.DesktopCompatible,
                plugin.info.compatibility
            )
            assertNotNull("Plugin must have a download URL", plugin.source?.pluginUrl)
            assertNotNull("Plugin must have a SHA-256 digest", plugin.source?.digest)
        }

        // Verify persistence to disk
        val repoConfigFile = File(testConfigDir, "repositories.json")
        assertTrue("repositories.json must be persisted after adding repository", repoConfigFile.exists())
        val persistedText = repoConfigFile.readText()
        assertTrue("Persisted text must contain repository URL", persistedText.contains(repoUrl))
    }

    @Test
    fun testDuplicateRepositoryHandling() = runBlocking {
        println("=== TEST 3: Duplicate Repository Handling ===")
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val repo = RepositoryInfo(
            name = "Test Repo",
            url = "https://example.com/repo.json",
            iconUrl = null,
            description = "First insertion"
        )

        manager.updateRepositoryInfo(repo)
        assertEquals("Must contain 1 repository", 1, manager.getRepositories().size)

        // Second update with same URL
        manager.updateRepositoryInfo(repo.copy(description = "Updated description"))
        assertEquals("Duplicate URL must not increase repository count", 1, manager.getRepositories().size)
        assertEquals("Repository description must be updated", "Updated description", manager.getRepositories()[0].description)
    }

    @Test
    fun testMalformedAndUnreachableRepositoryHandling() = runBlocking {
        println("=== TEST 4: Malformed and Unreachable Repository Handling ===")
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        // 1. Unreachable port / connection refused
        val unreachableRepo = RepositoryInfo(
            name = "Unreachable",
            url = "http://127.0.0.1:59999/repo.json",
            iconUrl = null,
            description = null
        )

        var connectionFailed = false
        try {
            manager.getPlugins(unreachableRepo, Uuid.random())
        } catch (t: Throwable) {
            connectionFailed = true
            println("  Captured expected connection failure: ${t.message}")
        }
        assertTrue("Unreachable repository must fail cleanly without crashing", connectionFailed)

        // 2. HTTP 404 Not Found
        val notFoundServer = HttpServer.create(InetSocketAddress(0), 0)
        val notFoundPort = notFoundServer.address.port
        notFoundServer.createContext("/") { exchange ->
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        }
        notFoundServer.start()

        var http404Failed = false
        try {
            manager.getPlugins(
                RepositoryInfo(name = "404", url = "http://127.0.0.1:$notFoundPort/repo.json", iconUrl = null, description = null),
                Uuid.random()
            )
        } catch (t: Throwable) {
            http404Failed = true
            println("  Captured expected HTTP 404 failure: ${t.message}")
        } finally {
            notFoundServer.stop(0)
        }
        assertTrue("HTTP 404 must fail cleanly without crashing", http404Failed)

        // 3. Invalid JSON Manifest
        val malformedServer = HttpServer.create(InetSocketAddress(0), 0)
        val malformedPort = malformedServer.address.port
        malformedServer.createContext("/repo.json") { exchange ->
            val badJson = "{ invalid_json_syntax: true ".toByteArray()
            exchange.responseHeaders.set("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, badJson.size.toLong())
            exchange.responseBody.use { it.write(badJson) }
        }
        malformedServer.start()

        var parseFailed = false
        try {
            manager.getPlugins(
                RepositoryInfo(name = "Malformed", url = "http://127.0.0.1:$malformedPort/repo.json", iconUrl = null, description = null),
                Uuid.random()
            )
        } catch (t: Throwable) {
            parseFailed = true
            println("  Captured expected JSON parse failure: ${t.message}")
        } finally {
            malformedServer.stop(0)
        }
        assertTrue("Malformed JSON manifest must fail cleanly without crashing", parseFailed)

        // Verify manager remains in a clean state
        assertEquals("Failed repositories must not leave corrupt state", 0, manager.getRepositories().size)
    }

    @Test
    fun testRepositoryRemoval() = runBlocking {
        println("=== TEST 5: Repository Removal & State Predictability ===")
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val repo = RepositoryInfo(
            name = "Removable Repo",
            url = "https://example.com/repo.json",
            iconUrl = null,
            description = null
        )

        manager.updateRepositoryInfo(repo)
        assertEquals("Repository must be registered", 1, manager.getRepositories().size)

        manager.deleteRepository(repo)
        assertEquals("Repository count must be 0 after deletion", 0, manager.getRepositories().size)

        val repoConfigFile = File(testConfigDir, "repositories.json")
        if (repoConfigFile.exists()) {
            val content = repoConfigFile.readText()
            assertFalse("Deleted repository must not be present in repositories.json", content.contains("https://example.com/repo.json"))
        }
    }

    @Test
    fun testInstalledProviderPersistsAcrossRestart() = runBlocking {
        println("=== TEST 6: Installed Provider Persists Across Application Restart ===")
        val stagedAkwamJar = File(findStagedDistDir(), "desktop-builds/Akwam.jar")
        assertTrue("staged Akwam.jar must exist", stagedAkwamJar.exists())

        // Copy Akwam.jar directly into profile pluginsDir as if installed
        val targetPluginJar = File(testPluginsDir, "Akwam.jar")
        stagedAkwamJar.copyTo(targetPluginJar, overwrite = true)
        assertTrue("Target plugin JAR must exist", targetPluginJar.exists())

        // Create fresh manager pointing to this profile (simulating application restart)
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        // Verify Akwam is dynamically loaded and registered in APIHolder
        val registeredApi = APIHolder.apis.firstOrNull { it.name == "Akwam" }
        assertNotNull("Akwam provider must be registered in APIHolder after restart", registeredApi)
        assertEquals("Provider name must be Akwam", "Akwam", registeredApi?.name)
    }
}
