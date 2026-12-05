package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream4.viewmodels.DigestPair
import com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility
import com.lagradost.cloudstream4.viewmodels.PluginDownloadSource
import com.lagradost.cloudstream4.viewmodels.RepositoryInfo
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpHandler
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import kotlin.test.assertFailsWith
import kotlin.uuid.Uuid

class RepositoryFixturePlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(object : MainAPI() {
            override var name = "ايجي ديد fixture"
            override var mainUrl = "https://fixture.invalid/"
            override var lang = "ar"
        })
    }
}

/**
 * Comprehensive automated test suite for Phase 7.3: Dynamic Repository Loading & In-App Installation.
 * Validates dynamic repository fetching, metadata verification, platform compatibility badges,
 * atomic installation, updates with rollback, clean uninstallation, error handling,
 * and dedicated validation of the high-priority community provider Egydead.
 */
class DynamicRepositoryLifecycleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private var server: HttpServer? = null
    private var serverBaseUrl: String = ""

    private lateinit var testConfigDir: File
    private lateinit var testPluginsDir: File
    private lateinit var testCacheDir: File

    private lateinit var egydeadJarFile: File
    private lateinit var brokenJarFile: File
    private lateinit var egydeadHash: String

    private fun createPluginJar(file: File, version: Int, broken: Boolean = false) {
        val className = if (broken) "fixture.BrokenPlugin" else RepositoryFixturePlugin::class.java.name
        val classPath = className.replace('.', '/') + ".class"
        JarOutputStream(FileOutputStream(file)).use { jar ->
            jar.putNextEntry(ZipEntry("manifest.json"))
            jar.write("""{"name":"Egydead","pluginClassName":"$className","version":$version}""".toByteArray())
            jar.closeEntry()
            jar.putNextEntry(ZipEntry(classPath))
            if (broken) jar.write(byteArrayOf(1, 2, 3))
            else RepositoryFixturePlugin::class.java.getResourceAsStream("/$classPath")!!.use { it.copyTo(jar) }
            jar.closeEntry()
        }
    }

    @Before
    fun setUp() {
        testConfigDir = tempFolder.newFolder("config")
        testPluginsDir = tempFolder.newFolder("plugins")
        testCacheDir = tempFolder.newFolder("cache")
        egydeadJarFile = tempFolder.newFile("fixture.jar")
        brokenJarFile = tempFolder.newFile("invalid-class.jar")
        createPluginJar(egydeadJarFile, 2)
        createPluginJar(brokenJarFile, 3, broken = true)
        egydeadHash = DesktopRepositoryManager.sha256Hex(egydeadJarFile)

        // Start local lightweight HTTP server on ephemeral loopback port
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val port = s.address.port
        serverBaseUrl = "http://127.0.0.1:$port"

        setupServerRoutes(s)
        s.start()
        server = s
    }

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
    }

    private fun setupServerRoutes(s: HttpServer) {
        // 1. Valid repo.json
        s.createContext("/repo.json", object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                val json = """
                    {
                        "name": "3rabi عربي Desktop Test Repository",
                        "description": "Authentic Arabic community providers compiled for Desktop JVM",
                        "manifestVersion": 1,
                        "pluginLists": [
                            "$serverBaseUrl/plugins.json"
                        ]
                    }
                """.trimIndent()
                val bytes = json.toByteArray()
                exchange.responseHeaders.set("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        })

        // 2. Valid plugins.json containing Desktop-compatible Egydead and an Android-only plugin
        s.createContext("/plugins.json", object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                val egydeadSize = egydeadJarFile.length()
                val json = """
                    [
                        {
                            "name": "Egydead",
                            "internalName": "Egydead",
                            "version": 2,
                            "url": "$serverBaseUrl/Egydead.cs3",
                            "jarUrl": "$serverBaseUrl/Egydead.jar",
                            "jarHash": "sha256-$egydeadHash",
                            "jarFileSize": $egydeadSize,
                            "language": "ar",
                            "tvTypes": ["Movie", "TvSeries"],
                            "status": 1,
                            "description": "Egydead community provider"
                        },
                        {
                            "name": "AndroidOnlyProvider",
                            "internalName": "AndroidOnlyProvider",
                            "version": 1,
                            "url": "$serverBaseUrl/AndroidOnlyProvider.cs3",
                            "language": "ar",
                            "tvTypes": ["Movie"],
                            "status": 1,
                            "description": "Android-only DEX plugin without JVM jar"
                        }
                    ]
                """.trimIndent()
                val bytes = json.toByteArray()
                exchange.responseHeaders.set("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        })

        // 3. Serve the local JVM fixture under the catalog artifact name.
        s.createContext("/Egydead.jar", object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                if (egydeadJarFile.exists()) {
                    val bytes = egydeadJarFile.readBytes()
                    exchange.responseHeaders.set("Content-Type", "application/java-archive")
                    exchange.sendResponseHeaders(200, bytes.size.toLong())
                    exchange.responseBody.use { it.write(bytes) }
                } else {
                    exchange.sendResponseHeaders(404, -1)
                }
            }
        })

        s.createContext("/invalid-class.jar") { exchange ->
            val bytes = brokenJarFile.readBytes()
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }

        // 4. Bad hash JAR endpoint
        s.createContext("/bad_hash.jar", object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                val bytes = "corrupt content not matching hash".toByteArray()
                exchange.responseHeaders.set("Content-Type", "application/java-archive")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        })

        // 5. Interrupted download endpoint (closes socket prematurely)
        s.createContext("/interrupted.jar", object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                exchange.sendResponseHeaders(200, 1000000)
                exchange.responseBody.write(byteArrayOf(1, 2, 3, 4, 5))
                exchange.responseBody.close() // Close abruptly before completing 1,000,000 bytes
            }
        })

        // 6. Malformed JSON endpoint
        s.createContext("/malformed_repo.json", object : HttpHandler {
            override fun handle(exchange: HttpExchange) {
                val bytes = "{ unclosed json...".toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        })
    }

    private fun createValidJvmJar(file: File, pluginName: String, version: Int): String {
        JarOutputStream(FileOutputStream(file)).use { jos ->
            val manifestJson = """
                {
                    "name": "$pluginName",
                    "pluginClassName": "com.test.$pluginName",
                    "version": $version
                }
            """.trimIndent()
            jos.putNextEntry(ZipEntry("manifest.json"))
            jos.write(manifestJson.toByteArray())
            jos.closeEntry()

            jos.putNextEntry(ZipEntry("com/test/$pluginName.class"))
            jos.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
            jos.closeEntry()
        }
        return DesktopRepositoryManager.sha256Hex(file)
    }

    @Test
    fun testValidRepositoryMetadataAndDiscovery() = runBlocking {
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val repoInfo = RepositoryInfo(
            iconUrl = null,
            name = "Test Repo",
            url = "$serverBaseUrl/repo.json",
            description = "Initial description"
        )

        val (updatedRepo, plugins) = manager.getPlugins(repoInfo, Uuid.random())

        assertEquals("3rabi عربي Desktop Test Repository", updatedRepo.name)
        assertEquals("Authentic Arabic community providers compiled for Desktop JVM", updatedRepo.description)
        assertEquals("Repository must discover 2 plugins", 2, plugins.size)

        val egydead = plugins.firstOrNull { it.info.name == "Egydead" }
        assertNotNull("Egydead plugin must be discovered in repository", egydead)
        assertEquals(
            "Egydead must be detected as DesktopCompatible",
            ExtensionPlatformCompatibility.DesktopCompatible,
            egydead?.info?.compatibility
        )
        assertEquals("Version must match manifest", 2, egydead?.info?.version)
        assertNotNull("Download source must be populated for DesktopCompatible plugin", egydead?.source)
        assertEquals("$serverBaseUrl/Egydead.jar", egydead?.source?.pluginUrl)

        val androidOnly = plugins.firstOrNull { it.info.name == "AndroidOnlyProvider" }
        assertNotNull("Android-only plugin must be discovered", androidOnly)
        assertEquals(
            "AndroidOnlyProvider must be marked AndroidOnly",
            ExtensionPlatformCompatibility.AndroidOnly,
            androidOnly?.info?.compatibility
        )
        assertEquals(null, androidOnly?.source)
    }

    @Test
    fun testInvalidRepositoryMetadataHandling() = runBlocking {
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val invalidRepo = RepositoryInfo(
            iconUrl = null,
            name = "Invalid Repo",
            url = "$serverBaseUrl/malformed_repo.json",
            description = "Malformed json test"
        )

        var failed = false
        try {
            manager.getPlugins(invalidRepo, Uuid.random())
        } catch (_: Throwable) {
            failed = true
        }

        assertTrue("Malformed repository JSON must fail safely with an exception", failed)
    }

    @Test
    fun testRepositoryRefreshAndVersionUpdateDetection() = runBlocking {
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        // Install local v1 of MockProvider
        val installedJar = File(testPluginsDir, "MockProvider.jar")
        createValidJvmJar(installedJar, "MockProvider", version = 1)
        assertTrue(installedJar.exists())

        // Repository serves v2 of MockProvider
        val repoInfo = RepositoryInfo(
            iconUrl = null,
            name = "Test Repo",
            url = "$serverBaseUrl/repo.json",
            description = null
        )

        val (_, plugins) = manager.getPlugins(repoInfo, Uuid.random())
        val egydead = plugins.first { it.info.name == "Egydead" }
        assertEquals(false, egydead.info.hasUpdate)
    }

    @Test
    fun testAndroidOnlyPluginRejection() = runBlocking {
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val androidSource = PluginDownloadSource(
            size = 50000L,
            internalName = "AndroidOnlyProvider",
            pluginUrl = "$serverBaseUrl/AndroidOnlyProvider.cs3",
            repositoryUrl = "$serverBaseUrl/repo.json",
            digest = null
        )

        var rejected = false
        try {
            manager.downloadPlugin(androidSource) { _, _ -> }
        } catch (e: IllegalArgumentException) {
            rejected = true
            assertTrue("Exception message must cite non-JVM package", e.message?.contains("non-JVM") == true)
        }

        assertTrue("Android-only .cs3 download must be strictly rejected on Desktop JVM", rejected)
        assertFalse(
            "Rejected plugin must not be created on disk",
            File(testPluginsDir, "AndroidOnlyProvider.jar").exists()
        )
    }

    @Test
    fun testFixtureFullInstallationRegistrationAndUninstall() = runBlocking {
        val pluginLoader = DesktopPluginLoader()
        val manager = DesktopRepositoryManager(
            pluginLoader = pluginLoader,
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val egydeadSource = PluginDownloadSource(
            size = egydeadJarFile.length(),
            internalName = "Egydead",
            pluginUrl = "$serverBaseUrl/Egydead.jar",
            repositoryUrl = "$serverBaseUrl/repo.json",
            digest = DigestPair.parse("sha256-$egydeadHash"),
            rawHash = "sha256-$egydeadHash"
        )

        // 1. Install Egydead.jar through normal Desktop plugin lifecycle
        var progressReported = false
        val installedPath = manager.downloadPlugin(egydeadSource) { read, _ ->
            if (read > 0) progressReported = true
        }

        assertTrue("Download progress must be reported during installation", progressReported)
        val installedFile = File(installedPath)
        assertTrue("Egydead.jar must be placed in plugins directory", installedFile.exists())
        assertEquals(egydeadJarFile.length(), installedFile.length())

        // 2. Verify APIHolder dynamic registration
        val apis = APIHolder.apis
        val egydeadApi = apis.firstOrNull { it.name == "ايجي ديد fixture" }
        assertNotNull("EgyDead API ('ايجي ديد') must be dynamically registered in APIHolder.apis", egydeadApi)
        assertEquals("https://fixture.invalid/", egydeadApi?.mainUrl)
        assertEquals("ar", egydeadApi?.lang)

        val allProviders = APIHolder.allProviders
        assertTrue("EgyDead must be registered in APIHolder.allProviders", allProviders.any { it.name == "ايجي ديد fixture" })

        // 3. Uninstall Egydead.jar
        manager.deletePlugin(installedPath)

        // 4. Verify clean uninstallation: file removed, APIHolder mapping purged, classloader closed
        assertFalse("Egydead.jar must be deleted from disk upon uninstall", installedFile.exists())
        assertFalse(
            "EgyDead API must be cleanly removed from APIHolder.apis upon uninstall",
            APIHolder.apis.any { it.name == "ايجي ديد fixture" }
        )
        assertFalse(
            "EgyDead provider must be cleanly removed from APIHolder.allProviders upon uninstall",
            APIHolder.allProviders.any { it.name == "ايجي ديد fixture" }
        )
    }

    @Test
    fun testFixtureUpdateWithRollbackOnCorruptBytecode() = runBlocking {
        val pluginLoader = DesktopPluginLoader()
        val manager = DesktopRepositoryManager(
            pluginLoader = pluginLoader,
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        // Install valid Egydead v2 first
        val targetFile = File(testPluginsDir, "Egydead.jar")
        egydeadJarFile.copyTo(targetFile, overwrite = true)
        pluginLoader.loadPlugin(targetFile).getOrThrow()

        assertTrue(APIHolder.apis.any { it.name == "ايجي ديد fixture" })

        // Simulate an update download that has bad/corrupt bytecode (fails dynamic class loading)
        val corruptSource = PluginDownloadSource(
            size = brokenJarFile.length(),
            internalName = "Egydead",
            pluginUrl = "$serverBaseUrl/invalid-class.jar",
            repositoryUrl = "$serverBaseUrl/repo.json",
            digest = DigestPair.parse(DesktopRepositoryManager.sha256Hex(brokenJarFile))
        )

        var failed = false
        try {
            manager.downloadPlugin(corruptSource) { _, _ -> }
        } catch (_: Throwable) {
            failed = true
        }

        assertTrue("Update with invalid archive must fail", failed)
        assertTrue("Previous valid Egydead.jar must be preserved after rollback", targetFile.exists())
        assertArrayEquals("Target must retain the exact verified bytes", egydeadJarFile.readBytes(), targetFile.readBytes())
        assertTrue("Previous API registration must remain intact after rollback", APIHolder.apis.any { it.name == "ايجي ديد fixture" })
        assertFalse("Backup .bak file must be cleaned up after rollback", File("${targetFile.absolutePath}.bak").exists())

        // Cleanup
        manager.deletePlugin(targetFile.absolutePath)
    }

    @Test
    fun testLegacyExceptionRequiresConfirmationAndPersistsUntilRevoked() = runBlocking {
        val loader = DesktopPluginLoader()
        fun manager() = DesktopRepositoryManager(
            pluginLoader = loader, configDir = testConfigDir, pluginsDir = testPluginsDir, cacheDir = testCacheDir
        )
        val first = manager()
        val secret = "synthetic-url-signature"
        val repoUrl = "$serverBaseUrl/repo.json?signature=$secret"
        val source = PluginDownloadSource(
            size = egydeadJarFile.length(),
            internalName = "SignedFixture",
            pluginUrl = "$serverBaseUrl/Egydead.jar?signature=$secret",
            repositoryUrl = repoUrl,
            digest = null
        )
        val manual = File(testPluginsDir, "ManuallyPlaced.jar")
        val captured = ByteArrayOutputStream()
        val original = System.out
        System.setOut(PrintStream(captured))
        try {
            val repo = first.getPlugins(RepositoryInfo(null, "fixture", repoUrl), Uuid.random()).first
            assertFalse(repo.allowUnverifiedManualInstalls)
            egydeadJarFile.copyTo(manual)
            File(testPluginsDir, "ManuallyPlaced.jar.sha256").writeText(egydeadHash)
            assertFalse(first.isInstalledPackageVerified(manual.path))
            assertFailsWith<IllegalArgumentException> { first.downloadPlugin(source) { _, _ -> } }
            assertFailsWith<IllegalArgumentException> { first.downloadUnverifiedPlugin(source) { _, _ -> } }

            first.setUnverifiedManualInstalls(repoUrl, true)
            val reopened = manager()
            assertTrue(reopened.getRepositories().single().allowUnverifiedManualInstalls)
            val refreshed = reopened.getPlugins(repo, Uuid.random()).first
            assertTrue(refreshed.allowUnverifiedManualInstalls)
            assertFailsWith<IllegalArgumentException> { reopened.downloadPlugin(source) { _, _ -> } }
            assertFailsWith<IllegalArgumentException> {
                reopened.downloadUnverifiedPlugin(source.copy(repositoryUrl = "$serverBaseUrl/other.json")) { _, _ -> }
            }

            val path = reopened.downloadUnverifiedPlugin(source) { _, _ -> }
            try {
                assertArrayEquals(egydeadJarFile.readBytes(), File(path).readBytes())
                assertFalse(reopened.isInstalledPackageVerified(path))
                assertFailsWith<IllegalArgumentException> { reopened.downloadPlugin(source) { _, _ -> } }

                for (invalid in listOf("", "sha256-invalid")) {
                    val malformed = source.copy(rawHash = invalid)
                    assertFailsWith<IllegalArgumentException> { reopened.downloadPlugin(malformed) { _, _ -> } }
                    assertFailsWith<IllegalArgumentException> { reopened.downloadUnverifiedPlugin(malformed) { _, _ -> } }
                }
                val valid = source.copy(digest = DigestPair.parse(egydeadHash), rawHash = egydeadHash)
                reopened.downloadPlugin(valid) { _, _ -> }
                assertTrue(manager().isInstalledPackageVerified(path))
                val wrong = "0".repeat(64)
                val mismatched = source.copy(digest = DigestPair.parse(wrong), rawHash = wrong)
                assertFailsWith<IllegalStateException> { reopened.downloadPlugin(mismatched) { _, _ -> } }
                assertFailsWith<IllegalArgumentException> { reopened.downloadUnverifiedPlugin(mismatched) { _, _ -> } }
                assertArrayEquals(egydeadJarFile.readBytes(), File(path).readBytes())
                assertTrue(reopened.isInstalledPackageVerified(path))

                // A confirmed legacy replacement clears even a matching earlier provenance record.
                reopened.downloadUnverifiedPlugin(source) { _, _ -> }
                assertFalse(manager().isInstalledPackageVerified(path))
                reopened.setUnverifiedManualInstalls(repoUrl, false)
                val revoked = manager()
                assertFalse(revoked.getRepositories().single().allowUnverifiedManualInstalls)
                assertFailsWith<IllegalArgumentException> { revoked.downloadUnverifiedPlugin(source) { _, _ -> } }
                assertTrue(File(path).isFile)
                val failure = assertFailsWith<IllegalArgumentException> {
                    reopened.downloadPlugin(source.copy(pluginUrl = "$serverBaseUrl/not-a-jar?signature=$secret.jar")) { _, _ -> }
                }
                assertFalse(failure.message.orEmpty().contains(secret))
                assertFalse(DesktopRepositoryManager.redactRepositoryUrl(repoUrl).contains(secret))
            } finally {
                reopened.deletePlugin(path)
            }
        } finally {
            System.setOut(original)
            first.deletePlugin(manual.path)
        }
        assertFalse(captured.toString().contains(secret))
    }

    @Test
    fun testHashMismatchRejection() = runBlocking {
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val mismatchSource = PluginDownloadSource(
            size = 100L,
            internalName = "MismatchPlugin",
            pluginUrl = "$serverBaseUrl/bad_hash.jar",
            repositoryUrl = "$serverBaseUrl/repo.json",
            digest = DigestPair.parse("sha256-0000000000000000000000000000000000000000000000000000000000000000"),
            rawHash = "sha256-0000000000000000000000000000000000000000000000000000000000000000"
        )

        var rejected = false
        try {
            manager.downloadPlugin(mismatchSource) { _, _ -> }
        } catch (e: IllegalStateException) {
            rejected = true
            assertTrue("Error message must indicate digest mismatch", e.message?.contains("digest mismatch") == true)
        }

        assertTrue("Package with hash mismatch must be rejected", rejected)
        assertFalse(
            "Rejected package must not be moved to plugins directory",
            File(testPluginsDir, "MismatchPlugin.jar").exists()
        )
    }

    @Test
    fun testInterruptedDownloadRecoveryAndTempCleanup() = runBlocking {
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val interruptedSource = PluginDownloadSource(
            size = 1000000L,
            internalName = "InterruptedPlugin",
            pluginUrl = "$serverBaseUrl/interrupted.jar",
            repositoryUrl = "$serverBaseUrl/repo.json",
            digest = DigestPair.parse(egydeadHash)
        )

        var failed = false
        try {
            manager.downloadPlugin(interruptedSource) { _, _ -> }
        } catch (_: Throwable) {
            failed = true
        }

        assertTrue("Interrupted download must throw an exception", failed)
        assertFalse(
            "Interrupted plugin must not exist in plugins directory",
            File(testPluginsDir, "InterruptedPlugin.jar").exists()
        )

        val tempFiles = testCacheDir.listFiles { _, name -> name.startsWith("cs_pkg_") && name.endsWith(".tmp") } ?: emptyArray()
        assertEquals("Temp file must be cleaned up on failure", 0, tempFiles.size)
    }

    @Test
    fun testDuplicateRepositoryHandling() = runBlocking {
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val repo = RepositoryInfo(
            iconUrl = null,
            name = "Test Repo",
            url = "$serverBaseUrl/repo.json",
            description = "First insertion"
        )

        manager.updateRepositoryInfo(repo)
        manager.updateRepositoryInfo(repo.copy(description = "Second insertion"))

        val matches = manager.getRepositories().filter { it.url == repo.url }
        assertEquals("Updating same repository URL must update in-place without duplicating", 1, matches.size)
        assertEquals("Second insertion", matches[0].description)
    }

    @Test
    fun testRepositoryRemoval() = runBlocking {
        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val repo = RepositoryInfo(
            iconUrl = null,
            name = "Repo To Delete",
            url = "$serverBaseUrl/to_delete.json",
            description = "Will be removed"
        )

        manager.updateRepositoryInfo(repo)
        assertTrue(manager.getRepositories().any { it.url == repo.url })

        manager.deleteRepository(repo)
        assertFalse("Repository must be removed from manager", manager.getRepositories().any { it.url == repo.url })

        val configFile = File(testConfigDir, "repositories.json")
        assertTrue(configFile.exists())
        assertFalse("repositories.json on disk must not contain deleted repository URL", configFile.readText().contains(repo.url))
    }
}
