package com.lagradost.cloudstream4.downloader

import com.lagradost.cloudstream3.TvType
import com.lagradost.nicehttp.Requests
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

class CancellationOrderingDesktopDownloadQueueManagerTest {
    @Test fun cancellationWaitsForOpenWriterThenCleansOnlyOwnedTemporaries() = runBlocking {
        val root=Files.createTempDirectory("cancel-order-").toFile()
        val service=DesktopDownloadFileService(baseDir=File(root,"downloads"))
        val queueFile=File(root,"queue.json")
        val release=CountDownLatch(1)
        val sent=CountDownLatch(1)
        val executor=Executors.newCachedThreadPool()
        val server=HttpServer.create(InetSocketAddress("127.0.0.1",0),0)
        server.executor=executor
        server.createContext("/") { exchange ->
            exchange.use {
                it.responseHeaders.set("Content-Length","65536")
                it.responseHeaders.set("Accept-Ranges","none")
                if(it.requestMethod=="HEAD") it.sendResponseHeaders(200,-1)
                else {
                    it.sendResponseHeaders(200,65536)
                    it.responseBody.write(ByteArray(8192));it.responseBody.flush();sent.countDown()
                    release.await(10,TimeUnit.SECONDS)
                    runCatching { it.responseBody.write(ByteArray(65536-8192)) }
                }
            }
        }
        server.start()
        val manager=DesktopDownloadQueueManager(service,DesktopDownloadEngine(service,Requests()),queueFile)
        try {
            val unrelated=File(root,"downloads/other.mp4.part").apply { parentFile.mkdirs();writeText("keep-resumable") }
            val completed=File(root,"downloads/completed.mp4").apply { writeText("keep-completed") }
            val item=assertNotNull(manager.enqueue(DownloadItemMetadata(id="cancel",title="Cancel",tvType=TvType.Movie,apiName="Fixture"),listOf(DownloadLinkMetadata(source="fixture",name="fixture",url="http://127.0.0.1:${server.address.port}/stream"))))
            assertTrue(sent.await(5,TimeUnit.SECONDS))
            withTimeout(5000) { while(!item.partFile.exists() || item.partFile.length()==0L) delay(10) }
            if(System.getProperty("os.name").startsWith("Windows")) {
                assertFailsWith<java.nio.file.FileSystemException> { Files.delete(item.partFile.toPath()) }
                println("Windows active output handle prevents deletion PASS")
            }
            assertTrue(manager.cancel(item.id))
            assertTrue(item.partFile.exists(),"Do not unlink while writer is still blocked/open")
            assertFalse(item.destinationFile.exists())
            release.countDown()
            withTimeout(5000) { while(item.partFile.exists() || manager.queueState.value.items.single().errorMessage!=null) delay(10) }
            val stopped=manager.queueState.value.items.single()
            assertEquals(DownloadQueueState.CANCELLED,stopped.state)
            assertEquals(0L,stopped.bytesPerSecond)
            assertFalse(service.getPartMetaFile(item.destinationFile).exists())
            assertFalse(item.destinationFile.exists(),"Cancelled content must never be promoted")
            assertEquals("keep-resumable",unrelated.readText())
            assertEquals("keep-completed",completed.readText())
            manager.close()
            val restored=DesktopDownloadQueueManager(service,DesktopDownloadEngine(service,Requests()),queueFile)
            try {assertEquals(DownloadQueueState.CANCELLED,restored.queueState.value.items.single().state);assertFalse(item.partFile.exists())} finally {restored.close()}
        } finally {release.countDown();manager.close();server.stop(0);executor.shutdownNow();root.deleteRecursively()}
    }
}
