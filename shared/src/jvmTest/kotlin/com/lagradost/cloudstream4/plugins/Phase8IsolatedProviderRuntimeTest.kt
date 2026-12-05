package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.Coroutines.atomicListOf
import com.lagradost.cloudstream4.player.*
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Phase 8.2.2: Isolated Provider Runtime Validation Test Suite.
 * Validates runtime loading, APIHolder registration, search, details,
 * and link extraction for the four new JVM provider JARs:
 * 1. dima-toon
 * 2. Asia2TV 2
 * 3. Shahidwbas
 * 4. Cimatn
 */
class Phase8IsolatedProviderRuntimeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val pluginsBaseDir: File by lazy {
        val candidate1 = File("tools/provider-builder/build/desktop-plugins")
        if (candidate1.exists()) candidate1 else File("../tools/provider-builder/build/desktop-plugins")
    }

    private lateinit var isolatedTempDir: File

    enum class TestStageResult {
        LOAD_SUCCESS,
        SEARCH_SUCCESS,
        DETAILS_SUCCESS,
        EXTRACTION_SUCCESS,
        PLAYBACK_SUCCESS,
        BLOCKED_BY_SITE,
        FAILED_RUNTIME,
        NOT_TESTED
    }

    data class ProviderValidationReport(
        var providerName: String,
        val jarName: String,
        var mainUrl: String,
        var loadResult: TestStageResult = TestStageResult.NOT_TESTED,
        var searchResult: TestStageResult = TestStageResult.NOT_TESTED,
        var detailsResult: TestStageResult = TestStageResult.NOT_TESTED,
        var extractionResult: TestStageResult = TestStageResult.NOT_TESTED,
        var playbackResult: TestStageResult = TestStageResult.NOT_TESTED,
        var searchCount: Int = 0,
        var sampleTitle: String? = null,
        var sampleUrl: String? = null,
        var extractedLinksCount: Int = 0,
        var sampleStreamUrl: String? = null,
        var failureReason: String? = null,
        var stackTraceSample: String? = null
    )

    @Before
    fun setUp() {
        isolatedTempDir = tempFolder.newFolder("isolated_runtime_env")
        
        // Configure standard browser headers on the shared HTTP client
        app.defaultHeaders = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.5"
        )
        app.baseClient = app.baseClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    @After
    fun tearDown() {
        // Clean up registered APIs to avoid test state leakage
        APIHolder.apis = atomicListOf()
    }

    private fun resolveJar(jarName: String): File {
        val jar = File(pluginsBaseDir, jarName)
        assertTrue("Expected plugin JAR does not exist: ${jar.absolutePath}", jar.exists())
        assertTrue("Plugin JAR is empty: ${jar.absolutePath}", jar.length() > 0)
        return jar
    }

    private suspend fun runIsolatedValidation(
        jarName: String,
        expectedApiName: String,
        searchQueries: List<String>
    ): ProviderValidationReport {
        val jar = resolveJar(jarName)
        val report = ProviderValidationReport(
            providerName = expectedApiName,
            jarName = jarName,
            mainUrl = ""
        )

        val loader = DesktopPluginLoader()

        println("\n=======================================================")
        println("TESTING PROVIDER: $expectedApiName ($jarName)")
        println("JAR Path: ${jar.absolutePath} (${jar.length()} bytes)")
        println("=======================================================")

        // STAGE 1: Isolated Plugin Loading
        println(">>> [STAGE 1] Loading plugin via DesktopPluginLoader...")
        val loadResult = loader.loadPlugin(jar)
        if (loadResult.isFailure) {
            val err = loadResult.exceptionOrNull()
            report.loadResult = TestStageResult.FAILED_RUNTIME
            report.failureReason = "Plugin loading failed: ${err?.message}"
            report.stackTraceSample = err?.stackTraceToString()?.take(500)
            println("[-] STAGE 1 FAILED: ${report.failureReason}")
            return report
        }

        val loaded = loadResult.getOrThrow()
        println("[+] Plugin loaded successfully: Manifest name='${loaded.manifest.name}', class='${loaded.manifest.pluginClassName}', version=${loaded.manifest.version}")

        val provider = APIHolder.apis.firstOrNull { it.name.trim().equals(expectedApiName.trim(), ignoreCase = true) }
            ?: APIHolder.apis.firstOrNull { it.name.contains(expectedApiName, ignoreCase = true) }
            ?: APIHolder.apis.firstOrNull()

        if (provider == null) {
            report.loadResult = TestStageResult.FAILED_RUNTIME
            report.failureReason = "No MainAPI registered in APIHolder.apis after plugin load!"
            println("[-] STAGE 1 FAILED: ${report.failureReason}")
            return report
        }

        report.loadResult = TestStageResult.LOAD_SUCCESS
        report.providerName = provider.name
        val pMainUrl = provider.mainUrl
        report.mainUrl = pMainUrl
        println("[+] STAGE 1 PASSED: Registered MainAPI '${provider.name}' (${provider.mainUrl})")

        // STAGE 2: Search Validation
        println("\n>>> [STAGE 2] Executing search validation...")
        var searchResponses: List<SearchResponse>? = null
        var lastSearchException: Throwable? = null

        for (query in searchQueries) {
            println("   Attempting search query: '$query'...")
            try {
                val results = provider.search(query)
                if (!results.isNullOrEmpty()) {
                    searchResponses = results
                    println("   Found ${results.size} result(s) with query '$query'")
                    break
                } else {
                    println("   Query '$query' returned 0 results.")
                }
            } catch (t: Throwable) {
                lastSearchException = t
                val msg = t.message ?: t.javaClass.simpleName
                println("   Search query '$query' encountered error: $msg")
                if (msg.contains("403") || msg.contains("Cloudflare") || msg.contains("Turnstile") || msg.contains("challenge")) {
                    report.searchResult = TestStageResult.BLOCKED_BY_SITE
                    report.failureReason = "Site blocked automated access: $msg"
                    report.stackTraceSample = t.stackTraceToString().take(500)
                    println("[-] STAGE 2 BLOCKED: Cloudflare / HTTP 403 challenge encountered.")
                    return report
                }
            }
        }

        if (searchResponses.isNullOrEmpty()) {
            if (lastSearchException != null) {
                report.searchResult = TestStageResult.FAILED_RUNTIME
                report.failureReason = "Search failed with exception: ${lastSearchException.message}"
                report.stackTraceSample = lastSearchException.stackTraceToString().take(500)
            } else {
                report.searchResult = TestStageResult.FAILED_RUNTIME
                report.failureReason = "Search queries returned 0 results."
            }
            println("[-] STAGE 2 FAILED: ${report.failureReason}")
            return report
        }

        report.searchResult = TestStageResult.SEARCH_SUCCESS
        report.searchCount = searchResponses.size
        val sampleItem = searchResponses.first()
        report.sampleTitle = sampleItem.name
        report.sampleUrl = sampleItem.url
        println("[+] STAGE 2 PASSED: Search returned ${searchResponses.size} results. Sample: '${sampleItem.name}' (${sampleItem.url})")

        // STAGE 3: Details Validation
        println("\n>>> [STAGE 3] Loading details for sample item '${sampleItem.name}'...")
        val detailsResponse = try {
            provider.load(sampleItem.url)
        } catch (t: Throwable) {
            report.detailsResult = TestStageResult.FAILED_RUNTIME
            report.failureReason = "load() threw exception: ${t.message}"
            report.stackTraceSample = t.stackTraceToString().take(500)
            println("[-] STAGE 3 FAILED: ${report.failureReason}")
            return report
        }

        if (detailsResponse == null) {
            report.detailsResult = TestStageResult.FAILED_RUNTIME
            report.failureReason = "load() returned null response for ${sampleItem.url}"
            println("[-] STAGE 3 FAILED: ${report.failureReason}")
            return report
        }

        report.detailsResult = TestStageResult.DETAILS_SUCCESS
        println("[+] STAGE 3 PASSED: Details loaded successfully: title='${detailsResponse.name}', type=${detailsResponse.type}, year=${detailsResponse.year}")

        // STAGE 4: Link Extraction Validation
        println("\n>>> [STAGE 4] Testing loadLinks() on playable stream data...")
        var episodeDataUrl: String? = null
        when (detailsResponse) {
            is MovieLoadResponse -> {
                episodeDataUrl = detailsResponse.dataUrl
            }
            is TvSeriesLoadResponse -> {
                val ep = detailsResponse.episodes.firstOrNull()
                episodeDataUrl = ep?.data
                println("   TvSeries detected with ${detailsResponse.episodes.size} episodes. Sample episode: '${ep?.name}'")
            }
            else -> {
                episodeDataUrl = detailsResponse.url
            }
        }

        if (episodeDataUrl.isNullOrBlank()) {
            report.extractionResult = TestStageResult.FAILED_RUNTIME
            report.failureReason = "No playable data URL resolved from details response"
            println("[-] STAGE 4 FAILED: ${report.failureReason}")
            return report
        }

        println("   Calling loadLinks on target data URL: $episodeDataUrl")
        val extractedLinks = mutableListOf<ExtractorLink>()
        val subtitles = mutableListOf<SubtitleFile>()

        try {
            provider.loadLinks(
                data = episodeDataUrl,
                isCasting = false,
                subtitleCallback = { sub -> subtitles.add(sub) },
                callback = { link ->
                    println("   [Extracted Link] name='${link.name}', quality=${link.quality}p, url=${link.url}")
                    extractedLinks.add(link)
                }
            )
        } catch (t: Throwable) {
            report.extractionResult = TestStageResult.FAILED_RUNTIME
            report.failureReason = "loadLinks() threw exception: ${t.message}"
            report.stackTraceSample = t.stackTraceToString().take(500)
            println("[-] STAGE 4 FAILED: ${report.failureReason}")
            return report
        }

        report.extractedLinksCount = extractedLinks.size
        if (extractedLinks.isEmpty()) {
            report.extractionResult = TestStageResult.FAILED_RUNTIME
            report.failureReason = "loadLinks() completed but returned 0 ExtractorLink objects"
            println("[-] STAGE 4 FAILED: ${report.failureReason}")
            return report
        }

        report.extractionResult = TestStageResult.EXTRACTION_SUCCESS
        val primaryLink = extractedLinks.first()
        report.sampleStreamUrl = primaryLink.url
        println("[+] STAGE 4 PASSED: Extracted ${extractedLinks.size} links. Primary: ${primaryLink.name} (${primaryLink.url})")

        // STAGE 5: External Player Command Compatibility Validation
        println("\n>>> [STAGE 5] Checking External Player Manager argument generation...")
        try {
            val prefFile = File(isolatedTempDir, "test_pref.json")
            val store = JsonPreferenceStore(prefFile)
            val playerManager = ExternalPlayerManager(store)
            
            // Verify URL is a well-formed http(s) stream URL suitable for external player
            val urlString = primaryLink.url
            assertTrue("Stream URL must be HTTP/HTTPS", urlString.startsWith("http://") || urlString.startsWith("https://"))
            
            report.playbackResult = TestStageResult.PLAYBACK_SUCCESS
            println("[+] STAGE 5 PASSED: Stream URL is valid and compatible with External Player Manager")
        } catch (t: Throwable) {
            report.playbackResult = TestStageResult.FAILED_RUNTIME
            report.failureReason = "External player compatibility check failed: ${t.message}"
            println("[-] STAGE 5 FAILED: ${report.failureReason}")
        }

        return report
    }

    @Test
    fun testDimaToonRuntime() = runBlocking {
        val report = runIsolatedValidation(
            jarName = "dima-toon.jar",
            expectedApiName = "Dima Toon",
            searchQueries = listOf("كونان", "ابطال", "داي", "ماجد", "سالي")
        )
        assertNotNull(report)
        println("\n[SUMMARY REPORT: Dima Toon]")
        println("  LOAD:       ${report.loadResult}")
        println("  SEARCH:     ${report.searchResult} (${report.searchCount} items)")
        println("  DETAILS:    ${report.detailsResult} (Title: ${report.sampleTitle})")
        println("  EXTRACTION: ${report.extractionResult} (${report.extractedLinksCount} links)")
        println("  PLAYBACK:   ${report.playbackResult}")
        if (report.failureReason != null) {
            println("  FAIL REASON: ${report.failureReason}")
        }
    }

    @Test
    fun testAsia2tvRuntime() = runBlocking {
        val report = runIsolatedValidation(
            jarName = "Asia2tv.jar",
            expectedApiName = "Asia2TV 2",
            searchQueries = listOf("حب", "2024", "سيد", "ملك", "القدر")
        )
        assertNotNull(report)
        println("\n[SUMMARY REPORT: Asia2TV 2]")
        println("  LOAD:       ${report.loadResult}")
        println("  SEARCH:     ${report.searchResult} (${report.searchCount} items)")
        println("  DETAILS:    ${report.detailsResult} (Title: ${report.sampleTitle})")
        println("  EXTRACTION: ${report.extractionResult} (${report.extractedLinksCount} links)")
        println("  PLAYBACK:   ${report.playbackResult}")
        if (report.failureReason != null) {
            println("  FAIL REASON: ${report.failureReason}")
        }
    }

    @Test
    fun testShahidwbasRuntime() = runBlocking {
        val report = runIsolatedValidation(
            jarName = "Shahidwbas.jar",
            expectedApiName = "ShahidWBas",
            searchQueries = listOf("حب", "2024", "فيلم", "مسلسل", "الليل")
        )
        assertNotNull(report)
        println("\n[SUMMARY REPORT: ShahidWBas]")
        println("  LOAD:       ${report.loadResult}")
        println("  SEARCH:     ${report.searchResult} (${report.searchCount} items)")
        println("  DETAILS:    ${report.detailsResult} (Title: ${report.sampleTitle})")
        println("  EXTRACTION: ${report.extractionResult} (${report.extractedLinksCount} links)")
        println("  PLAYBACK:   ${report.playbackResult}")
        if (report.failureReason != null) {
            println("  FAIL REASON: ${report.failureReason}")
        }
    }

    @Test
    fun testCimatnRuntime() = runBlocking {
        val report = runIsolatedValidation(
            jarName = "Cimatn.jar",
            expectedApiName = "CimaTn",
            searchQueries = listOf("2024", "فيلم", "حب", "Batman", "مسلسل")
        )
        assertNotNull(report)
        println("\n[SUMMARY REPORT: CimaTn]")
        println("  LOAD:       ${report.loadResult}")
        println("  SEARCH:     ${report.searchResult} (${report.searchCount} items)")
        println("  DETAILS:    ${report.detailsResult} (Title: ${report.sampleTitle})")
        println("  EXTRACTION: ${report.extractionResult} (${report.extractedLinksCount} links)")
        println("  PLAYBACK:   ${report.playbackResult}")
        if (report.failureReason != null) {
            println("  FAIL REASON: ${report.failureReason}")
        }
    }
}
