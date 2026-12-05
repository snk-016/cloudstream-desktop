package com.lagradost.cloudstream4.downloader

import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.nicehttp.Requests
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import okio.ForwardingSource
import okio.buffer
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.*

class CancellationBoundaryDesktopDownloadEngineTest {
    @Test fun cancellationAtEofNeverPromotesPartToCompleted(): Unit = runBlocking {
        val root=Files.createTempDirectory("cancel-eof-").toFile()
        val cancelled=AtomicBoolean(false)
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/") { e -> e.use {
            it.responseHeaders.set("Accept-Ranges","none");it.responseHeaders.set("Content-Length","1024")
            if(it.requestMethod=="HEAD") it.sendResponseHeaders(200,-1)
            else {it.sendResponseHeaders(200,1024);it.responseBody.write(ByteArray(1024))}
        } };server.start()
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val response=chain.proceed(chain.request())
            if(chain.request().method!="GET") response else {
                val body=response.body
                val source=object:ForwardingSource(body.source()) {
                    override fun close() {super.close();cancelled.set(true)}
                }.buffer()
                response.newBuilder().body(object:ResponseBody() {
                    override fun contentType()=body.contentType()
                    override fun contentLength()=body.contentLength()
                    override fun source()=source
                }).build()
            }
        }.build()
        try {
            val service=DesktopDownloadFileService(root)
            val destination=File(root,"cancel.mp4")
            val result=DesktopDownloadEngine(service,Requests(client)).downloadDirect(
                ExtractorLink("fixture","fixture","http://127.0.0.1:${server.address.port}/stream","",0,type=ExtractorLinkType.VIDEO),
                destination,isCancelled={cancelled.get()})
            assertTrue(cancelled.get());assertTrue(result.isCancelled);assertFalse(result.success)
            assertFalse(destination.exists(),"EOF cancellation must not commit a completed file")
            // A closed handle permits immediate deletion on Windows.
            Files.deleteIfExists(service.getPartFile(destination).toPath())
        } finally {server.stop(0);client.connectionPool.evictAll();client.dispatcher.executorService.shutdown();root.deleteRecursively()}
    }

    @Test fun httpFailureClosesTheAlreadyOpenedPartHandle(): Unit = runBlocking {
        val root=Files.createTempDirectory("cancel-handle-").toFile()
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.createContext("/") { e -> e.use {
            it.responseHeaders.set("Accept-Ranges","none");it.responseHeaders.set("Content-Length","1024")
            it.sendResponseHeaders(if(it.requestMethod=="HEAD") 200 else 503,-1)
        } };server.start()
        try {
            val service=DesktopDownloadFileService(root);val destination=File(root,"failed.mp4")
            val result=DesktopDownloadEngine(service,Requests()).downloadDirect(
                ExtractorLink("fixture","fixture","http://127.0.0.1:${server.address.port}/stream","",0,type=ExtractorLinkType.VIDEO),destination)
            assertFalse(result.success)
            Files.deleteIfExists(service.getPartFile(destination).toPath())
            assertFalse(service.getPartFile(destination).exists())
        } finally {server.stop(0);root.deleteRecursively()}
    }
}
