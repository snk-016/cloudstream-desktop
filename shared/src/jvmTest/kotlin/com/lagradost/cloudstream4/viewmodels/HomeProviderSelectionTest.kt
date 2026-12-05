package com.lagradost.cloudstream4.viewmodels

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream4.storage.DesktopBackupManager
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

open class TestMainApi(
    override var name: String,
    override var mainUrl: String = "https://$name.org",
    override val hasMainPage: Boolean = true,
    override val supportedTypes: Set<TvType> = setOf(TvType.Movie),
    override var lang: String = "en"
) : MainAPI() {
    override val mainPage = listOf(MainPageData("Popular", "popular_url"))

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse? {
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

@OptIn(ExperimentalCoroutinesApi::class)
class HomeProviderSelectionTest {

    private val testDispatcher = StandardTestDispatcher()
    private val testScope = TestScope(testDispatcher)

    private lateinit var tempDir: File
    private lateinit var settingsFile: File
    private lateinit var prefStore: JsonPreferenceStore
    private lateinit var appSettings: AppSettings

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
        tempDir = File(System.getProperty("java.io.tmpdir"), "cs_home_prov_test_${System.currentTimeMillis()}").apply { mkdirs() }
        settingsFile = File(tempDir, "settings.json")
        prefStore = JsonPreferenceStore(settingsFile)
        appSettings = AppSettings(prefStore)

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
        tempDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    private fun registerProvider(api: MainAPI) {
        APIHolder.allProviders.withLock {
            APIHolder.allProviders.add(api)
        }
        APIHolder.addPluginMapping(api)
    }

    @Test
    fun testDynamicDiscoveryFiltersMainPageAndExcludesSentinels() {
        val withMainPage = TestMainApi("WithFeed", hasMainPage = true)
        val withoutMainPage = TestMainApi("NoFeed", hasMainPage = false)
        registerProvider(withMainPage)
        registerProvider(withoutMainPage)
        registerProvider(NoneApi)
        registerProvider(RandomApi)

        val vm = HomeViewModel(testScope, appSettings)
        testDispatcher.scheduler.advanceUntilIdle()

        val available = vm.state.availableApis
        assertTrue(available.any { it.name == "WithFeed" })
        assertFalse(available.any { it.name == "NoFeed" })
        assertFalse(available.any { it.name == "None" })
        assertFalse(available.any { it.name == "Random" })
        vm.dispose()
    }

    @Test
    fun testSelectRegularProviderLoadsFeedAndPersists() {
        val api1 = TestMainApi("ProviderOne")
        val api2 = TestMainApi("ProviderTwo")
        registerProvider(api1)
        registerProvider(api2)

        val vm = HomeViewModel(testScope, appSettings)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.selectApi(api2)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("ProviderTwo", vm.state.currentApi?.name)
        assertFalse(vm.state.isNoneSelected)
        assertFalse(vm.state.isRandomSelected)
        assertEquals("ProviderTwo", appSettings.provider.currentHomePage.get())
        vm.dispose()
    }

    @Test
    fun testSelectNoneProviderClearsFeedAndPersists() {
        val api1 = TestMainApi("ProviderOne")
        registerProvider(api1)

        val vm = HomeViewModel(testScope, appSettings)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.selectApi(NoneApi)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.state.isNoneSelected)
        assertFalse(vm.state.isRandomSelected)
        assertEquals("None", vm.state.currentApi?.name)
        assertTrue(vm.state.homeSections.isEmpty())
        assertNull(vm.state.featuredItem)
        assertNull(vm.state.errorMessage)
        assertEquals("None", appSettings.provider.currentHomePage.get())
        vm.dispose()
    }

    @Test
    fun testSelectRandomProviderPicksFromAvailableAndPersists() {
        val api1 = TestMainApi("AlphaProvider")
        val api2 = TestMainApi("BetaProvider")
        registerProvider(api1)
        registerProvider(api2)

        val vm = HomeViewModel(testScope, appSettings)
        testDispatcher.scheduler.advanceUntilIdle()

        vm.selectApi(RandomApi)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.state.isRandomSelected)
        assertFalse(vm.state.isNoneSelected)
        assertNotNull(vm.state.currentApi)
        assertTrue(vm.state.currentApi?.name in listOf("AlphaProvider", "BetaProvider"))
        assertEquals("Random", appSettings.provider.currentHomePage.get())
        vm.dispose()
    }

    @Test
    fun testEmptyProviderListHandlesNoneAndRandomSafely() {
        val vm = HomeViewModel(testScope, appSettings)
        testDispatcher.scheduler.advanceUntilIdle()

        // Select None with no providers
        vm.selectApi(NoneApi)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.state.isNoneSelected)
        assertNull(vm.state.errorMessage)

        // Select Random with no providers
        vm.selectApi(RandomApi)
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(vm.state.isRandomSelected)
        assertNull(vm.state.currentApi)
        assertTrue(vm.state.homeSections.isEmpty())
        assertEquals("No providers available", vm.state.errorMessage)
        vm.dispose()
    }

    @Test
    fun testPinAndUnpinToggleUpdatesStateAndPersists() {
        val vm = HomeViewModel(testScope, appSettings)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.state.pinnedProviders.isEmpty())

        // Pin ProviderA
        vm.togglePinProvider("ProviderA")
        assertTrue(vm.state.pinnedProviders.contains("ProviderA"))
        assertTrue(appSettings.provider.pinnedProviders.get().contains("ProviderA"))

        // Pin ProviderB
        vm.togglePinProvider("ProviderB")
        assertEquals(setOf("ProviderA", "ProviderB"), vm.state.pinnedProviders)
        assertEquals(setOf("ProviderA", "ProviderB"), appSettings.provider.pinnedProviders.get())

        // Unpin ProviderA
        vm.togglePinProvider("ProviderA")
        assertFalse(vm.state.pinnedProviders.contains("ProviderA"))
        assertTrue(vm.state.pinnedProviders.contains("ProviderB"))
        assertFalse(appSettings.provider.pinnedProviders.get().contains("ProviderA"))
        vm.dispose()
    }

    @Test
    fun testColdRestartRestoresNonePreference() {
        val api1 = TestMainApi("InstalledProvider")
        registerProvider(api1)

        // Simulate existing preference set to None
        appSettings.provider.currentHomePage.set("None")

        val vm = HomeViewModel(testScope, appSettings)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.state.isNoneSelected)
        assertFalse(vm.state.isRandomSelected)
        assertEquals("None", vm.state.currentApi?.name)
        assertTrue(vm.state.homeSections.isEmpty())
        vm.dispose()
    }

    @Test
    fun testColdRestartRestoresRandomPreference() {
        val api1 = TestMainApi("RandomTargetProvider")
        registerProvider(api1)

        // Simulate existing preference set to Random
        appSettings.provider.currentHomePage.set("Random")

        val vm = HomeViewModel(testScope, appSettings)
        testDispatcher.scheduler.advanceUntilIdle()

        assertTrue(vm.state.isRandomSelected)
        assertFalse(vm.state.isNoneSelected)
        assertEquals("RandomTargetProvider", vm.state.currentApi?.name)
        vm.dispose()
    }

    @Test
    fun testColdRestartRestoresSavedProviderAndPinnedList() {
        val api1 = TestMainApi("Provider1")
        val api2 = TestMainApi("Provider2")
        registerProvider(api1)
        registerProvider(api2)

        appSettings.provider.currentHomePage.set("Provider2")
        appSettings.provider.pinnedProviders.set(setOf("Provider2"))

        val vm = HomeViewModel(testScope, appSettings)
        testDispatcher.scheduler.advanceUntilIdle()

        assertEquals("Provider2", vm.state.currentApi?.name)
        assertTrue(vm.state.pinnedProviders.contains("Provider2"))
        assertFalse(vm.state.isNoneSelected)
        assertFalse(vm.state.isRandomSelected)
        vm.dispose()
    }

    @Test
    fun testUninstalledSavedProviderSafelyFallsBackToAvailable() {
        val tmdb = TestMainApi("TMDB")
        val local = TestMainApi("LocalProvider")
        registerProvider(tmdb)
        registerProvider(local)

        // Stored preference is an uninstalled provider
        appSettings.provider.currentHomePage.set("DeletedProvider")

        val vm = HomeViewModel(testScope, appSettings)
        testDispatcher.scheduler.advanceUntilIdle()

        // Fallback priority: TMDB
        assertEquals("TMDB", vm.state.currentApi?.name)
        assertFalse(vm.state.isNoneSelected)
        assertFalse(vm.state.isRandomSelected)
        vm.dispose()
    }

    @Test
    fun testBackupManagerPreservesHomeProviderSettingKeys() {
        // Verify DesktopBackupManager includes both provider preferences in its supported settings set
        val method = DesktopBackupManager::class.java.getDeclaredField("SUPPORTED_DESKTOP_SETTING_KEYS").apply {
            isAccessible = true
        }
        @Suppress("UNCHECKED_CAST")
        val keys = method.get(DesktopBackupManager) as Set<String>

        assertTrue(keys.contains("current_homepage_api"), "current_homepage_api must be supported by DesktopBackupManager")
        assertTrue(keys.contains("user_pinned_providers"), "user_pinned_providers must be supported by DesktopBackupManager")
    }
}
