package com.lagradost.cloudstream4.images

import android.webkit.CookieManager
import coil3.Image
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.disk.DiskCache
import okio.Path.Companion.toOkioPath
import org.jetbrains.skia.Canvas
import coil3.decode.DataSource
import coil3.network.ktor3.asNetworkClient
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DesktopImagesTest {
    @Test fun protectedPostersUseCurrentCookieAndNeverReuseAuthenticatedCache() = runBlocking {
        Fixture().use { fixture ->
            val url = fixture.origin + "/protected"
            val request = posterRequest(url, fixture.origin, mapOf("X-Image-Control" to "expected"))
            assertIs<ErrorResult>(fixture.loader.execute(request))
            fixture.cookie("poster-session=synthetic-one; Secure; HttpOnly; Path=/protected; Max-Age=600")
            val first = success(fixture.loader.execute(request))
            assertEquals(DataSource.NETWORK, first.dataSource)
            fixture.cookie("poster-session=synthetic-two; Secure; HttpOnly; Path=/protected; Max-Age=900")
            val second = success(fixture.loader.execute(request))
            assertEquals(DataSource.NETWORK, second.dataSource)
            fixture.cookie("poster-session=; Secure; HttpOnly; Path=/protected; Max-Age=0")
            assertIs<ErrorResult>(fixture.loader.execute(request))
            assertEquals(listOf("missing", "first", "second", "missing"), fixture.protectedRequests.toList())
            assertEquals(null, first.memoryCacheKey)
            assertEquals(null, first.diskCacheKey)
        }
    }

    @Test fun publicAndRedirectedPostersIsolateCredentialsAndCheckDestinationPath() = runBlocking {
        Fixture().use { fixture ->
            val public = posterRequest(fixture.other + "/public", fixture.origin,
                mapOf("Cookie" to "caller=synthetic-private", "Referer" to fixture.origin))
            fixture.cookie("poster-session=synthetic-one; Secure; Path=/; Max-Age=600")
            success(fixture.loader.execute(public))
            success(fixture.loader.execute(posterRequest(fixture.origin + "/cross", fixture.origin,
                mapOf("Authorization" to "Fixture synthetic-private", "X-Image-Control" to "expected"))))
            assertTrue(fixture.crossOriginClean)
            assertTrue(fixture.returnOriginClean)
            fixture.cookie("poster-session=; Secure; Path=/; Max-Age=0")
            fixture.cookie("poster-session=synthetic-one; Secure; Path=/protected; Max-Age=600")
            success(fixture.loader.execute(posterRequest(fixture.origin + "/same", fixture.origin,
                mapOf("X-Image-Control" to "expected"))))
            assertEquals(listOf("first"), fixture.protectedRequests.toList())
            val unscoped = posterRequest(fixture.origin + "/protected", fixture.other)
            assertIs<ErrorResult>(fixture.loader.execute(unscoped))
            assertEquals("missing", fixture.protectedRequests.last())
        }
    }

    private fun success(result: coil3.request.ImageResult): SuccessResult {
        if (result is ErrorResult) throw AssertionError("Expected a decoded poster", result.throwable)
        return assertIs<SuccessResult>(result)
    }

    // The shared module has no Skiko platform runtime. The native GUI smoke uses the default decoder.
    private class TestPngDecoder(private val source: coil3.decode.ImageSource) : Decoder {
        override suspend fun decode(): DecodeResult {
            check(source.source().readByteArray().contentEquals(fixturePng))
            return DecodeResult(object : Image {
                override val width = 2
                override val height = 2
                override val size = width.toLong() * height * 4
                override val shareable = true
                override fun draw(canvas: Canvas) = error("Headless image")
            }, isSampled = false)
        }
    }

    private class Fixture : AutoCloseable {
        private val jar = CookieManager.getInstance()
        private val directory = Files.createTempDirectory("poster-fixture-").toFile()
        private val tls = makeTls()
        private val first = server("127.0.0.1")
        private val second = server("127.0.0.1")
        val origin = "https://127.0.0.1:${first.address.port}"
        val other = "https://127.0.0.1:${second.address.port}"
        private val client = HttpClient(Java) { followRedirects = false; engine { config { sslContext(tls) } } }
        val loader = ImageLoader.Builder(PlatformContext.INSTANCE)
            .diskCache { DiskCache.Builder().directory(directory.resolve("coil-cache").toOkioPath()).build() }
            .components {
                add(posterNetworkFetcher { client.asNetworkClient() })
                add(Decoder.Factory { result, _, _ ->
                    if (result.mimeType != "image/png") null else TestPngDecoder(result.source)
                })
            }.build()
        val protectedRequests = java.util.concurrent.CopyOnWriteArrayList<String>()
        @Volatile var crossOriginClean = false
        @Volatile var returnOriginClean = false

        init {
            jar.removeAllCookies(null)
            first.start()
            second.start()
        }

        fun cookie(header: String) = jar.setCookie(origin, header)

        private fun server(host: String): HttpsServer = HttpsServer.create(InetSocketAddress(host, 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(tls)
            createContext("/") { exchange ->
                exchange.use {
                    val headers = exchange.requestHeaders
                    val cookie = headers.getFirst("Cookie")
                    val clean = cookie == null && headers.getFirst("Authorization") == null &&
                        headers.getFirst("X-Image-Control") == null
                    var code = 200
                    when (exchange.requestURI.path) {
                        "/protected" -> {
                            val state = when (cookie) {
                                "poster-session=synthetic-one" -> "first"
                                "poster-session=synthetic-two" -> "second"
                                else -> "missing"
                            }
                            protectedRequests.add(state)
                            if (state == "missing" || headers.getFirst("X-Image-Control") != "expected") code = 401
                        }
                        "/same", "/cross", "/return-to-site" -> {
                            if (exchange.requestURI.path == "/return-to-site") crossOriginClean = clean
                            exchange.responseHeaders.set("Location", when (exchange.requestURI.path) {
                                "/same" -> "/protected"
                                "/cross" -> other + "/return-to-site"
                                else -> origin + "/return"
                            })
                            code = 302
                        }
                        "/return" -> { returnOriginClean = clean; if (!clean) code = 403 }
                        "/public" -> if (!clean || headers.getFirst("Referer") != origin) code = 403
                        else -> code = 404
                    }
                    if (code == 200) {
                        exchange.responseHeaders.set("Content-Type", "image/png")
                        exchange.sendResponseHeaders(code, fixturePng.size.toLong())
                        exchange.responseBody.write(fixturePng)
                    } else exchange.sendResponseHeaders(code, -1)
                }
            }
        }

        private fun makeTls(): SSLContext {
            val file = File(directory, "fixture.p12")
            val password = "fixture-pass"
            val executable = if (System.getProperty("os.name").startsWith("Windows")) "keytool.exe" else "keytool"
            val keytool = File(System.getProperty("java.home"), "bin/$executable")
            val child = ProcessBuilder(keytool.absolutePath, "-genkeypair", "-alias", "fixture", "-keyalg", "RSA",
                "-dname", "CN=poster fixture", "-ext", "SAN=ip:127.0.0.1", "-validity", "2",
                "-storetype", "PKCS12", "-keystore", file.absolutePath, "-storepass", password)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            try { check(child.waitFor(20, TimeUnit.SECONDS) && child.exitValue() == 0) }
            finally { if (child.isAlive) child.destroyForcibly() }
            val keys = KeyStore.getInstance(file, password.toCharArray())
            val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(keys, password.toCharArray())
            }
            val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(keys) }
            return SSLContext.getInstance("TLS").apply { init(km.keyManagers, tm.trustManagers, null) }
        }

        override fun close() {
            loader.diskCache?.shutdown()
            loader.shutdown()
            client.close()
            first.stop(0)
            second.stop(0)
            jar.removeAllCookies(null)
            check(directory.deleteRecursively())
        }
    }
    private companion object {
        val fixturePng = java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAEElEQVR4nGP4z8AARAwQCgAf7gP9i18U1AAAAABJRU5ErkJggg==")
    }

}
