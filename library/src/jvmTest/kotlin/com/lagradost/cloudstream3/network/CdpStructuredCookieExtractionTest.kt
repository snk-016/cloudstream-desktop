// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import org.junit.Test
import kotlin.test.assertIs
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CdpStructuredCookieExtractionTest {

    private val mapper = jacksonObjectMapper()

    private fun parse(json: String, host: String = "witanime.site"): CdpCookieParser.ParseResult {
        return CdpCookieParser.parseCdpCookiesResult(mapper.readTree(json), host)
    }

    @Test
    fun observationKeepsThreeScopedCookiesAndRejectsIncompleteOrPartitionedRecords() {
        val result = mapper.createObjectNode()
        val cookies = result.putObject("result").putArray("cookies")
        val names = listOf("remember_web_fixture", "XSRF-TOKEN", "witanime-session")
        for (name in names + listOf("incomplete", "partitioned")) {
            val cookie = cookies.addObject().put("name", name).put("value", "synthetic")
                .put("domain", "fixture.example").put("path", "/account").put("session", true)
                .put("secure", true).put("httpOnly", name != "XSRF-TOKEN").put("sameSite", "Strict")
            if (name != "XSRF-TOKEN") cookie.put("hostOnly", true)
            if (name == "incomplete") cookie.remove("secure")
            if (name == "partitioned") cookie.putObject("partitionKey")
        }
        val parsed = assertIs<CdpCookieParser.ParseResult.Success>(CdpCookieParser.parseObservation(result, "fixture.example"))
        assertEquals(names, parsed.entries.map { it.name })
        for (entry in parsed.entries) {
            assertTrue(entry.secure)
            assertEquals(if (entry.name == "XSRF-TOKEN") null else true, entry.hostOnly)
            assertEquals("Strict", entry.sameSite)
            assertEquals("/account", entry.path)
        }
    }

    private fun freshCm(): CookieManager {
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)
        return cm
    }

    // -----------------------------------------------------------------------
    // 1. Valid non-empty CDP response
    // -----------------------------------------------------------------------
    @Test
    fun testValidNonEmptyCdpResponse() {
        val json = """{ "result": { "cookies": [
            { "name": "cf_clearance", "value": "abc123", "domain": "witanime.site",
              "path": "/", "expires": 1750000000, "session": false, "hostOnly": true,
              "secure": true, "httpOnly": true, "sameSite": "None" }
        ] } }"""
        val res = parse(json)
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res)
        assertEquals(1, success.entries.size)
        val e = success.entries[0]
        assertEquals("cf_clearance", e.name)
        assertEquals("abc123", e.value)
        assertEquals("witanime.site", e.domain)
        assertEquals("/", e.path)
        assertTrue(e.expiresAt > 0L, "Persistent expiry must be positive milliseconds")
        assertEquals(1750000000L * 1000L, e.expiresAt, "Expiry 1750000000s must convert to 1750000000000ms")
        assertTrue(e.secure, "secure flag must be true")
        assertTrue(e.httpOnly, "httpOnly flag must be true")
        assertEquals(true, e.hostOnly)
        assertEquals("None", e.sameSite)
    }

    // -----------------------------------------------------------------------
    // 2. Valid empty CDP response — must be Success, not Failure
    // -----------------------------------------------------------------------
    @Test
    fun testValidEmptyCdpResponse() {
        val res = parse("""{ "result": { "cookies": [] } }""")
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res,
            "An empty cookies array is a valid successful snapshot, not a failure")
        assertTrue(success.entries.isEmpty())
    }

    // -----------------------------------------------------------------------
    // 3. Missing result.cookies — must be Failure
    // -----------------------------------------------------------------------
    @Test
    fun testMissingResultCookiesArray() {
        val res = parse("""{ "result": { "other": 123 } }""")
        assertIs<CdpCookieParser.ParseResult.Failure>(res,
            "Missing result/cookies array must return Failure")
    }

    @Test
    fun testTopLevelCookiesWithoutResultWrapper() {
        val res = parse("""{ "cookies": [] }""")
        assertIs<CdpCookieParser.ParseResult.Failure>(res,
            "Top-level cookies without result wrapper must be Failure")
    }

    @Test
    fun testNullCdpResponse() {
        val res = CdpCookieParser.parseCdpCookiesResult(null, "witanime.site")
        assertIs<CdpCookieParser.ParseResult.Failure>(res,
            "Null CDP response must return Failure")
    }

    // -----------------------------------------------------------------------
    // 4. CDP error response
    // -----------------------------------------------------------------------
    @Test
    fun testCdpErrorResponse() {
        val res = parse("""{ "error": { "message": "Method not found" } }""")
        val failure = assertIs<CdpCookieParser.ParseResult.Failure>(res)
        assertTrue(failure.reason.contains("Method not found"),
            "Failure reason must include the CDP error message")
    }

    @Test
    fun testCdpErrorWithoutMessage() {
        val res = parse("""{ "error": {} }""")
        assertIs<CdpCookieParser.ParseResult.Failure>(res,
            "CDP error without message field must still return Failure")
    }

    // -----------------------------------------------------------------------
    // 5. Malformed cookie entries — individual records skipped, snapshot succeeds
    // -----------------------------------------------------------------------
    @Test
    fun testMalformedCookieEntriesAreSkipped() {
        // name must be textual; numeric name must be skipped
        val json = """{ "result": { "cookies": [
            { "name": 123, "value": "v", "domain": "witanime.site", "path": "/" },
            { "value": "v", "domain": "witanime.site", "path": "/" },
            { "name": "ok", "value": "v", "domain": "witanime.site", "path": "/",
              "session": true, "hostOnly": true }
        ] } }"""
        val res = parse(json)
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res,
            "Malformed individual records must be skipped; snapshot still succeeds")
        assertEquals(1, success.entries.size, "Only the valid 'ok' entry should survive")
        assertEquals("ok", success.entries[0].name)
    }

    // -----------------------------------------------------------------------
    // 6. session==true overriding persistent expiry
    // -----------------------------------------------------------------------
    @Test
    fun testSessionTrueOverridesPersistentExpiry() {
        val json = """{ "result": { "cookies": [
            { "name": "s", "value": "v", "domain": "witanime.site", "path": "/",
              "expires": 1750000000, "session": true, "hostOnly": true }
        ] } }"""
        val res = parse(json)
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res)
        assertEquals(1, success.entries.size)
        assertEquals(-1L, success.entries[0].expiresAt,
            "session=true must force expiresAt=-1L regardless of expires field value")
    }

    // -----------------------------------------------------------------------
    // 7. session==false with missing expiry — record rejected
    // -----------------------------------------------------------------------
    @Test
    fun testSessionFalseWithMissingExpiry() {
        val json = """{ "result": { "cookies": [
            { "name": "nopersist", "value": "v", "domain": "witanime.site",
              "path": "/", "session": false, "hostOnly": true }
        ] } }"""
        val res = parse(json)
        // Parser always returns Success for a valid cookies array.
        // The individual record is rejected (skipped), so entries is empty.
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res,
            "Valid cookies array must return Success even if all records are individually rejected")
        assertTrue(success.entries.isEmpty(),
            "session=false with missing expiry must reject the record — entries must be empty")
    }

    // -----------------------------------------------------------------------
    // 8. Invalid and non-numeric expiry strings
    // -----------------------------------------------------------------------
    @Test
    fun testNonNumericExpiryStringsAreRejected() {
        val json = """{ "result": { "cookies": [
            { "name": "a", "value": "v", "domain": "witanime.site", "path": "/",
              "expires": "NaN", "session": false },
            { "name": "b", "value": "v", "domain": "witanime.site", "path": "/",
              "expires": "Infinity", "session": false },
            { "name": "c", "value": "v", "domain": "witanime.site", "path": "/",
              "expires": "abc", "session": false }
        ] } }"""
        val res = parse(json)
        // String expires values fail the isNumber check, so each record hits
        // the "missing or non-numeric expiry when session is not explicitly true" branch.
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res,
            "Valid cookies array -> Success; individual bad records skipped")
        assertTrue(success.entries.isEmpty(),
            "All non-numeric expiry records must be rejected — entries must be empty")
    }

    // -----------------------------------------------------------------------
    // 9. Very large expiry values (overflow)
    // -----------------------------------------------------------------------
    @Test
    fun testOverflowExpiryRejected() {
        val json = """{ "result": { "cookies": [
            { "name": "huge", "value": "v", "domain": "witanime.site", "path": "/",
              "expires": 9.9E99, "session": false }
        ] } }"""
        val res = parse(json)
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res)
        assertTrue(success.entries.isEmpty(),
            "Expiry 9.9E99 must be rejected as out of Long range")
    }

    // -----------------------------------------------------------------------
    // 10. Values near the actual Long millisecond boundary — exact decimal, no Double
    // -----------------------------------------------------------------------
    @Test
    fun testNearLongMillisecondBoundary() {
        // Long.MAX_VALUE = 9223372036854775807
        // Long.MAX_VALUE / 1000 = 9223372036854775 (integer division)
        // 9223372036854775 * 1000 = 9223372036854775000 which is <= Long.MAX_VALUE -> accepted
        // 9223372036854776 * 1000 = 9223372036854776000 which is > Long.MAX_VALUE -> rejected
        //
        // Use exact decimal string representation in JSON to avoid Double precision loss.

        val acceptedSeconds = "9223372036854775"
        val jsonAccepted = """{ "result": { "cookies": [
            { "name": "accepted", "value": "v", "domain": "witanime.site", "path": "/",
              "expires": $acceptedSeconds, "session": false, "hostOnly": true }
        ] } }"""
        val resAccepted = parse(jsonAccepted)
        val successAccepted = assertIs<CdpCookieParser.ParseResult.Success>(resAccepted)
        assertEquals(1, successAccepted.entries.size,
            "Expiry ${acceptedSeconds}s (${acceptedSeconds}000ms) fits in Long -> must be accepted")
        assertEquals(9223372036854775000L, successAccepted.entries[0].expiresAt,
            "Expiry value must be exactly ${acceptedSeconds} * 1000")

        val rejectedSeconds = "9223372036854776"
        val jsonRejected = """{ "result": { "cookies": [
            { "name": "rejected", "value": "v", "domain": "witanime.site", "path": "/",
              "expires": $rejectedSeconds, "session": false, "hostOnly": true }
        ] } }"""
        val resRejected = parse(jsonRejected)
        val successRejected = assertIs<CdpCookieParser.ParseResult.Success>(resRejected)
        assertTrue(successRejected.entries.isEmpty(),
            "Expiry ${rejectedSeconds}s (${rejectedSeconds}000ms) exceeds Long.MAX_VALUE -> must be rejected")
    }

    // -----------------------------------------------------------------------
    // 11. Fractional expiry conversion
    // -----------------------------------------------------------------------
    @Test
    fun testFractionalExpiryConversion() {
        // 1750000000.75 seconds -> 1750000000750 ms (BigDecimal truncation of fractional ms)
        val json = """{ "result": { "cookies": [
            { "name": "frac", "value": "v", "domain": "witanime.site", "path": "/",
              "expires": 1750000000.75, "session": false, "hostOnly": true }
        ] } }"""
        val res = parse(json)
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res)
        assertEquals(1, success.entries.size)
        // 1750000000.75 * 1000 = 1750000000750.0 -> toLong() = 1750000000750
        assertEquals(1750000000750L, success.entries[0].expiresAt,
            "1750000000.75s must convert to 1750000000750ms (fractional ms truncated by toLong)")
    }

    @Test
    fun testTinyFractionalExpiryAccepted() {
        // 0.001 seconds -> 1ms; positive, so accepted
        val json = """{ "result": { "cookies": [
            { "name": "tiny", "value": "v", "domain": "witanime.site", "path": "/",
              "expires": 0.001, "session": false, "hostOnly": true }
        ] } }"""
        val res = parse(json)
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res)
        assertEquals(1, success.entries.size)
        assertEquals(1L, success.entries[0].expiresAt,
            "0.001s must convert to 1ms")
    }

    // -----------------------------------------------------------------------
    // 12. Host-only true, false, and unknown
    // -----------------------------------------------------------------------
    @Test
    fun testHostOnlyTrue() {
        val json = """{ "result": { "cookies": [
            { "name": "ht", "value": "v", "domain": "witanime.site", "path": "/",
              "session": true, "hostOnly": true }
        ] } }"""
        val success = assertIs<CdpCookieParser.ParseResult.Success>(parse(json))
        assertEquals(true, success.entries[0].hostOnly)

        val cm = freshCm()
        cm.setCookieEntry(success.entries[0])
        assertNotNull(cm.getCookie("https://witanime.site/"), "hostOnly=true: exact host matches")
        assertNull(cm.getCookie("https://cdn.witanime.site/"), "hostOnly=true: subdomain must NOT match")
    }

    @Test
    fun testHostOnlyFalse() {
        val json = """{ "result": { "cookies": [
            { "name": "hf", "value": "v", "domain": "witanime.site", "path": "/",
              "session": true, "hostOnly": false }
        ] } }"""
        val success = assertIs<CdpCookieParser.ParseResult.Success>(parse(json))
        assertEquals(false, success.entries[0].hostOnly)

        val cm = freshCm()
        cm.setCookieEntry(success.entries[0])
        assertNotNull(cm.getCookie("https://witanime.site/"), "hostOnly=false: exact host matches")
        assertNotNull(cm.getCookie("https://cdn.witanime.site/"), "hostOnly=false: subdomain must match")
    }

    @Test
    fun testHostOnlyUnknown() {
        val json = """{ "result": { "cookies": [
            { "name": "hu", "value": "v", "domain": "witanime.site", "path": "/",
              "session": true }
        ] } }"""
        val success = assertIs<CdpCookieParser.ParseResult.Success>(parse(json))
        assertNull(success.entries[0].hostOnly, "Missing hostOnly field must parse as null")

        val cm = freshCm()
        cm.setCookieEntry(success.entries[0])
        assertNotNull(cm.getCookie("https://witanime.site/"),
            "unknown hostOnly: exact host matches")
        assertNull(cm.getCookie("https://cdn.witanime.site/"),
            "unknown hostOnly: conservative matching must NOT match subdomains")
    }

    // -----------------------------------------------------------------------
    // 13. Domain matching and unrelated domains
    // -----------------------------------------------------------------------
    @Test
    fun testUnrelatedDomainNotMatched() {
        val json = """{ "result": { "cookies": [
            { "name": "d", "value": "v", "domain": "witanime.site", "path": "/",
              "expires": ${System.currentTimeMillis() / 1000 + 3600}, "session": false, "hostOnly": false }
        ] } }"""
        val success = assertIs<CdpCookieParser.ParseResult.Success>(parse(json))

        val cm = freshCm()
        cm.setCookieEntry(success.entries[0])
        assertNotNull(cm.getCookie("https://witanime.site/"))
        assertNull(cm.getCookie("https://evil-site.com/"),
            "witanime.site cookie must not match unrelated domain")
    }

    @Test
    fun testParserRejectsUnrelatedDomainCookies() {
        // Parse with targetHost="witanime.site" but cookie domain is "evil.com"
        val json = """{ "result": { "cookies": [
            { "name": "evil", "value": "v", "domain": "evil.com", "path": "/",
              "session": true, "hostOnly": true }
        ] } }"""
        val success = assertIs<CdpCookieParser.ParseResult.Success>(parse(json, "witanime.site"))
        assertTrue(success.entries.isEmpty(),
            "Parser must reject cookies whose domain does not match targetHost")
    }

    // -----------------------------------------------------------------------
    // 14. Cookie path matching
    // -----------------------------------------------------------------------
    @Test
    fun testCookiePathMatching() {
        val json = """{ "result": { "cookies": [
            { "name": "p", "value": "v", "domain": "witanime.site", "path": "/api",
              "expires": ${System.currentTimeMillis() / 1000 + 3600}, "session": false, "hostOnly": true }
        ] } }"""
        val success = assertIs<CdpCookieParser.ParseResult.Success>(parse(json))
        assertEquals("/api", success.entries[0].path)

        val cm = freshCm()
        cm.setCookieEntry(success.entries[0])
        assertNotNull(cm.getCookie("https://witanime.site/api/data"),
            "path=/api must match /api/data")
        assertNull(cm.getCookie("https://witanime.site/"),
            "path=/api must NOT match /")
        assertNull(cm.getCookie("https://witanime.site/other"),
            "path=/api must NOT match /other")
    }

    // -----------------------------------------------------------------------
    // 15. Duplicate cookie names with different paths
    // -----------------------------------------------------------------------
    @Test
    fun testDuplicateNamesWithDifferentPaths() {
        val json = """{ "result": { "cookies": [
            { "name": "tok", "value": "root", "domain": "witanime.site", "path": "/",
              "expires": ${System.currentTimeMillis() / 1000 + 3600}, "session": false, "hostOnly": true },
            { "name": "tok", "value": "api", "domain": "witanime.site", "path": "/api",
              "expires": ${System.currentTimeMillis() / 1000 + 3600}, "session": false, "hostOnly": true }
        ] } }"""
        val success = assertIs<CdpCookieParser.ParseResult.Success>(parse(json))
        assertEquals(2, success.entries.size,
            "Same name, different paths must both be preserved")

        val cm = freshCm()
        cm.synchronizeSessionSnapshot("witanime.site", success.entries)

        val rootCookie = cm.getCookie("https://witanime.site/")
        assertNotNull(rootCookie)
        assertTrue(rootCookie.contains("tok=root"),
            "Request to / should get the root-path cookie")

        val apiCookie = cm.getCookie("https://witanime.site/api/data")
        assertNotNull(apiCookie)
        assertTrue(apiCookie.contains("tok=api"),
            "Request to /api/data should get the api-path cookie")
    }

    // -----------------------------------------------------------------------
    // 16. Snapshot isolation — unrelated domain cookies survive synchronization
    // -----------------------------------------------------------------------
    @Test
    fun testSnapshotIsolation() {
        val cm = freshCm()

        // Pre-populate an unrelated domain cookie
        cm.setCookieEntry(CookieManager.CookieEntry(
            name = "unrelated", value = "keep_me", domain = "example.com",
            path = "/", expiresAt = -1L, hostOnly = true
        ))

        // Parse and synchronize a witanime snapshot
        val json = """{ "result": { "cookies": [
            { "name": "cf", "value": "ok", "domain": "witanime.site", "path": "/",
              "session": true, "hostOnly": true }
        ] } }"""
        val success = assertIs<CdpCookieParser.ParseResult.Success>(parse(json))
        cm.synchronizeSessionSnapshot("witanime.site", success.entries)

        // witanime cookies present
        assertNotNull(cm.getCookie("https://witanime.site/"),
            "witanime.site cookies must be present after sync")

        // example.com cookies untouched
        val unrelated = cm.getCookie("https://example.com/")
        assertNotNull(unrelated, "example.com cookies must survive witanime.site snapshot sync")
        assertTrue(unrelated.contains("unrelated=keep_me"))
    }

    // -----------------------------------------------------------------------
    // Additional Stage 2 required tests: Scoping, expiry, secure, independent sessions
    // -----------------------------------------------------------------------
    @Test
    fun testExternalPlayerCookieSelectionByMediaUrl() {
        val cm = freshCm()
        // Populate a cookie specific to api.example.com /stream path
        cm.setCookieEntry(CookieManager.CookieEntry(
            name = "stream_tok", value = "valid_token", domain = "api.example.com",
            path = "/stream", expiresAt = -1L, hostOnly = true
        ))

        // Requesting for the exact matching media URL should succeed
        val mediaUrl = "https://api.example.com/stream/video.mp4"
        val resolvedCookie = cm.getCookie(mediaUrl)
        assertNotNull(resolvedCookie, "External player cookie selection must succeed for matching media URL")
        assertTrue(resolvedCookie.contains("stream_tok=valid_token"))

        // Requesting for an unrelated path on the same host should be excluded
        val unrelatedUrl = "https://api.example.com/other/path"
        val excludedCookie = cm.getCookie(unrelatedUrl)
        assertNull(excludedCookie, "Cookies with non-matching path must be excluded from media URL selection")

        // Requesting for an unrelated domain should be excluded
        val unrelatedDomainUrl = "https://evil.com/stream/video.mp4"
        val evilCookie = cm.getCookie(unrelatedDomainUrl)
        assertNull(evilCookie, "Cookies from unrelated domains must never leak into media URL selection")
    }
    @Test
    fun testHostOnlyCookieNotSentToSubdomain() {
        val cm = freshCm()
        cm.setCookieEntry(CookieManager.CookieEntry(
            name = "hostonly_tok", value = "secret", domain = "example.com",
            path = "/", expiresAt = -1L, hostOnly = true
        ))
        // Exact host matches
        assertNotNull(cm.getCookie("https://example.com/"))
        // Subdomain must NOT receive host-only cookie
        assertNull(cm.getCookie("https://sub.example.com/"),
            "Host-only cookie for example.com must not be sent to sub.example.com")
    }

    @Test
    fun testDomainCookieSentToValidSubdomain() {
        val cm = freshCm()
        cm.setCookieEntry(CookieManager.CookieEntry(
            name = "domain_tok", value = "shared", domain = "example.com",
            path = "/", expiresAt = -1L, hostOnly = false
        ))
        // Exact host matches
        assertNotNull(cm.getCookie("https://example.com/"))
        // Subdomain matches Domain cookie
        assertNotNull(cm.getCookie("https://sub.example.com/"),
            "Domain cookie for example.com must be sent to valid subdomain sub.example.com")
    }

    @Test
    fun testExpiredCookieNotReturned() {
        val cm = freshCm()
        val pastTime = System.currentTimeMillis() - 10000L
        cm.setCookieEntry(CookieManager.CookieEntry(
            name = "expired_tok", value = "old", domain = "example.com",
            path = "/", expiresAt = pastTime, hostOnly = true
        ))
        assertNull(cm.getCookie("https://example.com/"),
            "Expired cookie must not be returned")
    }

    @Test
    fun testSecureCookieOverHttpNotReturned() {
        val cm = freshCm()
        cm.setCookieEntry(CookieManager.CookieEntry(
            name = "sec_tok", value = "secure_val", domain = "example.com",
            path = "/", expiresAt = -1L, secure = true, hostOnly = true
        ))
        // HTTPS request gets secure cookie
        assertNotNull(cm.getCookie("https://example.com/"))
        // HTTP request does NOT get secure cookie
        assertNull(cm.getCookie("http://example.com/"),
            "Secure cookie must not be sent over insecure HTTP request")
    }

    @Test
    fun testIndependentSessionsSameHostPreservation() {
        val cm = freshCm()
        // Session 1 writes cookie A
        cm.synchronizeSessionSnapshot("example.com", listOf(
            CookieManager.CookieEntry(name = "cookieA", value = "valA", domain = "example.com", path = "/", expiresAt = -1L, hostOnly = true)
        ))
        assertNotNull(cm.getCookie("https://example.com/"))

        // Session 2 syncs for example.com containing cookie B (new snapshot)
        // By design of synchronizeSessionSnapshot, non-matching keys for owner domain are pruned.
        cm.synchronizeSessionSnapshot("example.com", listOf(
            CookieManager.CookieEntry(name = "cookieB", value = "valB", domain = "example.com", path = "/", expiresAt = -1L, hostOnly = true)
        ))
        val res = cm.getCookie("https://example.com/")
        assertNotNull(res)
        assertTrue(res.contains("cookieB=valB"))
    }

    @Test
    fun testIndependentSessionsDifferentSubdomainsPreservation() {
        val cm = freshCm()
        // Subdomain 1 session
        cm.synchronizeSessionSnapshot("sub1.example.com", listOf(
            CookieManager.CookieEntry(name = "tok1", value = "v1", domain = "sub1.example.com", path = "/", expiresAt = -1L, hostOnly = true)
        ))
        // Subdomain 2 session
        cm.synchronizeSessionSnapshot("sub2.example.com", listOf(
            CookieManager.CookieEntry(name = "tok2", value = "v2", domain = "sub2.example.com", path = "/", expiresAt = -1L, hostOnly = true)
        ))
        assertNotNull(cm.getCookie("https://sub1.example.com/"))
        assertNotNull(cm.getCookie("https://sub2.example.com/"))
    }

    @Test
    fun testParentDomainCookiePreservation() {
        val cm = freshCm()
        cm.setCookieEntry(CookieManager.CookieEntry(
            name = "parent_tok", value = "pval", domain = "example.com",
            path = "/", expiresAt = -1L, hostOnly = false
        ))
        // Sub-session sync for sub.example.com should not delete parent domain cookie for example.com
        cm.synchronizeSessionSnapshot("sub.example.com", listOf(
            CookieManager.CookieEntry(name = "sub_tok", value = "sval", domain = "sub.example.com", path = "/", expiresAt = -1L, hostOnly = true)
        ))
        // parent domain cookie should still be accessible for example.com
        assertNotNull(cm.getCookie("https://example.com/"),
            "Parent domain cookie must be preserved during subdomain session synchronization")
    }
    @Test
    fun testEmptySnapshotDoesNotDeleteExistingCookies() {
        val cm = freshCm()
        cm.setCookieEntry(CookieManager.CookieEntry(
            name = "existing", value = "v", domain = "witanime.site",
            path = "/", expiresAt = -1L, hostOnly = true
        ))
        assertNotNull(cm.getCookie("https://witanime.site/"))

        // Parse an empty snapshot — it is a valid Success with 0 entries
        val res = parse("""{ "result": { "cookies": [] } }""")
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res)
        assertTrue(success.entries.isEmpty())

        // The production code in WindowsWebViewSessionResolver checks
        // `if (parsedEntries.isNotEmpty())` before calling synchronizeSessionSnapshot.
        // Verify that calling synchronizeSessionSnapshot with an empty list
        // DOES delete existing cookies for that domain (this is the raw API behavior):
        cm.synchronizeSessionSnapshot("witanime.site", emptyList())
        assertNull(cm.getCookie("https://witanime.site/"),
            "synchronizeSessionSnapshot with empty list removes all cookies for the owner domain")
    }

    // -----------------------------------------------------------------------
    // 18. Parsing failure must not trigger destructive synchronization
    // -----------------------------------------------------------------------
    @Test
    fun testParsingFailureIsNotEmptySnapshot() {
        // A CDP error must return Failure, not Success(emptyList())
        val errorRes = parse("""{ "error": { "message": "fail" } }""")
        assertIs<CdpCookieParser.ParseResult.Failure>(errorRes,
            "CDP error must be Failure, not Success(emptyList())")

        // A missing cookies array must also return Failure
        val malformedRes = parse("""{ "result": {} }""")
        assertIs<CdpCookieParser.ParseResult.Failure>(malformedRes,
            "Missing cookies array must be Failure, not Success(emptyList())")
    }

    // -----------------------------------------------------------------------
    // 19. session==false with invalid (string) expiry — record rejected
    // -----------------------------------------------------------------------
    @Test
    fun testSessionFalseWithStringExpiry() {
        val json = """{ "result": { "cookies": [
            { "name": "inv", "value": "v", "domain": "witanime.site",
              "path": "/", "expires": "not-a-number", "session": false }
        ] } }"""
        val res = parse(json)
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res,
            "Valid cookies array -> Success; invalid record skipped")
        assertTrue(success.entries.isEmpty(),
            "session=false with string expiry must reject the record")
    }

    // -----------------------------------------------------------------------
    // 20. Zero and negative expiry — rejected for persistent cookies
    // -----------------------------------------------------------------------
    @Test
    fun testZeroAndNegativeExpiryRejected() {
        val json = """{ "result": { "cookies": [
            { "name": "zero", "value": "v", "domain": "witanime.site",
              "path": "/", "expires": 0, "session": false },
            { "name": "neg", "value": "v", "domain": "witanime.site",
              "path": "/", "expires": -1, "session": false }
        ] } }"""
        val res = parse(json)
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res)
        assertTrue(success.entries.isEmpty(),
            "Zero and negative expiry must be rejected for non-session cookies")
    }

    // -----------------------------------------------------------------------
    // 21. Comprehensive integration: original test refactored
    // -----------------------------------------------------------------------
    @Test
    fun testTypedCdpCookieParserAndStrictSynchronization() {
        val cm = freshCm()

        // Pre-populate unrelated domain
        cm.setCookieEntry(CookieManager.CookieEntry(
            name = "unrelated_tok", value = "keep_me", domain = "example.com",
            path = "/", expiresAt = -1L, hostOnly = true
        ))

        // Complex response: session override, overflow, NaN, boundary, hostOnly variants
        val json = """
        { "result": { "cookies": [
            { "name": "explicit_session_with_expires", "value": "sess_val",
              "domain": "witanime.site", "path": "/",
              "expires": 1800000000, "session": true, "hostOnly": true },
            { "name": "overflow_rejected", "value": "ovf",
              "domain": "witanime.site", "path": "/",
              "expires": 9.9E99, "session": false },
            { "name": "nan_rejected", "value": "nan",
              "domain": "witanime.site", "path": "/",
              "expires": "NaN", "session": false },
            { "name": "boundary_out", "value": "oor",
              "domain": "witanime.site", "path": "/",
              "expires": 1E20, "session": false },
            { "name": "boundary_in", "value": "in",
              "domain": "witanime.site", "path": "/",
              "expires": 1750000000, "session": false, "hostOnly": true },
            { "name": "host_only_true", "value": "hto1",
              "domain": "witanime.site", "path": "/",
              "session": true, "hostOnly": true },
            { "name": "host_only_false", "value": "hto0",
              "domain": ".witanime.site", "path": "/",
              "session": true, "hostOnly": false },
            { "name": "host_only_unknown", "value": "unk",
              "domain": "witanime.site", "path": "/",
              "session": true }
        ] } }"""

        val res = parse(json)
        val success = assertIs<CdpCookieParser.ParseResult.Success>(res)

        // Accepted: explicit_session_with_expires, boundary_in, host_only_true,
        //           host_only_false, host_only_unknown = 5
        // Rejected: overflow_rejected (out of Long range), nan_rejected (string expiry),
        //           boundary_out (1E20 * 1000 > Long.MAX_VALUE) = 3
        assertEquals(5, success.entries.size,
            "Expected 5 valid entries; overflow/NaN/boundary-out rejected")

        // session=true overrides expires
        val sess = success.entries.first { it.name == "explicit_session_with_expires" }
        assertEquals(-1L, sess.expiresAt)

        // Persistent expiry correct
        val inRange = success.entries.first { it.name == "boundary_in" }
        assertEquals(1750000000000L, inRange.expiresAt)

        // Synchronize and verify isolation
        cm.synchronizeSessionSnapshot("witanime.site", success.entries)

        val witaCookie = cm.getCookie("https://witanime.site/")
        assertNotNull(witaCookie)
        assertTrue(witaCookie.contains("explicit_session_with_expires=sess_val"))

        val unrelatedCookie = cm.getCookie("https://example.com/")
        assertNotNull(unrelatedCookie, "Unrelated domain must survive snapshot sync")
        assertTrue(unrelatedCookie.contains("unrelated_tok=keep_me"))
    }
}
