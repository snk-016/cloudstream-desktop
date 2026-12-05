package com.lagradost.cloudstream4.player

import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.net.InetSocketAddress
import java.time.Duration
import java.util.UUID
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Serves one static manifest for one owned player process. Segment URLs remain provider URLs. */
internal class DashManifestSession(xml: String, lifetime: Duration = Duration.ofHours(6)) : Closeable {
    private val body = xml.toByteArray(Charsets.UTF_8)
    private val deadline = System.nanoTime() + lifetime.toNanos()
    private val path = "/${UUID.randomUUID()}.mpd"
    private val closed = AtomicBoolean()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 8)
    private var expiry: ScheduledFuture<*>? = null
    val url = "http://127.0.0.1:${server.address.port}$path"

    init {
        try {
            server.createContext("/") { exchange ->
                exchange.use {
                    val head = it.requestMethod == "HEAD"
                    val valid = !closed.get() && System.nanoTime() - deadline < 0 &&
                        it.requestHeaders.getFirst("Host") == "127.0.0.1:${server.address.port}" &&
                        it.requestURI.rawPath == path && it.requestURI.rawQuery == null
                    when {
                        !valid -> it.sendResponseHeaders(404, -1)
                        !head && it.requestMethod != "GET" -> it.sendResponseHeaders(405, -1)
                        else -> {
                            it.responseHeaders.set("Content-Type", "application/dash+xml")
                            it.responseHeaders.set("Cache-Control", "no-store")
                            it.responseHeaders.set("Content-Length", body.size.toString())
                            it.sendResponseHeaders(200, if (head) -1 else body.size.toLong())
                            if (!head) it.responseBody.write(body)
                        }
                    }
                }
            }
            server.start()
            expiry = timer.schedule(::close, lifetime.toNanos(), TimeUnit.NANOSECONDS)
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            expiry?.cancel(false)
            server.stop(0)
        }
    }

    companion object {
        private val timer = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "desktop-dash-expiry").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
}
