// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.downloader

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream4.player.ExternalPlayerConfig
import com.lagradost.cloudstream4.player.ExternalPlayerLaunchResult
import com.lagradost.cloudstream4.player.ExternalPlayerManager
import com.lagradost.cloudstream4.player.ExternalPlayerType
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import com.lagradost.nicehttp.Requests
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ProviderDownloadIntegrationTest {

    private lateinit var tempDir: File
    private lateinit var downloadsDir: File
    private lateinit var profileDir: File
    private lateinit var queueFile: File
    private lateinit var settingsFile: File
    private lateinit var fileService: DesktopDownloadFileService
    private lateinit var engine: DesktopDownloadEngine
    private lateinit var queueManager: DesktopDownloadQueueManager
    private lateinit var prefStore: JsonPreferenceStore
    private lateinit var playerManager: ExternalPlayerManager

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("cs_test_provider_dl_").toFile()
        downloadsDir = File(tempDir, "downloads").apply { mkdirs() }
        profileDir = File(tempDir, "profile").apply { mkdirs() }
        queueFile = File(profileDir, "downloads_queue.json")
        settingsFile = File(profileDir, "settings.json")

        fileService = DesktopDownloadFileService(baseDir = downloadsDir)
        engine = DesktopDownloadEngine(fileService = fileService, requestClient = Requests())
        queueManager = DesktopDownloadQueueManager(
            fileService = fileService,
            engine = engine,
            persistenceFile = queueFile
        )
        prefStore = JsonPreferenceStore(settingsFile)
        playerManager = ExternalPlayerManager(preferenceStore = prefStore)
    }

    @After
    fun tearDown() {
        queueManager.close()
        playerManager.stop()
        tempDir.deleteRecursively()
    }

    // --------------------------------------------------------------------------------------
    // 1. Link Selection & Multiple Qualities
    // --------------------------------------------------------------------------------------
    @Test
    fun testLinkSelectionMultipleQualities() {
        // Provider returns 3 qualities: 1080p, 720p, 480p
        val link1080 = ExtractorLink(
            source = "Akwam CDN",
            name = "1080p FHD",
            url = "https://example.com/video_1080.mp4",
            referer = "https://akwam.to",
            quality = Qualities.P1080.value,
            type = ExtractorLinkType.VIDEO
        )
        val link720 = ExtractorLink(
            source = "FastMirror",
            name = "720p HD",
            url = "https://example.com/video_720.mp4",
            referer = "https://akwam.to",
            quality = Qualities.P720.value,
            type = ExtractorLinkType.VIDEO
        )
        val link480 = ExtractorLink(
            source = "LowData",
            name = "480p SD",
            url = "https://example.com/video_480.mp4",
            referer = "https://akwam.to",
            quality = Qualities.P480.value,
            type = ExtractorLinkType.VIDEO
        )

        val extractedLinks = listOf(link1080, link720, link480)

        // User chooses 720p
        val selected = link720
        val chosenMeta = DownloadLinkMetadata.fromExtractorLink(selected)
        val mirrorMetas = extractedLinks.filterNot { it.url == selected.url }.map { DownloadLinkMetadata.fromExtractorLink(it) }
        val allMetas = listOf(chosenMeta) + mirrorMetas

        assertEquals(3, allMetas.size)
        // Primary link must be the user's chosen 720p link
        assertEquals("720p HD", allMetas[0].name)
        assertEquals("https://example.com/video_720.mp4", allMetas[0].url)
        assertEquals(Qualities.P720.value, allMetas[0].quality)

        // Enqueue into queue manager
        val movieMeta = DownloadItemMetadata(
            id = "akwam:inception:movie",
            title = "Inception",
            tvType = TvType.Movie,
            apiName = "Akwam",
            url = "https://akwam.to/movie/123"
        )
        val item = queueManager.enqueue(movieMeta, allMetas)
        assertNotNull(item)
        assertEquals("Inception", item.metadata.title)
        assertEquals("720p HD", item.links[0].name)
        assertEquals(DownloadQueueState.PENDING, item.state)
    }

    // --------------------------------------------------------------------------------------
    // 2. Missing Quality Metadata Handling
    // --------------------------------------------------------------------------------------
    @Test
    fun testMissingQualityMetadataHandling() {
        // Missing quality (0 or negative) and blank name
        val rawLink = ExtractorLink(
            source = "DirectCDN",
            name = "",
            url = "https://example.com/stream.mp4",
            referer = "",
            quality = 0,
            type = ExtractorLinkType.VIDEO
        )

        // Verify Qualities helper resolves gracefully without throwing
        val qualityName = Qualities.getStringByInt(rawLink.quality)
        assertNotNull(qualityName)
        assertTrue(qualityName == "Auto" || qualityName == "Unknown")

        val linkMeta = DownloadLinkMetadata.fromExtractorLink(rawLink)
        assertEquals(0, linkMeta.quality)
        assertEquals("https://example.com/stream.mp4", linkMeta.url)

        // Enqueue item with missing quality metadata
        val movieMeta = DownloadItemMetadata(
            id = "test:unknown:movie",
            title = "Unknown Quality Movie",
            tvType = TvType.Movie,
            apiName = "TestAPI",
            url = "https://example.com/unknown"
        )
        val item = queueManager.enqueue(movieMeta, listOf(linkMeta))
        assertNotNull(item)
        assertEquals(1, item.links.size)
    }

    // --------------------------------------------------------------------------------------
    // 3. Extraction Failure & Error Safety
    // --------------------------------------------------------------------------------------
    @Test
    fun testExtractionFailureHandling() {
        // Simulate empty extraction result
        val emptyLinks = emptyList<ExtractorLink>()
        val errorMessage = "Provider returned 0 playable streams"

        // Enqueueing empty links must return null without crashing
        val movieMeta = DownloadItemMetadata(
            id = "err:failed:movie",
            title = "Failed Movie",
            tvType = TvType.Movie,
            apiName = "FailedAPI"
        )
        val item = queueManager.enqueue(movieMeta, emptyList())
        assertEquals(null, item, "Enqueueing empty links must be safely rejected")
    }

    // --------------------------------------------------------------------------------------
    // 4. Duplicate Download Prevention Across Provider Actions
    // --------------------------------------------------------------------------------------
    @Test
    fun testDuplicateDownloadPrevention() {
        val meta = DownloadItemMetadata(
            id = "akwam:oppenheimer:movie",
            title = "Oppenheimer",
            tvType = TvType.Movie,
            apiName = "Akwam",
            url = "https://akwam.to/movie/oppenheimer"
        )
        val links = listOf(
            DownloadLinkMetadata(
                source = "Akwam",
                name = "1080p",
                url = "https://example.com/opp.mp4"
            )
        )

        // First click
        val first = queueManager.enqueue(meta, links)
        assertNotNull(first)

        // Immediate second click (duplicate action)
        val second = queueManager.enqueue(meta, links)
        assertNotNull(second)

        // Must return identical queue entry
        assertEquals(first.id, second.id)
        assertEquals(1, queueManager.queueState.value.items.size, "Queue must contain only 1 item for duplicate requests")
    }

    // --------------------------------------------------------------------------------------
    // 5. Episode Metadata Preservation
    // --------------------------------------------------------------------------------------
    @Test
    fun testEpisodeMetadataPreservation() {
        val epMeta = DownloadItemMetadata(
            id = "sora:bettercallsaul:s3e5",
            title = "Better Call Saul",
            episodeName = "Chicanery",
            season = 3,
            episode = 5,
            posterUrl = "https://example.com/poster.jpg",
            tvType = TvType.TvSeries,
            apiName = "SoraStream",
            url = "https://example.com/bcs/s3e5"
        )

        val links = listOf(
            DownloadLinkMetadata(
                source = "FastServer",
                name = "1080p",
                url = "https://example.com/chicanery.mp4"
            )
        )

        val item = queueManager.enqueue(epMeta, links)
        assertNotNull(item)

        // Verify metadata preservation
        assertEquals("Better Call Saul", item.metadata.title)
        assertEquals("Chicanery", item.metadata.episodeName)
        assertEquals(3, item.metadata.season)
        assertEquals(5, item.metadata.episode)
        assertEquals("sorastream:better call saul:s3e5", item.metadata.duplicateKey)

        // Verify canonical destination filename contains S03E05
        assertTrue(
            item.destinationFilePath.contains("S03E05") || item.destinationFilePath.contains("S3E5") || item.destinationFilePath.contains("Chicanery"),
            "Destination path must reflect TV season & episode: ${item.destinationFilePath}"
        )
    }

    // --------------------------------------------------------------------------------------
    // 6. Local Media Playback Path Handling (ExternalPlayerManager)
    // --------------------------------------------------------------------------------------
    @Test
    fun testLocalMediaPlaybackPathHandling() = runBlocking {
        // Create an actual local media file
        val localMedia = File(downloadsDir, "OfflineMovie.mp4").apply {
            writeText("Local offline video payload for testing external player")
        }
        assertTrue(localMedia.exists())

        // Configure system default player
        playerManager.updateConfig(ExternalPlayerConfig(playerType = ExternalPlayerType.SYSTEM_DEFAULT))

        // Launch local file
        val result = playerManager.launchLocalFile(localMedia, "Offline Movie")
        assertNotNull(result)

        // Should return success or launch state without throwing illegal URL exceptions
        assertTrue(
            result is ExternalPlayerLaunchResult.Success || result is ExternalPlayerLaunchResult.Error,
            "Local file launch must execute safely"
        )

        // Attempting to launch non-existent file must throw IllegalArgumentException
        val missingFile = File(downloadsDir, "NonExistent.mp4")
        var thrown = false
        try {
            playerManager.launchLocalFile(missingFile)
        } catch (_: IllegalArgumentException) {
            thrown = true
        }
        assertTrue(thrown, "launchLocalFile on non-existent file must fail with IllegalArgumentException")
    }

    // --------------------------------------------------------------------------------------
    // 7. Sensitive Header Scrubbing
    // --------------------------------------------------------------------------------------
    @Test
    fun testSensitiveHeaderScrubbing() {
        val linkWithSecrets = ExtractorLink(
            source = "SecureServer",
            name = "1080p",
            url = "https://example.com/video.mp4",
            referer = "https://legit-site.com",
            quality = 1080,
            type = ExtractorLinkType.VIDEO,
            headers = mapOf(
                "Cookie" to "session_id=SECRET123; user=fixture-user",
                "Authorization" to "Bearer eyJhbGciOi...",
                "X-Api-Key" to "SUPER_SECRET_KEY",
                "User-Agent" to "CloudStream-Desktop/1.0",
                "Accept" to "*/*"
            )
        )

        val sanitized = DownloadLinkMetadata.fromExtractorLink(linkWithSecrets)

        // Non-sensitive headers preserved
        assertEquals("CloudStream-Desktop/1.0", sanitized.headers["User-Agent"])
        assertEquals("*/*", sanitized.headers["Accept"])
        assertEquals("https://legit-site.com", sanitized.referer)

        // Sensitive headers completely scrubbed
        assertFalse(sanitized.headers.containsKey("Cookie"), "Cookie must be scrubbed")
        assertFalse(sanitized.headers.containsKey("Authorization"), "Authorization must be scrubbed")
        assertFalse(sanitized.headers.containsKey("X-Api-Key"), "Api-Key must be scrubbed")
    }
}
