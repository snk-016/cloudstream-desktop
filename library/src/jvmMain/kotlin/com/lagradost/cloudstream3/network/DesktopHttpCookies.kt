package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import com.lagradost.cloudstream3.InternalAPI
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

internal class DesktopCookieExchange(val origin: HttpUrl, val explicit: List<String>) {
    var crossedOrigin = false
}

@InternalAPI
fun OkHttpClient.Builder.installDesktopSessionCookies(): OkHttpClient.Builder =
    addInterceptor { chain ->
        val request = chain.request()
        val exchange = DesktopCookieExchange(request.url, request.headers("Cookie"))
        chain.proceed(request.newBuilder().tag(DesktopCookieExchange::class.java, exchange).build())
    }.addInterceptor(CloudflareKiller()).addNetworkInterceptor { chain ->
        val request = chain.request()
        val url = request.url
        val exchange = checkNotNull(request.tag(DesktopCookieExchange::class.java))
        val origin = exchange.origin
        exchange.crossedOrigin = exchange.crossedOrigin ||
            url.scheme != origin.scheme || url.host != origin.host || url.port != origin.port
        val jar = CookieManager.getInstance()
        val eligible = url.isHttps && !exchange.crossedOrigin && exchange.explicit.isEmpty()
        val receipt = request.tag(DesktopSessionRevisionReceipt::class.java)
        val required = request.tag(RequiredDesktopSessionRevision::class.java)
        if (required != null && !eligible) throw SupersededDesktopSessionException()
        val outbound = request.newBuilder().removeHeader("Cookie")
        val (revision, sent) = if (eligible) jar.transaction {
            val now = System.currentTimeMillis()
            required?.receipt?.requireCurrent(jar, url, now)
            jar.cookieHeaderAt(url.toString(), now)?.let { outbound.header("Cookie", it) }
            jar.nextRevision() to receipt?.snapshot(jar, now)
        } else {
            if (!exchange.crossedOrigin && origin == url) {
                exchange.explicit.forEach { outbound.addHeader("Cookie", it) }
            }
            null to null
        }
        val response = chain.proceed(outbound.build())
        if (revision != null && !response.isDesktopChallenge()) {
            val entries = managedCookieEntries(url, response.headers("Set-Cookie"))
            if (receipt != null && sent != null && response.isSuccessful && url == origin) {
                jar.transaction {
                    receipt.complete(jar, url, sent, revision, entries) {
                        applyManagedCookieResponse(url, revision, entries)
                    }
                }
            } else {
                applyManagedCookieResponse(url, revision, entries)
            }
        }
        response
    }

/** Reserves the cookie revision before a scoped adaptive request goes upstream. */
@InternalAPI
fun beginAdaptiveCookieExchange(url: HttpUrl): Pair<String?, (List<String>) -> Unit> {
    require(url.isHttps)
    val jar = CookieManager.getInstance()
    return jar.transaction {
        val revision = jar.nextRevision()
        jar.getCookie(url.toString()) to { fields -> applyManagedCookieResponse(url, revision, managedCookieEntries(url, fields)) }
    }
}

private fun managedCookieEntries(url: HttpUrl, fields: List<String>): List<CookieManager.CookieEntry> =
    fields.mapNotNull { header ->
        val cookie = Cookie.parse(url, header) ?: return@mapNotNull null
        val attributes = header.split(';').drop(1).map(String::trim)
        // The central jar has no partition key. Flattening a partitioned
        // cookie would broaden its scope.
        if (attributes.any { it.substringBefore('=').trim().equals("Partitioned", ignoreCase = true) }) {
            return@mapNotNull null
        }
        if (cookie.name.startsWith("__Secure-") && !cookie.secure) return@mapNotNull null
        if (cookie.name.startsWith("__Host-") &&
            (!cookie.secure || !cookie.hostOnly || cookie.path != "/" ||
                attributes.none { it.equals("Path=/", ignoreCase = true) })
        ) return@mapNotNull null
        CookieManager.CookieEntry(
            cookie.name, cookie.value, cookie.domain, cookie.path,
            if (cookie.persistent) cookie.expiresAt else -1L,
            cookie.secure, cookie.httpOnly, cookie.hostOnly, cookie.sameSite
        )
    }

private fun applyManagedCookieResponse(url: HttpUrl, revision: Long, entries: List<CookieManager.CookieEntry>) {
    if (entries.isNotEmpty()) WindowsWebViewSessionResolver.acceptHttpCookies(url.host, revision, entries)
}
