// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4.ui.player.windows

import com.lagradost.cloudstream4.downloader.*
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.player.localMedia
import com.lagradost.cloudstream4.viewmodels.ResultUiState
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class DrawerAndRescanTest {
    private fun fixture(test: (File, File) -> Unit) {
        val dir = Files.createTempDirectory("drawer-scan").toFile()
        try {
            val file = dir.resolve("media/clip.mp4")
            file.parentFile.mkdirs()
            file.writeBytes(requireNotNull(javaClass.getResourceAsStream("/player-check.mp4")).use { it.readBytes() })
            file.setLastModified(System.currentTimeMillis() - 60000)
            test(dir, file)
        } finally { dir.deleteRecursively() }
    }

    @Test fun allPagesBothOrders() = fixture { dir, file ->
        DesktopLibraryManager(dir.resolve("library.json")).use { library ->
            for (size in listOf(1200, 2000)) {
                val rows = (1..size).map {
                    DesktopDownloadQueueItem("$it", DownloadItemMetadata("$it", "Sample", season = 1,
                        episode = it, parentUrl = "fixture:series"), emptyList(),
                        destinationFilePath = file.path, state = DownloadQueueState.COMPLETED)
                }
                val catalog = PlayerCatalog(rows[1099].metadata.localMedia(file), null, ResultUiState(), rows, library)
                repeat(2) { order ->
                    assertEquals("s1e1100", catalog.current.item.episodeKey)
                    while (catalog.turnPage(-1)) {}
                    val names = mutableListOf<String>()
                    do {
                        val page = Json.parseToJsonElement(catalog.metadata(emptyList())).jsonObject
                        assertEquals(names.size, catalog.episodeSlot(2000))
                        assertNull(catalog.episodeSlot(2100))
                        assertNull(catalog.episodeSlot(2999))
                        names += page.getValue("episodes").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
                    } while (catalog.turnPage(1))
                    val expected = (1..size).map { "S1 E$it" }
                    assertEquals(if (order == 0) expected else expected.reversed(), names)
                    runBlocking {
                        for (i in listOf(99, 100, 99, size - 1, if (order == 0) 1099 else size - 1100)) {
                            if (i != catalog.index) requireNotNull(catalog.episode(i)).invoke()
                            assertEquals(i, catalog.episodeSlot(2000 + i % 100))
                            assertEquals(i < size - 1, catalog.hasNext)
                            assertEquals("s1e" + (if (order == 0) i + 1 else size - i), catalog.current.item.episodeKey)
                        }
                    }
                    catalog.reverseOrder()
                }
            }
        }
    }

    @Test fun rescanIsIdempotent() = fixture { dir, file ->
        val root = file.parentFile
        val queue = dir.resolve("queue.json")
        val bytes = file.readBytes()
        fun copy(name: String, data: ByteArray) = root.resolve(name).apply {
            writeBytes(data)
            setLastModified(file.lastModified())
        }
        copy("broken.mp4", bytes.copyOf(bytes.size - 100))
        copy("copy.mp4", bytes)
        copy("active.mp4", bytes + 0)
        copy("active.mp4.part", bytes)
        copy("temp.tmp.mp4", bytes)
        DesktopDownloadQueueManager(DesktopDownloadFileService(root), persistenceFile = queue).use { manager ->
            val preview = manager.previewRescan()
            assertEquals(listOf("clip.mp4"), preview.map { it.relativePath })
            assertTrue(manager.queueState.value.items.isEmpty())
            assertEquals(1, manager.importRescan(preview))
            assertTrue(manager.previewRescan().isEmpty())
            assertFails { manager.importRescan(preview) }
        }
        DesktopDownloadQueueManager(DesktopDownloadFileService(root), persistenceFile = queue).use {
            assertEquals(DownloadQueueState.COMPLETED, it.queueState.value.items.single().state)
            assertTrue(it.previewRescan().isEmpty())
        }
        assertContentEquals(bytes, file.readBytes())
    }

    @Test fun excludesLinksPartialsAndActiveAndPreservesExistingRows() = fixture { dir, file ->
        val root = file.parentFile
        val original = DesktopDownloadQueueItem("keep", DownloadItemMetadata("keep", "Saved title",
            playbackEpisodeKey = "s2e9"), emptyList(), destinationFilePath = file.path,
            state = DownloadQueueState.PAUSED, downloadedBytes = 17, createdAt = 1234567)
        val queue = dir.resolve("queue.json")
        queue.writeText(Json.encodeToString(DesktopDownloadQueueState(items = listOf(original))))
        // Distinct bytes in the compatible-brand field leave the sample table intact.
        val other = file.readBytes().apply { this[15] = (this[15].toInt() xor 1).toByte() }
        fun stage(path: File) {
            path.writeBytes(other)
            path.setLastModified(file.lastModified())
        }
        stage(dir.resolve("outside.mp4"))
        stage(root.resolve("partial.tmp.mp4"))
        stage(root.resolve("inflight.mp4"))
        root.resolve("inflight.mp4.part").createNewFile()
        if (File.separatorChar == '/') {
            Files.createSymbolicLink(root.resolve("link.mp4").toPath(), dir.resolve("outside.mp4").toPath())
            Files.createLink(root.resolve("alias.mp4").toPath(), file.toPath())
        }
        DesktopDownloadQueueManager(DesktopDownloadFileService(root), persistenceFile = queue).use { manager ->
            assertTrue(manager.previewRescan().isEmpty())
            stage(root.resolve("fresh.mp4"))
            val preview = manager.previewRescan()
            assertEquals(listOf("fresh.mp4"), preview.map { it.relativePath })
            manager.importRescan(preview)
            assertEquals(original, manager.queueState.value.items.first())
            assertTrue(manager.previewRescan().isEmpty())
        }
    }

    @Test fun interruptedCommitKeepsOriginal() = fixture { dir, file ->
        val queue = dir.resolve("queue.json")
        DesktopDownloadQueueManager(DesktopDownloadFileService(file.parentFile), persistenceFile = queue).use { manager ->
            val preview = manager.previewRescan()
            val original = queue.readBytes()
            try {
                Thread.currentThread().interrupt()
                assertFails { manager.importRescan(preview) }
            } finally { Thread.interrupted() }
            assertContentEquals(original, queue.readBytes())
            assertTrue(manager.queueState.value.items.isEmpty())
            file.appendText("changed")
            assertFails { manager.importRescan(preview) }
            assertContentEquals(original, queue.readBytes())
        }
    }
}
