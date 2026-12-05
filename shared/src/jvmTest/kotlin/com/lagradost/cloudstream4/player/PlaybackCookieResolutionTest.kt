package com.lagradost.cloudstream4.player

import android.webkit.CookieManager
import com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class PlaybackCookieResolutionTest {

    private lateinit var prefFile: File
    private lateinit var manager: ExternalPlayerManager
    private val mpvExe = File("C:\\Program Files\\mpv.net\\mpvnet.exe")
    private val mpvOrigExe = File("C:\\Program Files\\mpv\\mpv.exe")
    private val vlcExe = File("C:\\Program Files\\VideoLAN\\VLC\\vlc.exe")

    private val mpvCfg = ExternalPlayerConfig(
        playerType = ExternalPlayerType.MPV_NET,
        passHttpHeaders = true,
        downloadSubtitles = false
    )

    private val mpvOrigCfg = ExternalPlayerConfig(
        playerType = ExternalPlayerType.MPV_ORIGINAL,
        passHttpHeaders = true,
        downloadSubtitles = false
    )

    private val vlcCfg = ExternalPlayerConfig(
        playerType = ExternalPlayerType.VLC,
        passHttpHeaders = true,
        downloadSubtitles = false
    )

    @Before
    fun setUp() {
        CookieManager.getInstance().removeAllCookies(null)
        prefFile = File.createTempFile("cs_cookie_test_pref_", ".json")
        manager = ExternalPlayerManager(JsonPreferenceStore(prefFile))
    }

    @After
    fun tearDown() {
        manager.close()
        CookieManager.getInstance().removeAllCookies(null)
        WindowsWebViewSessionResolver.invalidateSession("ua-test.example")
        prefFile.delete()
    }

    @Test
    fun originIsValidatedOnlyForExplicitProgressiveForwarding() = runBlocking {
        val config = ExternalPlayerConfig(playerType = ExternalPlayerType.CUSTOM, passHttpHeaders = true)
        manager.updateConfig(config)
        val item = MediaItem(url = "https://media.example/file.mp4", headers = mapOf("Origin" to "https://watch.example"))
        val invalid = item.copy(headers = mapOf("Origin" to "https://watch.example\r\nX-Fake: value"))
        val malformed = manager.launch(invalid, ExtractorLinkType.VIDEO) as ExternalPlayerLaunchResult.Error
        assertEquals("Invalid Origin header for progressive playback.", malformed.message)
        val unsupported = manager.launch(item, ExtractorLinkType.VIDEO) as ExternalPlayerLaunchResult.Error
        assertTrue(unsupported.message.contains("supported progressive"))
        for (format in listOf(null, ExtractorLinkType.M3U8, ExtractorLinkType.DASH)) {
            val result = manager.launch(item, format) as ExternalPlayerLaunchResult.Error
            assertTrue(result.message.contains(if (format == null) "Custom player executable path" else "supported progressive"))
        }
        manager.updateConfig(config.copy(passHttpHeaders = false))
        val disabled = manager.launch(invalid, ExtractorLinkType.VIDEO) as ExternalPlayerLaunchResult.Error
        assertTrue(disabled.message.contains("Custom player executable path"))
        assertNull(manager.currentProcess)
    }

    private fun extractCookieField(tokens: List<String>, playerType: ExternalPlayerType): String? {
        val prefix = when (playerType) {
            ExternalPlayerType.VLC -> ":http-header-fields=Cookie: "
            else -> "--http-header-fields=Cookie: "
        }
        return tokens.firstOrNull { it.startsWith(prefix) }?.removePrefix(prefix)
    }

    // -------------------------------------------------------------------------
    // 1. Explicit Cookie Forwarding & CookieManager Coexistence / Conflicts
    // -------------------------------------------------------------------------

    @Test
    fun testUnsupportedAuthenticatedLaunchIsBlockedBeforeSpawningManagedPlayers() = runBlocking {
        val item = MediaItem(
            url = "https://cdn.provider.example/stream/video.mp4",
            headers = mapOf("Cookie" to "playback_token=synth_token_abc123")
        )
        assertEquals("playback_token=synth_token_abc123", manager.resolvePlaybackCookieHeader(item))
        for ((exe, config) in listOf(mpvExe to mpvCfg, mpvOrigExe to mpvOrigCfg, vlcExe to vlcCfg)) {
            manager.updateConfig(config)
            val error = manager.launch(item, ExtractorLinkType.M3U8) as ExternalPlayerLaunchResult.Error
            assertTrue(error.message.contains("supported progressive"))
            assertFalse(error.message.contains("synth_token"))
            assertEquals(ExternalPlayerLaunchState.ERROR, manager.state.value)
            assertNull(manager.currentProcess)
            assertNull(extractCookieField(manager.buildExecutionTokens(exe, config, item), config.playerType))
        }
    }

    @Test
    fun testExplicitLowercaseCookieHeaderKeySupported() {
        val item = MediaItem(
            url = "https://cdn.provider.example/stream/video.mp4",
            headers = mapOf("cookie" to "session_key=synth_lowercase_val")
        )

        assertEquals("session_key=synth_lowercase_val", manager.resolvePlaybackCookieHeader(item).ifEmpty { null })
    }

    @Test
    fun testCookieManagerOnlyBehaviorRemainsCorrect() {
        val cm = CookieManager.getInstance()
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "cf_clearance",
                value = "synth_cf_clearance_val",
                domain = "stream.example",
                path = "/",
                expiresAt = -1L,
                secure = true,
                httpOnly = true,
                hostOnly = false
            )
        )

        val item = MediaItem(
            url = "https://edge1.stream.example/hls/master.m3u8",
            headers = emptyMap()
        )

        assertEquals("cf_clearance=synth_cf_clearance_val", manager.resolvePlaybackCookieHeader(item).ifEmpty { null })
    }

    @Test
    fun testExistingCdpSnapshotSynchronizationRemainsFunctional() {
        val entries = listOf(
            CookieManager.CookieEntry(
                name = "cf_clearance",
                value = "synth_cdp_clearance",
                domain = "cdp.example",
                path = "/",
                expiresAt = -1L,
                secure = true,
                httpOnly = true,
                hostOnly = false
            )
        )
        CookieManager.getInstance().synchronizeSessionSnapshot("cdp.example", entries)

        val item = MediaItem(url = "https://media.cdp.example/video.m3u8")
        assertEquals("cf_clearance=synth_cdp_clearance", manager.resolvePlaybackCookieHeader(item).ifEmpty { null })
    }

    @Test
    fun testExplicitAndStructuredCookiesWithDifferentNamesAreComposed() {
        val cm = CookieManager.getInstance()
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "cf_clearance",
                value = "synth_cf_1",
                domain = "hybrid.example",
                path = "/",
                expiresAt = -1L,
                secure = true,
                hostOnly = false
            )
        )

        val item = MediaItem(
            url = "https://cdn.hybrid.example/video.mp4",
            headers = mapOf("Cookie" to "accountToken=synth_explicit_2")
        )

        val cookieHeader = manager.resolvePlaybackCookieHeader(item).ifEmpty { null }
        assertEquals("cf_clearance=synth_cf_1; accountToken=synth_explicit_2", cookieHeader)
        assertFalse("Must never produce comma-separated Cookie header", cookieHeader!!.contains(","))
    }

    @Test
    fun testSameNameCookieConflictConservativelyUsesExplicitCookiesOnly() {
        val cm = CookieManager.getInstance()
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "video_key",
                value = "stale_cm_key",
                domain = "conflict.example",
                path = "/",
                expiresAt = -1L,
                hostOnly = true
            )
        )
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "coupled_session",
                value = "stale_session_abc",
                domain = "conflict.example",
                path = "/",
                expiresAt = -1L,
                hostOnly = true
            )
        )

        val item = MediaItem(
            url = "https://conflict.example/video.m3u8",
            headers = mapOf("Cookie" to "video_key=fresh_explicit_key")
        )

        val cookieHeader = manager.resolvePlaybackCookieHeader(item).ifEmpty { null }
        // Conservative conflict rule: divergent same-name cookie omits coupled CookieManager session
        // and forwards only the explicit playback cookie without duplicate names.
        assertEquals("video_key=fresh_explicit_key", cookieHeader)
    }

    @Test
    fun testCaseInsensitiveSameNameCollisionHandledConservatively() {
        val cm = CookieManager.getInstance()
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "Token",
                value = "cm_upper_val",
                domain = "casecollision.example",
                path = "/",
                expiresAt = -1L,
                hostOnly = true
            )
        )

        val item = MediaItem(
            url = "https://casecollision.example/stream.mp4",
            headers = mapOf("Cookie" to "token=explicit_lower_val")
        )

        assertEquals("token=explicit_lower_val", manager.resolvePlaybackCookieHeader(item).ifEmpty { null })
    }

    @Test
    fun testIdenticalSameNameCookieDeduplicatedAndComposedWithOthers() {
        val cm = CookieManager.getInstance()
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "cf_clearance",
                value = "synth_cf_same",
                domain = "sameval.example",
                path = "/",
                expiresAt = -1L,
                hostOnly = true
            )
        )
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "shared_tok",
                value = "identical_value",
                domain = "sameval.example",
                path = "/",
                expiresAt = -1L,
                hostOnly = true
            )
        )

        val item = MediaItem(
            url = "https://sameval.example/video.mp4",
            headers = mapOf("Cookie" to "shared_tok=identical_value; extra_tok=val2")
        )

        val cookieHeader = manager.resolvePlaybackCookieHeader(item).ifEmpty { null }!!
        val pairs = cookieHeader.split("; ")
        assertEquals(3, pairs.size)
        assertTrue(pairs.contains("cf_clearance=synth_cf_same"))
        assertTrue(pairs.contains("shared_tok=identical_value"))
        assertTrue(pairs.contains("extra_tok=val2"))
        assertFalse(cookieHeader.contains(","))
    }

    // -------------------------------------------------------------------------
    // 2. Duplicate Names, Empty/Absent, and Malformed Cookie Input
    // -------------------------------------------------------------------------

    @Test
    fun testDuplicateCookieNamesDeduplicatedInExplicitAndStructuredSources() {
        val cm = CookieManager.getInstance()
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "path_tok",
                value = "root_val",
                domain = "dup.example",
                path = "/",
                expiresAt = -1L,
                hostOnly = true
            )
        )
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "path_tok",
                value = "specific_path_val",
                domain = "dup.example",
                path = "/watch",
                expiresAt = -1L,
                hostOnly = true
            )
        )

        val item = MediaItem(
            url = "https://dup.example/watch/ep1.mp4",
            headers = mapOf(
                "Cookie" to "dup_explicit=first_val; mid=ok; dup_explicit=second_val",
                "cookie" to "dup_explicit=third_val; extra=tail"
            )
        )

        assertEquals(
            "path_tok=specific_path_val; dup_explicit=first_val; mid=ok; extra=tail",
            manager.resolvePlaybackCookieHeader(item).ifEmpty { null }
        )
    }

    @Test
    fun testEmptyOrAbsentCookieHeadersEmitNoCookieFlag() {
        val inputs = listOf(
            emptyMap(),
            mapOf("Cookie" to ""),
            mapOf("Cookie" to "   "),
            mapOf("Cookie" to " ; ; ")
        )

        for (headers in inputs) {
            val item = MediaItem(url = "https://nocookie.example/video.mp4", headers = headers)
            assertEquals("", manager.resolvePlaybackCookieHeader(item))
            val mpvTokens = manager.buildExecutionTokens(mpvExe, mpvCfg, item)
            val vlcTokens = manager.buildExecutionTokens(vlcExe, vlcCfg, item)
            assertNull("No Cookie flag should be emitted for $headers", extractCookieField(mpvTokens, ExternalPlayerType.MPV_NET))
            assertNull("No Cookie flag should be emitted for VLC for $headers", extractCookieField(vlcTokens, ExternalPlayerType.VLC))
        }
    }

    @Test
    fun testMalformedCookieInputsRejectedOrSanitizedSafely() {
        val completelyInvalidCookies = listOf(
            "missing_equals",
            "=missing_name",
            "bad name=value",
            "name=val\r\nX-Injected: evil",
            "name=val\nX-Injected: evil",
            "name=val\u0000evil",
            "a=1, b=2",
            "bad@name=1",
            "bad:name=1",
            "name=val\\escaped"
        )

        for (badCookie in completelyInvalidCookies) {
            val item = MediaItem(
                url = "https://malformed.example/video.mp4",
                headers = mapOf("Cookie" to badCookie)
            )
            assertNull(
                "Malformed cookie '$badCookie' must fail closed",
                manager.resolvePlaybackCookieHeader(item).ifEmpty { null }
            )
        }

        // Mixed valid + malformed segments: only valid pairs survive, base64 '=' preserved
        val mixedItem = MediaItem(
            url = "https://malformed.example/video.mp4",
            headers = mapOf("Cookie" to "not_a_pair; =noname; valid_b64=YWJj==; empty_val=")
        )
        assertEquals(
            "valid_b64=YWJj==; empty_val=",
            manager.resolvePlaybackCookieHeader(mixedItem).ifEmpty { null }
        )
    }

    // -------------------------------------------------------------------------
    // 3. Invalid URLs, Host, Port, Scheme, and IDN Boundaries
    // -------------------------------------------------------------------------

    @Test
    fun testInvalidMediaUrlsFailClosedAndDoNotEmitCookies() {
        val cm = CookieManager.getInstance()
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "global_tok",
                value = "should_not_leak",
                domain = "example.com",
                path = "/",
                expiresAt = -1L,
                hostOnly = false
            )
        )

        val invalidUrls = listOf(
            "",
            "   ",
            "not a url",
            "example.com/video.mp4",
            "file:///tmp/video.mp4",
            "C:\\fixtures\\video.mp4",
            "ftp://example.com/video.mp4",
            "javascript:alert(1)",
            "https:///missing_host.mp4",
            "https://:8080/missing_host.mp4",
            "https://example.com:99999/bad_port.mp4",
            "https://example.com:0/bad_port.mp4",
            "https://bad..example.com/video.mp4",
            "https://-bad.example.com/video.mp4",
            "https://bad-.example.com/video.mp4",
            "https://example.com/video\r\n.mp4"
        )

        for (badUrl in invalidUrls) {
            val item = MediaItem(
                url = badUrl,
                headers = mapOf("Cookie" to "explicit_tok=should_not_send")
            )
            assertNull(
                "Invalid/non-HTTP URL '$badUrl' must not receive HTTP Cookie header",
                manager.resolvePlaybackCookieHeader(item).ifEmpty { null }
            )
        }
    }

    @Test
    fun testHostSubdomainAndSchemeBoundaries() {
        val cm = CookieManager.getInstance()
        // hostOnly=true on example.com, Secure=true
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "host_only_tok",
                value = "root_only",
                domain = "boundary.example",
                path = "/",
                expiresAt = -1L,
                secure = true,
                hostOnly = true
            )
        )
        // hostOnly=false on boundary.example, Secure=false
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "domain_tok",
                value = "shared_sub",
                domain = "boundary.example",
                path = "/",
                expiresAt = -1L,
                secure = false,
                hostOnly = false
            )
        )

        // Subdomain HTTPS: gets domain_tok, NOT host_only_tok
        val subHttps = MediaItem(url = "https://cdn.boundary.example/video.mp4")
        assertEquals(
            "domain_tok=shared_sub",
            manager.resolvePlaybackCookieHeader(subHttps).ifEmpty { null }
        )

        // Root HTTP: Secure host_only_tok must be stripped by CookieManager; non-secure domain_tok allowed
        val rootHttp = MediaItem(url = "http://boundary.example/video.mp4")
        assertEquals(
            "domain_tok=shared_sub",
            manager.resolvePlaybackCookieHeader(rootHttp).ifEmpty { null }
        )

        // Root HTTPS: gets both
        val rootHttps = MediaItem(url = "https://boundary.example/video.mp4")
        val rootCookie = manager.resolvePlaybackCookieHeader(rootHttps).ifEmpty { null }!!
        assertTrue(rootCookie.contains("host_only_tok=root_only"))
        assertTrue(rootCookie.contains("domain_tok=shared_sub"))
    }

    @Test
    fun testInternationalizedDomainNameAndIpv6AndPortsSupportedSafely() {
        val cm = CookieManager.getInstance()
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "idn_sess",
                value = "punycode_val",
                domain = "xn--mnchen-3ya.example",
                path = "/",
                expiresAt = -1L,
                hostOnly = true
            )
        )

        val idnItem = MediaItem(
            url = "https://münchen.example:8443/stream.mp4",
            headers = mapOf("Cookie" to "stream_tok=idn_explicit")
        )
        assertEquals(
            "idn_sess=punycode_val; stream_tok=idn_explicit",
            manager.resolvePlaybackCookieHeader(idnItem).ifEmpty { null }
        )

        val ipv6Item = MediaItem(
            url = "https://[::1]:8080/local.mp4",
            headers = mapOf("Cookie" to "local_tok=v6_ok")
        )
        assertEquals("local_tok=v6_ok", manager.resolvePlaybackCookieHeader(ipv6Item).ifEmpty { null })
    }

    // -------------------------------------------------------------------------
    // 4. Compatibility: Non-Cookie Headers, Cookie-Free Playback, Downloader
    // -------------------------------------------------------------------------

    @Test
    fun testNonCookieHeadersUserAgentRefererAndOriginPreserved() {
        WindowsWebViewSessionResolver.cacheSession(
            "ua-test.example",
            WindowsWebViewSessionResolver.CfSession(
                cookies = mapOf("cf_clearance" to "unused_by_playback_without_cm"),
                userAgent = "CachedWebViewUA/131.0"
            )
        )

        // Explicit UA + Referer + Origin + Cookie
        val explicitItem = MediaItem(
            url = "https://ua-test.example/video.mp4",
            headers = mapOf(
                "User-Agent" to "ExplicitUA/2.0",
                "Referer" to "https://embed.ua-test.example/",
                "Origin" to "https://embed.ua-test.example",
                "Cookie" to "play_tok=abc"
            )
        )
        val mpvTokens = manager.buildExecutionTokens(mpvExe, mpvCfg, explicitItem)
        assertTrue(mpvTokens.contains("--user-agent=ExplicitUA/2.0"))
        assertTrue(mpvTokens.contains("--referrer=https://embed.ua-test.example/"))
        assertEquals("play_tok=abc", manager.resolvePlaybackCookieHeader(explicitItem).ifEmpty { null })

        // Absent UA falls back to cachedSession.userAgent without touching CookieManager
        val fallbackUaItem = MediaItem(
            url = "https://ua-test.example/video2.mp4",
            headers = mapOf("Referer" to "https://ua-test.example/")
        )
        val fallbackTokens = manager.buildExecutionTokens(mpvExe, mpvCfg, fallbackUaItem)
        assertTrue(fallbackTokens.contains("--user-agent=CachedWebViewUA/131.0"))
        assertTrue(fallbackTokens.contains("--referrer=https://ua-test.example/"))
        assertNull(manager.resolvePlaybackCookieHeader(fallbackUaItem).ifEmpty { null })

        // passHttpHeaders=false suppresses all header flags including Cookie
        val noHeadersCfg = mpvCfg.copy(passHttpHeaders = false)
        val noHeadersTokens = manager.buildExecutionTokens(mpvExe, noHeadersCfg, explicitItem)
        assertFalse(noHeadersTokens.any { it.startsWith("--user-agent=") })
        assertFalse(noHeadersTokens.any { it.startsWith("--referrer=") })
        assertFalse(noHeadersTokens.any { it.startsWith("--http-header-fields=") })
    }

    @Test
    fun testDownloadLinkHeadersNotMutatedByPlaybackCookieResolution() = runBlocking {
        val link = newExtractorLink(
            source = "TestSource",
            name = "TestLink",
            url = "https://cdn.example/video.mp4",
            type = ExtractorLinkType.VIDEO
        ) {
            this.referer = "https://provider.example/"
            this.headers = mapOf(
                "Cookie" to "accountToken=dl_tok_123",
                "Origin" to "https://provider.example"
            )
        }
        val mediaItem = MediaItem(
            url = link.url,
            headers = link.getAllHeaders()
        )
        assertEquals("accountToken=dl_tok_123", manager.resolvePlaybackCookieHeader(mediaItem).ifEmpty { null })
        // ExtractorLink headers and global CookieManager remain completely unaffected for downloader consumption
        val allLinkHeaders = link.getAllHeaders()
        assertEquals("accountToken=dl_tok_123", allLinkHeaders["Cookie"])
        assertEquals("https://provider.example", allLinkHeaders["Origin"])
        assertEquals("https://provider.example/", allLinkHeaders["referer"])
        assertNull(CookieManager.getInstance().getCookie(link.url))
    }

    // -------------------------------------------------------------------------
    // 5. Isolation, Persistence, and Logging Redaction
    // -------------------------------------------------------------------------

    @Test
    fun testPlaybackItemsCannotReuseEachOthersExplicitCookiesOrPersistToCookieManager() {
        val targetUrl = "https://shared-cdn.example/download/file.mp4"
        val providerAItem = MediaItem(
            url = targetUrl,
            headers = mapOf("Cookie" to "accountToken=provider_a_secret")
        )
        val providerBItem = MediaItem(
            url = targetUrl,
            headers = mapOf("Cookie" to "video_key=provider_b_secret")
        )
        val cookieFreeItem = MediaItem(
            url = targetUrl,
            headers = emptyMap()
        )
        val differentPortItem = MediaItem(
            url = "https://shared-cdn.example:8443/download/file.mp4",
            headers = emptyMap()
        )


        assertEquals("accountToken=provider_a_secret", manager.resolvePlaybackCookieHeader(providerAItem).ifEmpty { null })
        assertEquals("video_key=provider_b_secret", manager.resolvePlaybackCookieHeader(providerBItem).ifEmpty { null })
        assertNull("Cookie-free item must never inherit previous item's explicit cookie", manager.resolvePlaybackCookieHeader(cookieFreeItem).ifEmpty { null })
        assertNull("Different port item must never inherit previous item's explicit cookie", manager.resolvePlaybackCookieHeader(differentPortItem).ifEmpty { null })
        assertNull(
            "Explicit playback cookies must NEVER be persisted in global CookieManager",
            CookieManager.getInstance().getCookie(targetUrl)
        )
    }

    @Test
    fun testSanitizeCommandForLoggingRedactsExplicitAndComposedCookies() {
        val cm = CookieManager.getInstance()
        cm.setCookieEntry(
            CookieManager.CookieEntry(
                name = "cf_clearance",
                value = "secret_structured_cf_value",
                domain = "redact.example",
                path = "/",
                expiresAt = -1L,
                hostOnly = true
            )
        )
        val item = MediaItem(
            url = "https://redact.example/stream.mp4",
            headers = mapOf(
                "Cookie" to "accountToken=secret_explicit_value",
                "User-Agent" to "TestPlayerUA/1.0"
            )
        )

        val cookie = manager.resolvePlaybackCookieHeader(item)
        val mpvTokens = listOf(mpvExe.path, "--http-header-fields=Cookie: $cookie", "--user-agent=TestPlayerUA/1.0")
        val mpvLog = manager.sanitizeCommandForLogging("mpvnet.exe", mpvTokens, item.headers)
        assertFalse(mpvLog.contains("secret_structured_cf_value"))
        assertFalse(mpvLog.contains("secret_explicit_value"))
        assertTrue(mpvLog.contains("--http-header-fields=Cookie: [REDACTED]"))
        assertTrue(mpvLog.contains("TestPlayerUA/1.0"))

        val vlcTokens = listOf(vlcExe.path, ":http-header-fields=Cookie: $cookie")
        val vlcLog = manager.sanitizeCommandForLogging("vlc.exe", vlcTokens, item.headers)
        assertFalse(vlcLog.contains("secret_structured_cf_value"))
        assertFalse(vlcLog.contains("secret_explicit_value"))
        assertTrue(vlcLog.contains(":http-header-fields=Cookie: [REDACTED]"))
    }

    // -------------------------------------------------------------------------
    // 6. Real Extractor Patterns: Gofile & Mail.ru (Synthetic Test Values)
    // -------------------------------------------------------------------------

    @Test
    fun testGofileAccountTokenHeaderBehavior() {
        // Matches Gofile.kt: headers = mapOf("Cookie" to "accountToken=$token"), requiresReferer = false
        val gofileItem = MediaItem(
            url = "https://store1.gofile.io/download/web/synth-id-123/sample.mp4",
            title = "[Gofile] sample.mp4 [100.00 MB]",
            headers = mapOf("Cookie" to "accountToken=synthetic_gofile_account_token_xyz")
        )

        val mpvTokens = manager.buildExecutionTokens(mpvExe, mpvCfg, gofileItem)
        assertEquals("accountToken=synthetic_gofile_account_token_xyz", manager.resolvePlaybackCookieHeader(gofileItem).ifEmpty { null })
        assertFalse(mpvTokens.any { it.startsWith("--referrer=") })

        // Coexistence with domain-scoped WebView2 cf_clearance on gofile.io
        CookieManager.getInstance().setCookieEntry(
            CookieManager.CookieEntry(
                name = "cf_clearance",
                value = "synth_gofile_cf",
                domain = "gofile.io",
                path = "/",
                expiresAt = -1L,
                secure = true,
                hostOnly = false
            )
        )
        assertEquals(
            "cf_clearance=synth_gofile_cf; accountToken=synthetic_gofile_account_token_xyz",
            manager.resolvePlaybackCookieHeader(gofileItem).ifEmpty { null }
        )
    }

    @Test
    fun testMailRuVideoKeyAndRefererHeaderBehavior() {
        // Matches MailRuExtractor.kt + ResultDetailsScreen.kt:
        // headers = mapOf("Cookie" to "video_key=$videoKey", "Referer" to url)
        val mailRuItem = MediaItem(
            url = "https://cdn99.my.mail.ru/hv/synthetic123.mp4",
            title = "MailRu",
            headers = mapOf(
                "Cookie" to "video_key=synthetic_mailru_video_key_987",
                "Referer" to "https://my.mail.ru/video/embed/123456"
            )
        )

        val mpvTokens = manager.buildExecutionTokens(mpvExe, mpvCfg, mailRuItem)
        assertEquals("video_key=synthetic_mailru_video_key_987", manager.resolvePlaybackCookieHeader(mailRuItem).ifEmpty { null })
        assertTrue(mpvTokens.contains("--referrer=https://my.mail.ru/video/embed/123456"))

        // Conflicting stale video_key in CookieManager is overridden conservatively
        CookieManager.getInstance().setCookieEntry(
            CookieManager.CookieEntry(
                name = "video_key",
                value = "stale_mailru_video_key",
                domain = "my.mail.ru",
                path = "/",
                expiresAt = -1L,
                hostOnly = false
            )
        )
        assertEquals("video_key=synthetic_mailru_video_key_987", manager.resolvePlaybackCookieHeader(mailRuItem).ifEmpty { null })
    }
}
