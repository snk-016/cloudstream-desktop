package com.lagradost.cloudstream4.images

import android.webkit.CookieManager
import coil3.Extras
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.annotation.ExperimentalCoilApi
import coil3.network.NetworkClient
import coil3.network.NetworkFetcher
import coil3.network.NetworkHeaders
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.httpHeaders
import coil3.network.ktor3.asNetworkClient
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.lagradost.cloudstream3.APIHolder
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException

private val sessionOrigin = Extras.Key<HttpUrl?>(null)
private val publicImageHeaders = setOf("accept", "accept-language", "referer", "user-agent")

fun desktopImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
    .components {
        add(posterNetworkFetcher { HttpClient(Java) { followRedirects = false }.asNetworkClient() })
    }
    .build()

@OptIn(ExperimentalCoilApi::class)
internal fun posterNetworkFetcher(network: () -> NetworkClient): NetworkFetcher.Factory =
    NetworkFetcher.Factory(networkClient = { PosterNetworkClient(network()) })

/** The configured provider origin authorizes cookie selection, independently of the image URL. */
fun providerImage(url: String?, providerName: String, headers: Map<String, String>? = null): ImageRequest =
    posterRequest(url, APIHolder.getApiFromNameNull(providerName)?.mainUrl, headers.orEmpty())

internal fun posterRequest(url: String?, providerUrl: String?, headers: Map<String, String> = emptyMap()): ImageRequest {
    val target = url?.toHttpUrlOrNull()
    val provider = providerUrl?.toHttpUrlOrNull()
    val scoped = target != null && provider != null && target.isHttps && target.sameOrigin(provider) &&
        target.username.isEmpty() && target.password.isEmpty() && provider.username.isEmpty() && provider.password.isEmpty()
    return ImageRequest.Builder(PlatformContext.INSTANCE).data(url).apply {
        if (scoped) extras[sessionOrigin] = provider.newBuilder().encodedPath("/").query(null).fragment(null).build()
        if (headers.isNotEmpty()) {
            val outgoing = NetworkHeaders.Builder()
            headers.forEach { (name, value) ->
                if (scoped || name.lowercase() in publicImageHeaders) outgoing.set(name, value)
            }
            httpHeaders(outgoing.build())
        }
        // The same URL can represent different accounts, or become protected after login.
        // Bypass previous entries as well as writes, without keying on credentials.
        if (scoped || headers.isNotEmpty()) {
            memoryCachePolicy(CachePolicy.DISABLED)
            diskCachePolicy(CachePolicy.DISABLED)
        }
    }.build()
}

private fun HttpUrl.sameOrigin(other: HttpUrl): Boolean =
    scheme == other.scheme && host == other.host && port == other.port

internal class PosterNetworkClient(private val delegate: NetworkClient) : NetworkClient {
    override suspend fun <T> executeRequest(request: NetworkRequest, block: suspend (NetworkResponse) -> T): T {
        val initial = request.url.toHttpUrlOrNull() ?: throw IOException("Invalid image target")
        val owner = request.extras[sessionOrigin]
        return follow(request.copy(url = initial.toString()), initial, owner, crossedOrigin = false, remaining = 10, block)
    }

    private suspend fun <T> follow(
        request: NetworkRequest,
        url: HttpUrl,
        owner: HttpUrl?,
        crossedOrigin: Boolean,
        remaining: Int,
        block: suspend (NetworkResponse) -> T,
    ): T {
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) throw IOException("Invalid image target")
        val headers = NetworkHeaders.Builder()
        if (!crossedOrigin) {
            request.headers.asMap().forEach { (name, values) ->
                if (!name.equals("Cookie", ignoreCase = true) || request.url == url.toString()) headers.set(name, values)
            }
        }
        if (!crossedOrigin && owner != null && url.isHttps && url.sameOrigin(owner) && request.headers["Cookie"] == null) {
            CookieManager.getInstance().getCookie(url.toString())?.let { headers.set("Cookie", it) }
        }
        val outbound = request.copy(url = url.toString(), headers = headers.build())
        return delegate.executeRequest(outbound) { response ->
            val location = response.headers["Location"]
            if (response.code !in redirectCodes || location == null) return@executeRequest block(response)
            response.body?.close()
            val next = url.resolve(location) ?: throw IOException("Invalid image redirect")
            if (remaining == 0 || url.isHttps && !next.isHttps) throw IOException("Image redirect rejected")
            follow(request, next, owner, crossedOrigin || !url.sameOrigin(next), remaining - 1, block)
        }
    }

    private companion object {
        val redirectCodes = setOf(301, 302, 303, 307, 308)
    }
}
