package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import android.webkit.CookieManager.CookieEntry
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver.CfSession
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Test
import kotlin.test.*

class CookieStateConsistencyTest {
    private val jar = CookieManager.getInstance()
    private val resolver = WindowsWebViewSessionResolver
    private val vault = DesktopSessionVault
    private val host = "renewal.fixture.invalid"
    private val other = "unrelated.fixture.invalid"
    private val now = System.currentTimeMillis()
    private val v1 = CookieEntry("sid", "synthetic-one", host, "/", now + 600_000, true, true, true, "Strict")
    private val v2 = v1.copy(value = "synthetic-two", expiresAt = now + 800_000)
    private fun session(vararg cookies: CookieEntry) = CfSession(emptyMap(), "fixture", now, cookies.toList())
    private fun start(vararg cookies: CookieEntry) =
        resolver.acceptSnapshot(host, session(*cookies), jar.nextRevision())
    private fun latest() = resolver.getCachedSession(host)?.cookieEntries.orEmpty()
    private val windows = System.getProperty("os.name").startsWith("Windows")

    @After fun cleanup() {
        jar.setCookieEntry(v1.copy(name = "new", expiresAt = 1))
        resolver.invalidateSession(host)
        resolver.invalidateSession(other)
    }

    @Test fun rotationAndExpiryWinOverDelayedAndUnticketedSnapshots() {
        start(v1)
        val capture = jar.nextRevision()
        jar.setCookieEntry(v2)
        resolver.acceptSnapshot(host, session(v1), capture)
        resolver.cacheSession(host, session(v1))
        assertTrue(latest() == listOf(v2))
        assertTrue(jar.getCookie("https://$host/") == "sid="+v2.value)
    }

    @Test fun deletionAndInvalidationFenceOutstandingCaptures() {
        start(v1)
        val capture = jar.nextRevision()
        jar.setCookie("https://$host/", "sid=; Path=/; Max-Age=0")
        resolver.acceptSnapshot(host, session(v1), capture)
        assertTrue(latest().isEmpty())
        resolver.invalidateSession(host)
        resolver.cacheSession(host, session(v1))
        resolver.acceptSnapshot(host, session(v1), capture)
        assertNull(resolver.getCachedSession(host))
        assertTrue(jar.getCookie("https://$host/") == null)
        start(v2)
        assertTrue(latest() == listOf(v2))
    }

    @Test fun successfulEmptyAndFailedExtractionHaveDifferentEffects() {
        start(v1)
        val unrelated = v1.copy(domain = other)
        resolver.acceptSnapshot(other, session(unrelated), jar.nextRevision())
        val json = jacksonObjectMapper()
        assertNull(resolver.acceptNativeSession(host, json.readTree("""{"error":{}}""")))
        assertTrue(latest() == listOf(v1))
        resolver.acceptNativeSession(host, json.readTree("""{"cookieEntries":[],"userAgent":"fixture"}"""))
        assertTrue(latest() == listOf(v1))
        resolver.acceptSnapshot(host, session(), jar.nextRevision())
        assertTrue(latest().isEmpty())
        assertTrue(jar.getCookie("https://$host") == null)
        assertNotNull(jar.getCookie("https://$other"))
    }

    @Test fun observationalSnapshotsKeepAuthorizedStateAndRenewal() {
        val retained = v1.copy(name = "retained")
        start(v1, retained)
        vault.saveSession(host, session(v1, retained), false)
        val before = if (windows) vault.getSessionFile(host).readBytes() else null
        resolver.observeSnapshot(host, session(), jar.nextRevision())
        resolver.observeSnapshot(host, session(v2), jar.nextRevision())
        assertTrue(latest().toSet() == setOf(v1, retained))
        if (before != null) assertTrue(before.contentEquals(vault.getSessionFile(host).readBytes()))
        jar.setCookieEntry(v2)
        if (windows) assertTrue(vault.loadSession(host)?.cookieEntries?.toSet() == setOf(v2, retained))
    }

    @Test fun partialManualCandidateCannotReplaceApprovedVault() {
        val retained = v1.copy(name = "retained")
        start(v1, retained)
        vault.saveSession(host, session(v1, retained), false)
        val before = if (windows) vault.getSessionFile(host).readBytes() else null
        val attempt = resolver.beginVerification(host)
        if (windows) {
            assertFailsWith<IllegalStateException> { attempt.publish(session(v2)) }
            assertTrue(latest().toSet() == setOf(v1, retained))
            assertTrue(requireNotNull(before).contentEquals(vault.getSessionFile(host).readBytes()))
        } else {
            attempt.publish(session(v2))
            assertFalse(attempt.persist(requireNotNull(resolver.getCachedSession(host))))
            attempt.rollback(session(v1, retained))
        }
    }

    @Test fun rollbackRevertsCandidateWithoutResurrectingLaterDeletion() {
        val retained = v1.copy(name = "retained")
        start(v1, retained)
        vault.saveSession(host, session(v1, retained), false)
        val attempt = resolver.beginVerification(host)
        attempt.publish(session(v2, retained.copy(value = v2.value)))
        jar.setCookieEntry(retained.copy(expiresAt = 1))
        attempt.rollback(session(v1, retained))
        assertTrue(latest() == listOf(v1))
        assertTrue(jar.getCookie("https://$host")?.contains("retained=") == false)
        if (windows) assertTrue(vault.loadSession(host)?.cookieEntries == listOf(v1))
    }

    @Test fun freshSnapshotCanShortenExpiryAndRejectForeignEntries() {
        start(v2)
        val capture = jar.nextRevision()
        start(v1, v2.copy(domain = other))
        resolver.acceptSnapshot(host, session(v2), capture)
        assertTrue(latest() == listOf(v1))
        assertTrue(jar.getCookie("https://$other/") == null)
    }

    @Test fun concurrentIndependentMutationsSurviveOlderPublication() {
        val entries = (1..16).map { v1.copy(name = "cookie"+it) }
        start(*entries.toTypedArray())
        val capture = jar.nextRevision()
        val workers = Executors.newFixedThreadPool(4)
        try {
            val jobs = entries.map { entry -> workers.submit { jar.setCookieEntry(entry.copy(value = v2.value)) } }
            jobs.forEach { it.get() }
            resolver.acceptSnapshot(host, session(*entries.toTypedArray()), capture)
            assertTrue(latest().size == entries.size && latest().all { it.value == v2.value })
        } finally { workers.shutdownNow() }
    }

    @Test fun delayedSavesUseCurrentPersistentStateAndOriginalVerificationTime() {
        val removed = v1.copy(name = "gone")
        val ram = v1.copy(name = "ram", expiresAt = -1)
        val expired = v1.copy(name = "expired", expiresAt = now - 1)
        val old = session(v1, removed, ram, expired)
        start(v1, removed, ram, expired)
        vault.saveSession(host, old, false)
        jar.setCookieEntry(v2)
        jar.setCookieEntry(removed.copy(expiresAt = 1))
        vault.saveSession(host, old, false)
        if (windows) {
            val file = vault.getSessionFile(host)
            assertTrue(file.isFile)
            assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains("synthetic-"))
            val read = assertNotNull(vault.loadSession(host))
            assertTrue(read.timestamp == now && read.cookieEntries == listOf(v2))
            resolver.clearMemoryCache()
            assertTrue(latest() == listOf(v2))
        } else {
            assertNull(vault.loadSession(host))
            assertFalse(vault.getSessionFile(host).exists())
        }
    }

    @Test fun provisionalVerificationAndCancelledRetryCannotRenewOldGrant() {
        start(v1)
        vault.saveSession(host, session(v1), false)
        val attempt = resolver.beginVerification(host)
        attempt.publish(session(v2))
        jar.setCookieEntry(v2.copy(value = "synthetic-provisional"))
        if (windows) assertTrue(vault.loadSession(host)?.cookieEntries == listOf(v1))
        attempt.rollback(session(v1))
        jar.setCookieEntry(v2)
        if (windows) assertTrue(vault.loadSession(host)?.cookieEntries == listOf(v2))
        assertTrue(latest() == listOf(v2))
    }

    @Test fun insecureOriginCannotReplaceOrDeleteAnApprovedSecureCookie() {
        start(v1)
        jar.setCookie("http://$host/", "sid=synthetic-insecure; Path=/; Max-Age=60; Secure")
        jar.setCookie("http://$host/", "sid=; Path=/; Max-Age=0")
        assertTrue(latest() == listOf(v1))
    }

    @Test fun freshAcquisitionAndNewCookieKeysDoNotAcquirePersistence() {
        start(v1)
        jar.setCookieEntry(v2)
        assertNull(vault.loadSession(host))
        vault.saveSession(host, session(v2), false)
        val extra = v1.copy(name = "new")
        jar.setCookieEntry(extra)
        jar.setCookieEntry(v2.copy(expiresAt = now + 700_000))
        if (windows) assertTrue(vault.loadSession(host)?.cookieEntries?.map { it.name } == listOf("sid"))
        resolver.invalidateSession(host)
        jar.setCookieEntry(v1)
        assertNull(vault.loadSession(host))
    }
}
