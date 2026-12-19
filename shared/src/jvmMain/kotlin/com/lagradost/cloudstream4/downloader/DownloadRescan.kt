// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4.downloader

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest

@ConsistentCopyVisibility
data class RecoveredVideo internal constructor(
    internal val root: File,
    val relativePath: String, val size: Long, internal val modified: Long, internal val digest: String
)

internal object DownloadRescan {
    private val temporary = Regex("""(?i)(^|[._-])(part\d*|partial|tmp|temp|crdownload|download|incomplete)([._-]|$)""")

    fun scan(root: File, state: DesktopDownloadQueueState): List<RecoveredVideo> {
        val base = root.toPath()
        require(Files.isDirectory(base, NOFOLLOW_LINKS) && base.toRealPath() == base)
        val known = state.items.flatMap { listOf(it.destinationFilePath, it.partFilePath) }
            .map { File(it).absoluteFile.toPath().normalize() }.toSet()
        val hashes = state.items.mapTo(mutableSetOf()) { it.id }
        val videos = mutableListOf<RecoveredVideo>()
        // Never follow directory links or open queue paths outside the configured tree.
        Files.walk(base).use { stream ->
            val paths = stream.filter {
                it.fileName.toString().endsWith(".mp4", true) && Files.isRegularFile(it, NOFOLLOW_LINKS) &&
                    it.toRealPath() == it
            }.sorted().toList()
            val untracked = paths.filterNot { it in known }
            val sizes = untracked.mapTo(mutableSetOf()) { Files.size(it) }
            for (path in paths.filter { it in known && Files.size(it) in sizes }) {
                // An active destination can be changing. Never import aliases of it.
                hashes += "local-" + digest(path.toFile())
            }
            for (path in untracked) {
                val file = path.toFile()
                if (temporary.containsMatchIn(file.nameWithoutExtension) ||
                    File(file.path + ".part").exists() || File(file.path + ".part.meta").exists()) continue
                val size = file.length()
                val modified = file.lastModified()
                if (modified > System.currentTimeMillis() - 5000 || !completeVideo(file)) continue
                val hash = digest(file)
                if (size == file.length() && modified == file.lastModified() && hashes.add("local-" + hash))
                    videos += RecoveredVideo(root, base.relativize(path).toString(), size, modified, hash)
            }
        }
        return videos
    }

    private fun digest(file: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                sha.update(buffer, 0, n)
            }
        }
        return sha.digest().joinToString("") { "%02x".format(it) }
    }

    // Conservative ISO BMFF check for finalized, non-fragmented downloads.
    // Reject open-ended boxes and incomplete payloads even with a front-loaded moov.
    private fun completeVideo(file: File): Boolean = try {
        RandomAccessFile(file, "r").use { input ->
            var budget = 50000
            var brand = false
            var payload = 0L
            var sampleBytes = 0L
            var videoSamples = false
            var inVideo = false
            var video = false
            fun boxes(start: Long, end: Long, parent: String) {
                var pos = start
                while (pos < end) {
                    require(--budget > 0 && end - pos >= 8)
                    input.seek(pos)
                    var size = input.readInt().toLong() and 0xffffffffL
                    val type = ByteArray(4).also(input::readFully).toString(Charsets.US_ASCII)
                    if (size == 1L) size = input.readLong()
                    val body = input.filePointer
                    require(size >= body - pos && size <= end - pos)
                    val next = pos + size
                    when (parent to type) {
                        "" to "ftyp" -> brand = next - body >= 8
                        "" to "mdat" -> payload += next - body
                        "" to "moof" -> error("fragment")
                        "moov" to "trak" -> {
                            inVideo = false
                            boxes(body, next, type)
                        }
                        "" to "moov", "trak" to "mdia", "mdia" to "minf", "minf" to "stbl" ->
                            boxes(body, next, type)
                        "stbl" to "stsz" -> {
                            require(next - body >= 12)
                            input.skipBytes(4)
                            val fixed = input.readInt()
                            val count = input.readInt()
                            require(fixed >= 0 && count in 1..20_000_000)
                            if (fixed == 0) {
                                require(next - input.filePointer == count * 4L)
                                val block = java.nio.ByteBuffer.allocate(65536)
                                var remaining = count
                                while (remaining > 0) {
                                    val n = minOf(remaining, block.capacity() / 4)
                                    input.readFully(block.array(), 0, n * 4)
                                    block.rewind()
                                    repeat(n) {
                                        val bytes = block.int
                                        require(bytes >= 0)
                                        sampleBytes += bytes
                                    }
                                    remaining -= n
                                }
                            } else sampleBytes = Math.addExact(sampleBytes, fixed.toLong() * count)
                            if (inVideo) videoSamples = true
                        }
                        "mdia" to "hdlr" -> if (next - body >= 12) {
                            input.seek(body + 8)
                            inVideo = input.readInt() == 0x76696465
                            video = video || inVideo
                        }
                    }
                    pos = next
                }
            }
            boxes(0, input.length(), "")
            brand && video && videoSamples && sampleBytes in 1..payload
        }
    } catch (_: Exception) { false }
}
