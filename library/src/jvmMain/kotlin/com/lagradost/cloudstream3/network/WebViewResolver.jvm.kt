package com.lagradost.cloudstream3.network

import com.lagradost.cloudstream3.mvvm.debugException
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.nicehttp.requestCreator
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response

/**
 * When used as Interceptor additionalUrls cannot be returned, use WebViewResolver(...).resolveUsingWebView(...)
 * @param interceptUrl will stop the WebView when reaching this url.
 * @param additionalUrls this will make resolveUsingWebView also return all other requests matching the list of Regex.
 * @param userAgent if null then will use the default user agent
 * @param useOkhttp will try to use the okhttp client as much as possible, but this might cause some requests to fail. Disable for cloudflare.
 * @param script pass custom js to execute
 * @param scriptCallback will be called with the result from custom js
 * @param timeout close webview after timeout
 * */
actual class WebViewResolver actual constructor(
    val interceptUrl: Regex,
    val additionalUrls: List<Regex>,
    val userAgent: String?,
    val useOkhttp: Boolean,
    val script: String?,
    val scriptCallback: ((String) -> Unit)?,
    val timeout: Long
) :
    Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        return chain.proceed(request)
    }

    actual companion object {
        actual val DEFAULT_TIMEOUT = 60_000L
        actual var webViewUserAgent: String? = null
    }

    actual suspend fun resolveUsingWebView(
        url: String,
        referer: String?,
        method: String,
        requestCallBack: (Request) -> Boolean,
    ): Pair<Request?, List<Request>> =
        resolveUsingWebView(url, referer, emptyMap(), method, requestCallBack)

    actual suspend fun resolveUsingWebView(
        url: String,
        referer: String?,
        headers: Map<String, String>,
        method: String,
        requestCallBack: (Request) -> Boolean
    ): Pair<Request?, List<Request>> {
        return try {
            resolveUsingWebView(
                requestCreator(method, url, referer = referer, headers = headers), requestCallBack
            )
        } catch (e: java.lang.IllegalArgumentException) {
            logError(e)
            debugException { "ILLEGAL URL IN resolveUsingWebView!" }
            return null to emptyList()
        }
    }

    actual suspend fun resolveUsingWebView(
        request: Request,
        requestCallBack: (Request) -> Boolean
    ): Pair<Request?, List<Request>> {
        val url = request.url.toString()
        val host = request.url.host

        fun toOkHttpRequest(intercepted: WindowsWebViewSessionResolver.InterceptedRequest): Request {
            val builder = Request.Builder()
                .url(intercepted.url)
                .method(intercepted.method, null)
            intercepted.headers.forEach { (k, v) ->
                try {
                    builder.header(k, v)
                } catch (_: Throwable) {}
            }
            return builder.build()
        }

        // Intercept network requests matching patterns via CDP network sniffer
        val (fixedIntercepted, extraIntercepted) = WindowsWebViewSessionResolver.resolveWithNetworkSniffer(
            url = url,
            host = host,
            interceptUrl = interceptUrl,
            additionalUrls = additionalUrls,
            script = script,
            scriptCallback = scriptCallback,
            requestCallBack = { intercepted ->
                val okReq = toOkHttpRequest(intercepted)
                requestCallBack(okReq)
            },
            timeoutSeconds = (timeout / 1000L).coerceIn(5L, 30L)
        )

        val fixedRequest = fixedIntercepted?.let { toOkHttpRequest(it) }
        val extraRequests = extraIntercepted.map { toOkHttpRequest(it) }

        if (fixedRequest != null || extraRequests.isNotEmpty()) {
            return fixedRequest to extraRequests
        }

        val session = WindowsWebViewSessionResolver.resolveSession(url, host)
        if (session != null) {
            val cookieStr = session.cookieHeaderFor(url)
            webViewUserAgent = session.userAgent
            val updatedReq = request.newBuilder().apply {
                if (!cookieStr.isNullOrBlank()) header("Cookie", cookieStr)
                if (session.userAgent.isNotBlank()) header("User-Agent", session.userAgent)
            }.build()
            return updatedReq to emptyList()
        }
        return request to emptyList()
    }
}

