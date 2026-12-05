package com.lagradost.cloudstream4.player

/** Rewrites a bounded, clear VOD playlist. Unknown tags fail closed. */
internal object HlsRelayManifest {
    private val valueTags = setOf(
        "#EXT-X-VERSION", "#EXT-X-TARGETDURATION", "#EXT-X-MEDIA-SEQUENCE",
        "#EXT-X-DISCONTINUITY-SEQUENCE", "#EXT-X-BYTERANGE"
    )
    private val flagTags = setOf("#EXT-X-INDEPENDENT-SEGMENTS", "#EXT-X-DISCONTINUITY", "#EXT-X-ENDLIST")
    private val attribute = Regex("""([A-Z0-9-]+)=("[^"\r\n]*"|[A-Za-z0-9.+-]+)""")
    private val streamAttributes = setOf("BANDWIDTH", "AVERAGE-BANDWIDTH", "CODECS", "RESOLUTION",
        "FRAME-RATE", "AUDIO", "VIDEO", "CLOSED-CAPTIONS", "VIDEO-RANGE")
    private val renditionAttributes = setOf("TYPE", "GROUP-ID", "NAME", "LANGUAGE", "ASSOC-LANGUAGE",
        "DEFAULT", "AUTOSELECT", "CHANNELS", "URI", "CHARACTERISTICS")

    fun rewrite(text: String, local: (String, Boolean) -> String?): String? {
        val lines = text.removePrefix("\uFEFF").lineSequence().map(String::trim).toList()
        if (lines.firstOrNull() != "#EXTM3U" || lines.size > 8192) return null
        val output = mutableListOf("#EXTM3U")
        var pending: Boolean? = null // true for a child playlist, false for a media segment
        var variants = 0
        var segments = 0
        var ended = false
        var masterTag = false
        var mediaTag = false
        for (line in lines.drop(1)) {
            if (line.isEmpty() || line.startsWith('#') && !line.startsWith("#EXT")) continue
            if (ended || line.length > 8192 || line.any { it.code < 32 || it.code == 127 }) return null
            if (!line.startsWith('#')) {
                val playlist = pending ?: return null
                if (playlist) variants++ else segments++
                output += local(line, playlist) ?: return null
                pending = null
                continue
            }
            val tag = line.substringBefore(':')
            val value = line.substringAfter(':', "")
            if (pending != null && !(pending == false && tag == "#EXT-X-BYTERANGE")) return null
            when (tag) {
                "#EXT-X-STREAM-INF" -> {
                    val attributes = parseAttributes(value) ?: return null
                    if (attributes.keys.any { it !in streamAttributes } ||
                        attributes["BANDWIDTH"]?.toLongOrNull()?.let { it > 0 } != true) return null
                    pending = true
                    output += line
                }
                "#EXT-X-MEDIA" -> {
                    masterTag = true
                    val attrs = parseAttributes(value) ?: return null
                    if (attrs.keys.any { it !in renditionAttributes } || attrs["TYPE"] !in setOf("AUDIO", "VIDEO")) return null
                    output += replaceUri(tag, attrs, true, local, required = false) ?: return null
                }
                "#EXT-X-MAP" -> {
                    mediaTag = true
                    val attrs = parseAttributes(value) ?: return null
                    if (attrs.keys.any { it != "URI" && it != "BYTERANGE" }) return null
                    if (attrs["BYTERANGE"]?.let { !validRange(it.removeSurrounding("\"")) } == true) return null
                    output += replaceUri(tag, attrs, false, local, required = true) ?: return null
                }
                "#EXTINF" -> {
                    val duration = value.substringBefore(',')
                    if (!duration.matches(Regex("[0-9]{1,10}(\\.[0-9]{1,10})?")) || ',' !in value) return null
                    pending = false
                    output += "#EXTINF:$duration,"
                }
                "#EXT-X-PLAYLIST-TYPE" -> {
                    mediaTag = true
                    if (value != "VOD") return null
                    output += line
                }
                in valueTags -> {
                    if (tag != "#EXT-X-VERSION") mediaTag = true
                    if (tag == "#EXT-X-BYTERANGE") {
                        if (pending != false || !validRange(value)) return null
                    } else if (!value.matches(Regex("[0-9]{1,19}")) || value.toLongOrNull() == null) return null
                    output += line
                }
                in flagTags -> {
                    if (line != tag) return null
                    if (tag != "#EXT-X-INDEPENDENT-SEGMENTS") mediaTag = true
                    if (tag == "#EXT-X-ENDLIST") ended = true
                    output += line
                }
                // No keys, session data, variables, live low-latency tags or alternate fetch rules.
                else -> return null
            }
        }
        if (pending != null || !(variants > 0 && segments == 0 && !mediaTag ||
                segments > 0 && variants == 0 && !masterTag && ended)) return null
        return output.joinToString("\n", postfix = "\n")
    }

    private fun parseAttributes(value: String): LinkedHashMap<String, String>? {
        val result = linkedMapOf<String, String>()
        var index = 0
        while (index < value.length) {
            val match = attribute.matchAt(value, index) ?: return null
            if (result.put(match.groupValues[1], match.groupValues[2]) != null) return null
            index = match.range.last + 1
            if (index < value.length && (value[index++] != ',' || index == value.length)) return null
        }
        return result.takeUnless { it.isEmpty() }
    }

    private fun replaceUri(tag: String, attrs: LinkedHashMap<String, String>, playlist: Boolean,
                           local: (String, Boolean) -> String?, required: Boolean): String? {
        val uri = attrs["URI"]
        if (uri == null && required) return null
        if (uri != null) {
            if (!uri.startsWith('"')) return null
            val rewritten = local(uri.removeSurrounding("\""), playlist) ?: return null
            attrs["URI"] = "\"$rewritten\""
        }
        return tag + ":" + attrs.entries.joinToString(",") { (name, value) -> "$name=$value" }
    }

    private fun validRange(value: String): Boolean = value.matches(Regex("[0-9]{1,19}(@[0-9]{1,19})?")) &&
        value.substringBefore('@').toLongOrNull()?.let { it > 0 } == true &&
        ('@' !in value || value.substringAfter('@').toLongOrNull() != null)
}
