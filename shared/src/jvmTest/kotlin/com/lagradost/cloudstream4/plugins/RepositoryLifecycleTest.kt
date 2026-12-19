package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream4.viewmodels.DigestPair
import com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility
import com.lagradost.cloudstream4.viewmodels.PluginDownloadSource
import com.lagradost.cloudstream4.viewmodels.RepositoryInfo
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry

class RepositoryLifecycleTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createValidJvmJar(file: File, pluginName: String = "TestPlugin", version: Int = 1) {
        JarOutputStream(FileOutputStream(file)).use { jos ->
            // manifest.json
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

            // Dummy class file
            jos.putNextEntry(ZipEntry("com/test/TestPlugin.class"))
            jos.write(byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte()))
            jos.closeEntry()
        }
    }

    private fun createDexOnlyJar(file: File) {
        JarOutputStream(FileOutputStream(file)).use { jos ->
            jos.putNextEntry(ZipEntry("classes.dex"))
            jos.write("dex\n035\u0000".toByteArray())
            jos.closeEntry()
        }
    }

    @Test
    fun testRepositoryPersistenceAcrossInstances() = runBlocking {
        val testConfigDir = tempFolder.newFolder("config")
        val testPluginsDir = tempFolder.newFolder("plugins")
        val testCacheDir = tempFolder.newFolder("cache")

        // 1. Initial manager instance
        val manager1 = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val customRepo = RepositoryInfo(
            name = "Community Custom Repo",
            url = "https://example.com/custom/repo.json",
            iconUrl = "https://example.com/custom/icon.png",
            description = "A custom user repository"
        )

        manager1.updateRepositoryInfo(customRepo)

        val configFile = File(testConfigDir, "repositories.json")
        assertTrue("repositories.json must be persisted on disk", configFile.exists())
        val savedText = configFile.readText()
        assertTrue("Saved repositories must contain custom repo URL", savedText.contains("https://example.com/custom/repo.json"))

        // 2. Second manager instance loading from the same config directory
        val manager2 = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val loadedRepos = manager2.getRepositories()
        val found = loadedRepos.firstOrNull { it.url == customRepo.url }
        assertNotNull("Custom repository must survive across manager re-instantiation", found)
        assertEquals("Community Custom Repo", found?.name)
        assertEquals("https://example.com/custom/icon.png", found?.iconUrl)
    }

    @Test
    fun concurrentRepositoryUpdatesSurviveReload() = runBlocking {
        val configDir = tempFolder.newFolder("config_concurrent")
        val pluginsDir = tempFolder.newFolder("plugins_concurrent")
        val cacheDir = tempFolder.newFolder("cache_concurrent")
        val manager = DesktopRepositoryManager(configDir = configDir, pluginsDir = pluginsDir, cacheDir = cacheDir)
        val repositories = (1..64).map { index ->
            RepositoryInfo(iconUrl = null, name = "Fixture $index", url = "https://repo-$index.invalid/repo.json")
        }

        coroutineScope {
            repositories.forEach { repository ->
                launch { manager.updateRepositoryInfo(repository) }
            }
        }

        val reloaded = DesktopRepositoryManager(configDir = configDir, pluginsDir = pluginsDir, cacheDir = cacheDir)
        assertEquals(repositories.toSet(), reloaded.getRepositories().toSet())
        assertFalse(File(configDir, "repositories.json.tmp").exists())
    }

    @Test
    fun testRepositoryRemovalPersistence() = runBlocking {
        val testConfigDir = tempFolder.newFolder("config_removal")
        val testPluginsDir = tempFolder.newFolder("plugins_removal")
        val testCacheDir = tempFolder.newFolder("cache_removal")

        val manager1 = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val repoToRemove = RepositoryInfo(
            iconUrl = null,
            name = "Temporary Repo",
            url = "https://example.com/temp/repo.json",
            description = "Will be deleted"
        )
        manager1.updateRepositoryInfo(repoToRemove)
        assertTrue(manager1.getRepositories().any { it.url == repoToRemove.url })

        // Delete the repository
        manager1.deleteRepository(repoToRemove)
        assertFalse(manager1.getRepositories().any { it.url == repoToRemove.url })

        // Verify disk persistence after removal
        val manager2 = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )
        assertFalse("Deleted repository must not be loaded on restart", manager2.getRepositories().any { it.url == repoToRemove.url })
    }

    @Test
    fun testUpdateDetectionWithVersionComparison() {
        val testPluginsDir = tempFolder.newFolder("plugins_version")
        val localJar = File(testPluginsDir, "Akwam.jar")
        createValidJvmJar(localJar, pluginName = "Akwam", version = 1)

        val loader = DesktopPluginLoader()
        val installedVersion = loader.readPluginVersion(localJar)
        assertEquals(1, installedVersion)

        // Remote plugin has version 2
        val remotePlugin = SitePlugin(
            name = "Akwam",
            internalName = "Akwam",
            url = "https://example.com/Akwam.cs3",
            jarUrl = "https://example.com/Akwam.jar",
            version = 2
        )

        val hasUpdate = (installedVersion != null) && (remotePlugin.version > installedVersion)
        assertTrue("Extension update must be detected when remote version > installed version", hasUpdate)
    }

    @Test
    fun testAtomicUpdatePreservesOriginalOnFailedDownload() = runBlocking {
        val testConfigDir = tempFolder.newFolder("config_atomic")
        val testPluginsDir = tempFolder.newFolder("plugins_atomic")
        val testCacheDir = tempFolder.newFolder("cache_atomic")

        val targetFile = File(testPluginsDir, "MockPlugin.jar")
        createValidJvmJar(targetFile, pluginName = "MockPlugin", version = 1)
        val originalLength = targetFile.length()

        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        // Attempting to download from invalid / unreachable / non-jar source
        val invalidSource = PluginDownloadSource(
            size = 100L,
            internalName = "MockPlugin",
            pluginUrl = "https://invalid.unreachable.domain.local/nonexistent.cs3",
            repositoryUrl = "https://example.com/repo.json",
            digest = null
        )

        var failed = false
        try {
            manager.downloadPlugin(invalidSource) { _, _ -> }
        } catch (t: Throwable) {
            failed = true
        }

        assertTrue("Invalid download must fail", failed)
        assertTrue("Original plugin file must remain intact after failed download", targetFile.exists())
        assertEquals("Original plugin file content must be preserved", originalLength, targetFile.length())
    }

    @Test
    fun testExtensionRemovalDeletesFileAndCleansState() = runBlocking {
        val testConfigDir = tempFolder.newFolder("config_del")
        val testPluginsDir = tempFolder.newFolder("plugins_del")
        val testCacheDir = tempFolder.newFolder("cache_del")

        val targetFile = File(testPluginsDir, "ExtensionToDelete.jar")
        createValidJvmJar(targetFile, pluginName = "ExtensionToDelete", version = 1)
        assertTrue(targetFile.exists())

        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        manager.deletePlugin(targetFile.absolutePath)

        assertFalse("Extension file must be deleted from disk upon removal", targetFile.exists())
        assertFalse("Backup file must not remain on disk", File("${targetFile.absolutePath}.bak").exists())
    }

    @Test
    fun testRefusalToDownloadAndroidOnlyPackageOnDesktop() = runBlocking {
        val testConfigDir = tempFolder.newFolder("config_android")
        val testPluginsDir = tempFolder.newFolder("plugins_android")
        val testCacheDir = tempFolder.newFolder("cache_android")

        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val androidSource = PluginDownloadSource(
            size = 50000L,
            internalName = "AndroidOnlyPlugin",
            pluginUrl = "https://example.com/AndroidOnlyPlugin.cs3",
            repositoryUrl = "https://example.com/repo.json",
            digest = null
        )

        var rejected = false
        try {
            manager.downloadPlugin(androidSource) { _, _ -> }
        } catch (e: IllegalArgumentException) {
            rejected = true
            assertTrue(e.message?.contains("non-JVM") == true)
        }

        assertTrue("DesktopRepositoryManager must refuse to download Android .cs3 package", rejected)
    }

    @Test
    fun testDuplicateRepositoryUrlDoesNotDuplicateRows() = runBlocking {
        val testConfigDir = tempFolder.newFolder("config_dup")
        val testPluginsDir = tempFolder.newFolder("plugins_dup")
        val testCacheDir = tempFolder.newFolder("cache_dup")

        val manager = DesktopRepositoryManager(
            configDir = testConfigDir,
            pluginsDir = testPluginsDir,
            cacheDir = testCacheDir
        )

        val repo = RepositoryInfo(
            iconUrl = null,
            name = "Official Providers",
            url = "https://raw.githubusercontent.com/recloudstream/extensions/refs/heads/master/repo.json",
            description = "Duplicate test"
        )

        // Adding existing repo URL twice
        manager.updateRepositoryInfo(repo)
        manager.updateRepositoryInfo(repo)

        val matches = manager.getRepositories().filter { it.url == repo.url }
        assertEquals("Duplicate repository URL must not duplicate entries", 1, matches.size)
    }
}
