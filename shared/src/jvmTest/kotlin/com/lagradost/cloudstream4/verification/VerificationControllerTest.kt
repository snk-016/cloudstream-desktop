package com.lagradost.cloudstream4.verification

import android.webkit.CookieManager
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver.CfSession
import com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver
import kotlinx.coroutines.*
import org.junit.Test
import kotlin.test.*

class VerificationControllerTest {
    private val origin = "https://verification.example.org"
    private val api = object : MainAPI() { override var mainUrl = origin }
    private fun cookie(domain: String = "verification.example.org", path: String = "/", value: String = "synthetic") =
        CookieManager.CookieEntry("session", value, domain, path, System.currentTimeMillis() + 60_000, true, true, true, "Lax")
    private fun session(vararg entries: CookieManager.CookieEntry) = CfSession(emptyMap(), "Controlled browser", cookieEntries = entries.toList())
    private class Store(initial: CfSession? = null) : VerificationSessionStore {
        var value = initial
        var disk: CfSession? = null
        var saves = 0
        var rollbacks = 0
        override fun current(host: String) = value
        override fun publish(host: String, session: CfSession) { value = session }
        override fun rollback(host: String, previous: CfSession?) { value = previous; rollbacks++ }
        override fun persist(host: String, session: CfSession): Boolean { saves++; disk = session; return true }
        override fun undoPersistence(host: String, saved: CfSession, previous: CfSession?) { disk = previous }
    }
    @Test fun originSignalsAreCanonicalBoundedAndBoundToProvider() {
        val p = VerificationOriginPolicy()
        assertEquals(origin, p.signalOrigin("CS_VERIFY_V1|$origin", "$origin/path"))
        for (bad in listOf("http://verification.example.org", "$origin/", "$origin/?token=secret", "$origin#x", "https://other.example.org", "https://user@verification.example.org", "https://127.0.0.1", "https://2130706433", "https://localhost", "https://10.1.2.3", "$origin:70000", "$origin\\x"))
            assertNull(p.signalOrigin("CS_VERIFY_V1|$bad", origin), bad)
        assertNull(p.signalOrigin("CS_VERIFY_V1|" + "x".repeat(600), origin))
        val fixture = "http://127.0.0.1:18966"
        assertNull(p.origin(fixture))
        val pinned = VerificationOriginPolicy(fixture)
        assertEquals(fixture, pinned.origin(fixture))
        assertNull(pinned.origin("http://127.0.0.1:18967"))
    }
    @Test fun collectionAloneNeverCommitsAndDeniedRestoresPrevious() = runBlocking {
        val previous = session(cookie(value="previous")); val store = Store(previous); var retry = 0
        val c = WindowsVerificationController(store=store, browser={ BrowserCandidate.Collected(session(cookie())) })
        val r = c.verify(ProviderVerification(api, origin), true, {true}) { retry++; false }
        assertEquals(VerificationPhase.DENIED, r.phase); assertEquals(1, retry)
        assertSame(previous, store.value); assertEquals(0, store.saves); assertEquals(1, store.rollbacks)
    }
    @Test fun normalRetryAcceptsRotatedSessionAndPersistsLatest() = runBlocking {
        val store = Store(); val candidate = session(cookie()); val rotated = session(cookie(value="rotated")); var retry = 0
        val c = WindowsVerificationController(store=store, browser={ BrowserCandidate.Collected(candidate) })
        val r = c.verify(ProviderVerification(api, origin), true, {true}) { retry++; assertSame(candidate, store.value); store.value=rotated; true }
        assertEquals(VerificationPhase.ACCEPTED, r.phase); assertEquals(1, retry)
        assertSame(rotated, store.disk); assertTrue(r.summary.persisted); assertEquals(1, r.summary.validCookies)
    }
    @Test fun foreignExpiredAndMalformedCandidatesNeverReachRetry() = runBlocking {
        for (entry in listOf(cookie("unrelated.example.net"), cookie().copy(expiresAt=1), cookie().copy(path="bad"), cookie().copy(value="bad\nvalue"), cookie("org").copy(hostOnly=false))) {
            val store = Store(); val c = WindowsVerificationController(store=store, browser={ BrowserCandidate.Collected(session(entry)) })
            val r = c.verify(ProviderVerification(api, origin), true, {true}) { fail("invalid candidate retried") }
            assertEquals(VerificationPhase.FAILED, r.phase); assertNull(store.value); assertEquals(0,store.saves)
        }
    }
    @Test fun cancelAndTimeoutNeverPublishOrRetry() = runBlocking {
        for ((candidate, phase) in listOf(BrowserCandidate.Cancelled to VerificationPhase.CANCELLED, BrowserCandidate.TimedOut to VerificationPhase.TIMED_OUT)) {
            val store=Store(); val c=WindowsVerificationController(store=store,browser={candidate})
            assertEquals(phase,c.verify(ProviderVerification(api,origin),true,{true}){fail("retried")}.phase)
            assertNull(store.value); assertEquals(0,store.saves)
        }
        val c=WindowsVerificationController(humanTimeoutMs=30,browser={ delay(1000); BrowserCandidate.Unavailable })
        assertEquals(VerificationPhase.TIMED_OUT,c.verify(ProviderVerification(api,origin),false,{true}){fail("retried")}.phase)
    }
    @Test fun queryCancellationDuringRetryRollsBackWithoutPersistence() = runBlocking {
        val previous=session(cookie(value="old")); val store=Store(previous); val entered=CompletableDeferred<Unit>()
        val c=WindowsVerificationController(store=store,browser={BrowserCandidate.Collected(session(cookie()))})
        val job=launch { c.verify(ProviderVerification(api,origin),true,{true}) { entered.complete(Unit); awaitCancellation() } }
        entered.await(); job.cancelAndJoin()
        assertSame(previous,store.value); assertEquals(0,store.saves)
    }
    @Test fun sessionOnlyCookiesStayInMemoryAndNoConsentMeansNoSave() = runBlocking {
        for (remember in listOf(false,true)) {
            val store=Store(); val c=WindowsVerificationController(store=store,browser={BrowserCandidate.Collected(session(cookie().copy(expiresAt=-1)))})
            val r=c.verify(ProviderVerification(api,origin),remember,{true}){true}
            assertEquals(VerificationPhase.ACCEPTED,r.phase); assertFalse(r.summary.persisted); assertEquals(0,store.saves)
        }
    }
    @Test fun realCookieStoreRollbackPreservesPriorAndUnrelatedEntries() {
        val store=DesktopVerificationSessionStore()
        val host="rollback-verification.example.org"
        val foreign="unrelated-verification.example.net"
        val old=session(cookie(host,value="old"))
        val other=session(cookie(foreign,value="unrelated"))
        store.publish(host,old);store.publish(foreign,other)
        try {
            store.publish(host,session(cookie(host,value="candidate")))
            store.rollback(host,old)
            assertEquals("session=old",CookieManager.getInstance().getCookie("https://$host/"))
            assertEquals("session=unrelated",CookieManager.getInstance().getCookie("https://$foreign/"))
            store.publish(host,session())
            store.rollback(host,null)
            assertNull(store.current(host))
            store.rollback(host,null)
            assertNull(CookieManager.getInstance().getCookie("https://$host/"))
            assertEquals("session=unrelated",CookieManager.getInstance().getCookie("https://$foreign/"))
        } finally { WindowsWebViewSessionResolver.invalidateSession(host);WindowsWebViewSessionResolver.invalidateSession(foreign) }
    }
    @Test fun actualCookieMatchingHonorsDomainPathSecureExpiryAndRotation() {
        val jar=CookieManager.getInstance();val host="scope-verification.example.org"
        jar.setCookieEntry(cookie(host,path="/protected",value="initial"))
        try {
            assertEquals("session=initial",jar.getCookie("https://$host/protected/search"))
            assertNull(jar.getCookie("http://$host/protected/search"))
            assertNull(jar.getCookie("https://$host/protectedness"))
            assertNull(jar.getCookie("https://other.$host/protected/search"))
            jar.setCookieEntry(cookie(host,path="/protected",value="rotated"))
            assertEquals("session=rotated",jar.getCookie("https://$host/protected/search"))
            jar.setCookieEntry(cookie(host,path="/protected").copy(expiresAt=1))
            assertNull(jar.getCookie("https://$host/protected/search"))
        } finally { jar.setCookieEntry(cookie(host,path="/protected").copy(expiresAt=1)) }
    }
}
