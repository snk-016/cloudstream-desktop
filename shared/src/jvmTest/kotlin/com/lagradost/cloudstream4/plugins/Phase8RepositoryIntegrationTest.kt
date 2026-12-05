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
 * Phase 8.2.3: Desktop Repository Integration Test Suite.
 * Validates dynamic repository discovery, compatibility badge resolution,
 * atomic download with SHA-256 validation, in-app plugin installation,
 * post-installation search execution, clean uninstallation, and refresh persistence
 * for the verified community providers: Asia2TV 2, dima-toon, and Shahidwbas.
 * Strictly verifies exclusion of Cimatn.
 */
class Phase8RepositoryIntegrationTest {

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

    private val asia2tvJar: File by lazy { File(pluginsBaseDir, "Asia2tv.jar") }
    private val dimaToonJar: File by lazy { File(pluginsBaseDir, "dima-toon.jar") }
    private val shahidwbasJar: File by lazy { File(pluginsBaseDir, "Shahidwbas.jar") }

    private val asia2tvHash = "ae6436d1a61cf20ec5dc1aa88bfb4ef73b6e1cfad0caef44e1f4700d70c7a430"
    private val dimaToonHash = "cc32e9b824feb750d305b3631a100df6746ce6f88be0d7995c6d86946a75495f"
    private val shahidwbasHash = "5379cc8dbae26530584265a657039bfd08989920e9ff8ac13873e06a086a5104"

    @Before
    fun setUp() {
        testConfigDir = tempFolder.newFolder("config")
        testPluginsDir = tempFolder.newFolder("plugins")
        testCacheDir = tempFolder.newFolder("cache")

        // Ephemeral HTTP server for isolated repository hosting
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = s.address.port
        serverBaseUrl = "http://127.0.0.1:$port"

        setupServerRoutes(s)
        s.start()
        server = s

        // Reset APIHolder state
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
                        "name": "3rabi عربي (JVM Desktop)",
                        "description": "Verified Authentic Arabic Providers for Desktop JVM",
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

        // 2. plugins.json containing the 3 verified desktop providers and 1 android-only provider
        s.createContext("/plugins.json", object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                val json = """
                    [
                        {
                            "name": "Asia2TV 2",
                            "internalName": "Asia2tv",
                            "version": 5,
                            "url": "$serverBaseUrl/Asia2tv.cs3",
                            "jarUrl": "$serverBaseUrl/Asia2tv.jar",
                            "jarHash": "sha256-$asia2tvHash",
                            "jarFileSize": ${asia2tvJar.length()},
                            "language": "ar",
                            "tvTypes": ["Movie", "TvSeries", "AsianDrama"],
                            "status": 1,
                            "description": "Asian drama and Korean series"
                        },
                        {
                            "name": "Dima Toon",
                            "internalName": "dima-toon",
                            "version": 2,
                            "url": "$serverBaseUrl/dima-toon.cs3",
                            "jarUrl": "$serverBaseUrl/dima-toon.jar",
                            "jarHash": "sha256-$dimaToonHash",
                            "jarFileSize": ${dimaToonJar.length()},
                            "language": "ar",
                            "tvTypes": ["TvSeries", "Anime", "Cartoon"],
                            "status": 1,
                            "description": "Arabic cartoons and anime"
                        },
                        {
                            "name": "ShahidWBas",
                            "internalName": "Shahidwbas",
                            "version": 2,
                            "url": "$serverBaseUrl/Shahidwbas.cs3",
                            "jarUrl": "$serverBaseUrl/Shahidwbas.jar",
                            "jarHash": "sha256-$shahidwbasHash",
                            "jarFileSize": ${shahidwbasJar.length()},
                            "language": "ar",
                            "tvTypes": ["TvSeries", "Movie"],
                            "status": 1,
                            "description": "Arabic movies and series"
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
        serveFile(s, "/Asia2tv.jar", asia2tvJar)
        serveFile(s, "/dima-toon.jar", dimaToonJar)
        serveFile(s, "/Shahidwbas.jar", shahidwbasJar)

        // 4. Corrupted hash test JAR endpoint
        s.createContext("/corrupted.jar", object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                val bytes = "corrupted-payload".toByteArray()
                exchange.responseHeaders.set("Content-Type", "application/java-archive")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        })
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

        // Verify Asia2TV 2
        val asia = plugins.firstOrNull { it.info.internalName == "Asia2tv" }
        assertNotNull("Asia2TV 2 must be present in catalog", asia)
        assertEquals(ExtensionPlatformCompatibility.DesktopCompatible, asia!!.info.compatibility)
        assertEquals(5, asia.info.version)
        assertNotNull(asia.source)
        assertEquals("$serverBaseUrl/Asia2tv.jar", asia.source?.pluginUrl)
        assertEquals(asia2tvJar.length(), asia.source?.size)

        // Verify dima-toon
        val dima = plugins.firstOrNull { it.info.internalName == "dima-toon" }
        assertNotNull("dima-toon must be present in catalog", dima)
        assertEquals(ExtensionPlatformCompatibility.DesktopCompatible, dima!!.info.compatibility)
        assertEquals(2, dima.info.version)
        assertNotNull(dima.source)
        assertEquals("$serverBaseUrl/dima-toon.jar", dima.source?.pluginUrl)
        assertEquals(dimaToonJar.length(), dima.source?.size)

        // Verify ShahidWBas
        val shahid = plugins.firstOrNull { it.info.internalName == "Shahidwbas" }
        assertNotNull("ShahidWBas must be present in catalog", shahid)
        assertEquals(ExtensionPlatformCompatibility.DesktopCompatible, shahid!!.info.compatibility)
        assertEquals(2, shahid.info.version)
        assertNotNull(shahid.source)
        assertEquals("$serverBaseUrl/Shahidwbas.jar", shahid.source?.pluginUrl)
        assertEquals(shahidwbasJar.length(), shahid.source?.size)

        // Verify AndroidOnly provider (Faselhd)
        val fasel = plugins.firstOrNull { it.info.internalName == "Faselhd" }
        assertNotNull("Faselhd must be present in catalog", fasel)
        assertEquals(ExtensionPlatformCompatibility.AndroidOnly, fasel!!.info.compatibility)
        assertNull("Android-only plugin must NOT have download source", fasel.source)

        // Explicitly verify Cimatn is NOT present
        val cimatn = plugins.firstOrNull { it.info.name.contains("cimatn", ignoreCase = true) || it.info.internalName.contains("cimatn", ignoreCase = true) }
        assertNull("Cimatn MUST NOT be present in the active repository catalog", cimatn)

        println("[+] TEST 1 PASSED: Catalog discovered and compatibility badges verified!")
    }

    @Test
    fun testAtomicDownloadInstallationAndApiHolderRegistration() = runBlocking {
        println("=== TEST 2: Atomic Download, Installation, and APIHolder Registration ===")
        val repoManager = createRepositoryManager()

        // Install Asia2TV 2
        println("Installing Asia2TV 2...")
        val asiaSource = PluginDownloadSource(
            size = asia2tvJar.length(),
            internalName = "Asia2tv",
            pluginUrl = "$serverBaseUrl/Asia2tv.jar",
            repositoryUrl = "$serverBaseUrl/repo.json",
            digest = DigestPair.parse("sha256-$asia2tvHash"),
            rawHash = "sha256-$asia2tvHash"
        )
        val asiaPath = repoManager.downloadPlugin(asiaSource) { _, _ -> }
        val asiaFile = File(asiaPath)
        assertTrue("Asia2tv.jar must exist on disk in isolated plugins directory", asiaFile.exists())
        assertEquals(asia2tvJar.length(), asiaFile.length())

        // Install dima-toon
        println("Installing dima-toon...")
        val dimaSource = PluginDownloadSource(
            size = dimaToonJar.length(),
            internalName = "dima-toon",
            pluginUrl = "$serverBaseUrl/dima-toon.jar",
            repositoryUrl = "$serverBaseUrl/repo.json",
            digest = DigestPair.parse("sha256-$dimaToonHash"),
            rawHash = "sha256-$dimaToonHash"
        )
        val dimaPath = repoManager.downloadPlugin(dimaSource) { _, _ -> }
        val dimaFile = File(dimaPath)
        assertTrue("dima-toon.jar must exist on disk", dimaFile.exists())
        assertEquals(dimaToonJar.length(), dimaFile.length())

        // Install ShahidWBas
        println("Installing ShahidWBas...")
        val shahidSource = PluginDownloadSource(
            size = shahidwbasJar.length(),
            internalName = "Shahidwbas",
            pluginUrl = "$serverBaseUrl/Shahidwbas.jar",
            repositoryUrl = "$serverBaseUrl/repo.json",
            digest = DigestPair.parse("sha256-$shahidwbasHash"),
            rawHash = "sha256-$shahidwbasHash"
        )
        val shahidPath = repoManager.downloadPlugin(shahidSource) { _, _ -> }
        val shahidFile = File(shahidPath)
        assertTrue("Shahidwbas.jar must exist on disk", shahidFile.exists())
        assertEquals(shahidwbasJar.length(), shahidFile.length())

        // Verify APIHolder registration for all 3 (excluding built-in TMDB)
        val registeredApis = APIHolder.apis.filter { it.name != "TMDB" }
        println("Registered Community APIs after 3 installations: ${registeredApis.map { it.name }}")
        assertEquals(3, registeredApis.size)
        assertTrue(registeredApis.any { it.name == "Asia2TV 2" })
        assertTrue(registeredApis.any { it.name == "Dima Toon" })
        assertTrue(registeredApis.any { it.name == "ShahidWBas" })

        // Verify installed state query on disk and APIHolder
        val installedFiles = testPluginsDir.listFiles { _, name -> name.endsWith(".jar") } ?: emptyArray()
        assertEquals(3, installedFiles.size)
        assertTrue(File(testPluginsDir, "Asia2tv.jar").exists())
        assertTrue(File(testPluginsDir, "dima-toon.jar").exists())
        assertTrue(File(testPluginsDir, "Shahidwbas.jar").exists())

        println("[+] TEST 2 PASSED: All 3 verified providers installed and registered in APIHolder!")
    }

    @Test
    fun testPostInstallationSearchExecution() = runBlocking {
        println("=== TEST 3: Post-Installation Live Search Execution ===")
        val repoManager = createRepositoryManager()

        // Install all 3 providers
        repoManager.downloadPlugin(
            PluginDownloadSource(
                size = dimaToonJar.length(),
                internalName = "dima-toon",
                pluginUrl = "$serverBaseUrl/dima-toon.jar",
                repositoryUrl = "$serverBaseUrl/repo.json",
                digest = DigestPair.parse("sha256-$dimaToonHash"),
                rawHash = "sha256-$dimaToonHash"
            )
        ) { _, _ -> }

        repoManager.downloadPlugin(
            PluginDownloadSource(
                size = asia2tvJar.length(),
                internalName = "Asia2tv",
                pluginUrl = "$serverBaseUrl/Asia2tv.jar",
                repositoryUrl = "$serverBaseUrl/repo.json",
                digest = DigestPair.parse("sha256-$asia2tvHash"),
                rawHash = "sha256-$asia2tvHash"
            )
        ) { _, _ -> }

        val dimaProvider = APIHolder.apis.first { it.name == "Dima Toon" }
        val asiaProvider = APIHolder.apis.first { it.name == "Asia2TV 2" }

        // Test search on dima-toon
        println("Searching 'كونان' on Dima Toon...")
        val dimaResults = dimaProvider.search("كونان")
        assertNotNull("Dima Toon search results should not be null", dimaResults)
        assertTrue("Dima Toon should return search results", dimaResults!!.isNotEmpty())
        println("Dima Toon found ${dimaResults.size} results. Sample: '${dimaResults.first().name}'")

        // Test search on Asia2TV 2
        println("Searching 'حب' on Asia2TV 2...")
        val asiaResults = asiaProvider.search("حب")
        assertNotNull("Asia2TV search results should not be null", asiaResults)
        assertTrue("Asia2TV should return search results", asiaResults!!.isNotEmpty())
        println("Asia2TV found ${asiaResults.size} results. Sample: '${asiaResults.first().name}'")

        println("[+] TEST 3 PASSED: Post-installation search executed successfully on installed providers!")
    }

    @Test
    fun testCleanUninstallationLifecycle() = runBlocking {
        println("=== TEST 4: Clean Uninstallation Lifecycle ===")
        val repoManager = createRepositoryManager()

        // Install 2 plugins
        repoManager.downloadPlugin(
            PluginDownloadSource(
                size = asia2tvJar.length(),
                internalName = "Asia2tv",
                pluginUrl = "$serverBaseUrl/Asia2tv.jar",
                repositoryUrl = "$serverBaseUrl/repo.json",
                digest = DigestPair.parse("sha256-$asia2tvHash"),
                rawHash = "sha256-$asia2tvHash"
            )
        ) { _, _ -> }

        val shahidPath = repoManager.downloadPlugin(
            PluginDownloadSource(
                size = shahidwbasJar.length(),
                internalName = "Shahidwbas",
                pluginUrl = "$serverBaseUrl/Shahidwbas.jar",
                repositoryUrl = "$serverBaseUrl/repo.json",
                digest = DigestPair.parse("sha256-$shahidwbasHash"),
                rawHash = "sha256-$shahidwbasHash"
            )
        ) { _, _ -> }

        val communityApis = APIHolder.apis.filter { it.name != "TMDB" }
        assertEquals(2, communityApis.size)
        val targetJar = File(shahidPath)
        assertTrue("Target jar must exist before uninstall", targetJar.exists())

        // Uninstall ShahidWBas
        println("Uninstalling ShahidWBas...")
        repoManager.deletePlugin(shahidPath)

        // Verify file deleted from disk
        assertFalse("Shahidwbas.jar must be deleted from disk upon uninstall", targetJar.exists())

        // Verify unregistered from APIHolder.apis
        val remainingApis = APIHolder.apis.filter { it.name != "TMDB" }
        assertEquals(1, remainingApis.size)
        assertEquals("Asia2TV 2", remainingApis.first().name)

        // Verify remaining provider is still fully installed
        assertTrue("Asia2tv.jar must still exist on disk", File(testPluginsDir, "Asia2tv.jar").exists())

        println("[+] TEST 4 PASSED: Clean uninstallation verified with zero collateral impact!")
    }

    @Test
    fun testIntegrityCheckRejectsBadHashWithoutWritingFile() = runBlocking {
        println("=== TEST 5: Integrity Verification Rejects Corrupted Hash ===")
        val repoManager = createRepositoryManager()

        val badSource = PluginDownloadSource(
            size = 17L,
            internalName = "CorruptedPlugin",
            pluginUrl = "$serverBaseUrl/corrupted.jar",
            repositoryUrl = "$serverBaseUrl/repo.json",
            digest = DigestPair.parse("sha256-0000000000000000000000000000000000000000000000000000000000000000"),
            rawHash = "sha256-0000000000000000000000000000000000000000000000000000000000000000"
        )

        var failed = false
        try {
            repoManager.downloadPlugin(badSource) { _, _ -> }
        } catch (t: Throwable) {
            failed = true
            println("Caught expected integrity error: ${t.message}")
            assertTrue(
                "Error should mention digest, checksum, or hash mismatch",
                t.message?.contains("digest", ignoreCase = true) == true ||
                t.message?.contains("checksum", ignoreCase = true) == true ||
                t.message?.contains("hash", ignoreCase = true) == true
            )
        }

        assertTrue("Installation must fail on checksum mismatch", failed)
        assertFalse("Corrupted file must NOT exist in plugins directory", File(testPluginsDir, "CorruptedPlugin.jar").exists())
        val communityApisAfter = APIHolder.apis.filter { it.name != "TMDB" }
        assertEquals("APIHolder must have 0 community apis registered", 0, communityApisAfter.size)

        println("[+] TEST 5 PASSED: Corrupted download safely rejected by checksum verification!")
    }

    @Test
    fun testRepeatedRefreshAndNoDuplicates() = runBlocking {
        println("=== TEST 6: Repeated Refresh & Zero Duplicates ===")
        val repoManager = createRepositoryManager()

        val repoInfo = RepositoryInfo(
            iconUrl = null,
            name = "Test Repo",
            url = "$serverBaseUrl/repo.json",
            description = null
        )

        // Fetch 3 times sequentially
        val (_, f1) = repoManager.getPlugins(repoInfo, Uuid.random())
        val (_, f2) = repoManager.getPlugins(repoInfo, Uuid.random())
        val (_, f3) = repoManager.getPlugins(repoInfo, Uuid.random())

        assertEquals(4, f1.size)
        assertEquals(4, f2.size)
        assertEquals(4, f3.size)

        // Install Asia2tv once
        val p1 = repoManager.downloadPlugin(
            PluginDownloadSource(
                size = asia2tvJar.length(),
                internalName = "Asia2tv",
                pluginUrl = "$serverBaseUrl/Asia2tv.jar",
                repositoryUrl = "$serverBaseUrl/repo.json",
                digest = DigestPair.parse("sha256-$asia2tvHash"),
                rawHash = "sha256-$asia2tvHash"
            )
        ) { _, _ -> }
        assertTrue(File(p1).exists())

        // Install Asia2tv again (re-install / update scenario)
        val p2 = repoManager.downloadPlugin(
            PluginDownloadSource(
                size = asia2tvJar.length(),
                internalName = "Asia2tv",
                pluginUrl = "$serverBaseUrl/Asia2tv.jar",
                repositoryUrl = "$serverBaseUrl/repo.json",
                digest = DigestPair.parse("sha256-$asia2tvHash"),
                rawHash = "sha256-$asia2tvHash"
            )
        ) { _, _ -> }
        assertTrue(File(p2).exists())

        // Verify APIHolder only has 1 instance of Asia2TV 2, not 2
        val apis = APIHolder.apis.filter { it.name != "TMDB" }
        println("APIs after re-install: ${apis.map { it.name }}")
        assertEquals(1, apis.size)
        assertEquals("Asia2TV 2", apis.first().name)

        println("[+] TEST 6 PASSED: Repeated refresh and install operations produce zero duplicates!")
    }
}
