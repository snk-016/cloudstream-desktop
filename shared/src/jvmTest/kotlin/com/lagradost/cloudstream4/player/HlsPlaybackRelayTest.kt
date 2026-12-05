package com.lagradost.cloudstream4.player

import android.webkit.CookieManager
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Files
import java.security.KeyStore
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.Dns
import org.junit.Test
import kotlin.test.*

class HlsPlaybackRelayTest {
    @Test fun masterMapRangeRenewalAndOriginTaint() {
        Fixture().use { fixture ->
            fixture.seed()
            fixture.relay("/private/master").use { relay ->
                val master = get(relay.url)
                assertEquals(200, master.status)
                assertFalse(master.text.contains("synthetic-") || master.text.contains("https://") || master.text.contains('?'))
                val variants = master.references()
                val playable = get(resolve(relay.url, variants[0]))
                assertEquals(200, playable.status)
                val init = Regex("""URI="([^"]+)"""").find(playable.text)!!.groupValues[1]
                val part = playable.references().single()
                assertEquals(200, get(resolve(relay.url, init)).status)
                val ranged = get(resolve(relay.url, part), "bytes=2-5")
                assertEquals(206, ranged.status)
                assertEquals("bytes 2-5/8", ranged.range)
                assertContentEquals(byteArrayOf(2, 3, 4, 5), ranged.bytes)
                val anonymous = get(resolve(relay.url, variants[1]))
                assertEquals(200, anonymous.status)
                assertEquals(200, get(resolve(relay.url, anonymous.references().single())).status)
                assertTrue(fixture.foreignAnonymous && fixture.returnAnonymous)
                fixture.revoke()
                assertEquals(502, get(resolve(relay.url, part)).status)
                assertTrue(fixture.expiredCookieAbsent)
                assertEquals(404, get(relay.url + "?url=ignored").status)
            }
        }
    }

    @Test fun rejectsDrmAndUnmappedReferencesBeforeFetch() {
        val encrypted = """
            #EXTM3U
            #EXT-X-TARGETDURATION:2
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="https://drm.invalid/key",KEYFORMAT="example"
            #EXTINF:2,
            segment.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        assertNull(HlsRelayManifest.rewrite(encrypted) { _, _ -> fail("Unexpected DRM resource registration") })
        assertNull(HlsRelayManifest.rewrite("#EXTM3U\n#EXTINF:2,\npart.ts") { _, _ -> "/opaque.ts" })
        assertNull(HlsRelayManifest.rewrite("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=20,BANDWIDTH=30\nchild.m3u8") { _, _ ->
            fail("Unexpected malformed resource registration")
        })
        assertFailsWith<IllegalArgumentException> {
            ProgressivePlaybackRelay.openHls("https://example.invalid/playlist.m3u8", mapOf("Cookie" to "fixture=synthetic"))
        }
    }

    @Test fun productionBlocksPrivateTargetsAndExpiryClosesMappedRoutes() {
        Fixture().use { fixture ->
            ProgressivePlaybackRelay.openHls(fixture.origin + "/private/master", emptyMap()).use {
                assertEquals(502, get(it.url).status)
            }
            fixture.seed()
            val relay = fixture.relay("/private/master", Duration.ofMillis(1600))
            relay.use {
                val master = get(it.url)
                assertEquals(200, master.status)
                val mapped = resolve(it.url, master.references().first())
                val port = URI(mapped).port
                val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
                var closed = false
                while (!closed && System.nanoTime() < deadline) {
                    closed = runCatching { java.net.Socket("127.0.0.1", port).close() }.isFailure
                    if (!closed) Thread.sleep(30)
                }
                assertTrue(closed)
            }
        }
    }

    private data class Result(val status: Int, val bytes: ByteArray, val range: String?) {
        val text: String get() = bytes.toString(Charsets.UTF_8)
        fun references() = text.lineSequence().filter { it.startsWith("/media/") }.toList()
    }

    private fun resolve(base: String, path: String) = URI(base).resolve(path).toString()

    private fun get(url: String, range: String? = null): Result {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            if (range != null) connection.setRequestProperty("Range", range)
            val code = connection.responseCode
            return Result(code, if (code in 200..299) connection.inputStream.use { it.readAllBytes() } else byteArrayOf(),
                connection.getHeaderField("Content-Range"))
        } finally { connection.disconnect() }
    }

    private class Fixture : AutoCloseable {
        private val jar = CookieManager.getInstance()
        private val temporary = Files.createTempDirectory("cs-1576f-relay-").toFile()
        private val trust: X509TrustManager
        private val ssl: SSLContext
        init {
            val file = File(temporary, "fixture.p12")
            val password = "fixture-pass"
            val keytool = File(System.getProperty("java.home"), "bin/" +
                if (System.getProperty("os.name").startsWith("Windows")) "keytool.exe" else "keytool")
            val process = ProcessBuilder(keytool.absolutePath, "-genkeypair", "-alias", "relayfixture",
                "-keyalg", "RSA", "-dname", "CN=relay fixture", "-ext", "SAN=ip:127.0.0.1", "-validity", "2",
                "-storetype", "PKCS12", "-keystore", file.absolutePath, "-storepass", password)
                .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            try { check(process.waitFor(20, TimeUnit.SECONDS) && process.exitValue() == 0) }
            finally { if (process.isAlive) process.destroyForcibly() }
            val keyStore = KeyStore.getInstance(file, password.toCharArray())
            val key = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(keyStore, password.toCharArray())
            }
            trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                init(keyStore)
            }.trustManagers.filterIsInstance<X509TrustManager>().single()
            ssl = SSLContext.getInstance("TLS").apply { init(key.keyManagers, arrayOf(trust), null) }
        }
        private val source = server()
        private val foreign = server()
        val origin = "https://127.0.0.1:${source.address.port}"
        val other = "https://127.0.0.1:${foreign.address.port}"
        @Volatile var foreignAnonymous = false
        @Volatile var returnAnonymous = false
        @Volatile var expiredCookieAbsent = false
        private val client = ProgressivePlaybackRelay.client(Dns.SYSTEM).newBuilder()
            .sslSocketFactory(ssl.socketFactory, trust).build()

        init { jar.removeAllCookies(null); source.start(); foreign.start() }

        fun seed() = jar.setCookie(origin + "/private/master", "fixture=synthetic-first; Path=/private; Max-Age=600; Secure")
        fun revoke() = jar.setCookie(origin + "/private/master", "fixture=; Path=/private; Max-Age=0; Secure")
        fun relay(path: String, lifetime: Duration = Duration.ofSeconds(25)) =
            ProgressivePlaybackRelay.openHls(origin + path, mapOf("Referer" to "https://fixture.invalid/"), lifetime, client)

        private fun server(): HttpsServer = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(ssl)
            createContext("/") { exchange ->
                exchange.use {
                    val cookie = exchange.requestHeaders.getFirst("Cookie")
                    val anonymous = cookie == null && exchange.requestHeaders.getFirst("Referer") == null
                    val path = exchange.requestURI.path
                    var code = 200
                    var type = "application/vnd.apple.mpegurl"
                    val data = when (path) {
                        "/private/master" -> {
                            if (cookie != "fixture=synthetic-first") code = 403
                            exchange.responseHeaders.add("Set-Cookie", "fixture=synthetic-second; Path=/private; Max-Age=700; Secure")
                            """
                            #EXTM3U
                            #EXT-X-STREAM-INF:BANDWIDTH=100000
                            set/video.m3u8?key=synthetic-query
                            #EXT-X-STREAM-INF:BANDWIDTH=200000
                            $other/cross.m3u8
                            """.trimIndent().toByteArray()
                        }
                        "/private/set/video.m3u8" -> {
                            if (cookie != "fixture=synthetic-second") code = 403
                            """
                            #EXTM3U
                            #EXT-X-VERSION:7
                            #EXT-X-TARGETDURATION:2
                            #EXT-X-MAP:URI="../initial.mp4"
                            #EXTINF:2,
                            #EXT-X-BYTERANGE:4@2
                            chunk.m4s
                            #EXT-X-ENDLIST
                            """.trimIndent().toByteArray()
                        }
                        "/cross.m3u8" -> {
                            foreignAnonymous = anonymous
                            "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXTINF:2,\n$origin/private/anonymous.ts\n#EXT-X-ENDLIST".toByteArray()
                        }
                        else -> {
                            type = "video/mp4"
                            if (path == "/private/anonymous.ts") returnAnonymous = anonymous
                            else if (cookie != "fixture=synthetic-second") {
                                expiredCookieAbsent = cookie == null
                                code = 403
                            } else if (exchange.requestHeaders.getFirst("Range") == "bytes=2-5") {
                                code = 206
                                exchange.responseHeaders.add("Content-Range", "bytes 2-5/8")
                            }
                            if (code == 206) byteArrayOf(2, 3, 4, 5) else byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
                        }
                    }
                    exchange.responseHeaders.set("Content-Type", type)
                    exchange.sendResponseHeaders(code, data.size.toLong())
                    exchange.responseBody.write(data)
                }
            }
        }

        override fun close() {
            source.stop(0); foreign.stop(0)
            client.connectionPool.evictAll()
            jar.removeAllCookies(null)
            check(temporary.deleteRecursively())
        }
    }
}
