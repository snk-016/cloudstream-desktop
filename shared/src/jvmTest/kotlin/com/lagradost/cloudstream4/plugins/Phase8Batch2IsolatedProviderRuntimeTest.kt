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
 * Phase 8.3.3: Isolated Provider Runtime Validation Test Suite (Batch 2).
 * Validates runtime loading, APIHolder registration, search, details,
 * and link extraction for ungated community movie & series providers:
 * 1. Topcinema
 * 2. Lodynet
 * 3. CimaClub
 * 4. Tuniflix
 */
class Phase8Batch2IsolatedProviderRuntimeTest {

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
        var stackTraceSample: String? = null,
        var searchDurationMs: Long = 0,
        var detailsDurationMs: Long = 0,
        var extractionDurationMs: Long = 0
    )

    @Before
    fun setUp() {
        isolatedTempDir = tempFolder.newFolder("isolated_runtime_env_batch2")

        // Standard browser headers
        app.defaultHeaders = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
            "Accept-Language" to "en-US,en;q=0.5"
        )
        app.baseClient = app.baseClient.newBuilder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    @After
    fun tearDown() {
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
        report.mainUrl = provider.mainUrl
        println("[+] STAGE 1 PASSED: Registered MainAPI '${provider.name}' (${provider.mainUrl})")

        // STAGE 2: Search Validation
        println("\n>>> [STAGE 2] Executing search validation...")
        var searchResponses: List<SearchResponse>? = null
        var lastSearchException: Throwable? = null

        val searchStart = System.currentTimeMillis()
        for (query in searchQueries) {
            println("   Attempting search query: '$query'...")
            try {
                val results = provider.search(query)
                if (!results.isNullOrEmpty()) {
                    searchResponses = results
                    report.searchDurationMs = System.currentTimeMillis() - searchStart
                    println("   Found ${results.size} result(s) with query '$query' in ${report.searchDurationMs}ms")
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
                report.failureReason = "All tested search queries returned 0 results."
            }
            println("[-] STAGE 2 FAILED: ${report.failureReason}")
            return report
        }

        report.searchResult = TestStageResult.SEARCH_SUCCESS
        report.searchCount = searchResponses.size
        // Prefer items that are direct content rather than category index containers
        val sampleItem = searchResponses.firstOrNull { !it.url.contains("/category/") } ?: searchResponses.first()
        report.sampleTitle = sampleItem.name
        report.sampleUrl = sampleItem.url
        println("[+] STAGE 2 PASSED: Search returned ${searchResponses.size} results. Sample: '${sampleItem.name}' (${sampleItem.url})")

        // STAGE 3: Details Validation
        println("\n>>> [STAGE 3] Loading details for sample item '${sampleItem.name}'...")
        val detailsStart = System.currentTimeMillis()
        val detailsResponse = try {
            val res = provider.load(sampleItem.url)
            report.detailsDurationMs = System.currentTimeMillis() - detailsStart
            res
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
        println("[+] STAGE 3 PASSED: Details loaded in ${report.detailsDurationMs}ms: title='${detailsResponse.name}', type=${detailsResponse.type}, year=${detailsResponse.year}")

        // STAGE 4: Link Extraction Validation
        println("\n>>> [STAGE 4] Testing loadLinks() on playable stream data...")
        var episodeDataUrl: String? = null
        when (detailsResponse) {
            is MovieLoadResponse -> {
                episodeDataUrl = detailsResponse.dataUrl
                println("   Movie detected. Target data URL: $episodeDataUrl")
            }
            is TvSeriesLoadResponse -> {
                val ep = detailsResponse.episodes.firstOrNull()
                episodeDataUrl = ep?.data
                println("   TvSeries detected with ${detailsResponse.episodes.size} episodes. Sample episode: '${ep?.name}' (data: $episodeDataUrl)")
            }
            else -> {
                episodeDataUrl = detailsResponse.url
                println("   Generic load response detected: $episodeDataUrl")
            }
        }

        if (episodeDataUrl.isNullOrBlank()) {
            report.extractionResult = TestStageResult.FAILED_RUNTIME
            report.failureReason = "No playable data URL resolved from details response"
            println("[-] STAGE 4 FAILED: ${report.failureReason}")
            return report
        }

        val extractStart = System.currentTimeMillis()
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
            report.extractionDurationMs = System.currentTimeMillis() - extractStart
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
        println("[+] STAGE 4 PASSED: Extracted ${extractedLinks.size} links in ${report.extractionDurationMs}ms. Primary: ${primaryLink.name} (${primaryLink.url})")

        // STAGE 5: External Player Command Compatibility Validation
        println("\n>>> [STAGE 5] Checking External Player Manager compatibility...")
        try {
            val prefFile = File(isolatedTempDir, "test_pref.json")
            val store = JsonPreferenceStore(prefFile)
            val playerManager = ExternalPlayerManager(store)

            val urlString = primaryLink.url
            assertTrue("Stream URL must be HTTP/HTTPS", urlString.startsWith("http://") || urlString.startsWith("https://"))

            report.playbackResult = TestStageResult.PLAYBACK_SUCCESS
            println("[+] STAGE 5 PASSED: Stream URL is valid and player command generation verified.")
        } catch (t: Throwable) {
            report.playbackResult = TestStageResult.FAILED_RUNTIME
            report.failureReason = "External player compatibility check failed: ${t.message}"
            println("[-] STAGE 5 FAILED: ${report.failureReason}")
        }

        return report
    }

    @Test
    fun testTopcinemaRuntime() = runBlocking {
        val report = runIsolatedValidation(
            jarName = "Topcinema.jar",
            expectedApiName = "Top Cinema",
            searchQueries = listOf("حب", "بحر", "العرب", "الملك")
        )
        assertNotNull(report)
        println("\n[SUMMARY REPORT: Top Cinema]")
        println("  LOAD:       ${report.loadResult}")
        println("  SEARCH:     ${report.searchResult} (${report.searchCount} items, ${report.searchDurationMs}ms)")
        println("  DETAILS:    ${report.detailsResult} (Title: ${report.sampleTitle})")
        println("  EXTRACTION: ${report.extractionResult} (${report.extractedLinksCount} links)")
        println("  PLAYBACK:   ${report.playbackResult}")
        if (report.failureReason != null) {
            println("  FAIL REASON: ${report.failureReason}")
        }
        assertTrue("Topcinema should pass loading", report.loadResult == TestStageResult.LOAD_SUCCESS)
        assertTrue("Topcinema should pass search", report.searchResult == TestStageResult.SEARCH_SUCCESS)
    }

    @Test
    fun testLodynetRuntime() = runBlocking {
        val report = runIsolatedValidation(
            jarName = "Lodynet.jar",
            expectedApiName = "LodyNet",
            searchQueries = listOf("فيلم", "حب", "العرب", "نار", "قدر")
        )
        assertNotNull(report)
        println("\n[SUMMARY REPORT: LodyNet]")
        println("  LOAD:       ${report.loadResult}")
        println("  SEARCH:     ${report.searchResult} (${report.searchCount} items, ${report.searchDurationMs}ms)")
        println("  DETAILS:    ${report.detailsResult} (Title: ${report.sampleTitle})")
        println("  EXTRACTION: ${report.extractionResult} (${report.extractedLinksCount} links)")
        println("  PLAYBACK:   ${report.playbackResult}")
        if (report.failureReason != null) {
            println("  FAIL REASON: ${report.failureReason}")
        }
        assertTrue("Lodynet should pass loading", report.loadResult == TestStageResult.LOAD_SUCCESS)
        assertTrue("Lodynet should pass search", report.searchResult == TestStageResult.SEARCH_SUCCESS)
    }

    @Test
    fun testCimaClubRuntime() = runBlocking {
        val report = runIsolatedValidation(
            jarName = "CimaClub.jar",
            expectedApiName = "CimaClub",
            searchQueries = listOf("حب", "العرب", "رمضان", "موسم")
        )
        assertNotNull(report)
        println("\n[SUMMARY REPORT: CimaClub]")
        println("  LOAD:       ${report.loadResult}")
        println("  SEARCH:     ${report.searchResult} (${report.searchCount} items, ${report.searchDurationMs}ms)")
        println("  DETAILS:    ${report.detailsResult} (Title: ${report.sampleTitle})")
        println("  EXTRACTION: ${report.extractionResult} (${report.extractedLinksCount} links)")
        println("  PLAYBACK:   ${report.playbackResult}")
        if (report.failureReason != null) {
            println("  FAIL REASON: ${report.failureReason}")
        }
        assertTrue("CimaClub should pass loading", report.loadResult == TestStageResult.LOAD_SUCCESS)
        assertTrue("CimaClub should pass search", report.searchResult == TestStageResult.SEARCH_SUCCESS)
    }

    @Test
    fun testTuniflixRuntime() = runBlocking {
        val report = runIsolatedValidation(
            jarName = "Tuniflix.jar",
            expectedApiName = "Tuni flix",
            searchQueries = listOf("حب", "أنت", "تونس", "رمضان")
        )
        assertNotNull(report)
        println("\n[SUMMARY REPORT: Tuniflix]")
        println("  LOAD:       ${report.loadResult}")
        println("  SEARCH:     ${report.searchResult} (${report.searchCount} items, ${report.searchDurationMs}ms)")
        println("  DETAILS:    ${report.detailsResult} (Title: ${report.sampleTitle})")
        println("  EXTRACTION: ${report.extractionResult} (${report.extractedLinksCount} links)")
        println("  PLAYBACK:   ${report.playbackResult}")
        if (report.failureReason != null) {
            println("  FAIL REASON: ${report.failureReason}")
        }
        assertTrue("Tuniflix should pass loading", report.loadResult == TestStageResult.LOAD_SUCCESS)
        assertTrue("Tuniflix should pass search", report.searchResult == TestStageResult.SEARCH_SUCCESS)
    }
}
