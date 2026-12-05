// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.downloader

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.TvType
import com.lagradost.nicehttp.Requests
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.nio.file.Files
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient
import kotlin.test.assertContentEquals
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopDownloadEngineTest {

    private lateinit var tempDir: File
    private lateinit var fileService: DesktopDownloadFileService
    private lateinit var engine: DesktopDownloadEngine
    private var testServer: HttpServer? = null
    private var serverPort: Int = 0

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("cs_test_downloads_").toFile()
        fileService = DesktopDownloadFileService(baseDir = tempDir)
        engine = DesktopDownloadEngine(fileService = fileService, requestClient = Requests())
    }

    @After
    fun tearDown() {
        testServer?.stop(0)
        tempDir.deleteRecursively()
    }

    private fun startLocalServer(handler: (HttpExchange) -> Unit): String {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/", handler)
        server.executor = null
        server.start()
        testServer = server
        serverPort = server.address.port
        return "http://127.0.0.1:$serverPort"
    }

    @Test
    fun verifiesTlsAndFollowsTrustedRedirectWithDownloadHeaders() = runBlocking {
        val password = "synthetic-fixture"
        val ca = File(tempDir, "ca.p12")
        val certificate = File(tempDir, "ca.cer")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").let {
            if (it.isFile) it else File(it.parentFile, "keytool.exe")
        }
        fun key(vararg arguments: String) {
            val command = ProcessBuilder(listOf(keytool.absolutePath) + arguments +
                listOf("-storepass", password, "-noprompt")).redirectErrorStream(true).start()
            try {
                assertTrue(command.waitFor(20, TimeUnit.SECONDS), "Fixture keytool timed out")
                assertEquals(0, command.exitValue(), command.inputStream.bufferedReader().use { it.readText() })
            } finally {
                if (command.isAlive) command.destroyForcibly()
            }
        }
        key("-genkeypair", "-alias", "ca", "-dname", "CN=Download Fixture CA", "-keyalg", "RSA",
            "-ext", "bc=ca:true", "-validity", "30", "-keystore", ca.path)
        key("-exportcert", "-alias", "ca", "-keystore", ca.path, "-file", certificate.path)

        fun makeServerKey(alias: String, issuance: List<String>): SSLContext {
            val bundle = File(tempDir, "$alias.p12")
            val csr = File(tempDir, "$alias.csr")
            val signed = File(tempDir, "$alias.cer")
            key("-genkeypair", "-alias", alias, "-dname", "CN=127.0.0.1", "-keyalg", "RSA",
                "-keystore", bundle.path)
            key("-certreq", "-alias", alias, "-keystore", bundle.path, "-file", csr.path)
            key("-gencert", "-alias", "ca", "-keystore", ca.path, "-infile", csr.path, "-outfile",
                signed.path, "-ext", "san=ip:127.0.0.1", *issuance.toTypedArray())
            key("-importcert", "-alias", "ca", "-keystore", bundle.path, "-file", certificate.path)
            key("-importcert", "-alias", alias, "-keystore", bundle.path, "-file", signed.path)
            val store = KeyStore.getInstance("PKCS12")
            bundle.inputStream().use { store.load(it, password.toCharArray()) }
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            keys.init(store, password.toCharArray())
            return SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        }

        val trustStore = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            val root = certificate.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
            setCertificateEntry("fixture", root)
        }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trustStore) }
            .trustManagers.single() as X509TrustManager
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        val client = Requests(OkHttpClient.Builder().sslSocketFactory(tls.socketFactory, trust).build())
        val trustedEngine = DesktopDownloadEngine(fileService, client)
        val payload = ByteArray(65536) { it.toByte() }
        val authenticated = AtomicInteger()
        val headers = mapOf("Authorization" to "Bearer synthetic", "Cookie" to "fixture=synthetic",
            "Origin" to "https://fixture.invalid")

        fun server(context: SSLContext): HttpsServer {
            val server = HttpsServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            server.httpsConfigurator = HttpsConfigurator(context)
            server.createContext("/") { exchange ->
                exchange.use {
                    when {
                        headers.any { (name, value) -> exchange.requestHeaders.getFirst(name) != value } ->
                            exchange.sendResponseHeaders(403, -1)
                        exchange.requestURI.path == "/redirect" -> {
                            exchange.responseHeaders.set("Location", "/media")
                            exchange.sendResponseHeaders(302, -1)
                        }
                        exchange.requestMethod == "HEAD" -> {
                            exchange.responseHeaders.set("Content-Length", payload.size.toString())
                            exchange.responseHeaders.set("Accept-Ranges", "bytes")
                            exchange.sendResponseHeaders(200, -1)
                        }
                        else -> {
                            authenticated.incrementAndGet()
                            exchange.sendResponseHeaders(200, payload.size.toLong())
                            exchange.responseBody.write(payload)
                        }
                    }
                }
            }
            server.start()
            return server
        }

        suspend fun download(driver: DesktopDownloadEngine, url: String, case: String, expected: Boolean) {
            val dest = File(tempDir, "$case.mp4")
            val link = ExtractorLink("fixture", "TLS fixture", url, "", 0, type = ExtractorLinkType.VIDEO, headers = headers)
            val result = driver.downloadDirect(link, dest)
            assertEquals(expected, result.success, "$case: ${result.errorReason}")
            if (expected) {
                assertContentEquals(payload, dest.readBytes())
                assertFalse(fileService.getPartFile(dest).exists())
            } else assertFalse(dest.exists())
        }

        val valid = server(makeServerKey("valid", listOf("-validity", "7")))
        try {
            download(trustedEngine, "https://127.0.0.1:${valid.address.port}/redirect", "trusted", true)
            download(engine, "https://127.0.0.1:${valid.address.port}/media", "untrusted", false)
            download(trustedEngine, "https://localhost:${valid.address.port}/media", "hostname-mismatch", false)
        } finally { valid.stop(0) }

        val expired = server(makeServerKey("expired", listOf("-startdate", "2020/01/01 00:00:00", "-validity", "1")))
        try {
            download(trustedEngine, "https://127.0.0.1:${expired.address.port}/media", "expired", false)
        } finally { expired.stop(0) }
        assertEquals(1, authenticated.get(), "Only the trusted endpoint should receive a media GET")
    }

    // --------------------------------------------------------------------------------------
    // 1. Successful Direct Download
    // --------------------------------------------------------------------------------------
    @Test
    fun testSuccessfulDirectDownload() = runBlocking {
        val payload = "Hello CloudStream Desktop JVM Download Engine!".toByteArray()
        val serverUrl = startLocalServer { exchange ->
            if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
                exchange.responseHeaders.set("Content-Length", payload.size.toString())
                exchange.responseHeaders.set("Accept-Ranges", "bytes")
                exchange.sendResponseHeaders(200, -1)
            } else {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.write(payload)
                exchange.responseBody.close()
            }
        }

        val destination = fileService.resolveDestinationFile("Movies/Test", "test_success.mp4")
        val link = ExtractorLink(
            source = "TestProvider",
            name = "Test Link",
            url = "$serverUrl/video.mp4",
            referer = "$serverUrl/home",
            quality = 1080,
            type = ExtractorLinkType.VIDEO
        )

        val result = engine.downloadDirect(link, destination)
        println("DEBUG RESULT: success=${result.success}, errorReason=${result.errorReason}, downloaded=${result.bytesDownloaded}, total=${result.totalBytes}")
        assertTrue(result.success, "Download should succeed")
        assertTrue(destination.exists(), "Destination file must exist")
        assertEquals(payload.size.toLong(), destination.length())
        assertEquals(String(payload), destination.readText())
        assertFalse(fileService.getPartFile(destination).exists(), "Part file must be cleaned up")
    }

    // --------------------------------------------------------------------------------------
    // 2. Range Support & Multi-part Chunk Assembly
    // --------------------------------------------------------------------------------------
    @Test
    fun testRangeSupportedDownloadAndDataIntegrity() = runBlocking {
        // Create 128 KiB test payload with deterministic pattern
        val payload = ByteArray(128 * 1024) { idx -> (idx % 251).toByte() }

        val serverUrl = startLocalServer { exchange ->
            val rangeHeader = exchange.requestHeaders.getFirst("Range")
            if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
                exchange.responseHeaders.set("Content-Length", payload.size.toString())
                exchange.responseHeaders.set("Accept-Ranges", "bytes")
                exchange.sendResponseHeaders(200, -1)
            } else if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                val rangeVal = rangeHeader.removePrefix("bytes=")
                val parts = rangeVal.split('-')
                val start = parts[0].toInt()
                val end = if (parts.size > 1 && parts[1].isNotBlank()) parts[1].toInt() else payload.size - 1

                val sliceLength = (end - start + 1)
                exchange.responseHeaders.set("Content-Range", "bytes $start-$end/${payload.size}")
                exchange.responseHeaders.set("Content-Length", sliceLength.toString())
                exchange.sendResponseHeaders(206, sliceLength.toLong())
                exchange.responseBody.write(payload, start, sliceLength)
                exchange.responseBody.close()
            } else {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.write(payload)
                exchange.responseBody.close()
            }
        }

        val destination = fileService.resolveDestinationFile("Movies/Test", "test_range.mp4")
        val link = ExtractorLink(
            source = "TestProvider",
            name = "Test Range Link",
            url = "$serverUrl/video.mp4",
            referer = "",
            quality = 1080,
            type = ExtractorLinkType.VIDEO
        )

        val result = engine.downloadDirect(link, destination)
        assertTrue(result.success, "Range download should succeed")
        assertEquals(payload.size.toLong(), destination.length())
        assertTrue(payload.contentEquals(destination.readBytes()), "Downloaded bytes must match source payload exactly")
    }

    // --------------------------------------------------------------------------------------
    // 3. Interrupted and Resumed Download
    // --------------------------------------------------------------------------------------
    @Test
    fun testInterruptedAndResumedDownload() = runBlocking {
        val payload = ByteArray(64 * 1024) { idx -> (idx % 127).toByte() }
        val halfSize = payload.size / 2
        val secondHalfRequested = AtomicBoolean(false)

        val serverUrl = startLocalServer { exchange ->
            val rangeHeader = exchange.requestHeaders.getFirst("Range")
            if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
                exchange.responseHeaders.set("Content-Length", payload.size.toString())
                exchange.responseHeaders.set("Accept-Ranges", "bytes")
                exchange.responseHeaders.set("ETag", "\"test-etag-123\"")
                exchange.sendResponseHeaders(200, -1)
            } else if (rangeHeader != null && rangeHeader.startsWith("bytes=$halfSize-")) {
                secondHalfRequested.set(true)
                val remaining = payload.size - halfSize
                exchange.responseHeaders.set("Content-Range", "bytes $halfSize-${payload.size - 1}/${payload.size}")
                exchange.responseHeaders.set("Content-Length", remaining.toString())
                exchange.sendResponseHeaders(206, remaining.toLong())
                exchange.responseBody.write(payload, halfSize, remaining)
                exchange.responseBody.close()
            } else {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.write(payload)
                exchange.responseBody.close()
            }
        }

        val destination = fileService.resolveDestinationFile("Movies/Test", "test_resume.mp4")
        val partFile = fileService.getPartFile(destination)

        // Simulate an existing interrupted .part file with the first half of bytes
        partFile.parentFile.mkdirs()
        partFile.outputStream().use { it.write(payload, 0, halfSize) }

        fileService.writePartMetadata(
            destination,
            DesktopDownloadFileService.PartMetadata(
                url = "$serverUrl/video.mp4",
                totalBytes = payload.size.toLong(),
                eTag = "\"test-etag-123\""
            )
        )

        val link = ExtractorLink(
            source = "TestProvider",
            name = "Test Resume Link",
            url = "$serverUrl/video.mp4",
            referer = "",
            quality = 1080,
            type = ExtractorLinkType.VIDEO
        )

        val result = engine.downloadDirect(link, destination)
        assertTrue(result.success, "Resumed download should succeed")
        assertTrue(secondHalfRequested.get(), "Server must receive request starting from halfSize byte offset")
        assertEquals(payload.size.toLong(), destination.length())
        assertTrue(payload.contentEquals(destination.readBytes()), "Assembled file must match full payload")
    }

    // --------------------------------------------------------------------------------------
    // 4. Server Without Range Support (Single Connection Fallback)
    // --------------------------------------------------------------------------------------
    @Test
    fun testRangeProbeClosesFullResponseBeforeFallback() = runBlocking {
        val payload = ByteArray(16 * 1024 * 1024) { (it % 251).toByte() }
        val probes = AtomicInteger()
        val downloads = AtomicInteger()
        val serverUrl = startLocalServer { exchange ->
            exchange.use {
                if (exchange.requestMethod == "HEAD") {
                    exchange.responseHeaders.set("Content-Length", payload.size.toString())
                    exchange.sendResponseHeaders(200, -1)
                } else {
                    val isProbe = exchange.requestHeaders.getFirst("Range") == "bytes=0-1023"
                    if (isProbe) probes.incrementAndGet() else downloads.incrementAndGet()
                    exchange.sendResponseHeaders(200, payload.size.toLong())
                    try {
                        exchange.responseBody.write(payload)
                    } catch (error: IOException) {
                        if (!isProbe) throw error
                    }
                }
            }
        }
        val destination = fileService.resolveDestinationFile("Movies/Test", "ignored_range.mp4")
        val link = ExtractorLink(
            source = "TestProvider",
            name = "Full response to range probe",
            url = "$serverUrl/video.mp4",
            referer = "",
            quality = 720,
            type = ExtractorLinkType.VIDEO
        )

        val result = withTimeout(10_000) { engine.downloadDirect(link, destination) }

        assertTrue(result.success, result.errorReason)
        assertEquals(1, probes.get())
        assertEquals(1, downloads.get())
        assertTrue(payload.contentEquals(destination.readBytes()))
        assertFalse(fileService.getPartFile(destination).exists())
    }

    @Test
    fun testServerWithoutRangeSupportFallback() = runBlocking {
        val payload = "Single stream data without range support".toByteArray()
        val serverUrl = startLocalServer { exchange ->
            if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
                exchange.responseHeaders.set("Content-Length", payload.size.toString())
                exchange.responseHeaders.set("Accept-Ranges", "none")
                exchange.sendResponseHeaders(200, -1)
            } else {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.write(payload)
                exchange.responseBody.close()
            }
        }

        val destination = fileService.resolveDestinationFile("Movies/Test", "test_norange.mp4")
        val link = ExtractorLink(
            source = "TestProvider",
            name = "Test No Range Link",
            url = "$serverUrl/video.mp4",
            referer = "",
            quality = 1080,
            type = ExtractorLinkType.VIDEO
        )

        val result = engine.downloadDirect(link, destination)
        assertTrue(result.success, "Should fall back and succeed on single-connection stream")
        assertEquals(payload.size.toLong(), destination.length())
        assertEquals(String(payload), destination.readText())
    }

    // --------------------------------------------------------------------------------------
    // 5. Changed ETag or Last-Modified Resets Stale Resume
    // --------------------------------------------------------------------------------------
    @Test
    fun testChangedETagResetsStaleResume() = runBlocking {
        val newPayload = "Completely new file content after server updated".toByteArray()
        val serverUrl = startLocalServer { exchange ->
            if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
                exchange.responseHeaders.set("Content-Length", newPayload.size.toString())
                exchange.responseHeaders.set("Accept-Ranges", "bytes")
                exchange.responseHeaders.set("ETag", "\"new-etag-456\"")
                exchange.sendResponseHeaders(200, -1)
            } else {
                exchange.sendResponseHeaders(200, newPayload.size.toLong())
                exchange.responseBody.write(newPayload)
                exchange.responseBody.close()
            }
        }

        val destination = fileService.resolveDestinationFile("Movies/Test", "test_etag.mp4")
        val partFile = fileService.getPartFile(destination)

        // Stale partial file with OLD ETag
        partFile.parentFile.mkdirs()
        partFile.writeText("Corrupted old partial data")
        fileService.writePartMetadata(
            destination,
            DesktopDownloadFileService.PartMetadata(
                url = "$serverUrl/video.mp4",
                totalBytes = 1000L,
                eTag = "\"old-stale-etag-000\""
            )
        )

        val link = ExtractorLink(
            source = "TestProvider",
            name = "Test ETag Link",
            url = "$serverUrl/video.mp4",
            referer = "",
            quality = 1080,
            type = ExtractorLinkType.VIDEO
        )

        val result = engine.downloadDirect(link, destination)
        assertTrue(result.success, "Should detect stale ETag, reset, and successfully download new content")
        assertEquals(newPayload.size.toLong(), destination.length())
        assertEquals(String(newPayload), destination.readText())
    }

    // --------------------------------------------------------------------------------------
    // 6. HTTP Error Handling (404, 500)
    // --------------------------------------------------------------------------------------
    @Test
    fun testHttpErrorHandling() = runBlocking {
        val serverUrl = startLocalServer { exchange ->
            exchange.sendResponseHeaders(404, 0)
            exchange.responseBody.close()
        }

        val destination = fileService.resolveDestinationFile("Movies/Test", "test_404.mp4")
        val link = ExtractorLink(
            source = "TestProvider",
            name = "Dead Link",
            url = "$serverUrl/not_found.mp4",
            referer = "",
            quality = 1080,
            type = ExtractorLinkType.VIDEO
        )

        val result = engine.downloadDirect(link, destination)
        assertFalse(result.success, "Download must fail on 404")
        assertNotNull(result.errorReason)
        assertFalse(destination.exists(), "Final file must not be created on error")
    }

    // --------------------------------------------------------------------------------------
    // 7. Multi-Mirror Failover Across ExtractorLinks
    // --------------------------------------------------------------------------------------
    @Test
    fun testMultiMirrorFailover() = runBlocking {
        val mirror2Payload = "Payload from backup mirror 2".toByteArray()
        val serverUrl = startLocalServer { exchange ->
            if (exchange.requestURI.path.contains("mirror1")) {
                // Mirror 1 fails with 500 error
                exchange.sendResponseHeaders(500, 0)
                exchange.responseBody.close()
            } else {
                // Mirror 2 succeeds
                if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
                    exchange.responseHeaders.set("Content-Length", mirror2Payload.size.toString())
                    exchange.sendResponseHeaders(200, -1)
                } else {
                    exchange.sendResponseHeaders(200, mirror2Payload.size.toLong())
                    exchange.responseBody.write(mirror2Payload)
                    exchange.responseBody.close()
                }
            }
        }

        val destination = fileService.resolveDestinationFile("Movies/Test", "test_failover.mp4")
        val mirror1 = ExtractorLink(
            source = "Mirror1",
            name = "Bad Mirror 1",
            url = "$serverUrl/mirror1.mp4",
            referer = "$serverUrl/ref1",
            quality = 1080,
            type = ExtractorLinkType.VIDEO
        )
        val mirror2 = ExtractorLink(
            source = "Mirror2",
            name = "Good Mirror 2",
            url = "$serverUrl/mirror2.mp4",
            referer = "$serverUrl/ref2",
            quality = 1080,
            type = ExtractorLinkType.VIDEO
        )

        val result = engine.download(listOf(mirror1, mirror2), destination)
        assertTrue(result.success, "Should fail over to mirror 2 and succeed")
        assertEquals(1, result.mirrorUsedIndex, "Should indicate mirror at index 1 was used")
        assertEquals(String(mirror2Payload), destination.readText())
    }

    // --------------------------------------------------------------------------------------
    // 8. Cancellation Without Corrupting Final Destination
    // --------------------------------------------------------------------------------------
    @Test
    fun testCancellation() = runBlocking {
        val isCancelled = AtomicBoolean(false)
        val serverUrl = startLocalServer { exchange ->
            exchange.sendResponseHeaders(200, 5000000L)
            // Stream slowly
            val chunk = ByteArray(1024) { 1 }
            for (i in 0 until 50) {
                exchange.responseBody.write(chunk)
                exchange.responseBody.flush()
                Thread.sleep(50)
            }
            exchange.responseBody.close()
        }

        val destination = fileService.resolveDestinationFile("Movies/Test", "test_cancelled.mp4")
        val link = ExtractorLink(
            source = "TestProvider",
            name = "Slow Stream",
            url = "$serverUrl/slow.mp4",
            referer = "",
            quality = 1080,
            type = ExtractorLinkType.VIDEO
        )

        // Trigger cancellation after 150ms
        val cancelJob = launch {
            delay(150)
            isCancelled.set(true)
        }

        val result = engine.downloadDirect(link, destination, isCancelled = { isCancelled.get() })
        cancelJob.join()

        assertFalse(result.success, "Result must report failure on cancel")
        assertTrue(result.isCancelled, "isCancelled flag must be true")
        assertFalse(destination.exists(), "Final destination file must never be created when cancelled")
    }

    // --------------------------------------------------------------------------------------
    // 9. Windows Filename Sanitization & Device Name Safety
    // --------------------------------------------------------------------------------------
    @Test
    fun testWindowsFilenameSanitization() {
        // Reserved illegal characters: | \ ? * < " : > + [ ] / '
        val dirty = "Movie: The Return of *Super* [HD] <2026>? | Special / Edition.mp4"
        val clean = fileService.sanitizeFilename(dirty)
        assertFalse(clean.contains(':'))
        assertFalse(clean.contains('*'))
        assertFalse(clean.contains('<'))
        assertFalse(clean.contains('>'))
        assertFalse(clean.contains('?'))
        assertFalse(clean.contains('|'))
        assertFalse(clean.contains('/'))

        // Windows reserved device names: CON, PRN, AUX, NUL, COM1-9, LPT1-9
        assertEquals("cs_con.mp4", fileService.sanitizeFilename("con.mp4"))
        assertEquals("cs_CON", fileService.sanitizeFilename("CON"))
        assertEquals("cs_aux.mkv", fileService.sanitizeFilename("aux.mkv"))
        assertEquals("cs_NUL.avi", fileService.sanitizeFilename("NUL.avi"))
        assertEquals("cs_com1.mp4", fileService.sanitizeFilename("com1.mp4"))
        assertEquals("cs_LPT3.mp4", fileService.sanitizeFilename("LPT3.mp4"))

        // Trailing periods and spaces (forbidden by Windows)
        assertEquals("Filename", fileService.sanitizeFilename("Filename. . ."))
        assertEquals("Folder Name", fileService.sanitizeFilename("Folder Name   "))
    }

    // --------------------------------------------------------------------------------------
    // 10. Path Traversal Protection
    // --------------------------------------------------------------------------------------
    @Test(expected = SecurityException::class)
    fun testPathTraversalRejection() {
        fileService.resolveDestinationFile("../../System32", "evil.exe")
    }

    @Test(expected = SecurityException::class)
    fun testPathTraversalWithBackslashes() {
        fileService.resolveDestinationFile("..\\..\\Windows", "hack.dll")
    }

    // --------------------------------------------------------------------------------------
    // 11. Sensitive Header Scrubbing
    // --------------------------------------------------------------------------------------
    @Test
    fun testSensitiveHeadersScrubbed() {
        val headers = mapOf(
            "User-Agent" to "TestAgent/1.0",
            "Cookie" to "session=secret_token_12345",
            "Authorization" to "Bearer abcdef98765",
            "Referer" to "https://provider.example/watch"
        )

        val scrubbed = engine.sanitizeHeadersForLogging(headers)
        assertEquals("TestAgent/1.0", scrubbed["User-Agent"])
        assertEquals("https://provider.example/watch", scrubbed["Referer"])
        assertEquals("[REDACTED]", scrubbed["Cookie"])
        assertEquals("[REDACTED]", scrubbed["Authorization"])
    }

    // --------------------------------------------------------------------------------------
    // 12. Insufficient Disk Space Simulation
    // --------------------------------------------------------------------------------------
    @Test
    fun testInsufficientDiskSpaceSimulation() = runBlocking {
        val tightFileService = object : DesktopDownloadFileService(baseDir = tempDir) {
            override fun checkDiskSpace(requiredBytes: Long, targetFile: File): Boolean {
                return false
            }
        }
        val tightEngine = DesktopDownloadEngine(fileService = tightFileService, requestClient = Requests())

        val payload = "TestData".toByteArray()
        val serverUrl = startLocalServer { exchange ->
            if (exchange.requestMethod.equals("HEAD", ignoreCase = true)) {
                exchange.responseHeaders.set("Content-Length", payload.size.toString())
                exchange.sendResponseHeaders(200, -1)
            } else {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.write(payload)
                exchange.responseBody.close()
            }
        }

        val destination = tightFileService.resolveDestinationFile("Movies/Test", "test_tight.mp4")
        val link = ExtractorLink(
            source = "TestProvider",
            name = "Test",
            url = "$serverUrl/video.mp4",
            referer = "",
            quality = 1080,
            type = ExtractorLinkType.VIDEO
        )

        val result = tightEngine.downloadDirect(link, destination)
        assertFalse(result.success, "Download must fail when disk space is insufficient")
        assertTrue(result.isInsufficientDiskSpace, "Result must flag isInsufficientDiskSpace")
        assertFalse(destination.exists(), "Final destination must not be created")
    }

    // --------------------------------------------------------------------------------------
    // 13. HLS Multi-Segment Download & Assembly
    // --------------------------------------------------------------------------------------
    @Test
    fun testHlsDownload() = runBlocking {
        // Prepare 2 TS segments (valid TS packets begin with 0x47 sync byte)
        val seg0 = ByteArray(188) { idx -> if (idx == 0) 0x47 else (idx % 120 + 1).toByte() }
        val seg1 = ByteArray(188) { idx -> if (idx == 0) 0x47 else (idx % 120 + 2).toByte() }

        val serverUrl = startLocalServer { exchange ->
            val path = exchange.requestURI.path
            when {
                path.endsWith(".m3u8") -> {
                    val m3u8 = """
                        #EXTM3U
                        #EXT-X-VERSION:3
                        #EXT-X-TARGETDURATION:10
                        #EXTINF:10.0,
                        seg0.ts
                        #EXTINF:10.0,
                        seg1.ts
                        #EXT-X-ENDLIST
                    """.trimIndent()
                    exchange.responseHeaders.set("Content-Type", "application/vnd.apple.mpegurl")
                    exchange.sendResponseHeaders(200, m3u8.length.toLong())
                    exchange.responseBody.write(m3u8.toByteArray())
                    exchange.responseBody.close()
                }
                path.endsWith("seg0.ts") -> {
                    exchange.sendResponseHeaders(200, seg0.size.toLong())
                    exchange.responseBody.write(seg0)
                    exchange.responseBody.close()
                }
                path.endsWith("seg1.ts") -> {
                    exchange.sendResponseHeaders(200, seg1.size.toLong())
                    exchange.responseBody.write(seg1)
                    exchange.responseBody.close()
                }
                else -> {
                    exchange.sendResponseHeaders(404, 0)
                    exchange.responseBody.close()
                }
            }
        }

        val destination = fileService.resolveDestinationFile("Movies/Test", "test_hls.mp4")
        val link = ExtractorLink(
            source = "TestHlsProvider",
            name = "Test HLS",
            url = "$serverUrl/playlist.m3u8",
            referer = "",
            quality = 1080,
            type = ExtractorLinkType.M3U8
        )

        val result = engine.downloadHls(link, destination)
        assertTrue(result.success, "HLS download should succeed: ${result.errorReason}")
        assertTrue(destination.exists(), "Destination file must exist")
        assertEquals((seg0.size + seg1.size).toLong(), destination.length())
        val combined = destination.readBytes()
        assertTrue(combined.sliceArray(0 until 188).contentEquals(seg0), "Segment 0 must match")
        assertTrue(combined.sliceArray(188 until 376).contentEquals(seg1), "Segment 1 must match")
    }
}
