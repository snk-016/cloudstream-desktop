package com.lagradost.cloudstream4.player

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.Call
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Serves a single resource or a closed graph of HLS resources. Each HTTP request starts again at the original URL. */
internal class ProgressivePlaybackRelay private constructor(
    private val upstream: HttpUrl,
    private val headers: Map<String, String>,
    private val cookies: (String) -> String,
    private val lifetime: Duration,
    private val client: OkHttpClient,
    private val subtitle: Boolean,
    hls: Boolean
) : Closeable {
    private val token = "/media/" + Base64.getUrlEncoder().withoutPadding().encodeToString(
        ByteArray(32).also(random::nextBytes)
    )
    private val route = token + if (hls) ".m3u8" else ""
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 16)
    private val authority = "127.0.0.1:${server.address.port}"
    private val routes = if (hls) HlsRoutes("http://$authority") else null
    val url: String = "http://$authority$route"
    private val closed = AtomicBoolean()

    @Volatile internal var hlsActivity: Long? = if (routes != null) System.nanoTime() else null
        private set
    @Volatile private var interrupted = false
    @Volatile internal var accessDenied = false
        private set
    @Volatile internal var failure: PlaybackFailure? = null
        private set

    // Observe upstream operations only. A player closing its local socket is not a network failure.
    private inline fun <T> upstreamRead(block: () -> T): T = try {
        block()
    } catch (error: IOException) {
        if (!closed.get() && !interrupted && !subtitle && failure !in setOf(PlaybackFailure.HLS, PlaybackFailure.ENCRYPTION))
            failure = upstreamFailure(error)
        throw error
    }

    private val active = ConcurrentHashMap.newKeySet<Call>()
    private val expiresAt = System.nanoTime() + lifetime.toNanos()
    private val workers = ThreadPoolExecutor(
        4, 4, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(16),
        { task -> Thread(task, "CS-Playback-Relay").apply { isDaemon = true } }
    )
    private var expiration: ScheduledFuture<*>? = null

    private fun start() {
        server.executor = workers
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
        expiration = timer.schedule({ close() }, lifetime.toNanos(), TimeUnit.NANOSECONDS)
    }

    private fun handle(exchange: HttpExchange) {
        try {
            val validRoute = MessageDigest.isEqual(route.toByteArray(), exchange.requestURI.rawPath.orEmpty().toByteArray())
            val resource = if (validRoute) null else routes?.lookup(exchange.requestURI.rawPath.orEmpty())
            if (closed.get() || System.nanoTime() - expiresAt >= 0 || (!validRoute && resource == null) ||
                exchange.requestURI.rawQuery != null || exchange.requestURI.isAbsolute ||
                exchange.requestHeaders["Host"] != listOf(authority) ||
                exchange.requestHeaders.containsKey("Origin")
            ) {
                exchange.sendResponseHeaders(404, -1)
                return
            }
            val method = exchange.requestMethod
            if (method != "GET" && method != "HEAD") {
                exchange.responseHeaders.set("Allow", "GET, HEAD")
                exchange.sendResponseHeaders(405, -1)
                return
            }
            val ranges = exchange.requestHeaders["Range"].orEmpty()
            val range = ranges.singleOrNull()
            val requested = range?.let(ByteRange::parse)
            if (ranges.isNotEmpty() && requested == null) {
                exchange.sendResponseHeaders(400, -1)
                return
            }
            serve(exchange, method, range, requested, resource)
        } catch (_: IOException) {
            fail(exchange)
        } catch (_: IllegalArgumentException) {
            fail(exchange)
        } finally {
            exchange.close()
        }
    }

    private fun serve(exchange: HttpExchange, method: String, range: String?, requested: ByteRange?, resource: HlsRoutes.Resource?) {
            fetch(exchange, method, range, requested, resource)
    }

    private fun fetch(exchange: HttpExchange, method: String, range: String?, requested: ByteRange?,
                      resource: HlsRoutes.Resource?) {
        val playlist = routes != null && resource?.playlist != false
        var target = resource?.url ?: upstream
        var sendCredentials = resource?.credentials ?: true
        repeat(MAX_REDIRECTS + 1) { step ->
            // OkHttp can bypass Dns for numeric hosts, so validate those before opening a connection.
            if (client === productionClient && isNumericHost(target.host) &&
                !isPublicAddress(InetAddress.getByName(target.host))) {
                if (routes != null) failure = PlaybackFailure.HLS
                exchange.sendResponseHeaders(502, -1)
                return
            }
            val request = Request.Builder().url(target).method(if (playlist) "GET" else method, null)
                .header("Accept-Encoding", "identity")
            if (!playlist && range != null) request.header("Range", range)
            if (routes != null && (accessDenied || interrupted)) {
                exchange.sendResponseHeaders(if (accessDenied) 403 else 502, -1)
                return
            }
            if (sendCredentials) {
                headers.forEach { (name, value) -> request.header(name, value) }
                val cookie = cookies(target.toString())
                if (cookie.isNotEmpty()) request.header("Cookie", cookie)
            }
            val call = client.newCall(request.build())
            active.add(call)
            try {
                if (closed.get()) return
                upstreamRead { call.execute() }.use { response ->
                    if (routes == null || failure == PlaybackFailure.SERVICE && response.isSuccessful) failure = null
                    if (!subtitle && response.code in setOf(502, 503, 504) &&
                        failure != PlaybackFailure.HLS && failure != PlaybackFailure.ENCRYPTION
                    ) failure = PlaybackFailure.SERVICE
                    if (response.code !in redirects) {
                        if (playlist && response.code == 200) {
                            writePlaylist(exchange, response, routes, target, resource == null, sendCredentials)
                        } else if (playlist && response.code == 206) {
                            failure = PlaybackFailure.HLS
                            fail(exchange)
                        } else writeResponse(exchange, response, requested, resource)
                        return
                    }
                    val next = response.header("Location")?.let(target::resolve)
                        ?.takeIf { if (routes != null) HlsRoutes.valid(it) else isResourceUrl(it) }
                    if (next == null || step == MAX_REDIRECTS || (target.isHttps && !next.isHttps)) {
                        if (routes != null) failure = PlaybackFailure.HLS
                        exchange.sendResponseHeaders(502, -1)
                        return
                    }
                    // Once the chain leaves the original origin, every remaining hop is anonymous.
                    sendCredentials = sendCredentials && sameOrigin(upstream, next)
                    target = next
                }
            } finally {
                active.remove(call)
            }
        }
    }

    private fun writePlaylist(
        exchange: HttpExchange, response: Response, routes: HlsRoutes,
        target: HttpUrl, root: Boolean, sendCredentials: Boolean
    ) {
        val method = exchange.requestMethod
        try {
            val body = requireNotNull(response.body)
            if (!response.header("Content-Encoding", "identity").equals("identity", true))
                throw HlsRoutes.Rejected("CONTENT_ENCODING", 0)
            if (body.contentLength() > HlsRoutes.MAX_BYTES) throw HlsRoutes.Rejected("SIZE", 0)
            val bytes = upstreamRead {
                val source = body.source()
                if (source.request(HlsRoutes.MAX_BYTES + 1L)) throw HlsRoutes.Rejected("SIZE", 0)
                source.readByteArray()
            }
            val result = routes.rewrite(bytes, target, root, sendCredentials)
            exchange.responseHeaders.set("Content-Type", "application/vnd.apple.mpegurl")
            exchange.responseHeaders.set("Cache-Control", "no-store")
            exchange.responseHeaders.set("Content-Length", result.size.toString())
            exchange.sendResponseHeaders(200, if (method == "HEAD") -1 else result.size.toLong())
            if (method != "HEAD") exchange.responseBody.write(result)
        } catch (e: IllegalArgumentException) {
            failure = (e as? UnsupportedPlayback)?.reason ?: PlaybackFailure.HLS
            throw e
        } catch (e: java.nio.charset.CharacterCodingException) {
            failure = PlaybackFailure.HLS
            throw e
        }
    }

    // Aggregate timings only. Never record request URLs, headers or media bytes.
    private fun writeResponse(exchange: HttpExchange, upstreamResponse: Response, requested: ByteRange?,
                              resource: HlsRoutes.Resource?) {
        val status = upstreamResponse.code
        if (!subtitle && (status == 401 || status == 403)) accessDenied = true
        if (status == 416) {
            upstreamResponse.header("Content-Range")?.takeIf(unsatisfiedRange::matches)?.let {
                exchange.responseHeaders.set("Content-Range", it)
            }
            exchange.sendResponseHeaders(416, -1)
            return
        }
        val body = upstreamResponse.body
        if (status !in listOf(200, 206) || body == null ||
            upstreamResponse.header("Content-Encoding")?.equals("identity", ignoreCase = true) == false
        ) {
            exchange.sendResponseHeaders(502, -1)
            return
        }
        val contentRange = upstreamResponse.header("Content-Range")
        val headerLength = upstreamResponse.header("Content-Length")?.toLongOrNull()?.takeIf { it >= 0 }
        val length = if (status == 206) {
            val fields = contentRange?.let(partialRange::matchEntire)?.groupValues.orEmpty()
            val first = fields.getOrNull(1)?.toLongOrNull()
            val last = fields.getOrNull(2)?.toLongOrNull()
            val limit = fields.getOrNull(3)
            val total = limit?.toLongOrNull()
            if (first == null || last == null || last < first || last == Long.MAX_VALUE ||
                (limit != "*" && (total == null || last >= total)) ||
                requested?.matches(first, last, total) != true ||
                (headerLength != null && headerLength != last - first + 1)
            ) {
                exchange.sendResponseHeaders(502, -1)
                return
            }
            last - first + 1
        } else headerLength
        val type = upstreamResponse.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase()
        val accepted = if (subtitle) setOf("text/plain", "text/vtt", "application/x-subrip",
            "text/x-ssa", "text/x-ass", "application/octet-stream") else if (routes != null) mediaTypes + setOf("text/vtt", "video/iso.segment", "audio/iso.segment") else mediaTypes
        if ((type != null && type !in accepted) || isAdaptivePath(upstreamResponse.request.url.encodedPath)) {
            exchange.sendResponseHeaders(415, -1)
            return
        }
        val head = exchange.requestMethod == "HEAD"
        val source = body.source()
        // Count upstream body failures only. A seek can close the local writer at any time.
        fun <T> readMedia(block: () -> T): T = try {
            upstreamRead(block)
        } catch (error: IOException) {
            if (!closed.get() && resource != null && !resource.playlist &&
                resource.interruptedReads.incrementAndGet() >= 3) {
                interrupted = true
                failure = PlaybackFailure.INTERRUPTED
            }
            throw error
        }
        // Inspect the beginning even when an upstream labels a manifest as application/octet-stream.
        if (!head && (status == 200 || contentRange?.startsWith("bytes 0-") == true)) {
            val prefix = readMedia { source.peek().use {
                it.request(512)
                it.readByteArray(minOf(512, it.buffer.size)).toString(Charsets.UTF_8)
            } }.trimStart { it.isWhitespace() || it == '\uFEFF' }
            if (prefix.startsWith('#') || prefix.startsWith('<') || prefix.startsWith("[playlist]", true)) {
                exchange.sendResponseHeaders(415, -1)
                return
            }
        }
        val response = exchange.responseHeaders
        response.set("Content-Type", type ?: "application/octet-stream")
        response.set("Cache-Control", "no-store")
        response.set("X-Content-Type-Options", "nosniff")
        if (status == 206) response.set("Content-Range", contentRange)
        if (status == 206 || upstreamResponse.header("Accept-Ranges") == "bytes") response.set("Accept-Ranges", "bytes")
        if ((head || length == 0L) && length != null) response.set("Content-Length", length.toString())
        exchange.sendResponseHeaders(status, if (head || length == 0L) -1 else length ?: 0)
        if (!head && length != 0L) {
            // The handler closes the exchange in finally. Closing a short fixed-length
            // body first can leave the player socket open after an upstream read failure.
            exchange.responseBody.let { output ->
                val buffer = ByteArray(64 * 1024)
                while (!closed.get()) {
                    val count = readMedia { source.read(buffer) }
                    if (count == -1) {
                        resource?.interruptedReads?.set(0)
                        break
                    }
                    output.write(buffer, 0, count)
                    if (resource != null) hlsActivity = System.nanoTime()
                }
            }
        }
    }

    private fun fail(exchange: HttpExchange) {
        if (!closed.get() && exchange.responseCode == -1) runCatching { exchange.sendResponseHeaders(502, -1) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        expiration?.cancel(false)
        active.forEach(Call::cancel)
        // Stopping closes client sockets. Each handler closes its own exchange.
        routes?.clear()
        server.stop(0)
        workers.shutdownNow()
        slots.release()
    }

    private data class ByteRange(val start: Long?, val endOrSuffix: Long?) {
        fun matches(first: Long, last: Long, total: Long?): Boolean = if (start != null) {
            first == start && (endOrSuffix == null || last <= endOrSuffix)
        } else {
            total != null && endOrSuffix != null && first == (total - endOrSuffix).coerceAtLeast(0) &&
                last == total - 1
        }

        companion object {
            fun parse(header: String): ByteRange? {
                if (!validRange.matches(header)) return null
                val (first, last) = header.removePrefix("bytes=").split('-')
                val start = first.toLongOrNull()
                val end = last.toLongOrNull()
                if ((first.isNotEmpty() && start == null) || (last.isNotEmpty() && end == null) ||
                    (start != null && end != null && end < start) || (start == null && end == 0L)
                ) return null
                return ByteRange(start, end)
            }
        }
    }

    companion object {
        private const val MAX_REDIRECTS = 5
        private val redirects = setOf(301, 302, 303, 307, 308)
        private val validRange = Regex("bytes=(?:[0-9]{1,19}-[0-9]{0,19}|-[0-9]{1,19})")
        private val partialRange = Regex("bytes ([0-9]{1,19})-([0-9]{1,19})/([0-9]{1,19}|\\*)")
        private val unsatisfiedRange = Regex("bytes \\*/[0-9]{1,19}")
        private val random = SecureRandom()
        private val slots = Semaphore(8)
        private val timer = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "CS-Playback-Relay-Expiry").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
        private val mediaTypes = setOf(
            "application/octet-stream", "application/ogg", "audio/aac", "audio/flac", "audio/mp4",
            "audio/mpeg", "audio/ogg", "audio/wav", "audio/vnd.wave", "audio/webm", "audio/x-wav",
            "video/avi", "video/mp2t", "video/mp4", "video/mpeg", "video/ogg", "video/quicktime",
            "video/webm", "video/x-flv", "video/x-m4v", "video/x-matroska", "video/x-msvideo"
        )
        private val productionClient = client(Dns { host ->
            Dns.SYSTEM.lookup(host).also { answers ->
                if (answers.isEmpty() || answers.any { !isPublicAddress(it) }) throw UnknownHostException()
            }
        })

        internal fun client(dns: Dns): OkHttpClient = OkHttpClient.Builder()
            .dns(dns).proxy(Proxy.NO_PROXY).cookieJar(CookieJar.NO_COOKIES)
            .followRedirects(false).followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.MINUTES).retryOnConnectionFailure(false)
            .build()

        fun open(
            url: String,
            headers: Map<String, String>,
            cookies: (String) -> String,
            lifetime: Duration = Duration.ofHours(6),
            client: OkHttpClient = productionClient,
            subtitle: Boolean = false,
            hls: Boolean = false
        ): ProgressivePlaybackRelay {
            playbackOrigin(headers)
            val upstream = url.toHttpUrlOrNull()?.takeIf { if (hls) HlsRoutes.valid(it) else isResourceUrl(it) } ?: throw IOException("Invalid media URL")
            if (!slots.tryAcquire()) throw IOException("Too many playback sessions")
            val relay = try {
                ProgressivePlaybackRelay(upstream, headers.toMap(), cookies, lifetime, client, subtitle, hls)
            } catch (e: IOException) {
                slots.release()
                throw e
            }
            try {
                relay.start()
                return relay
            } catch (e: RuntimeException) {
                relay.close()
                throw e
            }
        }

        internal fun playbackOrigin(headers: Map<String, String>): String? {
            val values = headers.filterKeys { it.equals("Origin", ignoreCase = true) }.values
            if (values.isEmpty()) return null
            require(values.size == 1) { "Multiple playback Origin headers" }
            val value = values.single()
            require(value.length <= 512 && value.all { it in '!'..'~' && it != '%' }) {
                "Invalid playback Origin header"
            }
            val uri = try {
                URI(value)
            } catch (_: URISyntaxException) {
                throw IllegalArgumentException("Invalid playback Origin header")
            }
            val port = uri.port
            val authority = uri.host?.let { if (port == -1) it else "$it:$port" }
            require((uri.scheme == "http" || uri.scheme == "https") && authority != null &&
                uri.rawAuthority == authority && uri.rawPath == "" && uri.rawQuery == null &&
                uri.rawFragment == null && (port == -1 || port in 1..65535)
            ) { "Invalid playback Origin header" }
            return value
        }

        fun isAdaptivePath(path: String): Boolean {
            val leaf = path.substringBefore('?').substringBefore('#').lowercase()
            return leaf.endsWith(".m3u8") || leaf.endsWith(".m3u") || leaf.endsWith(".mpd")
        }

        private fun isResourceUrl(url: HttpUrl): Boolean =
            url.username.isEmpty() && url.password.isEmpty() && !isAdaptivePath(url.encodedPath)

        private fun sameOrigin(a: HttpUrl, b: HttpUrl): Boolean =
            a.scheme == b.scheme && a.host == b.host && a.port == b.port

        private fun isNumericHost(host: String): Boolean =
            ':' in host || host.all { it.isDigit() || it == '.' }

        internal fun isPublicAddress(address: InetAddress): Boolean {
            val bytes = address.address
            val a = bytes[0].toInt() and 255
            val b = bytes[1].toInt() and 255
            val c = bytes[2].toInt() and 255
            if (bytes.size == 4) {
                return when (a) {
                    0, 10, 127, in 224..255 -> false
                    100 -> b !in 64..127
                    169 -> b != 254
                    172 -> b !in 16..31
                    192 -> b != 168 && !(b == 0 && c in setOf(0, 2)) && !(b == 88 && c == 99)
                    198 -> b !in 18..19 && !(b == 51 && c == 100)
                    203 -> !(b == 0 && c == 113)
                    else -> true
                }
            }
            // Global IPv6 unicast, excluding transition, special-purpose and documentation ranges.
            return a in 32..63 && !(a == 32 && b == 2) &&
                !(a == 32 && b == 1 && (c < 2 || c == 13 && (bytes[3].toInt() and 255) == 184)) &&
                !(a == 63 && b == 255)
        }
    }
}
