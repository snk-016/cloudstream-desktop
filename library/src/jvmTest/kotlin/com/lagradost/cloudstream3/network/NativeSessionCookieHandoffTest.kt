package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test

class NativeSessionCookieHandoffTest {
    private val mapper = jacksonObjectMapper()
    private val host = "media.native-cookie.example"
    private val now = System.currentTimeMillis()
    private val persistentExpiry = now + 600_000L

    private fun snapshot() = mapper.readTree("""
        {
          "host":"$host", "userAgent":"Test UA", "createdAt":$now, "expiresAt":$persistentExpiry,
          "cookies":{"legacy":"synthetic"},
          "cookieEntries":[
            {"name":"local","value":"synthetic","domain":"$host","path":"/media",
             "expiresAt":-1,"secure":true,"httpOnly":true,"hostOnly":true,"sameSite":"Strict"},
            {"name":"shared","value":"synthetic","domain":"native-cookie.example","path":"/media",
             "expiresAt":$persistentExpiry,"secure":false,"httpOnly":false,"hostOnly":false,"sameSite":"Lax"},
            {"name":"other","value":"synthetic","domain":"unrelated.example","path":"/media",
             "expiresAt":-1,"secure":false,"httpOnly":false,"hostOnly":false},
            {"name":"invalid","value":"synthetic","domain":"$host","path":"/media",
             "secure":false,"httpOnly":false,"hostOnly":false}
          ]
        }
    """.trimIndent())

    @Test
    fun bridgePublishesScopedEntriesAndRetainsMetadata() {
        val jar = CookieManager.getInstance()
        jar.removeAllCookies(null)
        try {
            val session = assertNotNull(WindowsWebViewSessionResolver.acceptNativeSession(host, snapshot()))
            assertEquals(2, session.cookieEntries.size)
            val local = session.cookieEntries.first()
            assertTrue(local.secure && local.httpOnly && local.hostOnly == true)
            assertEquals("Strict", local.sameSite)
            assertEquals(-1L, local.expiresAt)
            assertEquals(persistentExpiry, session.cookieEntries.last().expiresAt)
            assertEquals(setOf("local=synthetic", "shared=synthetic"),
                jar.getCookie("https://$host/media/stream")?.split("; ")?.toSet())
            assertEquals("shared=synthetic", jar.getCookie("http://$host/media/stream"))
            assertEquals("shared=synthetic", jar.getCookie("https://cdn.$host/media/stream"))
            assertNull(jar.getCookie("https://$host/media2/stream"))
            assertNull(jar.getCookie("https://unrelated.example/media/stream"))
        } finally {
            WindowsWebViewSessionResolver.invalidateSession(host)
        }
        assertNull(jar.getCookie("https://$host/media/stream"))
    }

    @Test
    fun vaultRestorePublishesOnlyPersistentScopedEntries() {
        val restored = assertNotNull(DesktopSessionVault.readStoredSession(snapshot(), host))
        assertEquals(listOf("shared"), restored.cookieEntries.map { it.name })
        assertEquals("Lax", restored.cookieEntries.single().sameSite)
        try {
            WindowsWebViewSessionResolver.cacheSession(host, restored)
            assertEquals("shared=synthetic", restored.cookieHeaderFor("https://$host/media/stream"))
            assertEquals("shared=synthetic", CookieManager.getInstance().getCookie("https://$host/media/stream"))
            assertNull(restored.cookieHeaderFor("https://$host/other/stream"))
        } finally {
            WindowsWebViewSessionResolver.invalidateSession(host)
        }
        assertNull(DesktopSessionVault.readStoredSession(snapshot(), "unrelated.example"))
    }
}
