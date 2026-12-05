package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.metaproviders.TmdbProvider
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream4.viewmodels.HomeViewModel
import com.lagradost.cloudstream4.viewmodels.SearchViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry

open class DummySyncApi(
    override var name: String = "DummySyncApi",
    override var mainUrl: String = "https://dummy-sync.org",
    override val hasMainPage: Boolean = true
) : MainAPI() {
    override val supportedTypes = setOf(TvType.Movie)
    var getMainPageCalledCount = 0

    override val mainPage = listOf(
        MainPageData("Featured", "featured_url")
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
        getMainPageCalledCount++
        return newHomePageResponse(
            listOf(
                HomePageList(
                    name = request.name,
                    list = emptyList()
                )
            ),
            false
        )
    }
}

open class DynamicTestPluginStub : BasePlugin() {
    override fun load() {
        val api = DummySyncApi(name = "DynamicPluginProvider", mainUrl = "https://dynamic.org")
        api.sourcePlugin = filename
        APIHolder.allProviders.add(api)
        APIHolder.addPluginMapping(api)
    }
}

/**
 * Phase 6.6 Step 1 — P2 State & View Synchronization Test Suite.
 * Covers:
 * 1. Safe clearance of uninstalled provider in SearchViewModel (avoiding stale references).
 * 2. Automatic replacement of updated provider in SearchViewModel (preventing stale classloader reference).
 * 3. Preservation of existing valid provider selection in SearchViewModel.
 * 4. Safe fallback of uninstalled provider in HomeViewModel.
 * 5. Automatic replacement of updated provider in HomeViewModel.
 * 6. Avoidance of unnecessary application reloads when provider remains valid in HomeViewModel.
 * 7. End-to-end dynamic lifecycle synchronization via DesktopPluginLoader and PluginEventManager.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StateSynchronizationP2Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        // Ensure clean state
        APIHolder.apis.withLock {
            APIHolder.apis = com.lagradost.cloudstream3.utils.Coroutines.atomicListOf()
        }
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.clear()
        }
    }

    @After
    fun tearDown() {
        APIHolder.apis.withLock {
            APIHolder.apis = com.lagradost.cloudstream3.utils.Coroutines.atomicListOf()
        }
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.clear()
        }
        Dispatchers.resetMain()
    }

    private fun registerProvider(api: MainAPI) {
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.add(api)
        }
        APIHolder.addPluginMapping(api)
    }

    private fun unregisterProvider(api: MainAPI) {
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.remove(api)
        }
        APIHolder.removePluginMapping(api)
    }

    // ========================================================
    // 1. SearchViewModel State Synchronization Tests
    // ========================================================

    @Test
    fun testSearchViewModelSafelyClearsUninstalledProvider() {
        val providerA = DummySyncApi(name = "ProviderA", mainUrl = "https://a.org")
        val providerB = DummySyncApi(name = "ProviderB", mainUrl = "https://b.org")
        registerProvider(providerA)
        registerProvider(providerB)

        val viewModel = SearchViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        // Select ProviderA
        viewModel.selectApi(providerA)
        assertEquals("ProviderA must be selected", providerA, viewModel.state.selectedApi)
        assertSame("Must be exact instance", providerA, viewModel.state.selectedApi)

        // Uninstall ProviderA
        unregisterProvider(providerA)
        PluginEventManager.notifyPluginsChanged()
        testDispatcher.scheduler.advanceUntilIdle()

        // Verify selectedApi is safely cleared (null = All Providers)
        assertNull("Uninstalled provider must be cleared to null in SearchViewModel", viewModel.state.selectedApi)
        assertFalse("ProviderA must no longer be in availableApis", viewModel.state.availableApis.contains(providerA))
        assertTrue("ProviderB must still be in availableApis", viewModel.state.availableApis.contains(providerB))

        viewModel.dispose()
    }

    @Test
    fun testSearchViewModelUpdatesReplacedProviderInstance() {
        val providerV1 = DummySyncApi(name = "UpdatableProvider", mainUrl = "https://update.org")
        registerProvider(providerV1)

        val viewModel = SearchViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.selectApi(providerV1)
        assertSame("Provider V1 must be selected", providerV1, viewModel.state.selectedApi)

        // Simulate extension update: v1 is removed, v2 with same name is registered
        val providerV2 = DummySyncApi(name = "UpdatableProvider", mainUrl = "https://update.org")
        unregisterProvider(providerV1)
        registerProvider(providerV2)

        PluginEventManager.notifyPluginsChanged()
        testDispatcher.scheduler.advanceUntilIdle()

        // Verify selectedApi is updated to v2 and stale v1 is eliminated
        assertNotNull("Selected API must remain selected by name", viewModel.state.selectedApi)
        assertEquals("Name must match UpdatableProvider", "UpdatableProvider", viewModel.state.selectedApi?.name)
        assertSame("Must point to new instance v2", providerV2, viewModel.state.selectedApi)
        assertNotEquals("Must not retain stale v1 instance", providerV1, viewModel.state.selectedApi)

        viewModel.dispose()
    }

    @Test
    fun testSearchViewModelPreservesValidSelectionWhenOtherProviderChanges() {
        val providerA = DummySyncApi(name = "ProviderA", mainUrl = "https://a.org")
        val providerB = DummySyncApi(name = "ProviderB", mainUrl = "https://b.org")
        registerProvider(providerA)
        registerProvider(providerB)

        val viewModel = SearchViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.selectApi(providerA)
        assertSame("ProviderA must be selected", providerA, viewModel.state.selectedApi)

        // ProviderB is uninstalled, but ProviderA remains untouched
        unregisterProvider(providerB)
        PluginEventManager.notifyPluginsChanged()
        testDispatcher.scheduler.advanceUntilIdle()

        assertSame("ProviderA selection must be preserved intact", providerA, viewModel.state.selectedApi)
        assertEquals(1, viewModel.state.availableApis.size)

        viewModel.dispose()
    }

    // ========================================================
    // 2. HomeViewModel State Synchronization Tests
    // ========================================================

    @Test
    fun testHomeViewModelSafelyFallsBackWhenCurrentProviderUninstalled() {
        val tmdb = TmdbProvider().apply { name = "TMDB" }
        val customProvider = DummySyncApi(name = "CustomHomeProvider", mainUrl = "https://custom.org")
        registerProvider(tmdb)
        registerProvider(customProvider)

        val viewModel = HomeViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        // Select CustomHomeProvider
        viewModel.selectApi(customProvider)
        testDispatcher.scheduler.advanceUntilIdle()
        assertSame("CustomHomeProvider must be active", customProvider, viewModel.state.currentApi)

        // Uninstall CustomHomeProvider
        unregisterProvider(customProvider)
        PluginEventManager.notifyPluginsChanged()
        testDispatcher.scheduler.advanceUntilIdle()

        // Verify fallback to TMDB
        assertNotNull("HomeViewModel must have a fallback provider", viewModel.state.currentApi)
        assertEquals("Must fallback to TMDB", "TMDB", viewModel.state.currentApi?.name)
        assertNotEquals("Stale CustomHomeProvider instance must be eliminated", customProvider, viewModel.state.currentApi)

        viewModel.dispose()
    }

    @Test
    fun testHomeViewModelUpdatesReplacedProviderInstance() {
        val v1 = DummySyncApi(name = "HotSwapProvider", mainUrl = "https://hotswap.org")
        registerProvider(v1)

        val viewModel = HomeViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.selectApi(v1)
        testDispatcher.scheduler.advanceUntilIdle()
        assertSame("V1 instance must be selected", v1, viewModel.state.currentApi)

        // Simulate update: v1 uninstalled, v2 installed with same name
        val v2 = DummySyncApi(name = "HotSwapProvider", mainUrl = "https://hotswap.org")
        unregisterProvider(v1)
        registerProvider(v2)

        PluginEventManager.notifyPluginsChanged()
        testDispatcher.scheduler.advanceUntilIdle()

        // Verify currentApi is updated to v2
        assertSame("V2 instance must be selected in HomeViewModel", v2, viewModel.state.currentApi)
        assertNotEquals("V1 instance must not linger", v1, viewModel.state.currentApi)

        viewModel.dispose()
    }

    @Test
    fun testHomeViewModelAvoidsUnnecessaryReloadsWhenProviderUnchanged() {
        val stableProvider = DummySyncApi(name = "StableProvider", mainUrl = "https://stable.org")
        val otherProvider = DummySyncApi(name = "OtherProvider", mainUrl = "https://other.org")
        registerProvider(stableProvider)
        registerProvider(otherProvider)

        val viewModel = HomeViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.selectApi(stableProvider)
        testDispatcher.scheduler.advanceUntilIdle()

        // Wait briefly for background Dispatchers.IO worker to invoke getMainPage
        var waitMs = 0
        while (stableProvider.getMainPageCalledCount == 0 && waitMs < 3000) {
            Thread.sleep(50)
            waitMs += 50
        }

        val initialCalls = stableProvider.getMainPageCalledCount
        assertTrue("getMainPage must have been called at least once", initialCalls > 0)
        assertSame("StableProvider must be currentApi", stableProvider, viewModel.state.currentApi)

        // Simulate user tab navigation or unrelated provider removal with forceReload = false
        unregisterProvider(otherProvider)
        PluginEventManager.notifyPluginsChanged()
        testDispatcher.scheduler.advanceUntilIdle()
        Thread.sleep(100)

        assertEquals("getMainPage must NOT be called again when provider remains unchanged", initialCalls, stableProvider.getMainPageCalledCount)
        assertSame("StableProvider must remain active", stableProvider, viewModel.state.currentApi)

        viewModel.dispose()
    }

    // ========================================================
    // 3. End-to-End Lifecycle Synchronization via DesktopPluginLoader
    // ========================================================

    @Test
    fun testDynamicPluginLoaderLifecycleSynchronizesViewModels() = runBlocking {
        val testPluginsDir = tempFolder.newFolder("sync_e2e_plugins")
        val jarFile = File(testPluginsDir, "DynamicSyncPlugin.jar")

        val stubClassName = DynamicTestPluginStub::class.java.name
        val resourcePath = stubClassName.replace('.', '/') + ".class"
        val classBytes = DynamicTestPluginStub::class.java.classLoader.getResourceAsStream(resourcePath)?.readBytes()
            ?: byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xBA.toByte(), 0xBE.toByte())

        JarOutputStream(FileOutputStream(jarFile)).use { jos ->
            val manifestJson = """
                {
                    "name": "DynamicSyncPlugin",
                    "pluginClassName": "$stubClassName",
                    "version": 1
                }
            """.trimIndent()
            jos.putNextEntry(ZipEntry("manifest.json"))
            jos.write(manifestJson.toByteArray())
            jos.closeEntry()

            jos.putNextEntry(ZipEntry(resourcePath))
            jos.write(classBytes)
            jos.closeEntry()
        }

        val searchViewModel = SearchViewModel(testScope)
        val homeViewModel = HomeViewModel(testScope)
        testDispatcher.scheduler.advanceUntilIdle()

        val loader = DesktopPluginLoader()

        // 1. Load plugin dynamically -> should automatically notify PluginEventManager
        val loadResult = loader.loadPlugin(jarFile)
        assertTrue("Plugin load must succeed", loadResult.isSuccess)
        testDispatcher.scheduler.advanceUntilIdle()

        // Verify provider is automatically discovered in SearchViewModel without manual refresh
        val discoveredApi = searchViewModel.state.availableApis.firstOrNull { it.name == "DynamicPluginProvider" }
        assertNotNull("DynamicPluginProvider must be discovered in SearchViewModel automatically", discoveredApi)

        // Select the dynamically loaded provider in both view models
        searchViewModel.selectApi(discoveredApi)
        homeViewModel.selectApi(discoveredApi!!)
        testDispatcher.scheduler.advanceUntilIdle()

        assertSame(discoveredApi, searchViewModel.state.selectedApi)
        assertSame(discoveredApi, homeViewModel.state.currentApi)

        // 2. Unload plugin dynamically -> should automatically notify PluginEventManager
        val unloadResult = loader.unloadPlugin(jarFile.absolutePath)
        assertTrue("Plugin unload must succeed", unloadResult)
        testDispatcher.scheduler.advanceUntilIdle()

        // Verify SearchViewModel cleared the uninstalled provider
        assertNull("SearchViewModel must clear uninstalled provider reference", searchViewModel.state.selectedApi)
        assertFalse(searchViewModel.state.availableApis.any { it.name == "DynamicPluginProvider" })

        // Verify HomeViewModel cleared the uninstalled provider
        assertNotEquals(discoveredApi, homeViewModel.state.currentApi)
        assertFalse(homeViewModel.state.availableApis.any { it.name == "DynamicPluginProvider" })

        searchViewModel.dispose()
        homeViewModel.dispose()
    }
}
