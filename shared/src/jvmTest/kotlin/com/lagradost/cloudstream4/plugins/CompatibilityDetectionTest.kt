package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CompatibilityDetectionTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Test
    fun testValidJarUrlIdentifiedAsDesktopCompatible() {
        val plugin = SitePlugin(
            name = "YoutubeProvider",
            internalName = "YoutubeProvider",
            url = "https://raw.githubusercontent.com/recloudstream/extensions/builds/YoutubeProvider.cs3",
            jarUrl = "https://raw.githubusercontent.com/recloudstream/extensions/builds/YoutubeProvider.jar",
            fileHash = "sha256-cs3hash",
            jarHash = "sha256-jarhash",
            fileSize = 1000L,
            jarFileSize = 45000L
        )

        val result = DesktopRepositoryManager.detectCompatibility(plugin)
        assertEquals(ExtensionPlatformCompatibility.DesktopCompatible, result.compatibility)
        assertEquals("https://raw.githubusercontent.com/recloudstream/extensions/builds/YoutubeProvider.jar", result.downloadUrl)
        assertEquals("sha256-jarhash", result.hash)
        assertEquals(45000L, result.size)
        assertTrue(result.reason?.contains("JVM") == true)
    }

    @Test
    fun testMissingJarUrlWithCs3IdentifiedAsAndroidOnly() {
        val plugin = SitePlugin(
            name = "Akwam",
            internalName = "Akwam",
            url = "https://raw.githubusercontent.com/Abodabodd/re-3arabi/builds/Akwam.cs3",
            jarUrl = null,
            fileHash = "sha256-akwamhash",
            fileSize = 30000L
        )

        val result = DesktopRepositoryManager.detectCompatibility(plugin)
        assertEquals(ExtensionPlatformCompatibility.AndroidOnly, result.compatibility)
        assertNull("Android-only package must not provide a desktop download URL", result.downloadUrl)
        assertNull(result.hash)
        assertNull(result.size)
        assertTrue(result.reason?.contains("Android package") == true)
    }

    @Test
    fun testDirectJarUrlIdentifiedAsDesktopCompatible() {
        val plugin = SitePlugin(
            name = "CustomJVMPlugin",
            internalName = "CustomJVMPlugin",
            url = "https://example.com/builds/CustomJVMPlugin.jar",
            jarUrl = null,
            fileHash = "sha256-directjarhash",
            fileSize = 25000L
        )

        val result = DesktopRepositoryManager.detectCompatibility(plugin)
        assertEquals(ExtensionPlatformCompatibility.DesktopCompatible, result.compatibility)
        assertEquals("https://example.com/builds/CustomJVMPlugin.jar", result.downloadUrl)
        assertEquals("sha256-directjarhash", result.hash)
        assertEquals(25000L, result.size)
    }

    @Test
    fun testMalformedOrUnsupportedPackageUrlIdentifiedAsInvalid() {
        val plugin = SitePlugin(
            name = "BrokenPlugin",
            internalName = "BrokenPlugin",
            url = "https://example.com/archive.unknown",
            jarUrl = null
        )

        val result = DesktopRepositoryManager.detectCompatibility(plugin)
        assertEquals(ExtensionPlatformCompatibility.Invalid, result.compatibility)
        assertNull(result.downloadUrl)
    }

    @Test
    fun testMissingOrInvalidExtensionFieldsHandledSafely() {
        val plugin = SitePlugin(
            name = "",
            internalName = "FallbackName",
            url = "https://example.com/pkg.cs3",
            version = -5,
            status = 0,
            authors = emptyList(),
            description = null,
            jarUrl = null
        )

        val result = DesktopRepositoryManager.detectCompatibility(plugin)
        assertEquals(ExtensionPlatformCompatibility.AndroidOnly, result.compatibility)
        assertNull(result.downloadUrl)
    }

    @Test
    fun testAndroidOnlyRepositoryCompatibility() = runBlocking {
        val names = listOf("Akwam", "Faselhd", "3isk") + (1..41).map { "Fixture$it" }
        val entries = names.joinToString(",", "[", "]") { name ->
            """{"name":"$name","internalName":"$name","url":"$name.cs3","version":1,"apiVersion":1}"""
        }
        withRepository("3rabi عربي", entries) { repoUrl ->
            val repo = json.decodeFromString<Repository>(app.get(repoUrl).text)
            assertEquals("3rabi عربي", repo.name)
            assertFalse(repo.pluginLists.isEmpty())
            val sitePlugins = json.decodeFromString<List<SitePlugin>>(app.get(repo.pluginLists.first()).text)
            assertEquals(44, sitePlugins.size)
            val results = sitePlugins.map { DesktopRepositoryManager.detectCompatibility(it).compatibility }
            assertEquals(44, results.count { it == ExtensionPlatformCompatibility.AndroidOnly })
            assertEquals(0, results.count { it == ExtensionPlatformCompatibility.DesktopCompatible })
            assertTrue(sitePlugins.map { it.internalName }.containsAll(listOf("Akwam", "Faselhd", "3isk")))
        }
    }

    @Test
    fun testDualArtifactRepositoryCompatibility() = runBlocking {
        val entries = """[{"name":"Fixture","internalName":"Fixture","url":"Fixture.cs3",
            "jarUrl":"Fixture.jar","jarHash":"${"a".repeat(64)}","version":1,"apiVersion":1}]"""
        withRepository("Dual fixture", entries) { repoUrl ->
            val repo = json.decodeFromString<Repository>(app.get(repoUrl).text)
            assertFalse(repo.pluginLists.isEmpty())
            val sitePlugins = json.decodeFromString<List<SitePlugin>>(app.get(repo.pluginLists.first()).text)
            val plugin = sitePlugins.single { it.internalName == "Fixture" }
            val result = DesktopRepositoryManager.detectCompatibility(plugin)
            assertEquals(ExtensionPlatformCompatibility.DesktopCompatible, result.compatibility)
            assertEquals("Fixture.jar", result.downloadUrl)
            assertEquals("a".repeat(64), result.hash)
        }
    }

    private suspend fun withRepository(name: String, entries: String, test: suspend (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val base = "http://127.0.0.1:${server.address.port}"
        val repo = """{"name":"$name","manifestVersion":1,"pluginLists":["$base/plugins.json"]}"""
        for ((path, body) in mapOf("/repo.json" to repo, "/plugins.json" to entries)) {
            server.createContext(path) { exchange ->
                val bytes = body.toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
        try { test("$base/repo.json") } finally { server.stop(0) }
    }

    @Test
    fun dualArtifactDoesNotInheritAndroidIntegrityMetadata() {
        val plugin = SitePlugin(
            name = "Dual fixture", internalName = "fixture", url = "android.cs3",
            fileHash = "a".repeat(64), fileSize = 23, jarUrl = "desktop.jar"
        )
        val result = DesktopRepositoryManager.detectCompatibility(plugin)
        assertEquals("desktop.jar", result.downloadUrl)
        assertNull(result.hash)
        assertNull(result.size)
    }

    @Test
    fun testDesktopPluginLoaderRejectsDexOnlyPackage() = runBlocking {
        val tempFile = File.createTempFile("dex_test_", ".jar")
        try {
            // Create a fake JAR containing only classes.dex
            ZipOutputStream(FileOutputStream(tempFile)).use { zos ->
                zos.putNextEntry(ZipEntry("classes.dex"))
                zos.write("DEX DUMMY DATA".toByteArray())
                zos.closeEntry()
            }

            val loader = DesktopPluginLoader()
            val loadResult = loader.loadPlugin(tempFile)

            assertTrue("Loader must fail when loading DEX-only archive", loadResult.isFailure)
            val exception = loadResult.exceptionOrNull()
            assertNotNull(exception)
            assertTrue(
                "Exception message must mention Android DEX bytecode: ${exception?.message}",
                exception?.message?.contains("Android Dalvik DEX bytecode") == true
            )
        } finally {
            tempFile.delete()
        }
    }
}
