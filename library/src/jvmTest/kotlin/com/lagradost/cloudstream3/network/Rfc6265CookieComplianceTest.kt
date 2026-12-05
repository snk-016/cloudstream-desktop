// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Rfc6265CookieComplianceTest {

    @Test
    fun testHostOnlyVsDomainCookieScoping() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)

        // 1. Host-only cookie for witanime.site
        cm.setCookie("https://witanime.site/", "host_cookie=secret123")
        // 2. Domain cookie with Domain=witanime.site
        cm.setCookie("https://witanime.site/", "domain_cookie=shared456; Domain=witanime.site")

        // Request to root domain should receive both
        val rootCookie = cm.getCookie("https://witanime.site/anime")
        assertNotNull(rootCookie)
        assertTrue(rootCookie.contains("host_cookie=secret123"))
        assertTrue(rootCookie.contains("domain_cookie=shared456"))

        // Request to subdomain cdn.witanime.site should receive domain cookie but NOT host-only cookie (RFC 6265)
        val subCookie = cm.getCookie("https://cdn.witanime.site/poster.jpg")
        assertNotNull(subCookie)
        assertTrue(subCookie.contains("domain_cookie=shared456"), "Subdomain must receive domain cookie")
        assertFalse(subCookie.contains("host_cookie=secret123"), "Subdomain must NOT receive host-only cookie")

        // Unrelated domain should receive neither
        val unrelated = cm.getCookie("https://streamwish.to/embed")
        assertNull(unrelated, "Unrelated domain must not receive witanime cookies")
    }

    @Test
    fun testStrictRfc6265PathMatchingAndRequestPath() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)

        // Set cookie with explicit path /anime/title
        cm.setCookie("https://site.org/anime/title/details", "token=abc; path=/anime/title")

        // Request to /anime/title should match (exact)
        val cookie1 = cm.getCookie("https://site.org/anime/title")
        assertNotNull(cookie1)
        assertTrue(cookie1.contains("token=abc"))

        // Request to /anime/title/episode-1 should match (sub-path prefix with slash boundary)
        val cookie2 = cm.getCookie("https://site.org/anime/title/episode-1")
        assertNotNull(cookie2)
        assertTrue(cookie2.contains("token=abc"))

        // Request to /anime/title2 should NOT match (violates boundary check)
        val cookie3 = cm.getCookie("https://site.org/anime/title2")
        assertNull(cookie3, "Path /anime/title must not match /anime/title2")
    }

    @Test
    fun testDefaultCookiePathDerivation() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)

        // Set cookie without explicit path attribute on different request URLs
        cm.setCookie("https://site.org/anime/title/details", "tok1=v1")
        cm.setCookie("https://site.org/anime/", "tok2=v2")
        cm.setCookie("https://site.org/", "tok3=v3")

        // 1. /anime/title/details -> default path is /anime/title
        val h1 = cm.getCookie("https://site.org/anime/title/episode-1")
        assertNotNull(h1)
        assertTrue(h1.contains("tok1=v1"))

        // 2. /anime/ -> default path is /anime
        val h2 = cm.getCookie("https://site.org/anime/show")
        assertNotNull(h2)
        assertTrue(h2.contains("tok2=v2"))

        // 3. / -> default path is /
        val h3 = cm.getCookie("https://site.org/other")
        assertNotNull(h3)
        assertTrue(h3.contains("tok3=v3"))
    }

    @Test
    fun testDuplicateCookieNamesAcrossPathsAndPrioritization() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)

        // Set session cookie at root path and another session cookie at /anime path with the same name
        cm.setCookie("https://site.org/", "session=root; path=/")
        cm.setCookie("https://site.org/anime", "session=anime; path=/anime")

        // Request to /anime/1 should match both paths and preserve duplicate names (longer path first)
        val header = cm.getCookie("https://site.org/anime/1")
        assertNotNull(header)
        assertTrue(header.contains("session=anime"), "Must contain longer path cookie")
        assertTrue(header.contains("session=root"), "Must contain root path cookie")

        // Verify longer path appears before root path in header string
        val animeIdx = header.indexOf("session=anime")
        val rootIdx = header.indexOf("session=root")
        assertTrue(animeIdx < rootIdx, "Longer path cookie must be prioritized over root cookie")
    }

    @Test
    fun testValidEmptyCookieValuesRetained() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)

        // Set cookie with empty value
        cm.setCookie("https://site.org/", "empty_cookie=; path=/")
        val cookie = cm.getCookie("https://site.org/")
        assertNotNull(cookie, "Empty-valued cookie must remain stored")
        assertTrue(cookie.contains("empty_cookie="))
    }

    @Test
    fun testExpiresDateParsingAndIndependentExpiration() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)

        val pastDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.now().minusSeconds(3600).atZone(ZoneId.of("GMT")))
        val futureDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.now().plusSeconds(3600).atZone(ZoneId.of("GMT")))

        cm.setCookie("https://site.org/", "past=val; Expires=$pastDate")
        cm.setCookie("https://site.org/", "future=val; Expires=$futureDate")

        val cookieHeader = cm.getCookie("https://site.org/")
        assertNotNull(cookieHeader)
        assertFalse(cookieHeader.contains("past=val"), "Past expired cookie must be absent")
        assertTrue(cookieHeader.contains("future=val"), "Future valid cookie must be present")
    }

    @Test
    fun testMaxAgePrecedenceOverExpires() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)

        val pastDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.now().minusSeconds(3600).atZone(ZoneId.of("GMT")))

        // 1. Invalid Max-Age plus valid future Expires -> Expires should be used
        val futureDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.now().plusSeconds(3600).atZone(ZoneId.of("GMT")))
        cm.setCookie("https://site.org/", "fallback=val; Max-Age=invalid; Expires=$futureDate")
        val h1 = cm.getCookie("https://site.org/")
        assertNotNull(h1)
        assertTrue(h1.contains("fallback=val"), "Valid Expires should work when Max-Age is invalid")

        // 2. Valid Max-Age overrides past Expires (both attribute orders)
        cm.setCookie("https://site.org/", "override1=val; Expires=$pastDate; Max-Age=3600")
        cm.setCookie("https://site.org/", "override2=val; Max-Age=3600; Expires=$pastDate")
        val h2 = cm.getCookie("https://site.org/")
        assertNotNull(h2)
        assertTrue(h2.contains("override1=val"), "Valid Max-Age must take precedence over expired Expires")
        assertTrue(h2.contains("override2=val"), "Valid Max-Age must take precedence over expired Expires regardless of order")
    }

    @Test
    fun testHugeMaxAgeOverflowSaturationAndDeletion() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)

        val pastDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.now().minusSeconds(3600).atZone(ZoneId.of("GMT")))
        val futureDate = DateTimeFormatter.RFC_1123_DATE_TIME.format(Instant.now().plusSeconds(3600).atZone(ZoneId.of("GMT")))

        // Huge positive Max-Age overriding past Expires
        cm.setCookie("https://site.org/", "huge=val; Expires=$pastDate; Max-Age=999999999999999999999999999999")
        val h = cm.getCookie("https://site.org/")
        assertNotNull(h)
        assertTrue(h.contains("huge=val"), "Huge positive Max-Age must saturate and override past Expires")

        // Huge negative Max-Age overriding future Expires (unconditional absence assertion)
        cm.setCookie("https://site.org/", "huge_neg=val; Expires=$futureDate; Max-Age=-999999999999999999999999999999")
        val hNeg = cm.getCookie("https://site.org/")
        assertTrue(
            hNeg == null || !hNeg.contains("huge_neg=val"),
            "Huge negative Max-Age must override future Expires and delete the cookie"
        )

        // Max-Age=0 deleting existing cookie with same identity
        cm.setCookie("https://site.org/path", "tok=123; path=/path")
        assertEquals("tok=123; huge=val", cm.getCookie("https://site.org/path"))
        cm.setCookie("https://site.org/path", "tok=; path=/path; Max-Age=0")
        assertEquals("huge=val", cm.getCookie("https://site.org/path"), "Max-Age=0 must delete only the matching cookie")
    }

    @Test
    fun testDomainAttributeRejectionAndPublicSuffixSafeguard() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)

        // Valid domain attribute (subdomain of request host)
        cm.setCookie("https://witanime.site/", "valid=1; Domain=witanime.site")
        assertNotNull(cm.getCookie("https://witanime.site/"))

        // Invalid domain attribute (unrelated domain) must be rejected entirely
        cm.setCookie("https://witanime.site/", "invalid=1; Domain=google.com")
        assertNull(cm.getCookie("https://google.com/"), "Cookie must be absent from google.com")
        assertEquals("valid=1", cm.getCookie("https://witanime.site/"), "Rejecting an unrelated Domain must preserve the valid cookie")

        // Multi-part / TLD public suffix safeguard rejection (e.g., Domain=com or Domain=co.uk)
        cm.setCookie("https://site.com/", "tld=1; Domain=com")
        assertNull(cm.getCookie("https://site.com/"), "TLD Domain=com must be rejected")

        cm.setCookie("https://site.co.uk/", "tld2=1; Domain=co.uk")
        assertNull(cm.getCookie("https://site.co.uk/"), "TLD Domain=co.uk must be rejected")
    }

    @Test
    fun testHttpDateFormatsAndRfc850TwoDigitYearMapping() {
        // RFC 1123
        val epoch1 = CookieManager.parseHttpDate("Sun, 06 Nov 1994 08:49:37 GMT")
        assertNotNull(epoch1)

        // RFC 850 with 2-digit years (RFC 6265 mapping: 70-99 -> 1970-1999, 00-69 -> 2000-2069)
        val epoch94 = CookieManager.parseHttpDate("Sunday, 06-Nov-94 08:49:37 GMT")
        assertNotNull(epoch94)
        val zdt94 = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epoch94), ZoneId.of("GMT"))
        assertEquals(1994, zdt94.year)

        val epoch70 = CookieManager.parseHttpDate("Thursday, 01-Jan-70 00:00:00 GMT")
        assertNotNull(epoch70)
        val zdt70 = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epoch70), ZoneId.of("GMT"))
        assertEquals(1970, zdt70.year)

        val epoch69 = CookieManager.parseHttpDate("Tuesday, 01-Jan-69 00:00:00 GMT")
        assertNotNull(epoch69)
        val zdt69 = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epoch69), ZoneId.of("GMT"))
        assertEquals(2069, zdt69.year)

        val epoch00 = CookieManager.parseHttpDate("Saturday, 01-Jan-00 00:00:00 GMT")
        assertNotNull(epoch00)
        val zdt00 = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epoch00), ZoneId.of("GMT"))
        assertEquals(2000, zdt00.year)

        // ANSI C asctime
        val epochAscii = CookieManager.parseHttpDate("Sun Nov  6 08:49:37 1994")
        assertNotNull(epochAscii)
    }

    @Test
    fun testSecureAndHttpOnlyCompliance() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)

        cm.setCookie("https://secure.site/", "secure_cookie=val1; Secure; HttpOnly")

        // Request over HTTPS should receive secure cookie
        val httpsCookie = cm.getCookie("https://secure.site/page")
        assertNotNull(httpsCookie)
        assertTrue(httpsCookie.contains("secure_cookie=val1"))

        // Request over HTTP should NOT receive secure cookie
        val httpCookie = cm.getCookie("http://secure.site/page")
        assertNull(httpCookie, "Secure cookie must not be sent over plain HTTP")
    }

    @Test
    fun testSessionCookieAndExpiration() {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)

        // Session cookie (expiresAt = -1)
        cm.setCookie("https://test.site/", "session_tok=active999")
        val cookie = cm.getCookie("https://test.site/")
        assertNotNull(cookie)
        assertTrue(cookie.contains("session_tok=active999"))
    }
}
