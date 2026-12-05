// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream3.network

import org.junit.Test
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Phase11SessionVaultAndResolverTest {

    @Test
    fun testCfSessionPropertiesAndExpiration() {
        val cookies = mapOf("cf_clearance" to "abc123token", "__cf_bm" to "bm456token")
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
        val session = WindowsWebViewSessionResolver.CfSession(
            cookies = cookies,
            userAgent = ua,
            timestamp = System.currentTimeMillis()
        )

        assertFalse(session.isExpired(60_000L), "Session should not be expired immediately")
        val cookieHeader = session.toCookieHeader()
        assertTrue(cookieHeader.contains("cf_clearance=abc123token"), "Header must include cf_clearance")
        assertTrue(cookieHeader.contains("__cf_bm=bm456token"), "Header must include __cf_bm")

        val expiredSession = WindowsWebViewSessionResolver.CfSession(
            cookies = cookies,
            userAgent = ua,
            timestamp = System.currentTimeMillis() - 100_000L
        )
        assertTrue(expiredSession.isExpired(50_000L), "Session should report expired when past TTL")
    }

    @Test
    fun testDomainScopingAndBaseDomainLookup() {
        val host = "video.cdn.witanime.site"
        val baseHost = "witanime.site"

        val cookies = mapOf("cf_clearance" to "witanime_clearance_xyz")
        val session = WindowsWebViewSessionResolver.CfSession(cookies, "Custom-UA", System.currentTimeMillis())

        WindowsWebViewSessionResolver.cacheSession(baseHost, session)

        // Lookup via exact base host
        val direct = WindowsWebViewSessionResolver.getCachedSession(baseHost)
        assertNotNull(direct, "Base domain must return cached session")
        assertEquals("witanime_clearance_xyz", direct.cookies["cf_clearance"])

        // Lookup via subdomain (should resolve via base domain fallback)
        val sub = WindowsWebViewSessionResolver.getCachedSession("sub.witanime.site")
        assertNotNull(sub, "Subdomain must resolve session from base domain")
        assertEquals("witanime_clearance_xyz", sub.cookies["cf_clearance"])

        // Invalidation clears both
        WindowsWebViewSessionResolver.invalidateSession(baseHost)
        assertNull(WindowsWebViewSessionResolver.getCachedSession(baseHost), "Base domain must be cleared")
        assertNull(WindowsWebViewSessionResolver.getCachedSession("sub.witanime.site"), "Subdomain lookup must be cleared")
    }

    @Test
    fun testUnavailableSecureStorageUsesMemoryAndPreservesLegacyFiles() {
        val host = "vault-memory.test"
        val session = WindowsWebViewSessionResolver.CfSession(mapOf("session_id" to "synthetic"), "Fixture")
        val file = DesktopSessionVault.getSessionFile(host)
        val temporary = File(file.parentFile, "$host.session.tmp")
        val bridgeProperty = "cloudstream.webview2.bridge"
        val oldBridge = System.getProperty(bridgeProperty)
        System.setProperty(bridgeProperty, File(file.parentFile, "missing-webview2.exe").absolutePath)
        try {
            DesktopSessionVault.saveSession(host, session)
            assertFalse(file.exists())
            assertFalse(temporary.exists())
            assertNull(DesktopSessionVault.loadSession(host))
            assertEquals(session, WindowsWebViewSessionResolver.getCachedSession(host))

            file.parentFile.mkdirs()
            for (existing in listOf("{\"cookies\":{\"session_id\":\"synthetic-old\"}}", "invalid encrypted bytes")) {
                file.writeText(existing)
                DesktopSessionVault.saveSession(host, session)
                WindowsWebViewSessionResolver.invalidateSession(host)
                assertEquals(existing, file.readText())
                assertFalse(temporary.exists())
                assertNull(DesktopSessionVault.loadSession(host))
                assertNull(WindowsWebViewSessionResolver.getCachedSession(host))
            }
        } finally {
            file.delete()
            WindowsWebViewSessionResolver.invalidateSession(host)
            if (oldBridge == null) System.clearProperty(bridgeProperty)
            else System.setProperty(bridgeProperty, oldBridge)
        }
    }

    @Test
    fun testCloudflareKillerCookieHeaders() {
        val cfKiller = CloudflareKiller()
        val testUrl = "https://witanime.site/anime/naruto"
        val host = "witanime.site"

        val cookies = mapOf("cf_clearance" to "cf_token_888", "__cf_bm" to "bm_token_999")
        val ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Edg/131.0.0.0"
        val entries = cookies.map { (name, value) ->
            android.webkit.CookieManager.CookieEntry(name, value, host, path = "/anime", hostOnly = true)
        }
        val session = WindowsWebViewSessionResolver.CfSession(cookies, ua, cookieEntries = entries)

        WindowsWebViewSessionResolver.cacheSession(host, session)

        val headers = cfKiller.getCookieHeaders(testUrl)
        assertEquals(ua, headers["User-Agent"], "User-Agent must match native WebView2 session")
        val cookieHeader = headers["Cookie"] ?: ""
        assertTrue(cookieHeader.contains("cf_clearance=cf_token_888"), "Cookie header must contain clearance")
        assertTrue(cookieHeader.contains("__cf_bm=bm_token_999"), "Cookie header must contain cf_bm")

        assertNull(cfKiller.getCookieHeaders("https://$host/unrelated")["Cookie"])

        // Clean up
        WindowsWebViewSessionResolver.invalidateSession(host)
    }

    @Test
    fun testBridgeDiscoveryAndWindowsPathConversion() {
        val onWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
        val path = if (onWindows) "C:\\Temp\\fixture.txt" else "/mnt/c/Temp/fixture.txt"
        assertEquals("C:\\Temp\\fixture.txt", WindowsWebViewSessionResolver.toWindowsPath(path))

        val resourcesProperty = "compose.application.resources.dir"
        val bridgeProperty = "cloudstream.webview2.bridge"
        val previousResources = System.getProperty(resourcesProperty)
        val previousBridge = System.getProperty(bridgeProperty)
        val root = java.nio.file.Files.createTempDirectory("relocated-cloudstream-").toFile()
        try {
            val resources = root.resolve("app/resources")
            val bridgeDir = resources.resolve("webview2").apply { mkdirs() }
            val executable = bridgeDir.resolve("CloudStreamWebViewBridge.exe").apply { createNewFile() }
            System.setProperty(resourcesProperty, resources.absolutePath)
            System.setProperty(bridgeProperty, "")
            assertNull(WindowsWebViewSessionResolver.findBridgeExecutable())

            listOf("Microsoft.Web.WebView2.Core.dll", "Microsoft.Web.WebView2.WinForms.dll", "WebView2Loader.dll")
                .forEach { bridgeDir.resolve(it).createNewFile() }
            assertEquals(executable, WindowsWebViewSessionResolver.findBridgeExecutable())

            System.clearProperty(resourcesProperty)
            System.setProperty(bridgeProperty, executable.absolutePath)
            assertEquals(executable, WindowsWebViewSessionResolver.findBridgeExecutable())

            System.setProperty(bridgeProperty, executable.name)
            assertNull(WindowsWebViewSessionResolver.findBridgeExecutable())
        } finally {
            if (previousResources == null) System.clearProperty(resourcesProperty)
            else System.setProperty(resourcesProperty, previousResources)
            if (previousBridge == null) System.clearProperty(bridgeProperty)
            else System.setProperty(bridgeProperty, previousBridge)
            root.deleteRecursively()
        }
    }
}
