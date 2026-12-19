// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.downloader

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.utils.ExtractorLink
import kotlinx.serialization.Serializable
import java.io.File

/**
 * Lifecycle states of an item in the desktop download queue.
 */
@Serializable
enum class DownloadQueueState {
    PENDING,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED;

    val isTerminal: Boolean
        get() = this == COMPLETED || this == CANCELLED

    val isActive: Boolean
        get() = this == DOWNLOADING

    val isPausable: Boolean
        get() = this == DOWNLOADING || this == PENDING

    val isResumable: Boolean
        get() = this == PAUSED || this == FAILED
}

/**
 * Metadata identifying media content in the download queue.
 */
@Serializable
data class DownloadItemMetadata(
    val id: String,
    val title: String,
    val episodeName: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val posterUrl: String? = null,
    val tvType: TvType = TvType.Movie,
    val apiName: String = "",
    val url: String = "",
    val parentUrl: String? = null,
    val playbackEpisodeKey: String? = null
) {
    /**
     * Unique key for duplicate prevention (e.g. same provider + show + season + episode).
     */
    val duplicateKey: String
        get() = "${apiName.trim().lowercase()}:${title.trim().lowercase()}:s${season ?: 0}e${episode ?: 0}"
}

/**
 * Serializable link metadata for mirror fallbacks.
 * Sensitive headers (cookies, auth tokens) are sanitized prior to storage.
 */
@Serializable
data class DownloadLinkMetadata(
    val source: String = "",
    val name: String = "",
    val url: String,
    val referer: String = "",
    val quality: Int = 1080,
    val isM3u8: Boolean = false,
    val headers: Map<String, String> = emptyMap()
) {
    companion object {
        private val SENSITIVE_HEADERS = setOf("cookie", "authorization", "token", "password", "key", "auth")

        fun fromExtractorLink(link: ExtractorLink): DownloadLinkMetadata {
            val safeHeaders = link.headers.filterNot { (k, _) ->
                val lower = k.lowercase()
                SENSITIVE_HEADERS.any { lower.contains(it) }
            }
            return DownloadLinkMetadata(
                source = link.source,
                name = link.name,
                url = link.url,
                referer = link.referer,
                quality = link.quality,
                isM3u8 = link.isM3u8 || link.url.contains(".m3u8", ignoreCase = true),
                headers = safeHeaders
            )
        }
    }

    fun toExtractorLink(): ExtractorLink {
        return ExtractorLink(
            source = source,
            name = name,
            url = url,
            referer = referer,
            quality = quality,
            type = if (isM3u8) com.lagradost.cloudstream3.utils.ExtractorLinkType.M3U8 else com.lagradost.cloudstream3.utils.ExtractorLinkType.VIDEO,
            headers = headers
        )
    }
}

/**
 * Core entity representing a trackable download item in the queue.
 */
@Serializable
data class DesktopDownloadQueueItem(
    val id: String,
    val metadata: DownloadItemMetadata,
    val links: List<DownloadLinkMetadata>,
    val selectedLinkIndex: Int = 0,
    val destinationFilePath: String,
    val partFilePath: String = destinationFilePath + ".part",
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val bytesPerSecond: Long = 0L,
    val state: DownloadQueueState = DownloadQueueState.PENDING,
    val errorMessage: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
    val pausedAt: Long? = null
) {
    val progressPercentage: Float
        get() {
            val total = totalBytes ?: return 0f
            if (total <= 0L) return 0f
            return ((downloadedBytes.toDouble() / total.toDouble()) * 100.0).toFloat().coerceIn(0f, 100f)
        }

    val destinationFile: File
        get() = File(destinationFilePath)

    val partFile: File
        get() = File(partFilePath)
}

/**
 * Root container for persistent queue serialization.
 */
@Serializable
data class DesktopDownloadQueueState(
    val version: Int = 1,
    val maxConcurrentDownloads: Int = 1,
    val items: List<DesktopDownloadQueueItem> = emptyList()
)
