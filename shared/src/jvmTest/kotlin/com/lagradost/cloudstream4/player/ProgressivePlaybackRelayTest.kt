package com.lagradost.cloudstream4.player

import android.webkit.CookieManager
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProgressivePlaybackRelayTest {
    private val upstreamClient = ProgressivePlaybackRelay.client(Dns.SYSTEM)
    private val localClient = OkHttpClient()
    private val wav = ByteArray(1024).also {
        "RIFF".toByteArray().copyInto(it)
        "WAVE".toByteArray().copyInto(it, 8)
    }

    private fun upstream(handler: (HttpExchange) -> Unit): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 4).apply {
            createContext("/") { it.use(handler) }
            start()
        }

    private val HttpServer.url: String get() = "http://127.0.0.1:${address.port}"
    private fun HttpExchange.media(status: Int = 200, bytes: ByteArray = wav) {
        responseHeaders.set("Content-Type", "audio/wav")
        responseHeaders.set("Content-Length", bytes.size.toString())
        responseHeaders.set("Accept-Ranges", "bytes")
        responseHeaders.set("Set-Cookie", "hidden=synthetic")
        responseHeaders.set("Authorization", "synthetic")
        if (requestMethod == "HEAD") sendResponseHeaders(status, -1) else {
            sendResponseHeaders(status, bytes.size.toLong())
            responseBody.write(bytes)
        }
    }

    private fun call(
        url: String,
        method: String = "GET",
        range: String? = null,
        origin: String? = null
    ) = localClient.newCall(Request.Builder().url(url).method(method, null).apply {
        range?.let { header("Range", it) }
        origin?.let { header("Origin", it) }
        header("Cookie", "client=ignored")
        header("Authorization", "client-ignored")
    }.build()).execute()

    @Test fun relayRetainsOnlyTypedUpstreamFailure() {
        for ((error, expected) in listOf(
            java.net.SocketTimeoutException() to PlaybackFailure.TIMEOUT,
            java.net.SocketException() to PlaybackFailure.NETWORK,
            javax.net.ssl.SSLPeerUnverifiedException("synthetic hostname") to PlaybackFailure.CERTIFICATE,
            javax.net.ssl.SSLHandshakeException("synthetic").apply {
                initCause(java.security.cert.CertPathBuilderException())
            } to PlaybackFailure.CERTIFICATE
        )) {
            val client = upstreamClient.newBuilder().addInterceptor { throw error }.build()
            ProgressivePlaybackRelay.open("https://example.invalid/clip", emptyMap(), { "" }, client = client).use { relay ->
                call(relay.url).use { assertEquals(502, it.code) }
                assertEquals(expected, relay.failure)
                assertFalse(relay.accessDenied)
            }
        }
    }

    @Test fun accessDenialIsScopedToTheMediaLease() {
        for (status in listOf(401, 403, 503)) {
            val source = upstream { it.sendResponseHeaders(status, -1) }
            try {
                ProgressivePlaybackRelay.open(source.url, emptyMap(), { "" }, client = upstreamClient).use { relay ->
                    assertFalse(relay.accessDenied)
                    call(relay.url).use { assertEquals(502, it.code) }
                    assertEquals(status != 503, relay.accessDenied)
                    assertEquals(if (status == 503) PlaybackFailure.SERVICE else null, relay.failure)
                }
            } finally { source.stop(0) }
        }
    }

    @Test
    fun onlyFixedResourceAndProxyHeaderAllowlist() {
        val requests = AtomicInteger()
        val source = upstream {
            requests.incrementAndGet()
            val headers = it.requestHeaders
            if (headers.getFirst("Cookie") == "upstream=test" && headers.getFirst("Authorization") == "test") {
                it.media()
            } else it.sendResponseHeaders(403, -1)
        }
        try {
            ProgressivePlaybackRelay.open(source.url + "/file", mapOf("Authorization" to "test"), { "upstream=test" },
                client = upstreamClient).use { relay ->
                call(relay.url).use {
                    assertEquals(200, it.code)
                    assertEquals(wav.toList(), it.body!!.bytes().toList())
                    assertNull(it.header("Set-Cookie"))
                    assertNull(it.header("Authorization"))
                }
                call(relay.url + "?source=http://localhost").use { assertEquals(404, it.code) }
                call(relay.url.substringBeforeLast('/') + "/invalid").use { assertEquals(404, it.code) }
                call(relay.url, origin = "https://example.org").use { assertEquals(404, it.code) }
                call(relay.url, "DELETE").use { assertEquals(405, it.code) }
                assertEquals(1, requests.get())
            }
        } finally {
            source.stop(0)
        }
    }

    @Test
    fun supportsHeadAndSingleByteRanges() {
        val source = upstream {
            when (it.requestHeaders.getFirst("Range")) {
                "bytes=64-127" -> {
                    it.responseHeaders.set("Content-Range", "bytes 64-127/1024")
                    it.media(206, wav.copyOfRange(64, 128))
                }
                "bytes=2048-" -> {
                    it.responseHeaders.set("Content-Range", "bytes */1024")
                    it.sendResponseHeaders(416, -1)
                }
                "bytes=256-" -> {
                    it.responseHeaders.set("Content-Range", "bytes 0-127/1024")
                    it.media(206, wav.copyOf(128))
                }
                else -> it.media()
            }
        }
        try {
            ProgressivePlaybackRelay.open(source.url, emptyMap(), { "" }, client = upstreamClient).use {
                call(it.url, method = "HEAD").use { res ->
                    assertEquals(200, res.code)
                    assertEquals("1024", res.header("Content-Length"))
                    assertEquals("bytes", res.header("Accept-Ranges"))
                    assertEquals(0, res.body!!.bytes().size)
                }
                call(it.url, range = "bytes=64-127").use { res ->
                    assertEquals(206, res.code)
                    assertEquals("bytes 64-127/1024", res.header("Content-Range"))
                    assertEquals(64, res.body!!.bytes().size)
                }
                call(it.url, range = "bytes=2048-").use { res ->
                    assertEquals(416, res.code)
                    assertEquals("bytes */1024", res.header("Content-Range"))
                }
                call(it.url, range = "bytes=1-2,4-5").use { res -> assertEquals(400, res.code) }
                call(it.url, range = "bytes=256-").use { res -> assertEquals(502, res.code) }
            }
        } finally {
            source.stop(0)
        }
    }

    @Test
    fun recomputesScopedCookiesAndDropsCredentialsAfterOriginChange() {
        val origin = "https://watch.example"
        val target = upstream {
            val headers = it.requestHeaders
            if (listOf("Authorization", "Cookie", "Referer", "Origin", "X-Session").any(headers::containsKey)) {
                it.sendResponseHeaders(403, -1)
            } else it.media()
        }
        val first = upstream {
            when (it.requestURI.path) {
                "/start" -> {
                    if (it.requestHeaders.getFirst("Origin") != origin) {
                        it.sendResponseHeaders(403, -1)
                        return@upstream
                    }
                    it.responseHeaders.set("Location", "/private/file")
                    it.sendResponseHeaders(302, -1)
                }
                "/private/file" -> {
                    val headers = it.requestHeaders
                    if (headers.getFirst("Cookie") == "path=test" && headers.getFirst("Authorization") == "test" &&
                        headers.getFirst("Origin") == origin) {
                        it.responseHeaders.set("Location", target.url + "/file")
                        it.sendResponseHeaders(302, -1)
                    } else it.sendResponseHeaders(403, -1)
                }
                else -> it.sendResponseHeaders(500, -1)
            }
        }
        try {
            val jar = CookieManager.getInstance()
            jar.setCookie(first.url + "/private/file", "path=test; Path=/private")
            val snapshot = jar.snapshotForPlayback("127.0.0.1")
            ProgressivePlaybackRelay.open(first.url + "/start",
                mapOf("Origin" to origin, "Authorization" to "test", "Referer" to "synthetic"), { snapshot(it).orEmpty() },
                client = upstreamClient).use { call(it.url).use { res -> assertEquals(200, res.code) } }
        } finally {
            CookieManager.getInstance().removeAllCookies(null)
            first.stop(0)
            target.stop(0)
        }
    }

    @Test
    fun rejectsInvalidOrDuplicateOriginBeforeOpeningRelay() {
        val invalid = listOf(
            "", "null", "https://example.test/", "https://example.test?query", "https://example.test#fragment",
            "https://user@example.test", "https://example.test:", "https://example.test:0",
            "https://example.test:65536", "ftp://example.test", "https://ex%61mple.test",
            "https://[fe80::1%25zone]", "https://example.test https://other.test",
            "https://example.test,https://other.test", "https://example.test\r\nCookie: injected",
        )
        for (value in invalid) {
            assertFailsWith<IllegalArgumentException>(value) {
                ProgressivePlaybackRelay.open("http://127.0.0.1/file", mapOf("Origin" to value), { "" },
                    client = upstreamClient).close()
            }
        }
        assertFailsWith<IllegalArgumentException> {
            ProgressivePlaybackRelay.playbackOrigin(mapOf("Origin" to "http://example.test", "origin" to "http://example.test"))
        }
        assertEquals("https://[2001:db8::1]:8443",
            ProgressivePlaybackRelay.playbackOrigin(mapOf("origin" to "https://[2001:db8::1]:8443")))
    }

    @Test
    fun crossHostAndCrossSchemeRedirectsStripScopedHeadersWithoutRestoringThem() {
        val callerOrigin = "https://watch.example"
        val originHeaders = mapOf("Origin" to callerOrigin, "Authorization" to "synthetic",
            "Referer" to "https://watch.example/file", "User-Agent" to "synthetic")
        val initial = "http://media.example:8080"
        val upgrade = "https://media.example:8080"
        val otherHost = "http://other.example:8080"
        val protectedHeaders = originHeaders + ("Cookie" to "session=synthetic")
        val cases = listOf(
            listOf("$initial/start", "$initial/same", "$otherHost/other", "$initial/return") to 200,
            listOf("$initial/start", "$upgrade/secure") to 200,
            listOf("$upgrade/start", "$initial/downgrade") to 502,
        )
        for ((urls, status) in cases) {
            val requests = AtomicInteger()
            // Fixture transport exercises the redirect policy without sending traffic to those hosts.
            val client = upstreamClient.newBuilder().addInterceptor { chain ->
                val request = chain.request()
                val step = requests.getAndIncrement()
                val scope = step == 0 || urls[step].endsWith("/same")
                val valid = request.url.toString() == urls[step] && protectedHeaders.all { (key, value) ->
                    request.header(key) == if (scope) value else null
                }
                val next = urls.getOrNull(step + 1)
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .message("Fixture")
                    .code(if (!valid) 403 else if (next != null) 302 else 200)
                    .apply { if (next != null) header("Location", next) }
                    .header("Content-Type", "audio/wav")
                    .body(wav.toResponseBody("audio/wav".toMediaType()))
                    .build()
            }.build()
            ProgressivePlaybackRelay.open(urls.first(), originHeaders, { "session=synthetic" }, client = client).use {
                call(it.url).use { response -> assertEquals(status, response.code) }
                assertEquals(if (status == 502) 1 else urls.size, requests.get())
            }
        }
    }

    @Test
    fun simultaneousSessionsKeepTheirOriginsSeparate() {
        val firstOrigin = "https://first.example"
        val secondOrigin = "https://second.example"
        val source = upstream {
            val expected = if (it.requestURI.path == "/first") firstOrigin else secondOrigin
            if (it.requestHeaders.getFirst("Origin") == expected) it.media()
            else it.sendResponseHeaders(403, -1)
        }
        try {
            ProgressivePlaybackRelay.open(source.url + "/first", mapOf("Origin" to firstOrigin), { "" },
                client = upstreamClient).use { one ->
                ProgressivePlaybackRelay.open(source.url + "/second", mapOf("Origin" to secondOrigin), { "" },
                    client = upstreamClient).use { two ->
                    val calls = listOf(one, two).map { relay ->
                        CompletableFuture.supplyAsync { call(relay.url).use { it.code } }
                    }
                    assertEquals(listOf(200, 200), calls.map { it.get(5, TimeUnit.SECONDS) })
                }
            }
        } finally {
            source.stop(0)
        }
    }

    @Test
    fun productionTransportBlocksLocalDestinationsAndReservedAddresses() {
        val requests = AtomicInteger()
        val source = upstream {
            requests.incrementAndGet()
            it.media()
        }
        try {
            ProgressivePlaybackRelay.open(source.url, emptyMap(), { "opaque=test" }).use {
                call(it.url).use { res -> assertEquals(502, res.code) }
            }
            ProgressivePlaybackRelay.open(source.url.replace("127.0.0.1", "localhost"), emptyMap(), { "opaque=test" }).use {
                call(it.url).use { res -> assertEquals(502, res.code) }
            }
            assertEquals(0, requests.get())
            for (ip in listOf("127.0.0.1", "10.0.0.1", "169.254.169.254", "192.168.0.1", "100.64.0.1",
                "::1", "::ffff:127.0.0.1", "fd00::1", "fe80::1", "2001:db8::1")
            ) assertFalse(ProgressivePlaybackRelay.isPublicAddress(InetAddress.getByName(ip)), ip)
            assertTrue(ProgressivePlaybackRelay.isPublicAddress(InetAddress.getByName("8.8.8.8")))
        } finally {
            source.stop(0)
        }
    }

    @Test
    fun sessionsExpireAndCannotReuseAnotherPlaybackToken() {
        val source = upstream { it.media() }
        try {
            ProgressivePlaybackRelay.open(source.url, emptyMap(), { "" }, Duration.ofMillis(500), upstreamClient).use { one ->
                ProgressivePlaybackRelay.open(source.url, emptyMap(), { "" }, client = upstreamClient).use { two ->
                    val fromAnotherSession = two.url.substringBeforeLast('/') + "/" + one.url.substringAfterLast('/')
                    call(fromAnotherSession).use { assertEquals(404, it.code) }
                    Thread.sleep(650)
                    assertTrue(runCatching { call(one.url).use {} }.isFailure)
                    call(two.url).use { assertEquals(200, it.code) }
                }
            }
        } finally {
            source.stop(0)
        }
    }

    @Test
    fun rejectsAdaptiveContentsAndBoundsRedirectChains() {
        val hops = AtomicInteger()
        val source = upstream {
            if (it.requestURI.path == "/playlist") {
                it.responseHeaders.set("Content-Type", "application/octet-stream")
                val manifest = "#EXTM3U\n#EXT-X-VERSION:6\n".toByteArray()
                it.sendResponseHeaders(200, manifest.size.toLong())
                it.responseBody.write(manifest)
            } else {
                hops.incrementAndGet()
                it.responseHeaders.set("Location", "/redirect")
                it.sendResponseHeaders(302, -1)
            }
        }
        try {
            ProgressivePlaybackRelay.open(source.url + "/playlist", emptyMap(), { "" }, client = upstreamClient).use {
                call(it.url).use { res -> assertEquals(415, res.code) }
            }
            ProgressivePlaybackRelay.open(source.url + "/redirect", emptyMap(), { "" }, client = upstreamClient).use {
                call(it.url).use { res -> assertEquals(502, res.code) }
                assertEquals(6, hops.get())
            }
        } finally {
            source.stop(0)
        }
    }

    @Test
    fun firstChunkArrivesBeforeUpstreamCompletesAndCloseCancelsBody() {
        val release = CountDownLatch(1)
        val source = upstream {
            it.responseHeaders.set("Content-Type", "audio/wav")
            it.sendResponseHeaders(200, 0)
            it.responseBody.write(wav)
            it.responseBody.flush()
            release.await(4, TimeUnit.SECONDS)
        }
        try {
            ProgressivePlaybackRelay.open(source.url, emptyMap(), { "" }, client = upstreamClient).use { relay ->
                call(relay.url).use {
                    assertEquals(200, it.code)
                    assertEquals(82, it.body!!.byteStream().read())
                    assertEquals(1, release.count)
                    relay.close()
                    assertTrue(runCatching { call(relay.url).use {} }.isFailure)
                }
            }
        } finally {
            release.countDown()
            source.stop(0)
        }
    }
}
