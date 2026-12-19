// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4.ui.player.windows

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream4.player.PlaybackState
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import kotlinx.serialization.json.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class VideoSize { Fit, Fill, Stretch }

internal class Overlay(store: JsonPreferenceStore) {
    private val auto = store.getBoolean("internal_auto_next",false)
    private val rates = listOf(0.5f,0.75f,1f,1.25f,1.5f,1.75f,2f)
    private var scale = 1f
    private var style = 0
    private var delay = 0
    private var resize = VideoSize.Fit
    private var resizeNotice = ""
    private var resizeUntil = 0L

    // The overlay outlives individual source engines. Configure the new engine
    // before loading the file, independently of subtitle styling.
    fun restoreResize(player: WindowsMpvPlayer) {
        resizeUntil = 0L
        if (!player.resize(resize)) {
            resize = VideoSize.Fit
            showResize("Resize unavailable")
        }
    }

    private fun showResize(message: String) {
        resizeNotice = message
        resizeUntil = System.nanoTime() + 1_800_000_000L
    }

    private suspend fun cycleResize(player: WindowsMpvPlayer) {
        val next = VideoSize.entries[(resize.ordinal + 1) % VideoSize.entries.size]
        if (!withContext(Dispatchers.IO) { player.resize(next) }) {
            showResize("Resize unavailable")
            return
        }
        resize = next
        val aspect = player.property("video-params/aspect").toDoubleOrNull()
        val width = player.property("osd-width").toIntOrNull() ?: 0
        val height = player.property("osd-height").toIntOrNull() ?: 0
        val matches = aspect != null && height > 0 && width > 0 && kotlin.math.abs(aspect * height - width) <= 1
        showResize(if (matches) "$next · Aspect ratios match" else next.name)
    }

    private var speed = 2
    private var lastPacket = ""
    private var audio = listOf<Pair<Int,String>>()
    private var subtitles = listOf<Pair<Int,String>>()
    private var preferredAudio: String? = null
    private var preferredSubtitle: String? = null
    private var count = -1
    private var contentType: TvType? = null
    private var skip: OpeningSkip? = null
    private var endSeen = false
    private var lastPoll = 0L
    private var height = 0
    private var sid = -1
    private var aid = -1
    private var eof = false
    fun reset(player: WindowsMpvPlayer, type: TvType?) {
        lastPacket = ""
        count = -1
        contentType = type
        skip = null
        audio = emptyList()
        subtitles = emptyList()
        lastPoll = 0
        height = 0
        eof = false
        endSeen = false
        player.setSubtitleOffset(delay.toLong())
        applyStyle(player)
        player.setSpeed(rates[speed])
    }
    private fun applyStyle(p: WindowsMpvPlayer) {
        p.set("sub-scale",scale.toString())
        p.set("sub-color", if(style==1) "#FFFF66" else "#FFFFFF")
        p.set("sub-back-color",if(style==2) "#A0000000" else "#00000000")
    }

    private fun poll(p: WindowsMpvPlayer) {
        height = p.property("video-params/h").toIntOrNull() ?: 0
        sid = p.property("sid").toIntOrNull() ?: -1
        aid = p.property("aid").toIntOrNull() ?: -1
        eof = p.property("eof-reached") == "yes"
        val n = p.property("track-list/count").toIntOrNull()?.coerceIn(0,128) ?: return
        if(count == n) return
        count = n
        val tracks = (0 until n).mapNotNull { i ->
            val key="track-list/$i"
            val kind=p.property("$key/type")
            if(kind!="sub" && kind!="audio") return@mapNotNull null
            val id=p.property("$key/id").toIntOrNull() ?: return@mapNotNull null
            val lang=p.property("$key/lang").takeIf { it.matches(Regex("[a-zA-Z-]{2,8}")) }
            val fallback=if(kind=="sub") "Subtitle $id" else "Audio $id"
            val name=if(kind=="sub" && p.property("$key/external")=="yes") {
                val path=p.property("$key/external-filename")
                p.state.value.subtitleTracks.firstOrNull { it.uri==path }?.name
            }
                else null
            kind to (id to label(name ?: lang,fallback))
        }
        audio=tracks.filter { it.first=="audio" }.map { it.second }.take(64)
        subtitles=tracks.filter { it.first=="sub" }.map { it.second }.take(64)
        // IDs belong to one engine only. Match a unique language or sanitized
        // external label, never a positional placeholder from a different file.
        fun restore(key: String, wanted: String?, tracks: List<Pair<Int,String>>) {
            if (wanted == null) return
            if (wanted.isEmpty()) { p.set(key,"no"); return }
            tracks.singleOrNull { it.second == wanted }?.let { p.set(key,it.first.toString()) }
        }
        restore("aid", preferredAudio, audio)
        restore("sid", preferredSubtitle, subtitles)
    }

    fun update(p: WindowsMpvPlayer, fullscreen: Boolean, busy: Boolean, message: String, stalled: Boolean = false): Boolean {
        val state=p.state.value
        val now=System.nanoTime()
        if(!p.starting && now-lastPoll>400_000_000L) {
            if(skip == null && state.durationMs > 0) {
                skip = OpeningSkip(contentType, state.durationMs, p::property)
            }
            poll(p)
            lastPoll=now
        }
        val packet=buildJsonObject {
            put("position",state.currentPositionMs/250*250)
            put("duration",state.durationMs)
            put("paused",state.playbackState==PlaybackState.PAUSED || eof)
            put("stalled",stalled)
            put("buffering",busy || p.starting || state.playbackState==PlaybackState.BUFFERING)
            put("muted",state.isMuted)
            put("volume",(state.volume*100).toInt())
            put("full",fullscreen)
            put("height",height)
            put("resize",resize.name)
            put("speed",rates[speed])
            put("scale",(scale*100).toInt())
            put("style",style)
            put("delay",delay)
            put("auto",auto.get())
            put("manualOpening", skip?.manualTarget(state.currentPositionMs, state.durationMs) != null)
            put("notice", if (now < resizeUntil) resizeNotice else message)
            put("skip",skip?.stamp(state.currentPositionMs, state.durationMs)?.kind.orEmpty())
            put("aid",audio.indexOfFirst { it.first==aid })
            put("sid",subtitles.indexOfFirst { it.first==sid })
            putJsonArray("audio") { audio.forEach { add(it.second) } }
            putJsonArray("subs") { subtitles.forEach { add(it.second) } }
        }.toString()
        if(packet!=lastPacket) { p.publish(packet); lastPacket=packet }
        val next=eof && !endSeen && auto.get() && !busy
        endSeen=eof
        return next
    }

    suspend fun command(code:Int,p:WindowsMpvPlayer,hasNext:Boolean):Boolean {
        val state=p.state.value
        when(code) {
            9 -> cycleResize(p)
            12 -> auto.set(!auto.get())
            13 -> skip?.stamp(state.currentPositionMs, state.durationMs)?.let {
                if(it.kind=="Outro" && hasNext && state.durationMs-it.end < 20_000L) return true
                p.seekTo(it.end + minOf(1L, state.durationMs - it.end))
            }
            14 -> { style=(style+1)%3;applyStyle(p) }
            15,16 -> { delay=(delay+if(code==15) -100 else 100).coerceIn(-10000,10000);p.setSubtitleOffset(delay.toLong()) }
            19 -> skip?.manualTarget(state.currentPositionMs, state.durationMs)?.let(p::seekTo)
            in 20..26 -> { speed=code-20;p.setSpeed(rates[speed]) }
            27,28 -> { scale=(scale+if(code==27) -0.1f else 0.1f).coerceIn(0.5f,2f);applyStyle(p) }
            29,30 -> p.setVolume(state.volume+if(code==29) -0.05f else 0.05f)
            in 1200..1300 -> p.setVolume((code-1200)/100f)
            1500 -> { preferredSubtitle = ""; p.set("sid","no") }
            in 1501..1564 -> subtitles.getOrNull(code-1501)?.let {
                preferredSubtitle = it.second.takeUnless { name -> name.startsWith("Subtitle ") }
                p.set("sid",it.first.toString())
            }
            in 1600..1663 -> audio.getOrNull(code-1600)?.let {
                preferredAudio = it.second.takeUnless { name -> name.startsWith("Audio ") }
                p.set("aid",it.first.toString())
            }
        }
        return false
    }
}
