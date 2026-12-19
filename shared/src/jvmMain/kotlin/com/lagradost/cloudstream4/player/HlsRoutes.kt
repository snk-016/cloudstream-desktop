// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4.player

import okhttp3.HttpUrl
import java.util.UUID

/** One master level. No upstream text is passed through as an unchecked URI or tag. */
internal class HlsRoutes(private val local: String) {
    // Diagnostics contain only predefined categories and a 1-based line number.
    class Rejected(val rule: String, val line: Int) : IllegalArgumentException()

    class Resource(val url: HttpUrl, val playlist: Boolean, val credentials: Boolean) {
        val interruptedReads = java.util.concurrent.atomic.AtomicInteger()
    }
    private val paths = mutableMapOf<Triple<HttpUrl, Boolean, Boolean>, String>()
    private val resources = mutableMapOf<String, Resource>()
    private var budget = 4 * 1024 * 1024
    private var disposed = false

    @Synchronized fun lookup(path: String) = resources[path]

    @Synchronized fun clear() {
        disposed = true
        paths.clear()
        resources.clear()
    }

    @Synchronized private fun register(url: HttpUrl, playlist: Boolean, credentials: Boolean, line: Int): String {
        if (disposed) throw Rejected("DISPOSED", line)
        return paths.getOrPut(Triple(url, playlist, credentials)) {
            budget -= url.toString().length
            if (resources.size >= 8192 || budget < 0) throw Rejected("MAPPING_LIMIT", line)
            val suffix = if (playlist) "m3u8" else when (val ext = url.encodedPath.substringAfterLast('.').lowercase()) {
                "mp4", "m4s", "aac", "vtt", "mp3" -> ext
                else -> "ts"
            }
            val path = "/hls/${UUID.randomUUID()}.$suffix"
            resources[path] = Resource(url, playlist, credentials)
            local + path
        }
    }

    fun rewrite(bytes: ByteArray, base: HttpUrl, root: Boolean, credentials: Boolean): ByteArray {
        var number = 0
        fun reject(rule: String): Nothing = throw Rejected(rule, number)
        fun validate(ok: Boolean, rule: String) { if (!ok) reject(rule) }
        validate(bytes.size <= MAX_BYTES, "SIZE")
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        number = 1
        if (!text.startsWith("#EXTM3U")) {
            val first = text.trimStart().firstOrNull()
            reject(when (first) {
                null -> "EMPTY"
                '<' -> "MARKUP"
                '{', '[' -> "JSON_LIKE"
                '\uFEFF' -> "BOM"
                '#' -> "PREAMBLE"
                else -> "HEADER"
            })
        }
        fun route(value: String, playlist: Boolean): String {
            validate(value.isNotEmpty() && value.none { it.isWhitespace() || it in "\\{}" }, "URI_SYNTAX")
            val url = base.resolve(value) ?: reject("URI_RESOLUTION")
            validate(valid(url), "INVALID_URL")
            validate(!base.isHttps || url.isHttps, "DOWNGRADE")
            val scoped = credentials && base.scheme == url.scheme && base.host == url.host && base.port == url.port
            return register(url, playlist, scoped, number)
        }
        var master = false
        var media = false
        var target = false
        var pending: Boolean? = null
        var count = 0
        var ended = false
        var cacheHintSeen = false
        val output = StringBuilder()
        text.lineSequence().forEachIndexed { index, line ->
            number = index + 1
            validate(index < 16384, "LINE_COUNT")
            validate(line.length <= 8192, "LINE_SIZE")
            validate(line.none { it.isISOControl() }, "CONTROL_CHARACTER")
            if (line.isEmpty()) return@forEachIndexed
            val tag = line.substringBefore(':')
            val value = line.substringAfter(':', "")
            val safe = when {
                index == 0 -> { validate(line == "#EXTM3U", "HEADER"); line }
                !line.startsWith('#') -> {
                    val playlist = pending ?: reject("UNEXPECTED_URI")
                    pending = null
                    count++
                    route(line, playlist)
                }
                !line.startsWith("#EXT") -> return@forEachIndexed
                tag == "#EXT-X-KEY" || tag == "#EXT-X-SESSION-KEY" -> {
                    if (line != "#EXT-X-KEY:METHOD=NONE") throw UnsupportedPlayback(
                        PlaybackFailure.ENCRYPTION.description, PlaybackFailure.ENCRYPTION)
                    media = true
                    line
                }
                tag == "#EXT-X-STREAM-INF" || tag == "#EXT-X-MEDIA" || tag == "#EXT-X-MAP" -> {
                    val map = tag == "#EXT-X-MAP"
                    if (map) media = true else master = true
                    validate(pending == null && (map || root), "NESTING")
                    val fields = linkedMapOf<String, String>()
                    var offset = 0
                    while (offset < value.length) {
                        val match = attribute.matchAt(value, offset) ?: reject("ATTRIBUTE_SYNTAX")
                        val (name, raw) = match.destructured
                        validate(name !in fields, "DUPLICATE_ATTRIBUTE")
                        if (name !in allowed.getValue(tag)) reject(when (tag) {
                            "#EXT-X-MAP" -> "MAP_ATTRIBUTE"
                            "#EXT-X-MEDIA" -> "MEDIA_ATTRIBUTE"
                            else -> "VARIANT_ATTRIBUTE"
                        })
                        fields[name] = if (name == "URI") {
                            validate(raw.startsWith('"'), "URI_QUOTES")
                            "\"" + route(raw.drop(1).dropLast(1), !map) + "\""
                        } else {
                            // Do not expose arbitrary provider metadata, URLs or embedded attribute syntax.
                            validate(raw.length <= 256 && raw.none { it in ":?&=%{}" }, "ATTRIBUTE_VALUE")
                            raw
                        }
                        offset = match.range.last + 1
                    }
                    validate(fields.isNotEmpty() && !value.endsWith(','), "ATTRIBUTE_LIST")
                    if (map) {
                        validate("URI" in fields, "MAP_URI")
                        fields["BYTERANGE"]?.let { validate(range.matches(it.removeSurrounding("\"")), "MAP_RANGE") }
                    }
                    if (tag == "#EXT-X-MEDIA") {
                        validate(fields["TYPE"] in setOf("AUDIO", "SUBTITLES"), "MEDIA_TYPE")
                        validate("GROUP-ID" in fields && "NAME" in fields, "MEDIA_LABEL")
                        if (fields["TYPE"] == "SUBTITLES") validate("URI" in fields, "SUBTITLE_URI")
                    }
                    if (tag == "#EXT-X-STREAM-INF") {
                        validate((fields["BANDWIDTH"]?.toLongOrNull() ?: 0) > 0, "BANDWIDTH")
                        pending = true
                    }
                    tag + ":" + fields.entries.joinToString(",") { "${it.key}=${it.value}" }
                }
                tag == "#EXTINF" -> {
                    validate(pending == null && !ended, "SEGMENT_ORDER")
                    media = true
                    pending = false
                    val seconds = value.substringBefore(',')
                    validate(duration.matches(seconds), "DURATION")
                    "#EXTINF:$seconds,"
                }
                tag in numbers -> {
                    validate(value.all { it in '0'..'9' } && value.toLongOrNull() != null, "NUMBER")
                    if (tag != "#EXT-X-VERSION") media = true
                    if (tag == "#EXT-X-TARGETDURATION") {
                        validate(value.toLong() > 0, "TARGET_DURATION")
                        target = true
                    }
                    line
                }
                tag == "#EXT-X-BYTERANGE" -> { validate(pending == false && range.matches(value), "BYTE_RANGE"); line }
                line == "#EXT-X-ENDLIST" -> { validate(!ended && pending == null && media, "ENDLIST"); ended = true; line }
                line == "#EXT-X-INDEPENDENT-SEGMENTS" -> line
                line in mediaFlags -> { media = true; line }
                tag == "#EXT-X-ALLOW-CACHE" -> {
                    // Legacy metadata only. Both values leave the relay's no-store policy intact.
                    validate(!cacheHintSeen && (line == "#EXT-X-ALLOW-CACHE:YES" ||
                        line == "#EXT-X-ALLOW-CACHE:NO"), "ALLOW_CACHE_TAG")
                    cacheHintSeen = true
                    return@forEachIndexed
                }
                tag == "#EXT-X-PROGRAM-DATE-TIME" -> return@forEachIndexed
                else -> reject(when (tag) {
                    "#EXT-X-START" -> "START_TAG"
                    "#EXT-X-DATERANGE" -> "DATERANGE_TAG"
                    "#EXT-X-I-FRAME-STREAM-INF" -> "IFRAME_TAG"
                    "#EXT-X-SESSION-DATA" -> "SESSION_DATA_TAG"
                    "#EXT-X-DEFINE" -> "DEFINE_TAG"
                    "#EXT-X-GAP" -> "GAP_TAG"
                    "#EXT-X-PART", "#EXT-X-SERVER-CONTROL", "#EXT-X-PART-INF",
                    "#EXT-X-PRELOAD-HINT", "#EXT-X-RENDITION-REPORT", "#EXT-X-SKIP" -> "LOW_LATENCY_TAG"
                    else -> "UNSUPPORTED_TAG"
                })
            }
            validate(!(master && media), "MIXED_PLAYLIST")
            output.appendLine(safe)
            validate(output.length <= 2 * MAX_BYTES, "OUTPUT_LIMIT")
        }
        validate(pending == null, "MISSING_URI")
        validate(count > 0, "NO_ENTRIES")
        validate(master || target, "NO_TARGET_DURATION")
        return output.toString().encodeToByteArray()
    }

    companion object {
        const val MAX_BYTES = 1024 * 1024
        fun valid(url: HttpUrl) = url.username.isEmpty() && url.password.isEmpty() &&
            url.fragment == null && url.toString().length <= 8192
        private val attribute = Regex("""([A-Z0-9-]+)=("[^"\\]*"|[A-Za-z0-9.-]+)(?:,|$)""")
        private val duration = Regex("[0-9]{1,8}([.][0-9]{1,12})?")
        private val range = Regex("[1-9][0-9]{0,17}(@[0-9]{1,18})?")
        private val numbers = setOf("#EXT-X-TARGETDURATION", "#EXT-X-VERSION", "#EXT-X-MEDIA-SEQUENCE", "#EXT-X-DISCONTINUITY-SEQUENCE")
        private val mediaFlags = setOf("#EXT-X-DISCONTINUITY", "#EXT-X-PLAYLIST-TYPE:VOD", "#EXT-X-PLAYLIST-TYPE:EVENT")
        private val allowed = mapOf(
            "#EXT-X-MAP" to setOf("URI", "BYTERANGE"),
            "#EXT-X-STREAM-INF" to setOf("BANDWIDTH", "AVERAGE-BANDWIDTH", "CODECS", "RESOLUTION", "FRAME-RATE",
                "AUDIO", "VIDEO", "SUBTITLES", "CLOSED-CAPTIONS", "VIDEO-RANGE"),
            "#EXT-X-MEDIA" to setOf("TYPE", "URI", "GROUP-ID", "LANGUAGE", "ASSOC-LANGUAGE", "NAME",
                "DEFAULT", "AUTOSELECT", "FORCED", "INSTREAM-ID", "CHARACTERISTICS", "CHANNELS")
        )
    }
}
