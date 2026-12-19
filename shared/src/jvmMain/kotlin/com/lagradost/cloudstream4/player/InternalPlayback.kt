// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4.player

import android.webkit.CookieManager
import com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream4.downloader.DownloadItemMetadata
import com.lagradost.cloudstream4.library.DesktopLibraryItem
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Owns every relay until native disposal. No browser receives the prepared item. */
class InternalPlayback internal constructor(
    private val owner: ExternalPlayerManager,
    private val generation: Long,
    val item: MediaItem,
    private val leases: List<Closeable>
) : Closeable {
    private val closed = AtomicBoolean()
    val accessDenied get() = leases.any { it is ProgressivePlaybackRelay && it.accessDenied }
    val hlsActivity get() = (leases.firstOrNull() as? ProgressivePlaybackRelay)?.hlsActivity
    val failure get() = (leases.firstOrNull() as? ProgressivePlaybackRelay)?.failure
    val current get() = !closed.get() && owner.currentSessionId == generation

    suspend fun confirm(state: PlayerState) {
        val id = item.mediaId ?: return
        if (!current || state.playbackState !in setOf(PlaybackState.PLAYING, PlaybackState.PAUSED, PlaybackState.ENDED)) return
        if (item.libraryItem == null && id.startsWith("offline:")) {
            // Old queue entries have no title page. Do not invent a navigable library URL.
            val position = state.currentPositionMs
            if (position > 0 && state.durationMs > 0 && current) {
                val resume = if (position >= state.durationMs * 0.95) 0L else position
                owner.preferenceStore.getString(id, "").set(resume.toString())
            }
            return
        }
        owner.libraryManager?.recordPlayback(id, item.episodeKey, state.currentPositionMs,
            state.durationMs, item.libraryItem) { current }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) leases.forEach { it.close() }
    }
}

fun DownloadItemMetadata.localMedia(file: File): MediaItem {
    val key = playbackEpisodeKey ?: if (season != null || episode != null || episodeName != null)
        DesktopLibraryManager.generateEpisodeKey(season, episode) else null
    // Legacy episode downloads only stored extractor data. Never use it as a title URL.
    val parent = parentUrl ?: if (key == null) url else ""
    val identity = if (parent.isNotBlank()) DesktopLibraryManager.generateId(apiName, parent)
        else "offline:$id"
    return MediaItem(url = file.absolutePath, title = title, posterUrl = posterUrl,
        mediaId = identity, apiName = apiName, episodeKey = key, contentType = tvType,
        libraryItem = parent.takeIf { it.isNotBlank() }?.let {
            DesktopLibraryItem(identity, title, it, apiName, tvType, posterUrl)
        })
}

class UnsupportedPlayback(message: String, val reason: PlaybackFailure = PlaybackFailure.UNKNOWN) : IllegalArgumentException(message)

/** Null format is reserved for a file selected from the download queue. */
fun ExternalPlayerManager.prepareInternal(item: MediaItem, format: ExtractorLinkType?): InternalPlayback {
    val leases = mutableListOf<Closeable>()
    fun reject(): Nothing = throw UnsupportedPlayback("Unsupported playback source or headers.")
    fun prepare(url: String, headers: Map<String, String>, adaptive: Boolean, subtitle: Boolean): MediaItem {
        val dest = parseValidHttpDestination(url) ?: reject()
        if (java.net.URI(url.trim()).rawUserInfo != null) reject()
        val lower = headers.mapKeys { it.key.lowercase() }
        if (lower.size != headers.size || lower.any { (key, value) ->
                key !in setOf("cookie","authorization","origin","referer","user-agent") ||
                    value.any { it.code < 32 || it.code == 127 }
            }) reject()
        lower["cookie"]?.let { if (parseCookiePairs(it) == null) reject() }
        val session = WindowsWebViewSessionResolver.getCachedSession(dest.asciiHost)
        val snapshot = CookieManager.getInstance().snapshotForPlayback(dest.asciiHost)
        val input = MediaItem(url, headers)
        val explicit = explicitPlaybackCookies(input)
        val cookies = { target: String -> composeCookies(explicit, snapshot(target)) }
        val upstream = buildMap {
            (lower["user-agent"] ?: session?.userAgent)?.let { put("User-Agent", it) }
            lower["referer"]?.let { put("Referer", it) }
            lower["authorization"]?.let { put("Authorization", it) }
            ProgressivePlaybackRelay.playbackOrigin(headers)?.let { put("Origin", it) }
        }
        if (adaptive) {
            if (lower.keys.any { it !in setOf("user-agent","referer") } || cookies(dest.normalizedUrl).isNotEmpty()) {
                if (format != ExtractorLinkType.M3U8)
                    throw UnsupportedPlayback(PlaybackFailure.PROTECTED.description, PlaybackFailure.PROTECTED)
                val relay = ProgressivePlaybackRelay.open(dest.normalizedUrl, upstream, cookies, hls = true)
                leases.add(relay)
                return MediaItem(relay.url)
            }
            return MediaItem(dest.normalizedUrl, upstream)
        }
        if (ProgressivePlaybackRelay.isAdaptivePath(url)) reject()
        val relay = if (subtitle) openSubtitleRelay(url, upstream, cookies) else openRelay(url, upstream, cookies)
        leases.add(relay)
        return MediaItem(relay.url)
    }
    try {
        val source = when (format) {
            null -> {
                if (item.headers.isNotEmpty() || item.subtitles.isNotEmpty()) reject()
                val file = File(item.url)
                if (!file.isAbsolute || !file.isFile || ProgressivePlaybackRelay.isAdaptivePath(file.name)) reject()
                MediaItem(file.canonicalPath)
            }
            ExtractorLinkType.VIDEO -> prepare(item.url, item.headers, false, false)
            ExtractorLinkType.M3U8, ExtractorLinkType.DASH -> prepare(item.url, item.headers, true, false)
            else -> reject()
        }
        val preferred = preferenceStore.getString("player_subtitles_language_key", "en").get()
        if (item.subtitles.size + leases.size > 8)
            throw UnsupportedPlayback("Too many separate subtitle sources for secure playback.")
        val subtitles = item.subtitles.sortedByDescending {
            it.language.equals(preferred,true) || it.name.contains(preferred,true)
        }.mapIndexed { index, track ->
            val sub = prepare(track.uri ?: reject(), track.headers, false, true)
            track.copy(id = (index + 1).toString(), uri = sub.url, headers = emptyMap())
        }
        val resume = item.mediaId?.let { id ->
            if (item.libraryItem == null && id.startsWith("offline:"))
                preferenceStore.getString(id, "").get().toLongOrNull()
            else libraryManager?.resumePosition(id, item.episodeKey)
        } ?: 0
        val prepared = item.copy(url = source.url, headers = source.headers, subtitles = subtitles,
            startPositionMs = if (item.startPositionMs > 0) item.startPositionMs else resume)
        return InternalPlayback(this, beginInternal(), prepared, leases)
    } catch (failure: Throwable) {
        leases.forEach { it.close() }
        throw failure
    }
}
