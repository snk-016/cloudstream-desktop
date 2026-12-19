// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4.player

import android.webkit.CookieManager
import com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsServer
import com.sun.net.httpserver.HttpsConfigurator
import java.io.File
import java.security.KeyStore
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class HlsRelayTest {
    private val client = OkHttpClient.Builder().retryOnConnectionFailure(false).build()
    private val fixture = ProgressivePlaybackRelay.client(Dns.SYSTEM)
    private fun get(url: String, range: String? = null) = client.newCall(Request.Builder().url(url)
        .apply { if (range != null) header("Range", range) }.build()).execute().use { it.code to it.body.string() }
    private fun media(path: String) = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\n$path\n"
    private fun server() = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 4)
    private val HttpServer.base get() = "http://127.0.0.1:${address.port}"

    private fun legacy(value: String) = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-ALLOW-CACHE:$value\n"

    @Test fun legacyHintsAreOmittedAndAuthenticatedSegmentsStayNoStore() {
        for (value in listOf("YES", "NO")) {
            val origin = server()
            val hits = AtomicInteger()
            try {
                origin.createContext("/") { it.use { ex ->
                    if (ex.requestHeaders.getFirst("Cookie") != "session=fixture" ||
                        ex.requestHeaders.getFirst("Authorization") != "fixture") {
                        ex.sendResponseHeaders(403, -1)
                        return@use
                    }
                    hits.incrementAndGet()
                    val content = when (ex.requestURI.path) {
                        "/root.m3u8" -> legacy(value) + "#EXT-X-STREAM-INF:BANDWIDTH=100\nmedia.m3u8\n"
                        "/media.m3u8" -> legacy(value) + media("part.ts").removePrefix("#EXTM3U\n") + "#EXT-X-ENDLIST\n"
                        "/part.ts" -> "fixture"
                        else -> error("Unmapped")
                    }.encodeToByteArray()
                    ex.responseHeaders.set("Cache-Control", "public")
                    ex.sendResponseHeaders(200, content.size.toLong())
                    ex.responseBody.write(content)
                } }
                origin.start()
                ProgressivePlaybackRelay.open(origin.base + "/root.m3u8", mapOf("Authorization" to "fixture"),
                    { "session=fixture" }, client = fixture, hls = true).use { relay ->
                    fun read(url: String) = client.newCall(Request.Builder().url(url).build()).execute().use {
                        assertEquals(200, it.code)
                        assertEquals("no-store", it.header("Cache-Control"))
                        it.body.string()
                    }
                    fun child(url: String): String {
                        val text = read(url)
                        assertFalse(text.contains("ALLOW-CACHE"))
                        assertFalse(text.contains(origin.base))
                        return text.lineSequence().single { it.startsWith("http://127.0.0.1:") }
                    }
                    assertEquals("fixture", read(child(child(relay.url))))
                    assertEquals(3, hits.get())
                    assertNull(relay.failure)
                }
            } finally { origin.stop(0) }
        }
    }

    @Test fun legacyHintRequiresOneExactYesOrNo() {
        val routes = HlsRoutes("http://127.0.0.1:1234")
        val base = "https://example.invalid/root".toHttpUrl()
        val rest = media("part.ts").removePrefix("#EXTM3U\n")
        for (suffix in listOf("", ":", ":yes", ":no", ":1", ":TRUE", ": YES", ":NO ", ":\"YES\"",
                ":YES:EXTRA", ":NO,URI=\"extra.ts\"", ":YES,OTHER=1", ":NO\n#EXT-X-ALLOW-CACHE:YES")) {
            val text = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-ALLOW-CACHE$suffix\n$rest"
            val error = assertFailsWith<HlsRoutes.Rejected> {
                routes.rewrite(text.encodeToByteArray(), base, true, true)
            }
            assertEquals("ALLOW_CACHE_TAG", error.rule)
            assertEquals(if ('\n' in suffix) 4 else 3, error.line)
        }
    }

    @Test fun legacyHintCannotMaskInvalidContentOrEncryption() {
        val routes = HlsRoutes("http://127.0.0.1:1234")
        val base = "https://example.invalid/root".toHttpUrl()
        fun parse(tail: String) = routes.rewrite((legacy("YES") + tail).encodeToByteArray(), base, true, true)
        for ((tail, rule) in listOf(
            "part.ts" to "UNEXPECTED_URI",
            "#EXT-X-OTHER:URI=\"extra.ts\"" to "UNSUPPORTED_TAG",
            "#EXTINF:bad," to "DURATION",
            "#EXT-X-STREAM-INF:BANDWIDTH=1,URI=\"extra.ts\"" to "VARIANT_ATTRIBUTE",
            "#EXTINF:1,\nhttp://example.invalid/a.ts" to "DOWNGRADE"
        )) {
            assertEquals(rule, assertFailsWith<HlsRoutes.Rejected> { parse(tail) }.rule)
        }
        for (method in listOf("AES-128", "SAMPLE-AES")) {
            assertEquals(PlaybackFailure.ENCRYPTION, assertFailsWith<UnsupportedPlayback> {
                parse("#EXT-X-KEY:METHOD=$method,URI=\"key\"")
            }.reason)
        }
    }

    @Test fun authenticatedRedirectMasterTracksMapRangeAndAnonymousChild() {
        val origin = server()
        val other = server()
        val received = AtomicInteger()
        try {
            other.createContext("/") { it.use { ex ->
                if (listOf("Cookie","Authorization","Referer","Origin").none { ex.requestHeaders.containsKey(it) })
                    received.incrementAndGet()
                ex.sendResponseHeaders(200, 3)
                ex.responseBody.write("abc".toByteArray())
            } }
            origin.createContext("/") { it.use { ex ->
                if (ex.requestHeaders.getFirst("Authorization") != "fixture" ||
                    ex.requestHeaders.getFirst("Cookie") != "id=fixture") {
                    ex.sendResponseHeaders(401,-1)
                    return@use
                }
                val content = when (ex.requestURI.path) {
                    "/start" -> {
                        ex.responseHeaders.set("Location","/dir/master.m3u8")
                        ex.sendResponseHeaders(302,-1)
                        return@use
                    }
                    "/dir/master.m3u8" -> """#EXTM3U
#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",URI="audio.m3u8"
#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="s",NAME="English",URI="sub.m3u8"
#EXT-X-STREAM-INF:BANDWIDTH=100,AUDIO="a",SUBTITLES="s"
low.m3u8
#EXT-X-STREAM-INF:BANDWIDTH=200
${origin.base}/dir/high.m3u8"""
                    "/dir/low.m3u8" -> "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:2,\n#EXT-X-BYTERANGE:3@2\nseg.m4s"
                    "/dir/high.m3u8" -> media("${other.base}/external.ts")
                    "/dir/audio.m3u8", "/dir/sub.m3u8" -> media("redirect")
                    "/dir/redirect" -> {
                        ex.responseHeaders.set("Location","${other.base}/end.ts")
                        ex.sendResponseHeaders(302,-1)
                        return@use
                    }
                    "/dir/init.mp4" -> "init"
                    "/dir/seg.m4s" -> {
                        if (ex.requestHeaders.getFirst("Range") != "bytes=2-4") error("Range")
                        ex.responseHeaders.set("Content-Range","bytes 2-4/9")
                        ex.sendResponseHeaders(206,3)
                        ex.responseBody.write("cde".toByteArray())
                        return@use
                    }
                    else -> error("Unknown")
                }
                ex.sendResponseHeaders(200,content.length.toLong())
                ex.responseBody.write(content.toByteArray())
            } }
            other.start()
            origin.start()
            ProgressivePlaybackRelay.open(origin.base+"/start",mapOf("Authorization" to "fixture",
                "Origin" to origin.base,"Referer" to origin.base),{"id=fixture"},client=fixture,hls=true).use { relay ->
                val master = get(relay.url).second
                assertFalse(master.contains(origin.base))
                val links = Regex("""http://127[.]0[.]0[.]1:[0-9]+/hls/[a-z0-9.-]+""")
                val children = links.findAll(master).map { get(it.value).second }.toList()
                assertEquals(4,children.size)
                for (i in listOf(0,1,3)) assertEquals(200 to "abc",get(links.find(children[i])!!.value))
                assertEquals(3,received.get())
                val parts = links.findAll(children[2]).map { it.value }.toList()
                assertEquals(200 to "init",get(parts.first()))
                assertEquals(206 to "cde",get(parts.last(),"bytes=2-4"))
                assertEquals(404,get(relay.url+"?target=bad").first)
            }
        } finally { origin.stop(0); other.stop(0) }
    }

    @Test fun blockedDestinationsMalformedEncryptionAndRefresh() {
        val routes = HlsRoutes("http://127.0.0.1:1234")
        fun parse(text: String, root: Boolean = true) =
            routes.rewrite(text.encodeToByteArray(),"https://example.invalid/live".toHttpUrl(),root,true).decodeToString()
        val first = parse(media("a.ts"))
        assertEquals(first,parse(media("a.ts")))
        assertNotEquals(first,parse(media("b.ts")))
        for (bad in listOf("bad", media("file:///etc"), media("http://example.invalid/seg"),
            media("https://x@y.invalid/a"), media("a.ts")+"#EXT-X-PART:URI=\"foo\"",
            media("a.ts")+"#EXT-X-MAP:URI=\"a\",URI=\"b\"",media("a.ts")+"bogus",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=100\nchild.m3u8")) {
            assertFailsWith<IllegalArgumentException> { parse(bad,false) }
        }
        for (method in listOf("AES-128","SAMPLE-AES")) {
            assertEquals(PlaybackFailure.ENCRYPTION,assertFailsWith<UnsupportedPlayback> {
                parse(media("s.ts")+"#EXT-X-KEY:METHOD=$method,URI=\"k\"")
            }.reason)
        }
        ProgressivePlaybackRelay.open("http://127.0.0.1:1/a.m3u8",emptyMap(),{""},hls=true).use {
            assertEquals(502,get(it.url).first)
        }
    }

    @Test fun anonymousPlaylistCannotRestoreCredentialsOrExceedMappingLimit() {
        val routes = HlsRoutes("http://127.0.0.1:1234")
        val cdn = "https://cdn.invalid/master".toHttpUrl()
        val rewritten = routes.rewrite(media("https://original.invalid/video.ts").encodeToByteArray(),
            cdn, false, false).decodeToString()
        val path = rewritten.trim().substringAfterLast('\n').toHttpUrl().encodedPath
        assertFalse(assertNotNull(routes.lookup(path)).credentials)
        val many = buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:2\n")
            repeat(4200) { append("#EXTINF:2,\n$it.ts\n") }
        }
        routes.rewrite(many.encodeToByteArray(),cdn,false,false)
        assertFailsWith<IllegalArgumentException> {
            routes.rewrite(many.encodeToByteArray(),"https://other.invalid/video".toHttpUrl(),false,false)
        }
        routes.clear()
        assertNull(routes.lookup(path))
    }

    @Test fun serviceFailureIsRecoverableAndClearsOnSuccess() {
        val origin = server()
        val hits = AtomicInteger()
        try {
            origin.createContext("/") { it.use { ex ->
                if (hits.incrementAndGet() == 1) ex.sendResponseHeaders(503,-1) else {
                    val bytes = media("part.ts").encodeToByteArray()
                    ex.sendResponseHeaders(200,bytes.size.toLong())
                    ex.responseBody.write(bytes)
                }
            } }
            origin.start()
            ProgressivePlaybackRelay.open(origin.base,emptyMap(),{""},client=fixture,hls=true).use {
                assertEquals(502,get(it.url).first)
                assertEquals(PlaybackFailure.SERVICE,it.failure)
                assertFalse(it.accessDenied)
                assertEquals(200,get(it.url).first)
                assertNull(it.failure)
            }
        } finally { origin.stop(0) }
    }

    @Test fun truncatedSegmentClosesPlayerConnectionAndNextRangeWorks() = interruptedSegment(false)

    @Test fun repeatedTruncationStopsForwardingWithoutDenyingAccess() = interruptedSegment(true)

    private fun interruptedSegment(persistent: Boolean) {
        val origin = server()
        val hits = AtomicInteger()
        try {
            origin.createContext("/") { it.use { ex ->
                val bytes = media("part.ts").encodeToByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.write(bytes)
            } }
            origin.createContext("/part.ts") { it.use { ex ->
                ex.responseHeaders.set("Content-Type", "video/mp2t")
                ex.responseHeaders.set("Content-Range", "bytes 0-32767/32768")
                ex.sendResponseHeaders(206, 32768)
                ex.responseBody.write(ByteArray(if (hits.incrementAndGet() == 1 || persistent) 16384 else 32768) { 71 })
            } }
            origin.start()
            ProgressivePlaybackRelay.open(origin.base, emptyMap(), { "" }, client = fixture, hls = true).use { relay ->
                val segment = get(relay.url).second.trim().lines().last()
                val bounded = client.newBuilder().readTimeout(3, TimeUnit.SECONDS).build()
                val request = Request.Builder().url(segment).header("Range", "bytes=0-").build()
                repeat(if (persistent) 3 else 1) {
                    bounded.newCall(request).execute().use { response ->
                        assertEquals(206, response.code)
                        val error = assertFailsWith<java.io.IOException> { response.body.bytes() }
                        assertFalse(error is java.io.InterruptedIOException, "Player waited for timeout")
                    }
                }
                if (persistent) {
                    assertEquals(502, get(segment, "bytes=0-").first)
                    assertEquals(3, hits.get())
                    assertEquals(PlaybackFailure.INTERRUPTED, relay.failure)
                    assertFalse(relay.accessDenied)
                    return
                }
                assertEquals(1, hits.get())
                assertEquals(206 to "G".repeat(32768), get(segment, "bytes=0-"))
            }
        } finally { origin.stop(0) }
    }

    @Test fun denialIsSticky() {
        for (status in listOf(401,403)) {
            val server = server()
            val hits = AtomicInteger()
            try {
                server.createContext("/") { it.use { ex -> hits.incrementAndGet(); ex.sendResponseHeaders(status,-1) } }
                server.start()
                ProgressivePlaybackRelay.open(server.base, emptyMap(),{""},client=fixture,hls=true).use {
                    assertEquals(502,get(it.url).first)
                    assertTrue(it.accessDenied)
                    assertEquals(403,get(it.url).first)
                    assertEquals(1,hits.get())
                }
            } finally { server.stop(0) }
        }
    }

    @Test fun disposalInterruptsManifestAndSegment() {
        for (segment in listOf(false,true)) {
            val server = server()
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            try {
                server.createContext("/") { it.use { ex ->
                    if (segment && ex.requestURI.path == "/") {
                        val body = media("a.ts").toByteArray()
                        ex.sendResponseHeaders(200,body.size.toLong())
                        ex.responseBody.write(body)
                    } else {
                        entered.countDown()
                        release.await(5,TimeUnit.SECONDS)
                    }
                } }
                server.start()
                val relay = ProgressivePlaybackRelay.open(server.base,emptyMap(),{""},client=fixture,hls=true)
                relay.use {
                    val url = if (segment) get(it.url).second.trim().substringAfterLast('\n') else it.url
                    val job = CompletableFuture.supplyAsync { runCatching { get(url) }.isFailure }
                    assertTrue(entered.await(3,TimeUnit.SECONDS))
                    it.close()
                    assertTrue(job.get(2,TimeUnit.SECONDS))
                    assertFails { get(url) }
                }
            } finally { release.countDown(); server.stop(0) }
        }
    }
    @Test fun expiredSnapshotAndOversizePlaylist() {
        val cm = CookieManager.getInstance()
        val url = "https://session.invalid/protected/a"
        cm.setCookieEntry(CookieManager.CookieEntry("lab","value","session.invalid",
            path="/protected", secure=true, hostOnly=true, expiresAt=System.currentTimeMillis()+1000))
        try {
            val snapshot = cm.snapshotForPlayback("session.invalid")
            assertEquals("lab=value",snapshot(url))
            assertTrue(snapshot("https://session.invalid/other").isNullOrEmpty())
            assertTrue(snapshot("http://session.invalid/protected/a").isNullOrEmpty())
            Thread.sleep(1100)
            assertTrue(snapshot(url).isNullOrEmpty())
        } finally { cm.removeAllCookies(null) }

        val server = server()
        try {
            server.createContext("/") { it.use { ex -> ex.sendResponseHeaders(200,HlsRoutes.MAX_BYTES+1L) } }
            server.start()
            ProgressivePlaybackRelay.open(server.base,emptyMap(),{""},client=fixture,hls=true).use {
                assertEquals(502,get(it.url).first)
                assertEquals(PlaybackFailure.HLS,it.failure)
            }
        } finally { server.stop(0) }
    }

    @Test fun invalidFixtureCertificateRejectedBeforeHttp() {
        val dir = java.nio.file.Files.createTempDirectory("hls-cert").toFile()
        val store = File(dir,"fixture.p12")
        val server = HttpsServer.create(InetSocketAddress("127.0.0.1",0),2)
        val requests = AtomicInteger()
        try {
            val keytool = File(System.getProperty("java.home"),"bin/keytool")
            val process = ProcessBuilder(keytool.path,"-genkeypair","-alias","fixture","-keyalg","RSA",
                "-dname","CN=localhost","-ext","SAN=ip:127.0.0.1","-keystore",store.path,
                "-storetype","PKCS12","-storepass","fixture").start()
            try {
                assertTrue(process.waitFor(20,TimeUnit.SECONDS))
                assertEquals(0,process.exitValue())
            } finally { process.destroyForcibly().waitFor() }
            val password = "fixture".toCharArray()
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            keys.init(KeyStore.getInstance(store,password),password)
            server.httpsConfigurator = HttpsConfigurator(SSLContext.getInstance("TLS").apply {
                init(keys.keyManagers,null,null)
            })
            server.createContext("/") { requests.incrementAndGet(); it.close() }
            server.start()
            ProgressivePlaybackRelay.open("https://127.0.0.1:${server.address.port}/test.m3u8",
                emptyMap(),{""},client=fixture,hls=true).use {
                assertEquals(502,get(it.url).first)
                assertEquals(PlaybackFailure.CERTIFICATE,it.failure)
                assertEquals(0,requests.get())
            }
        } finally { server.stop(0); store.delete(); dir.delete() }
    }
    @Test fun diagnosticCategoriesAreStaticAndNeverContainBodyData() {
        val base = "https://example.invalid/".toHttpUrl()
        for ((text, expected) in listOf(
            "<html>synthetic</html>" to "MARKUP",
            "\uFEFF#EXTM3U" to "BOM",
            "#EXTM3U\n#EXT-X-ALLOW-CACHE:MAYBE" to "ALLOW_CACHE_TAG",
            "#EXTM3U\n#EXT-X-synthetic:https://example.invalid/" to "UNSUPPORTED_TAG",
            "#EXTM3U\n#EXTINF:2,\nsynthetic.ts" to "NO_TARGET_DURATION",
            "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=200,PRIVATE=synthetic" to "VARIANT_ATTRIBUTE"
        )) {
            val rejection = assertFailsWith<HlsRoutes.Rejected> {
                HlsRoutes("http://127.0.0.1").rewrite(text.encodeToByteArray(),base,true,true)
            }
            assertEquals(expected,rejection.rule)
            assertEquals(text.lines().size,rejection.line)
            assertNull(rejection.message)
        }
    }

    @Test fun browserSnapshotAndProviderHeadersReachHlsWithoutLeavingOrigin() {
        val host = "playback.session.invalid"
        val url = "https://$host/media/master.m3u8"
        val resolver = WindowsWebViewSessionResolver
        val cookie = CookieManager.CookieEntry("scoped","test",host,path="/media",secure=true,hostOnly=true)
        val file = File.createTempFile("session-hls",".json")
        val manager = ExternalPlayerManager(JsonPreferenceStore(file))
        try {
            resolver.cacheSession(host,WindowsWebViewSessionResolver.CfSession(
                emptyMap(),"Fixture Agent",cookieEntries=listOf(cookie)))
            val context = mapOf("Referer" to "https://provider.invalid/", "Origin" to "https://provider.invalid",
                "Cookie" to "provider=fixture", "Authorization" to "fixture")
            manager.prepareInternal(MediaItem(url,context),ExtractorLinkType.M3U8).use { playback ->
                assertTrue(playback.item.headers.isEmpty())
                assertTrue(playback.item.url.startsWith("http://127.0.0.1:"))
                // Read the actual lease in this test only. No transport switch in production.
                fun Any.field(name: String) = javaClass.getDeclaredField(name).apply { isAccessible=true }.get(this)
                val lease = (playback.field("leases") as List<*>).single() as ProgressivePlaybackRelay
                @Suppress("UNCHECKED_CAST")
                val headers = lease.field("headers") as Map<String,String>
                @Suppress("UNCHECKED_CAST")
                val cookies = lease.field("cookies") as (String) -> String
                assertEquals("Fixture Agent",headers["User-Agent"])
                assertEquals("fixture",headers["Authorization"])
                assertEquals(context["Referer"],headers["Referer"])
                assertEquals(context["Origin"],headers["Origin"])
                assertEquals(setOf("provider=fixture","scoped=test"),cookies(url).split("; ").toSet())
                assertEquals("provider=fixture",cookies("https://$host/other/part.ts"))
                val routes = lease.field("routes") as HlsRoutes
                val text = routes.rewrite(media("https://cdn.invalid/part.ts").encodeToByteArray(),
                    url.toHttpUrl(),true,true).decodeToString()
                val target = text.trim().substringAfterLast('\n').toHttpUrl()
                assertFalse(assertNotNull(routes.lookup(target.encodedPath)).credentials)
            }
            manager.prepareInternal(MediaItem(url),ExtractorLinkType.M3U8).use {
                assertTrue(it.item.url.startsWith("http://127.0.0.1:"))
            }
            resolver.invalidateSession(host)
            manager.prepareInternal(MediaItem(url),ExtractorLinkType.M3U8).use {
                assertEquals(url,it.item.url)
            }
        } finally {
            manager.close()
            resolver.invalidateSession(host)
            file.delete()
        }
    }
}
