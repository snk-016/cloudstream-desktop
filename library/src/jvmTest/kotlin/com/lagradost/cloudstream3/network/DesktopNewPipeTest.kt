package com.lagradost.cloudstream3.network

import com.sun.net.httpserver.HttpServer
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

class DesktopNewPipeTest {
    @Test
    fun registersDownloaderForPublishedExtractorApi() = withDownloader { _ ->
        assertIs<DesktopNewPipeDownloader>(NewPipe.getDownloader())
        assertEquals("Big Buck Bunny", ServiceList.YouTube.getSearchExtractor("Big Buck Bunny").searchString)
    }

    @Test
    fun preservesRequestsAndReturnsHttpResponses() = withDownloader { downloader ->
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/post") { exchange ->
            exchange.use {
                val request = it.requestBody.readBytes().decodeToString()
                val observed = listOf(it.requestMethod, it.requestHeaders.getFirst("User-Agent"),
                    it.requestHeaders["X-Test"]?.joinToString(","), request).joinToString(":")
                val body = observed.encodeToByteArray()
                it.responseHeaders.add("X-Response", "fixture")
                it.sendResponseHeaders(201, body.size.toLong())
                it.responseBody.write(body)
            }
        }
        server.createContext("/start") { exchange ->
            exchange.use {
                it.responseHeaders.add("Location", "/end")
                it.sendResponseHeaders(302, -1)
            }
        }
        server.createContext("/end") { exchange -> exchange.use { it.sendResponseHeaders(204, -1) } }
        server.createContext("/limited") { exchange -> exchange.use { it.sendResponseHeaders(429, -1) } }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val response = downloader.post(
                "$base/post",
                mapOf("User-Agent" to listOf("request-agent"), "X-Test" to listOf("a", "b")),
                "payload".encodeToByteArray(),
            )
            assertEquals(201, response.responseCode())
            assertEquals("POST:request-agent:a,b:payload", response.responseBody())
            assertEquals("fixture", response.getHeader("X-Response"))
            val redirected = downloader.head("$base/start")
            assertEquals(204, redirected.responseCode())
            assertEquals("$base/end", redirected.latestUrl())
            assertFailsWith<ReCaptchaException> { downloader.get("$base/limited") }
        } finally {
            server.stop(0)
        }
    }

    private fun withDownloader(test: (DesktopNewPipeDownloader) -> Unit) {
        val previous = NewPipe.getDownloader()
        val localization = NewPipe.getPreferredLocalization()
        val country = NewPipe.getPreferredContentCountry()
        DesktopNewPipe.initialize("test-agent")
        try {
            test(assertIs<DesktopNewPipeDownloader>(NewPipe.getDownloader()))
        } finally {
            NewPipe.init(previous, localization, country)
        }
    }
}
