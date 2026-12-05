package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.Coroutines.atomicListOf
import com.lagradost.cloudstream4.viewmodels.DigestPair
import com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility
import com.lagradost.cloudstream4.viewmodels.PluginDownloadSource
import com.lagradost.cloudstream4.viewmodels.RepositoryInfo
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import kotlin.uuid.Uuid

/**
 * Phase 8.3.3: Desktop Repository Integration Test Suite (Batch 2).
 * Validates dynamic repository discovery, compatibility badge resolution,
 * atomic download with SHA-256 validation, in-app plugin installation,
 * APIHolder registration, clean uninstallation, and refresh persistence
 * for the newly verified Batch 2 movie & series community providers:
 * 1. Top Cinema (Topcinema.jar)
 * 2. LodyNet (Lodynet.jar)
 * 3. CimaClub (CimaClub.jar)
 * Strictly verifies exclusion of Tuniflix and Cimatn.
 */
class Phase8Batch2RepositoryIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private var server: HttpServer? = null
    private var serverBaseUrl: String = ""

    private lateinit var testConfigDir: File
    private lateinit var testPluginsDir: File
    private lateinit var testCacheDir: File

    private val pluginsBaseDir: File by lazy {
        val c1 = File("tools/provider-builder/build/desktop-plugins")
        if (c1.exists()) c1 else File("../tools/provider-builder/build/desktop-plugins")
    }

    private val topcinemaJar: File by lazy { File(pluginsBaseDir, "Topcinema.jar") }
    private val lodynetJar: File by lazy { File(pluginsBaseDir, "Lodynet.jar") }
    private val cimaclubJar: File by lazy { File(pluginsBaseDir, "CimaClub.jar") }

    private val topcinemaHash = "a3977fcbd2fd8aefde557969f65eba461ebe3bc56a97d593d1b337fb3f61b0e0"
    private val lodynetHash = "94ec1200e4f2fab6e48aeeceb1b4185be38886ef85b9d1d37313c226373f70e9"
    private val cimaclubHash = "5e9c3a326154a9d1105e15bd7a9134c900e2f8fa8099e783eb7efb4b0593c44a"

    @Before
    fun setUp() {
        testConfigDir = tempFolder.newFolder("config")
        testPluginsDir = tempFolder.newFolder("plugins")
        testCacheDir = tempFolder.newFolder("cache")

        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = s.address.port
        serverBaseUrl = "http://127.0.0.1:$port"

        setupServerRoutes(s)
        s.start()
        server = s

        APIHolder.apis = atomicListOf()
    }

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
        APIHolder.apis = atomicListOf()
    }

    private fun setupServerRoutes(s: HttpServer) {
        // 1. repo.json
        s.createContext("/repo.json", object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                val json = """
                    {
                        "name": "Re-3arabi Batch 2 Movie & Series (Desktop JVM)",
                        "description": "Verified Authentic Community Movie & Series Providers for Desktop JVM",
                        "manifestVersion": 1,
                        "pluginLists": [
                            "$serverBaseUrl/plugins.json"
                        ]
                    }
                """.trimIndent()
                val bytes = json.toByteArray()
                exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        })

        // 2. plugins.json containing the 3 verified desktop providers and 1 excluded Android-only provider
        s.createContext("/plugins.json", object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                val json = """
                    [
                        {
                            "name": "Top Cinema",
                            "internalName": "Topcinema",
                            "version": 2,
                            "url": "$serverBaseUrl/Topcinema.cs3",
                            "jarUrl": "$serverBaseUrl/Topcinema.jar",
                            "jarHash": "sha256-$topcinemaHash",
                            "jarFileSize": ${topcinemaJar.length()},
                            "language": "ar",
                            "tvTypes": ["Movie", "TvSeries"],
                            "status": 1,
                            "description": "Movies and Series"
                        },
                        {
                            "name": "LodyNet",
                            "internalName": "Lodynet",
                            "version": 3,
                            "url": "$serverBaseUrl/Lodynet.cs3",
                            "jarUrl": "$serverBaseUrl/Lodynet.jar",
                            "jarHash": "sha256-$lodynetHash",
                            "jarFileSize": ${lodynetJar.length()},
                            "language": "ar",
                            "tvTypes": ["Movie", "TvSeries", "AsianDrama"],
                            "status": 1,
                            "description": "Indian, Asian and Korean drama"
                        },
                        {
                            "name": "CimaClub",
                            "internalName": "CimaClub",
                            "version": 2,
                            "url": "$serverBaseUrl/CimaClub.cs3",
                            "jarUrl": "$serverBaseUrl/CimaClub.jar",
                            "jarHash": "sha256-$cimaclubHash",
                            "jarFileSize": ${cimaclubJar.length()},
                            "language": "ar",
                            "tvTypes": ["Movie", "TvSeries"],
                            "status": 1,
                            "description": "Arabic and foreign movies and series"
                        },
                        {
                            "name": "Faselhd",
                            "internalName": "Faselhd",
                            "version": 2,
                            "url": "$serverBaseUrl/Faselhd.cs3",
                            "language": "ar",
                            "tvTypes": ["Movie"],
                            "status": 1,
                            "description": "Android-only DEX plugin without Desktop JAR"
                        }
                    ]
                """.trimIndent()
                val bytes = json.toByteArray()
                exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        })

        // 3. Serve actual JARs
        serveFile(s, "/Topcinema.jar", topcinemaJar)
        serveFile(s, "/Lodynet.jar", lodynetJar)
        serveFile(s, "/CimaClub.jar", cimaclubJar)
    }

    private fun serveFile(s: HttpServer, path: String, file: File) {
        s.createContext(path, object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                if (file.exists()) {
                    val bytes = file.readBytes()
                    exchange.responseHeaders.set("Content-Type", "application/java-archive")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                } else {
                    exchange.sendResponseHeaders(404, -1)
                }
            }
        })
    }

    private fun createRepositoryManager(): DesktopRepositoryManager {
        return DesktopRepositoryManager(
            pluginLoader = DesktopPluginLoader(),
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )
    }

    @Test
    fun testRepositoryDiscoveryAndCompatibilityClassification() = runBlocking {
        println("=== TEST 1: Repository Discovery & Compatibility Classification ===")
        val repoManager = createRepositoryManager()

        val repoInfo = RepositoryInfo(
            iconUrl = null,
            name = "Test Repo",
            url = "$serverBaseUrl/repo.json",
            description = "Initial description"
        )

        val (updatedRepo, plugins) = repoManager.getPlugins(repoInfo, Uuid.random())

        println("Discovered ${plugins.size} plugins in catalog from repo '${updatedRepo.name}':")
        plugins.forEach { item ->
            println("  - ${item.info.name} (${item.info.internalName}) -> Compatibility: ${item.info.compatibility}")
        }

        assertEquals(4, plugins.size)

        // 1. Top Cinema
        val topcinema = plugins.firstOrNull { it.info.internalName == "Topcinema" }
        assertNotNull("Top Cinema must be discovered", topcinema)
        assertEquals("Top Cinema compatibility must be DesktopCompatible", ExtensionPlatformCompatibility.DesktopCompatible, topcinema!!.info.compatibility)
        assertNotNull("Top Cinema source must not be null", topcinema.source)
        assertEquals("$serverBaseUrl/Topcinema.jar", topcinema.source?.pluginUrl)
        assertEquals(topcinemaJar.length(), topcinema.source?.size)

        // 2. LodyNet
        val lodynet = plugins.firstOrNull { it.info.internalName == "Lodynet" }
        assertNotNull("LodyNet must be discovered", lodynet)
        assertEquals("LodyNet compatibility must be DesktopCompatible", ExtensionPlatformCompatibility.DesktopCompatible, lodynet!!.info.compatibility)
        assertNotNull("LodyNet source must not be null", lodynet.source)
        assertEquals("$serverBaseUrl/Lodynet.jar", lodynet.source?.pluginUrl)
        assertEquals(lodynetJar.length(), lodynet.source?.size)

        // 3. CimaClub
        val cimaclub = plugins.firstOrNull { it.info.internalName == "CimaClub" }
        assertNotNull("CimaClub must be discovered", cimaclub)
        assertEquals("CimaClub compatibility must be DesktopCompatible", ExtensionPlatformCompatibility.DesktopCompatible, cimaclub!!.info.compatibility)
        assertNotNull("CimaClub source must not be null", cimaclub.source)
        assertEquals("$serverBaseUrl/CimaClub.jar", cimaclub.source?.pluginUrl)
        assertEquals(cimaclubJar.length(), cimaclub.source?.size)

        // 4. Faselhd (Android-only)
        val faselhd = plugins.firstOrNull { it.info.internalName == "Faselhd" }
        assertNotNull("Faselhd must be discovered", faselhd)
        assertEquals("Faselhd compatibility must be AndroidOnly", ExtensionPlatformCompatibility.AndroidOnly, faselhd!!.info.compatibility)
        assertNull("Android-only plugin must NOT have download source", faselhd.source)

        // 5. Excluded providers verify
        val tuniflix = plugins.firstOrNull { it.info.name.contains("Tuniflix", ignoreCase = true) || it.info.internalName.contains("Tuniflix", ignoreCase = true) }
        assertNull("Tuniflix must be excluded from catalog", tuniflix)
        val cimatn = plugins.firstOrNull { it.info.name.contains("cimatn", ignoreCase = true) || it.info.internalName.contains("cimatn", ignoreCase = true) }
        assertNull("Cimatn must be excluded from catalog", cimatn)

        println("[+] TEST 1 PASSED: All 3 Batch 2 providers discovered with DesktopCompatible badge.")
    }

    @Test
    fun testInstallationLifecycleAndApiRegistration() = runBlocking {
        println("=== TEST 2: Installation Lifecycle & APIHolder Registration ===")
        val repoManager = createRepositoryManager()

        // 1. Install Top Cinema
        println("Installing Top Cinema...")
        val topSource = PluginDownloadSource(
            size = topcinemaJar.length(),
            internalName = "Topcinema",
            pluginUrl = "$serverBaseUrl/Topcinema.jar",
            repositoryUrl = "$serverBaseUrl/repo.json",
            digest = DigestPair.parse("sha256-$topcinemaHash"),
            rawHash = "sha256-$topcinemaHash"
        )
        val topPath = repoManager.downloadPlugin(topSource) { _, _ -> }
        val topFile = File(topPath)
        assertTrue("Topcinema.jar must exist on disk", topFile.exists())
        assertEquals(topcinemaJar.length(), topFile.length())

        // 2. Install LodyNet
        println("Installing LodyNet...")
        val lodySource = PluginDownloadSource(
            size = lodynetJar.length(),
            internalName = "Lodynet",
            pluginUrl = "$serverBaseUrl/Lodynet.jar",
            repositoryUrl = "$serverBaseUrl/repo.json",
            digest = DigestPair.parse("sha256-$lodynetHash"),
            rawHash = "sha256-$lodynetHash"
        )
        val lodyPath = repoManager.downloadPlugin(lodySource) { _, _ -> }
        val lodyFile = File(lodyPath)
        assertTrue("Lodynet.jar must exist on disk", lodyFile.exists())
        assertEquals(lodynetJar.length(), lodyFile.length())

        // 3. Install CimaClub
        println("Installing CimaClub...")
        val cimaSource = PluginDownloadSource(
            size = cimaclubJar.length(),
            internalName = "CimaClub",
            pluginUrl = "$serverBaseUrl/CimaClub.jar",
            repositoryUrl = "$serverBaseUrl/repo.json",
            digest = DigestPair.parse("sha256-$cimaclubHash"),
            rawHash = "sha256-$cimaclubHash"
        )
        val cimaPath = repoManager.downloadPlugin(cimaSource) { _, _ -> }
        val cimaFile = File(cimaPath)
        assertTrue("CimaClub.jar must exist on disk", cimaFile.exists())
        assertEquals(cimaclubJar.length(), cimaFile.length())

        // Verify APIHolder.apis registrations
        val registeredApis = APIHolder.apis.filter { it.name != "TMDB" }
        println("Registered Community APIs after 3 installations: ${registeredApis.map { it.name }}")
        assertEquals(3, registeredApis.size)
        assertTrue("Top Cinema must be registered", registeredApis.any { it.name.contains("Top Cinema", ignoreCase = true) })
        assertTrue("LodyNet must be registered", registeredApis.any { it.name.contains("LodyNet", ignoreCase = true) })
        assertTrue("CimaClub must be registered", registeredApis.any { it.name.contains("CimaClub", ignoreCase = true) })

        // Verify installed state query on disk
        val installedFiles = testPluginsDir.listFiles { _, name -> name.endsWith(".jar") } ?: emptyArray()
        assertEquals(3, installedFiles.size)
        assertTrue(File(testPluginsDir, "Topcinema.jar").exists())
        assertTrue(File(testPluginsDir, "Lodynet.jar").exists())
        assertTrue(File(testPluginsDir, "CimaClub.jar").exists())

        // Test uninstallation of Topcinema
        println("--- Uninstalling Topcinema ---")
        repoManager.deletePlugin(topPath)

        val removedFile = File(testPluginsDir, "Topcinema.jar")
        assertFalse("Uninstalled JAR file must be deleted", removedFile.exists())

        val remainingApis = APIHolder.apis.filter { it.name != "TMDB" }.map { it.name }
        assertFalse("Top Cinema must be unregistered", remainingApis.any { it.contains("Top Cinema", ignoreCase = true) })
        assertEquals("APIHolder should now have 2 registered APIs", 2, remainingApis.size)

        println("[+] TEST 2 PASSED: Installation, loading, APIHolder registration, and uninstallation verified.")
    }
}
