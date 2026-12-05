package com.lagradost.cloudstream4.downloader

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.*

class CancellationOwnershipDesktopDownloadQueueManagerTest {
    @Test fun neitherCancelledEntryMayDeleteSharedResumableData() {
        val root=Files.createTempDirectory("cancel-owners-").toFile()
        val service=DesktopDownloadFileService(root)
        val destination=File(root,"shared.mp4")
        val part=service.getPartFile(destination).apply { writeText("owned-by-two-records") }
        val records=(1..2).map { n -> DesktopDownloadQueueItem(id="entry$n",metadata=DownloadItemMetadata(id="entry$n",title="Series$n"),links=emptyList(),destinationFilePath=destination.path,partFilePath=part.path,state=DownloadQueueState.PAUSED) }
        val persistence=File(root,"queue.json").apply {writeText(Json.encodeToString(DesktopDownloadQueueState(items=records)))}
        val manager=DesktopDownloadQueueManager(service,DesktopDownloadEngine(service),persistence)
        try {
            assertTrue(manager.cancel("entry1"));assertTrue(manager.cancel("entry2"))
            assertEquals("owned-by-two-records",part.readText())
            assertTrue(manager.queueState.value.items.all { it.state==DownloadQueueState.CANCELLED && it.errorMessage!=null })
        } finally {manager.close();root.deleteRecursively()}
    }

    @Test fun failedCleanupIsReportedWithoutDeletingOtherFiles() {
        val root=Files.createTempDirectory("cancel-delete-failure-").toFile()
        val service=DesktopDownloadFileService(root);val destination=File(root,"target.mp4")
        val part=service.getPartFile(destination).apply {mkdirs()}
        val sentinel=File(part,"unrelated.txt").apply {writeText("keep")}
        val record=DesktopDownloadQueueItem(id="entry",metadata=DownloadItemMetadata(id="entry",title="Title"),links=emptyList(),destinationFilePath=destination.path,partFilePath=part.path,state=DownloadQueueState.PAUSED)
        val persistence=File(root,"queue.json").apply {writeText(Json.encodeToString(DesktopDownloadQueueState(items=listOf(record))))}
        val manager=DesktopDownloadQueueManager(service,DesktopDownloadEngine(service),persistence)
        try {
            assertTrue(manager.cancel("entry"))
            assertEquals(DownloadQueueState.CANCELLED,manager.queueState.value.items.single().state)
            assertNotNull(manager.queueState.value.items.single().errorMessage)
            assertEquals("keep",sentinel.readText())
        } finally {manager.close();root.deleteRecursively()}
    }
}
