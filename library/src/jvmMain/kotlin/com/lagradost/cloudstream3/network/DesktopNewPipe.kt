package com.lagradost.cloudstream3.network

import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import java.util.concurrent.TimeUnit

/** Owns the transport shared by Desktop's NewPipe extractors and plugins. */
object DesktopNewPipe {
    private val client = OkHttpClient.Builder()
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    fun initialize(userAgent: String?) {
        NewPipe.init(DesktopNewPipeDownloader(client, userAgent))
    }

    fun shutdown() {
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        client.dispatcher.executorService.shutdown()
    }
}

internal class DesktopNewPipeDownloader(
    private val client: OkHttpClient,
    private val userAgent: String?,
) : Downloader() {
    override fun execute(request: Request): Response {
        val method = request.httpMethod()
        val body = request.dataToSend()?.toRequestBody()
            ?: if (method == "POST") ByteArray(0).toRequestBody() else null
        val builder = okhttp3.Request.Builder().url(request.url()).method(method, body)
        userAgent?.let { builder.header("User-Agent", it) }
        for ((name, values) in request.headers()) {
            if (values.isEmpty()) continue
            builder.removeHeader(name)
            values.forEach { builder.addHeader(name, it) }
        }

        return client.newCall(builder.build()).execute().use { response ->
            if (response.code == 429) {
                throw ReCaptchaException("NewPipe request rate limited", request.url())
            }
            Response(
                response.code,
                response.message,
                response.headers.toMultimap(),
                response.body.string(),
                response.request.url.toString(),
            )
        }
    }
}
