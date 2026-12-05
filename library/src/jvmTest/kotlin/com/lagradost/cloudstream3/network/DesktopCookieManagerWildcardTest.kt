// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import org.junit.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopCookieManagerWildcardTest {

    @Test
    fun testEnhancedCookieManagerWildcardAndSubdomains() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)

        val testUrl = "https://witanime.site/anime"
        cm.setCookie(testUrl, "laravel_session=secret_laravel_123; path=/; domain=witanime.site")
        cm.setCookie(testUrl, "cf_clearance=cf_tok_abc; path=/")

        // Test exact root domain lookup
        val rootCookie = cm.getCookie("https://witanime.site/anime/1")
        assertNotNull(rootCookie, "Root domain request must retrieve cookies")
        assertTrue(rootCookie.contains("laravel_session=secret_laravel_123"), "Must contain laravel_session")
        assertTrue(rootCookie.contains("cf_clearance=cf_tok_abc"), "Must contain cf_clearance")

        // Test CDN / Video subdomain lookup (cdn.witanime.site should inherit witanime.site cookies)
        val cdnCookie = cm.getCookie("https://cdn.witanime.site/images/poster.jpg")
        assertNotNull(cdnCookie, "Subdomain request must inherit root domain cookies")
        assertTrue(cdnCookie.contains("laravel_session=secret_laravel_123"), "Subdomain must receive laravel_session")
        assertFalse(cdnCookie.contains("cf_clearance="), "Host-only cookie must remain on its issuing host")

        // Test unrelated domain isolation (should NOT receive witanime cookies)
        val unrelatedCookie = cm.getCookie("https://streamwish.to/embed/123")
        assertNull(unrelatedCookie, "Unrelated domain must not receive either cookie")
    }
}
