package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DesktopHttpCookiesTest {
    companion object {
        private val jar = CookieManager.getInstance()
        private val resolver = WindowsWebViewSessionResolver
        private const val HOST = "127.0.0.1"
        private val password = "fixture-pass".toCharArray()

        @JvmStatic
        fun main(args: Array<String>) {
            Fixture().use { fixture ->
                when (args.single()) {
                    "renew" -> {
                        resolver.invalidateSession(HOST)
                        fixture.seedConsent()
                        fixture.get("/rotate")
                        fixture.expectRenewed()
                    }
                    "restore" -> fixture.expectRenewed()
                    else -> error("Unknown fixture mode")
                }
                val restored = requireNotNull(DesktopSessionVault.loadSession(HOST))
                val cookie = restored.cookieEntries.single()
                check(cookie.name == "sid" && cookie.sameSite.equals("Strict", true))
                check(cookie.secure && cookie.httpOnly && cookie.hostOnly == true && cookie.path == "/")
                check(cookie.expiresAt > restored.timestamp + 600_000)
                val vault = DesktopSessionVault.getSessionFile(HOST)
                check(!vault.readBytes().toString(Charsets.ISO_8859_1).contains("fixture-cookie-"))
                println("PASS HTTPS ${args.single()}, encrypted consented rotation, deletion and scope")
            }
        }
    }

    @Test fun ordinaryResponsesRotateDeleteAndRetainAttributes() = run {
        seedConsent()
        get("/rotate")
        expectRenewed()
        assertTrue(resolver.getCachedSession(HOST)?.cookieEntries?.single()?.sameSite.equals("Strict", true))
        assertTrue(jar.getCookie(origin + "/scope/check")?.contains("pathonly=") == true)
        assertTrue(jar.getCookie(origin + "/scope%2Fcheck")?.contains("pathonly=") == false)
        assertTrue(jar.getCookie(origin.replace("https:", "http:")) == null)
    }

    @Test fun sameOriginRedirectUsesEachResponsesCookiesAndRequestPath() = run {
        get("/scope/redirect")
        assertTrue(jar.getCookie(origin + "/scope/check")?.contains("redirected=") == true)
    }

    @Test fun crossOriginRedirectStripsExplicitAndManagedCredentialsAndIgnoresOffOriginWrites() = run {
        get("/rotate")
        get("/cross", explicit = "caller=fixture-cookie-explicit")
        assertTrue(jar.getCookie(otherOrigin)?.contains("foreign=") != true)
        get("/cross")
    }

    @Test fun explicitCookieRequestCannotRenewAnotherIdentity() = run {
        get("/rotate", explicit = "sid=fixture-cookie-explicit")
        assertTrue(jar.getCookie(origin) == null)
    }

    @Test fun malformedScopeAndPrefixAreRejected() = run {
        get("/invalid")
        assertTrue(jar.getCookie(origin) == null)
        assertTrue(jar.getCookie("https://unrelated.invalid") == null)
    }

    @Test fun olderResponseCannotUndoNewerRotationOrDeletion() = run {
        val worker = Executors.newSingleThreadExecutor()
        try {
            val old = worker.submit { get("/slow") }
            check(slowStarted.await(10, TimeUnit.SECONDS))
            get("/rotate")
            releaseSlow.countDown()
            old.get(10, TimeUnit.SECONDS)
            expectRenewed()
        } finally {
            releaseSlow.countDown()
            worker.shutdownNow()
        }
    }

    @Test fun receiptAcceptsWatchRenewalAndIgnoresUnrelatedChanges() = run {
        seedConsent()
        val receipt = watchReceipt()
        jar.setCookie("https://unrelated.invalid/", "sid=other; Secure; Path=/")
        jar.setCookie(origin, "sid=path-only; Secure; Path=/private")
        jar.setCookie(origin, "other=untracked; Secure; Path=/private")
        dispatch(discovery(receipt))
        assertEquals(1, checkRequests.get())
        assertEquals("sid=other", jar.getCookie("https://unrelated.invalid/"))
    }

    @Test fun receiptRechecksAfterConstructionBeforeSendingCookies() = run {
        seedConsent()
        val receipt = watchReceipt()
        val ready = discovery(receipt)
        jar.setCookie(origin, "sid=changed; Secure; Path=/")
        assertFailsWith<SupersededDesktopSessionException> { dispatch(ready) }
        assertFailsWith<SupersededDesktopSessionException> { discovery(receipt) }
        assertEquals(0, checkRequests.get())
        assertTrue(jar.getCookie(origin)?.contains("sid=changed") == true)
    }

    @Test fun unapprovedCookiesStayOutOfVault() = run {
        get("/rotate")
        expectRenewed()
        assertTrue(DesktopSessionVault.loadSession(HOST) == null)
    }

    private fun run(test: Fixture.() -> Unit) {
        resolver.invalidateSession(HOST)
        jar.removeAllCookies(null)
        try { Fixture().use(test) }
        finally {
            resolver.invalidateSession(HOST)
            jar.removeAllCookies(null)
        }
    }

    private class Fixture : AutoCloseable {
        private val dir = Files.createTempDirectory("desktop-cookie-tls-").toFile()
        private val threads = Executors.newCachedThreadPool()
        val checkRequests = AtomicInteger()
        val slowStarted = CountDownLatch(1)
        val releaseSlow = CountDownLatch(1)
        private val keyStore = generateKeyStore()
        private val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keyStore) }
        private val trustManager = trust.trustManagers.single() as X509TrustManager
        private val tls = SSLContext.getInstance("TLS").apply {
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            keys.init(keyStore, password)
            init(keys.keyManagers, arrayOf(trustManager), null)
        }
        private val first = server()
        private val second = server()
        val origin = "https://$HOST:${first.address.port}"
        val otherOrigin = "https://$HOST:${second.address.port}"
        private val client = OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, trustManager)
            .installDesktopSessionCookies().build()

        init {
            first.start()
            second.start()
        }

        fun seedConsent() {
            val timestamp = System.currentTimeMillis()
            val cookies = listOf("sid", "gone").map {
                CookieManager.CookieEntry(it, "fixture-cookie-old", HOST, "/", timestamp + 500_000,
                    true, true, true, "Lax")
            }
            val session = WindowsWebViewSessionResolver.CfSession(emptyMap(), "Fixture", timestamp, cookies)
            resolver.beginVerification(HOST).publish(session)
            DesktopSessionVault.saveSession(HOST, session, false)
        }

        fun expectRenewed() = get("/check")

        fun get(path: String, explicit: String? = null) {
            val request = Request.Builder().url(origin + path).apply {
                explicit?.let { header("Cookie", it) }
            }.build()
            client.newCall(request).execute().use { assertEquals(200, it.code) }
        }

        fun watchReceipt(): DesktopSessionRevisionReceipt {
            val watch = "$origin/rotate".toHttpUrl()
            val receipt = DesktopSessionRevisionReceipt(watch, setOf("sid"))
            dispatch(receipt.captureOnWatch(Request.Builder().url(watch)).build())
            return receipt
        }

        fun discovery(receipt: DesktopSessionRevisionReceipt): Request {
            val target = "$origin/check".toHttpUrl()
            return receipt.requireOnRequest(Request.Builder().url(target), target).build()
        }

        fun dispatch(request: Request) {
            client.newCall(request).execute().use { assertEquals(200, it.code) }
        }

        private fun generateKeyStore(): KeyStore {
            val binary = if (System.getProperty("os.name").startsWith("Windows")) "keytool.exe" else "keytool"
            val file = File(dir, "tls.p12")
            val keytool = File(System.getProperty("java.home"), "bin/$binary")
            val child = ProcessBuilder(keytool.absolutePath, "-genkeypair", "-alias", "fixture", "-keyalg", "RSA",
                "-dname", "CN=loopback fixture", "-ext", "SAN=ip:$HOST", "-validity", "2",
                "-storetype", "PKCS12", "-keystore", file.absolutePath, "-storepass", String(password))
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            try { check(child.waitFor(20, TimeUnit.SECONDS) && child.exitValue() == 0) }
            finally { if (child.isAlive) child.destroyForcibly() }
            return KeyStore.getInstance(file, password)
        }

        private fun server(): HttpsServer = HttpsServer.create(InetSocketAddress(HOST, 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(tls)
            executor = threads
            createContext("/") { exchange ->
                exchange.use {
                    val cookie = exchange.requestHeaders.getFirst("Cookie").orEmpty()
                    val headers = exchange.responseHeaders
                    val sameOrigin = exchange.localAddress.port == first.address.port
                    val code = when (exchange.requestURI.path) {
                        "/rotate" -> {
                            headers.add("Set-Cookie", "sid=fixture-cookie-current; Path=/; Secure; HttpOnly; SameSite=Strict; Max-Age=900")
                            headers.add("Set-Cookie", "gone=; Path=/; Secure; HttpOnly; Max-Age=0")
                            headers.add("Set-Cookie", "pathonly=fixture-cookie-path; Path=/scope; Secure")
                            200
                        }
                        "/check" -> {
                            checkRequests.incrementAndGet()
                            if (cookie == "sid=fixture-cookie-current") 200 else 400
                        }
                        "/scope/redirect" -> {
                            headers.add("Set-Cookie", "redirected=fixture-cookie-redirect; Secure")
                            headers["Location"] = listOf("/scope/check")
                            302
                        }
                        "/scope/check" -> if (cookie == "redirected=fixture-cookie-redirect") 200 else 400
                        "/cross" -> {
                            headers["Location"] = listOf(otherOrigin + "/foreign")
                            302
                        }
                        "/foreign" -> {
                            headers.add("Set-Cookie", "foreign=fixture-cookie-foreign; Secure; Path=/")
                            headers["Location"] = listOf(origin + "/return")
                            if (!sameOrigin && cookie.isEmpty()) 302 else 400
                        }
                        "/return" -> if (cookie.isEmpty()) 200 else 400
                        "/invalid" -> {
                            headers.add("Set-Cookie", "foreign=fixture-cookie-invalid; Domain=unrelated.invalid; Secure")
                            headers.add("Set-Cookie", "__Host-bad=fixture-cookie-invalid; Secure")
                            headers.add("Set-Cookie", "partitioned=fixture-cookie-invalid; Secure; Partitioned")
                            200
                        }
                        "/slow" -> {
                            slowStarted.countDown()
                            check(releaseSlow.await(10, TimeUnit.SECONDS))
                            headers.add("Set-Cookie", "sid=fixture-cookie-stale; Secure; Path=/")
                            headers.add("Set-Cookie", "gone=fixture-cookie-stale; Secure; Path=/")
                            200
                        }
                        else -> 404
                    }
                    exchange.sendResponseHeaders(code, -1)
                }
            }
        }

        override fun close() {
            first.stop(0)
            second.stop(0)
            threads.shutdownNow()
            client.connectionPool.evictAll()
            client.dispatcher.executorService.shutdownNow()
            check(dir.deleteRecursively())
        }
    }
}
