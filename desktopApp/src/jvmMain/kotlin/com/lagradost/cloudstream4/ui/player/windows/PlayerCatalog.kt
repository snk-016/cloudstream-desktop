// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4.ui.player.windows

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream4.core.APIRepository
import com.lagradost.cloudstream4.downloader.DesktopDownloadQueueItem
import com.lagradost.cloudstream4.downloader.DownloadQueueState
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.player.*
import com.lagradost.cloudstream4.viewmodels.ResultUiState
import java.io.ByteArrayOutputStream
import java.io.File
import coil3.BitmapImage
import coil3.PlatformContext
import coil3.SingletonImageLoader
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import kotlinx.serialization.json.*

// Only short display labels cross the browser boundary. Never serialize a provider object.
internal fun label(raw: String?, fallback: String): String {
    val text = raw?.trim().orEmpty()
    if (text.isBlank() || text.length > 120 || text.any { it.isISOControl() } ||
        Regex("""(?i)://|[/\\@?=&%#]|cookie|bearer|authorization|token|password|[a-z0-9_-]{36}""").containsMatchIn(text)) return fallback
    return text
}

// Provider quality 400 is the API unknown sentinel. Keep decoded height separate.
internal fun advertised(name: String, quality: Int?): String {
    val height = quality?.takeIf { it in 100..8640 && it != 400 }
    if (Regex("""(?i)\b[1-9]\d{2,3}p\b""").containsMatchIn(name)) return name
    return name + " · " + (height?.let { "${it}p" } ?: "Unknown")
}

internal data class Source(val item: MediaItem, val type: ExtractorLinkType?, val name: String, val quality: Int = 0)
private data class Entry(val key: String, val title: String, val episode: Episode?, val files: List<Source>)

internal class PlayerCatalog(
    private val initial: MediaItem, type: ExtractorLinkType?, details: ResultUiState,
    downloads: List<DesktopDownloadQueueItem>, private val library: DesktopLibraryManager
) {
    private val title = label(initial.libraryItem?.title ?: initial.title, "CloudStream")
    private val local = type == null
    private val files = if (!local) emptyList() else downloads.filter {
        it.state == DownloadQueueState.COMPLETED && it.metadata.localMedia(it.destinationFile).mediaId == initial.mediaId
    }.sortedWith(compareBy({ it.metadata.season }, { it.metadata.episode }))
    private fun fileSource(row: DesktopDownloadQueueItem): Source {
        val source = row.links.getOrNull(row.selectedLinkIndex)
        val name = label(source?.name, "Downloaded file")
        return Source(row.metadata.localMedia(row.destinationFile), null, advertised(name, source?.quality), source?.quality?.takeUnless { it == 400 } ?: 0)
    }
    private fun caption(s: Int?, e: Int?, name: String?) =
        listOfNotNull(s?.let { "S$it" }, e?.let { "E$it" }, label(name, "").ifEmpty { null }).joinToString(" ")
    private var entries = when {
        initial.episodeKey == null -> emptyList()
        local -> files.groupBy { fileSource(it).item.episodeKey }.mapNotNull { (key, group) ->
            val meta = group.first().metadata
            key?.let { Entry(it, caption(meta.season,meta.episode,meta.episodeName), null, group.map(::fileSource)) }
        }
        else -> details.allEpisodes.map { ep ->
            Entry(DesktopLibraryManager.generateEpisodeKey(ep.season, ep.episode, ep.data),
                caption(ep.season,ep.episode,ep.name), ep, emptyList())
        }.distinctBy { it.key }
    }
    var index = entries.indexOfFirst { it.key == initial.episodeKey }
        private set
    // Only page-relative slots cross the bridge. Playback always uses the full list.
    private val pageSize = 100
    private var offset = index.coerceAtLeast(0) / pageSize * pageSize
    fun reverseOrder() {
        if (index < 0) return
        entries = entries.reversed()
        index = entries.lastIndex - index
        offset = index / pageSize * pageSize
    }
    fun turnPage(direction: Int): Boolean {
        if (direction != -1 && direction != 1) return false
        val start = offset + direction * pageSize
        if (start !in entries.indices) return false
        offset = start
        return true
    }
    fun episodeSlot(code: Int): Int? {
        if (code !in 2000 until 2000 + pageSize) return null
        return (offset + (code - 2000)).takeIf { it in entries.indices }
    }
    private fun fromLink(link: ExtractorLink, item: MediaItem): Source {
        val headers = link.headers.toMutableMap()
        if (link.referer.isNotBlank() && headers.keys.none { it.equals("referer",true) }) headers["Referer"] = link.referer
        return Source(item.copy(url=link.url,headers=headers), link.type, advertised(label(link.name,"Source"),link.quality), link.quality.takeUnless { it == 400 } ?: 0)
    }
    private var sources = (if (local) entries.getOrNull(index)?.files ?: files.filter { it.metadata.episode == null }.map(::fileSource)
        else details.extractedLinks.map { fromLink(it,initial) }).take(64)
    var selected = sources.indexOfFirst { it.item.url == initial.url && it.type == type }
        private set
    init {
        if (selected < 0) {
            sources = (listOf(Source(initial,type,if(local) label(initial.title, "Local file") else "Source · Unknown")) + sources).take(64)
            selected = 0
        }
    }
    fun recovery() = SourceRecovery(sources, selected)
    val current get() = sources[selected]
    val hasNext get() = index >= 0 && index + 1 < entries.size
    fun select(i: Int): Boolean {
        if (i !in sources.indices || i == selected) return false
        selected = i
        return true
    }
    suspend fun episode(i: Int): (() -> Unit)? {
        val entry = entries.getOrNull(i) ?: return null
        if (index < 0 || index == i) return null
        val options = if (local) entry.files.filter { File(it.item.url).isFile } else {
            val provider = APIHolder.getApiFromNameNull(initial.apiName ?: return null) ?: return null
            val links = CopyOnWriteArrayList<ExtractorLink>()
            val subs = CopyOnWriteArrayList<SubtitleTrack>()
            APIRepository(provider).loadLinks(requireNotNull(entry.episode).data, false,
                subtitleCallback = { sub: SubtitleFile ->
                    if (subs.size < 64) subs.add(SubtitleTrack(sub.url, sub.lang, sub.lang, sub.url, true, sub.headers.orEmpty()))
                }, callback = { if (links.size < 64) links.add(it) })
            val next = initial.copy(title = "$title · ${entry.title}",episodeKey=entry.key,
                subtitles=subs.toList(),startPositionMs=0)
            links.sortedByDescending { it.quality }.map { fromLink(it,next) }
        }
        if (options.isEmpty()) return null
        // Commit on the playback coroutine only if this request is still current.
        val nextSources = options.take(64)
        return {
            selected = nextSources.indexOfFirst { it.name == current.name }.coerceAtLeast(0)
            sources = nextSources
            index = i
            offset = i / pageSize * pageSize
        }
    }

    // Local preview strips contain ten equally spaced 160x90 frames. Decode and
    // re-encode bounded pixels so no path, metadata or active content is forwarded.
    private fun preview(path: String, tile: Int? = null): String? = runCatching {
        val file = File(path).let { File(it.parentFile, it.nameWithoutExtension + ".preview.jpg") }
        if (!file.isFile || file.length() !in 1..256000 || java.nio.file.Files.isSymbolicLink(file.toPath())) return null
        val reader = ImageIO.getImageReadersByFormatName("JPEG").next()
        val image = try {
            ImageIO.createImageInputStream(file).use {
                reader.input = it
                if (reader.getWidth(0) != 1600 || reader.getHeight(0) != 90) return null
                reader.read(0)
            }
        } finally { reader.dispose() }
        val out = ByteArrayOutputStream()
        ImageIO.write(if(tile == null) image else image.getSubimage(tile*160,0,160,90),"jpg",out)
        Base64.getEncoder().encodeToString(out.toByteArray())
    }.getOrNull()

    // Only reuse decoded posters already present in the app cache. Opening
    // the sidebar must never initiate a request or disclose a poster URL.
    private fun cachedPoster(url: String?): String? = runCatching {
        if (url.isNullOrBlank()) return null
        val cache = SingletonImageLoader.get(PlatformContext.INSTANCE).memoryCache ?: return null
        val key = cache.keys.firstOrNull { it.key == url } ?: return null
        val bitmap = (cache[key]?.image as? BitmapImage)?.bitmap ?: return null
        Surface.makeRasterN32Premul(160,90).use { surface ->
            Image.makeFromBitmap(bitmap).use { image ->
                surface.canvas.drawImageRect(image,Rect.makeWH(160f,90f))
            }
            surface.makeImageSnapshot().use { image ->
                image.encodeToData(EncodedImageFormat.JPEG,80)?.use {
                    Base64.getEncoder().encodeToString(it.bytes)
                }
            }
        }
    }.getOrNull()

    fun metadata(failed: List<Int>) = buildJsonObject {
        put("title", title)
        put("episode", index)
        put("offset", offset)
        put("count", entries.size)
        put("playing", entries.getOrNull(index)?.title?.ifBlank { "Episode ${index + 1}" }.orEmpty())
        put("source", selected)
        putJsonArray("failed") { failed.forEach { add(it) } }
        putJsonArray("sources") { sources.forEach { add(it.name) } }
        if(local) preview(current.item.url)?.let { put("strip",it) }
        val watched = initial.mediaId?.let { library.getItem(it)?.watchedEpisodes }
        putJsonArray("episodes") {
            for (i in offset until minOf(entries.size, offset + pageSize)) addJsonObject {
                val e = entries[i]
                put("name",e.title.ifBlank { "Episode ${i+1}" })
                put("watched",watched?.containsKey(e.key)==true)
                if (kotlin.math.abs(i-index)<10) {
                    val thumb = if(local) preview(e.files.first().item.url,2) else cachedPoster(e.episode?.posterUrl)
                    thumb?.let { put("image",it) }
                }
            }
        }
    }.toString()
}
