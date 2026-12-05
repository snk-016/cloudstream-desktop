// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.downloader

import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.M3u8Helper
import com.lagradost.cloudstream3.utils.M3u8Helper2
import com.lagradost.nicehttp.Requests
import com.lagradost.nicehttp.NiceResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Native JVM Streaming & Download Engine for CloudStream Desktop.
 *
 * Adapted from upstream VideoDownloadManager.kt (streamLazy, downloadThing, downloadHLS) with:
 * - 100% native Kotlin coroutines and OkHttp/NiceHttp network stack (no external download libraries)
 * - Safe range support detection with automated fallback to single-connection streaming
 * - ETag / Last-Modified resume integrity validation
 * - In-flight .part file safety and atomic promotion via DesktopDownloadFileService
 * - Multi-mirror failover across ExtractorLinks preserving provider request metadata
 * - 50 MB in-flight RAM throttle to prevent memory exhaustion on gigabit connections
 * - HLS M3U8 multi-segment extraction and AES-128 decryption via M3u8Helper2
 */
class DesktopDownloadEngine(
    val fileService: DesktopDownloadFileService = DesktopDownloadFileService(),
    val requestClient: Requests = app
) {
    companion object {
        // Default segmented chunk size (10 MiB)
        const val DEFAULT_CHUNK_SIZE: Long = 10L * 1024L * 1024L

        // Minimum file size required to justify multi-connection parallel downloading (20 MiB)
        const val MINIMUM_PARALLEL_SIZE: Long = DEFAULT_CHUNK_SIZE * 2

        // Maximum memory buffer for out-of-order chunks before throttling (50 MB)
        const val RAM_THROTTLE_LIMIT_BYTES: Long = 50L * 1024L * 1024L

        // Default parallel connections per download
        const val DEFAULT_PARALLEL_CONNECTIONS: Int = 3

        // Buffer size for reading streams (32 KiB)
        const val DEFAULT_STREAM_BUFFER_SIZE: Int = 32 * 1024

        // Sensitive header keys that must NEVER be logged
        private val SENSITIVE_HEADERS = setOf("cookie", "authorization", "token", "password", "key", "auth")
    }

    data class DownloadResult(
        val success: Boolean,
        val errorReason: String? = null,
        val bytesDownloaded: Long = 0,
        val totalBytes: Long = 0,
        val isCancelled: Boolean = false,
        val isInsufficientDiskSpace: Boolean = false,
        val mirrorUsedIndex: Int = 0
    )

    data class ChunkResponse(
        val bytes: ByteArray,
        val startByte: Long,
        val endByte: Long
    ) {
        val size: Long get() = endByte - startByte

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is ChunkResponse) return false
            return startByte == other.startByte && endByte == other.endByte
        }

        override fun hashCode(): Int {
            return 31 * startByte.hashCode() + endByte.hashCode()
        }
    }

    /**
     * Sanitizes headers for safe internal logging (stripping cookies and credentials).
     */
    fun sanitizeHeadersForLogging(headers: Map<String, String>): Map<String, String> {
        return headers.mapValues { (key, value) ->
            if (SENSITIVE_HEADERS.contains(key.lowercase())) "[REDACTED]" else value
        }
    }

    /**
     * Main entry point to download content with automatic mirror failover across candidate links.
     */
    suspend fun download(
        links: List<ExtractorLink>,
        destinationFile: File,
        isCancelled: () -> Boolean = { false },
        progressCallback: (bytesDownloaded: Long, totalBytes: Long, bytesPerSec: Long) -> Unit = { _, _, _ -> }
    ): DownloadResult = downloadControlled(links, destinationFile, isCancelled, progressCallback, null)

    internal suspend fun downloadControlled(
        links: List<ExtractorLink>,
        destinationFile: File,
        isCancelled: () -> Boolean = { false },
        progressCallback: (bytesDownloaded: Long, totalBytes: Long, bytesPerSec: Long) -> Unit = { _, _, _ -> },
        commit: ((File) -> Boolean)?
    ): DownloadResult = withContext(Dispatchers.IO) {
        if (links.isEmpty()) {
            return@withContext DownloadResult(
                success = false,
                errorReason = "No extractor links provided"
            )
        }

        var lastError: String? = null
        for (index in links.indices) {
            if (isCancelled()) {
                return@withContext DownloadResult(
                    success = false,
                    isCancelled = true,
                    errorReason = "Download cancelled by user"
                )
            }

            val link = links[index]
            val isHls = link.isM3u8 || link.url.contains(".m3u8", ignoreCase = true)

            val result = if (isHls) {
                downloadHlsControlled(link, destinationFile, isCancelled, progressCallback, commit)
            } else {
                downloadDirectControlled(link, destinationFile, isCancelled, progressCallback, commit)
            }

            if (result.success) {
                return@withContext result.copy(mirrorUsedIndex = index)
            }

            if (result.isCancelled || result.isInsufficientDiskSpace) {
                return@withContext result
            }

            lastError = result.errorReason
        }

        return@withContext DownloadResult(
            success = false,
            errorReason = lastError ?: "All mirrors failed to download"
        )
    }

    /**
     * Downloads direct HTTP / HTTPS stream with range detection, resume validation,
     * parallel chunking, and fallback to single-connection streaming.
     */
    suspend fun downloadDirect(
        link: ExtractorLink,
        destinationFile: File,
        isCancelled: () -> Boolean = { false },
        progressCallback: (bytesDownloaded: Long, totalBytes: Long, bytesPerSec: Long) -> Unit = { _, _, _ -> }
    ): DownloadResult = downloadDirectControlled(link, destinationFile, isCancelled, progressCallback, null)

    private suspend fun downloadDirectControlled(
        link: ExtractorLink,
        destinationFile: File,
        isCancelled: () -> Boolean = { false },
        progressCallback: (bytesDownloaded: Long, totalBytes: Long, bytesPerSec: Long) -> Unit = { _, _, _ -> },
        commit: ((File) -> Boolean)?
    ): DownloadResult = withContext(Dispatchers.IO) {
        val partFile = fileService.getPartFile(destinationFile)
        var fileOutputStream: OutputStream? = null

        try {
            val url = link.url.trim().replace(" ", "%20")
            val baseHeaders = mergeHeaders(link.headers, link.referer)

            // Step 1: Probe server capabilities (HEAD request)
            var headResponse: NiceResponse? = null
            var contentLength: Long? = null
            var eTag: String? = null
            var lastModified: String? = null
            var acceptRangesHeader: String? = null

            try {
                headResponse = requestClient.head(url = url, headers = baseHeaders, referer = link.referer)
                if (headResponse.code in 400..599 && headResponse.code != 405) {
                    return@withContext DownloadResult(
                        success = false,
                        errorReason = "HTTP ${headResponse.code} error on HEAD request"
                    )
                }
                contentLength = headResponse.size
                eTag = headResponse.headers["ETag"]
                lastModified = headResponse.headers["Last-Modified"]
                acceptRangesHeader = headResponse.headers["Accept-Ranges"]?.lowercase()?.trim()
            } catch (_: Exception) {
                // If HEAD fails, we proceed to GET probing
            }

            // Step 2: Determine Range support
            var hasRangeSupport = when (acceptRangesHeader) {
                "bytes" -> true
                "none" -> false
                else -> {
                    // Probe via 1024-byte partial GET request
                    try {
                        requestClient.get(
                            url = url,
                            headers = baseHeaders + mapOf("Range" to "bytes=0-1023"),
                            referer = link.referer
                        ).okhttpResponse.use { probe ->
                            // A server can ignore Range and start sending the entire resource.
                            // Close the response before starting the actual download.
                            if (contentLength == null) {
                                val rangeHeader = probe.header("Content-Range")?.trim()?.lowercase()
                                if (rangeHeader != null && rangeHeader.startsWith("bytes")) {
                                    contentLength = rangeHeader.substringAfter("/").toLongOrNull()
                                }
                            }
                            if (eTag == null) eTag = probe.header("ETag")
                            if (lastModified == null) lastModified = probe.header("Last-Modified")
                            probe.code == 206
                        }
                    } catch (_: Exception) {
                        false
                    }
                }
            }

            // Step 3: Resume Validation
            var startByte = 0L
            if (partFile.exists() && partFile.length() > 0) {
                val existingLength = partFile.length()
                val prevMeta = fileService.readPartMetadata(destinationFile)

                val isValidResume = hasRangeSupport &&
                        prevMeta != null &&
                        prevMeta.url == url &&
                        (prevMeta.eTag == null || eTag == null || prevMeta.eTag == eTag) &&
                        (prevMeta.lastModified == null || lastModified == null || prevMeta.lastModified == lastModified)

                if (isValidResume) {
                    startByte = existingLength
                } else {
                    // Stale or invalid resume: wipe partial files and restart from 0
                    fileService.deletePartFiles(destinationFile)
                    startByte = 0L
                }
            }

            // Step 4: Disk Space Check
            val totalExpected = contentLength ?: 0L
            if (totalExpected > 0) {
                val remainingBytes = maxOf(0L, totalExpected - startByte)
                if (!fileService.checkDiskSpace(remainingBytes, destinationFile)) {
                    return@withContext DownloadResult(
                        success = false,
                        isInsufficientDiskSpace = true,
                        errorReason = "Insufficient disk space to complete download of $totalExpected bytes"
                    )
                }
            }

            // Step 5: Save or update part metadata
            fileService.writePartMetadata(
                destinationFile,
                DesktopDownloadFileService.PartMetadata(
                    url = url,
                    totalBytes = contentLength,
                    eTag = eTag,
                    lastModified = lastModified,
                    linkHash = link.url.hashCode(),
                    isHls = false
                )
            )

            // Step 6: Prepare target directory & stream
            partFile.parentFile?.mkdirs()
            val shouldAppend = startByte > 0
            fileOutputStream = FileOutputStream(partFile, shouldAppend)

            val totalBytesReport = if (totalExpected > 0) totalExpected else 0L
            val bytesWritten = AtomicLong(startByte)
            val bytesDownloaded = AtomicLong(startByte)

            var lastReportTime = System.currentTimeMillis()
            var lastReportBytes = startByte

            val notifyProgress = {
                val now = System.currentTimeMillis()
                val dt = maxOf(100L, now - lastReportTime)
                val currentBytes = bytesDownloaded.get()
                val speed = ((currentBytes - lastReportBytes) * 1000L) / dt
                lastReportTime = now
                lastReportBytes = currentBytes
                progressCallback(currentBytes, totalBytesReport, speed)
            }

            // Step 7: Stream Download Execution
            if (!hasRangeSupport || totalExpected <= 0 || totalExpected < MINIMUM_PARALLEL_SIZE) {
                // Single-stream sequential download
                val getRequest = requestClient.get(
                    url = url,
                    headers = if (startByte > 0 && hasRangeSupport) {
                        baseHeaders + mapOf("Range" to "bytes=$startByte-")
                    } else {
                        baseHeaders
                    },
                    referer = link.referer
                )

                if (!getRequest.isSuccessful || getRequest.code in 400..599) {
                    getRequest.okhttpResponse.close()
                    return@withContext DownloadResult(
                        success = false,
                        errorReason = "HTTP ${getRequest.code} error fetching stream"
                    )
                }

                val inputStream = getRequest.body.byteStream()
                val buffer = ByteArray(DEFAULT_STREAM_BUFFER_SIZE)
                var read: Int

                try {
                    while (inputStream.read(buffer).also { read = it } != -1) {
                        if (isCancelled()) {
                            fileOutputStream.flush()
                            fileOutputStream.close()
                            return@withContext DownloadResult(
                                success = false,
                                isCancelled = true,
                                bytesDownloaded = bytesDownloaded.get(),
                                totalBytes = totalBytesReport,
                                errorReason = "Download cancelled by user"
                            )
                        }

                        fileOutputStream.write(buffer, 0, read)
                        bytesDownloaded.addAndGet(read.toLong())
                        bytesWritten.addAndGet(read.toLong())

                        if (System.currentTimeMillis() - lastReportTime >= 1000L) {
                            notifyProgress()
                        }
                    }
                } finally {
                    inputStream.close()
                }
            } else {
                // Multi-connection parallel chunk download
                val remainingBytes = totalExpected - startByte
                val chunkCount = ((remainingBytes + DEFAULT_CHUNK_SIZE - 1) / DEFAULT_CHUNK_SIZE).toInt()
                val chunkRanges = LongArray(chunkCount) { idx -> startByte + idx * DEFAULT_CHUNK_SIZE }

                val currentChunkIndex = AtomicLong(0)
                val pendingData = HashMap<Long, ChunkResponse>()
                val fileMutex = Mutex()
                val isFailed = AtomicBoolean(false)
                var failReason: String? = null

                val workerCount = minOf(DEFAULT_PARALLEL_CONNECTIONS, chunkCount)
                val safeOutputStream = fileOutputStream

                val jobs = (0 until workerCount).map {
                    launch(Dispatchers.IO) {
                        val threadBuffer = ByteArray(DEFAULT_STREAM_BUFFER_SIZE)

                        while (isActive && !isFailed.get() && !isCancelled()) {
                            // Check memory throttle
                            var isThrottled = false
                            fileMutex.withLock {
                                if (bytesDownloaded.get() - bytesWritten.get() > RAM_THROTTLE_LIMIT_BYTES) {
                                    isThrottled = true
                                }
                            }
                            if (isThrottled) {
                                delay(200)
                                continue
                            }

                            val idx = currentChunkIndex.getAndIncrement().toInt()
                            if (idx >= chunkRanges.size) break

                            val chunkStart = chunkRanges[idx]
                            val chunkEnd = if (idx + 1 < chunkRanges.size) chunkRanges[idx + 1] else totalExpected

                            try {
                                resolveChunk(
                                    url = url,
                                    headers = baseHeaders,
                                    referer = link.referer,
                                    startByte = chunkStart,
                                    endByte = chunkEnd,
                                    buffer = threadBuffer
                                ) { chunkResponse ->
                                    fileMutex.withLock {
                                        if (isCancelled() || !isActive) return@withLock
                                        bytesDownloaded.addAndGet(chunkResponse.size)

                                        if (chunkResponse.startByte == bytesWritten.get()) {
                                            safeOutputStream.write(chunkResponse.bytes, 0, chunkResponse.size.toInt())
                                            bytesWritten.addAndGet(chunkResponse.size)
                                        } else {
                                            pendingData[chunkResponse.startByte] = chunkResponse.copy(
                                                bytes = chunkResponse.bytes.clone()
                                            )
                                        }

                                        // Flush consecutive chunks from queue
                                        while (true) {
                                            val pending = pendingData.remove(bytesWritten.get()) ?: break
                                            safeOutputStream.write(pending.bytes, 0, pending.size.toInt())
                                            bytesWritten.addAndGet(pending.size)
                                        }

                                        if (System.currentTimeMillis() - lastReportTime >= 1000L) {
                                            notifyProgress()
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                if (!isCancelled()) {
                                    isFailed.set(true)
                                    failReason = e.message ?: "Failed downloading chunk at byte $chunkStart"
                                }
                                break
                            }
                        }
                    }
                }

                jobs.forEach { it.join() }

                if (isCancelled()) {
                    fileOutputStream.flush()
                    fileOutputStream.close()
                    return@withContext DownloadResult(
                        success = false,
                        isCancelled = true,
                        bytesDownloaded = bytesDownloaded.get(),
                        totalBytes = totalBytesReport,
                        errorReason = "Download cancelled by user"
                    )
                }

                if (isFailed.get()) {
                    fileOutputStream.flush()
                    fileOutputStream.close()
                    return@withContext DownloadResult(
                        success = false,
                        bytesDownloaded = bytesDownloaded.get(),
                        totalBytes = totalBytesReport,
                        errorReason = failReason ?: "Parallel chunk download failed"
                    )
                }
            }

            fileOutputStream.flush()
            fileOutputStream.close()
            fileOutputStream = null

            // Step 8: Verify file integrity
            val finalPartLength = partFile.length()
            if (totalExpected > 0 && finalPartLength < totalExpected) {
                return@withContext DownloadResult(
                    success = false,
                    bytesDownloaded = finalPartLength,
                    totalBytes = totalExpected,
                    errorReason = "Downloaded file size ($finalPartLength) less than expected ($totalExpected)"
                )
            }

            // Step 9: Atomic Promotion
            if (isCancelled() || (commit != null && !commit(destinationFile))) {
                return@withContext DownloadResult(success = false, isCancelled = true,
                    errorReason = "Download cancelled before finalization")
            }
            if (commit == null) fileService.finalizePartFile(destinationFile)
            notifyProgress()

            return@withContext DownloadResult(
                success = true,
                bytesDownloaded = finalPartLength,
                totalBytes = finalPartLength
            )
        } catch (e: CancellationException) {
            fileOutputStream?.flush()
            fileOutputStream?.close()
            return@withContext DownloadResult(
                success = false,
                isCancelled = true,
                errorReason = "Download cancelled"
            )
        } catch (e: Exception) {
            fileOutputStream?.flush()
            fileOutputStream?.close()
            val cancelled = isCancelled() || (e.message?.contains("cancel", ignoreCase = true) == true)
            return@withContext DownloadResult(
                success = false,
                isCancelled = cancelled,
                errorReason = e.message ?: "Unexpected download error"
            )
        } finally {
            runCatching { fileOutputStream?.close() }
        }
    }

    /**
     * Downloads an HLS (M3U8) stream by extracting TS segments and decrypting AES-128 blocks via M3u8Helper2.
     */
    suspend fun downloadHls(
        link: ExtractorLink,
        destinationFile: File,
        isCancelled: () -> Boolean = { false },
        progressCallback: (bytesDownloaded: Long, totalBytes: Long, bytesPerSec: Long) -> Unit = { _, _, _ -> }
    ): DownloadResult = downloadHlsControlled(link, destinationFile, isCancelled, progressCallback, null)

    private suspend fun downloadHlsControlled(
        link: ExtractorLink,
        destinationFile: File,
        isCancelled: () -> Boolean = { false },
        progressCallback: (bytesDownloaded: Long, totalBytes: Long, bytesPerSec: Long) -> Unit = { _, _, _ -> },
        commit: ((File) -> Boolean)?
    ): DownloadResult = withContext(Dispatchers.IO) {
        val partFile = fileService.getPartFile(destinationFile)
        var fileOutputStream: OutputStream? = null

        try {
            val url = link.url.trim().replace(" ", "%20")
            val baseHeaders = mergeHeaders(link.headers, link.referer)

            val m3u8Stream = M3u8Helper.M3u8Stream(
                streamUrl = url,
                quality = link.quality,
                headers = baseHeaders
            )

            val hlsData = M3u8Helper2.hslLazy(
                playlistStream = m3u8Stream,
                selectBest = true,
                requireAudio = true
            )

            val totalSegments = hlsData.size
            if (totalSegments <= 0) {
                return@withContext DownloadResult(
                    success = false,
                    errorReason = "HLS playlist contained 0 playable segments"
                )
            }

            var startSegmentIndex = 0
            if (partFile.exists() && partFile.length() > 0) {
                val prevMeta = fileService.readPartMetadata(destinationFile)
                if (prevMeta != null && prevMeta.isHls && prevMeta.url == url) {
                    startSegmentIndex = prevMeta.hlsSegmentsDownloaded
                } else {
                    fileService.deletePartFiles(destinationFile)
                    startSegmentIndex = 0
                }
            }

            partFile.parentFile?.mkdirs()
            fileOutputStream = FileOutputStream(partFile, startSegmentIndex > 0)

            val bytesDownloaded = AtomicLong(partFile.length())
            var lastReportTime = System.currentTimeMillis()
            var lastReportBytes = bytesDownloaded.get()

            for (segIndex in startSegmentIndex until totalSegments) {
                if (isCancelled()) {
                    fileOutputStream.flush()
                    fileOutputStream.close()
                    fileService.writePartMetadata(
                        destinationFile,
                        DesktopDownloadFileService.PartMetadata(
                            url = url,
                            totalBytes = null,
                            isHls = true,
                            hlsSegmentsDownloaded = segIndex
                        )
                    )
                    return@withContext DownloadResult(
                        success = false,
                        isCancelled = true,
                        bytesDownloaded = bytesDownloaded.get(),
                        totalBytes = bytesDownloaded.get(),
                        errorReason = "HLS download cancelled by user"
                    )
                }

                val segmentBytes = hlsData.resolveLinkSafe(segIndex)
                    ?: return@withContext DownloadResult(
                        success = false,
                        bytesDownloaded = bytesDownloaded.get(),
                        totalBytes = bytesDownloaded.get(),
                        errorReason = "Failed downloading HLS segment $segIndex / $totalSegments"
                    )

                if (isCancelled()) {
                    return@withContext DownloadResult(success = false, isCancelled = true,
                        bytesDownloaded = bytesDownloaded.get(), errorReason = "HLS download cancelled before segment write")
                }
                fileOutputStream.write(segmentBytes)
                bytesDownloaded.addAndGet(segmentBytes.size.toLong())

                fileService.writePartMetadata(
                    destinationFile,
                    DesktopDownloadFileService.PartMetadata(
                        url = url,
                        totalBytes = null,
                        isHls = true,
                        hlsSegmentsDownloaded = segIndex + 1
                    )
                )

                val now = System.currentTimeMillis()
                if (now - lastReportTime >= 1000L) {
                    val dt = maxOf(100L, now - lastReportTime)
                    val currentBytes = bytesDownloaded.get()
                    val speed = ((currentBytes - lastReportBytes) * 1000L) / dt
                    lastReportTime = now
                    lastReportBytes = currentBytes
                    progressCallback(currentBytes, currentBytes, speed)
                }
            }

            fileOutputStream.flush()
            fileOutputStream.close()
            fileOutputStream = null

            // Atomic Promotion
            if (isCancelled() || (commit != null && !commit(destinationFile))) {
                return@withContext DownloadResult(success = false, isCancelled = true,
                    errorReason = "Download cancelled before finalization")
            }
            if (commit == null) fileService.finalizePartFile(destinationFile)
            progressCallback(bytesDownloaded.get(), bytesDownloaded.get(), 0L)

            return@withContext DownloadResult(
                success = true,
                bytesDownloaded = bytesDownloaded.get(),
                totalBytes = bytesDownloaded.get()
            )
        } catch (e: Exception) {
            fileOutputStream?.flush()
            fileOutputStream?.close()
            val cancelled = isCancelled() || e is CancellationException || (e.message?.contains("cancel", ignoreCase = true) == true)
            return@withContext DownloadResult(
                success = false,
                isCancelled = cancelled,
                errorReason = e.message ?: "Unexpected HLS download error"
            )
        } finally {
            runCatching { fileOutputStream?.close() }
        }
    }

    private suspend fun resolveChunk(
        url: String,
        headers: Map<String, String>,
        referer: String,
        startByte: Long,
        endByte: Long,
        buffer: ByteArray,
        callback: suspend (ChunkResponse) -> Unit
    ) {
        var current = startByte
        val stopAt = endByte
        if (current >= stopAt) return

        val rangeHeader = "bytes=$startByte-${endByte - 1}"
        val response = requestClient.get(
            url = url,
            headers = headers + mapOf("Range" to rangeHeader),
            referer = referer
        )

        if (!response.isSuccessful || response.code in 400..599) {
            response.okhttpResponse.close()
            throw IOException("HTTP ${response.code} error fetching range $rangeHeader")
        }

        val stream = response.body.byteStream()
        try {
            var read: Int
            while (stream.read(buffer, 0, buffer.size).also { read = it } >= 0) {
                val chunkStart = current
                current += read.toLong()

                if (current >= stopAt) {
                    val finalSize = (stopAt - chunkStart).toInt()
                    val slice = ByteArray(finalSize)
                    System.arraycopy(buffer, 0, slice, 0, finalSize)
                    callback(ChunkResponse(slice, chunkStart, stopAt))
                    break
                } else {
                    val slice = ByteArray(read)
                    System.arraycopy(buffer, 0, slice, 0, read)
                    callback(ChunkResponse(slice, chunkStart, current))
                }
            }
        } finally {
            stream.close()
        }
    }

    private fun mergeHeaders(providerHeaders: Map<String, String>, referer: String): Map<String, String> {
        val merged = mutableMapOf<String, String>()
        merged["User-Agent"] = USER_AGENT
        if (referer.isNotBlank()) {
            merged["Referer"] = referer
        }
        for ((k, v) in providerHeaders) {
            merged[k] = v
        }
        return merged
    }
}
