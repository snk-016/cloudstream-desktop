package com.lagradost.cloudstream3.network

import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.Response
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

/**
 * JVM native CloudflareKiller for CloudStream Desktop.
 * Synchronizes sessions, cookies (including cf_clearance), and native User-Agent with Windows Edge/WebView2.
 */
class CloudflareKiller : Interceptor {
    companion object {
        const val TAG = "CloudflareKiller"
        val ERROR_CODES = listOf(403, 503)
        val CLOUDFLARE_SERVERS = listOf("cloudflare-nginx", "cloudflare")

        fun parseCookieMap(cookie: String): Map<String, String> {
            return cookie.split(";").associate {
                val split = it.split("=")
                (split.getOrNull(0)?.trim() ?: "") to (split.getOrNull(1)?.trim() ?: "")
            }.filter { it.key.isNotBlank() && it.value.isNotBlank() }
        }
    }

    val savedCookies: MutableMap<String, Map<String, String>> = ConcurrentHashMap()

    /**
     * Gets the headers with cookies and webview user agent included.
     */
    fun getCookieHeaders(url: String): Headers {
        val host = (try { URI(url).host } catch (_: Throwable) { null })
            ?: url.substringAfter("://").substringBefore("/").substringBefore(":").trim().ifBlank { null }
        val session = if (host != null) WindowsWebViewSessionResolver.getCachedSession(host) else null
        val cookieHeader = session?.cookieHeaderFor(url) ?: savedCookies[host]?.entries
            ?.joinToString("; ") { "${it.key}=${it.value}" }

        val builder = Headers.Builder()
        val ua = session?.userAgent ?: WebViewResolver.webViewUserAgent
        if (!ua.isNullOrBlank()) {
            builder.add("User-Agent", ua)
        }

        if (!cookieHeader.isNullOrBlank()) builder.add("Cookie", cookieHeader)
        return builder.build()
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = request.url.host
        val session = WindowsWebViewSessionResolver.getCachedSession(host)
        val cookieHeader = session?.cookieHeaderFor(request.url.toString())
            ?: savedCookies[host]?.entries?.joinToString("; ") { "${it.key}=${it.value}" }
        val requestToExecute = request.newBuilder().apply {
            if (request.tag(DesktopCookieExchange::class.java) == null && !cookieHeader.isNullOrBlank()) header("Cookie", cookieHeader)
            if (session != null && session.userAgent.isNotBlank()) header("User-Agent", session.userAgent)
        }.build()

        val response = chain.proceed(requestToExecute)

        if (response.isDesktopChallenge() &&
            request.tag(DesktopCookieExchange::class.java)?.crossedOrigin != true) {
            response.close()
            println("[$TAG] Cloudflare challenge detected (${response.code}) on $host. Invalidating stale session and resolving...")
            WindowsWebViewSessionResolver.invalidateSession(host)
            savedCookies.remove(host)
            val resolvedSession = WindowsWebViewSessionResolver.resolveSession(
                url = request.url.toString(),
                host = host,
                interactiveFallback = true
            )
            if (resolvedSession != null) {
                val cookieStr = resolvedSession.cookieHeaderFor(request.url.toString())
                WebViewResolver.webViewUserAgent = resolvedSession.userAgent

                val retryReq = request.newBuilder().apply {
                    if (request.tag(DesktopCookieExchange::class.java) == null && !cookieStr.isNullOrBlank()) header("Cookie", cookieStr)
                    if (resolvedSession.userAgent.isNotBlank()) header("User-Agent", resolvedSession.userAgent)
                }.build()
                return chain.proceed(retryReq)
            }
        }

        return response
    }
}

internal fun Response.isDesktopChallenge(): Boolean {
    val server = header("Server")?.lowercase().orEmpty()
    return header("cf-mitigated")?.equals("challenge", ignoreCase = true) == true ||
        (code in CloudflareKiller.ERROR_CODES &&
            (header("cf-ray") != null || CloudflareKiller.CLOUDFLARE_SERVERS.any { server.contains(it) }))
}
