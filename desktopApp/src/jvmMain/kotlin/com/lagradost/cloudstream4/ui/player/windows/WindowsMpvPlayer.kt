// SPDX-License-Identifier: GPL-3.0-only
// Modified 2026-12-16 for native VO, playback-restart and restricted controls.
package com.lagradost.cloudstream4.ui.player.windows

import com.lagradost.cloudstream4.player.AudioTrack
import com.lagradost.cloudstream4.player.IMediaPlayer
import com.lagradost.cloudstream4.player.MediaItem
import com.lagradost.cloudstream4.player.PlaybackState
import com.lagradost.cloudstream4.player.PlayerState
import com.lagradost.cloudstream4.player.SubtitleTrack
import com.lagradost.cloudstream4.player.VideoTrack
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred

internal object NativeMpv {
    fun loadLibrary(directory: File) {
        check(System.getProperty("os.name").startsWith("Windows"))
        System.load(directory.resolve("WebView2Loader.dll").canonicalPath)
        System.load(directory.resolve("libmpv-2.dll").canonicalPath)
        System.load(directory.resolve(System.mapLibraryName("cloudstream-mpv")).canonicalPath)
    }

    external fun create(host: Long): Long
    external fun controlsReady(handle: Long): Boolean
    external fun beginMedia(handle: Long): Boolean
    external fun endMedia(handle: Long)
    external fun action(handle: Long): Int
    external fun fullscreen(handle: Long, enter: Boolean): Boolean
    external fun publish(handle: Long, value: String, catalog: Boolean)
    external fun ready(handle: Long): Boolean
    external fun command(handle: Long, name: ByteArray, argument: ByteArray): Int
    external fun resize(handle: Long, keepAspect: Boolean, fill: Boolean): Boolean
    external fun set(handle: Long, name: String, value: String): Int
    external fun sample(handle: Long): DoubleArray
    external fun info(handle: Long, name: String): String
    external fun close(handle: Long)
}

// A nonzero resume position can be visible while mpv is still held for preroll.
internal fun nativeMediaState(starting: Boolean, duration: Long, caching: Boolean, paused: Boolean) = when {
    starting || duration <= 0 || caching -> PlaybackState.BUFFERING
    paused -> PlaybackState.PAUSED
    else -> PlaybackState.PLAYING
}

// libmpv owns its child surface. Only filtered display data and playback state reach the browser.
internal class WindowsMpvPlayer(private val handle: Long) : IMediaPlayer {
    @Volatile var accessDenied = false
        private set
    @Volatile var unsupportedFormat = false
        private set
    private var maxDrops = 0L
    private val worker = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "CloudStream-mpv-events")
    }
    private val mutableState = MutableStateFlow(PlayerState())
    override val state = mutableState
    private val closed = CompletableDeferred<Unit>()
    suspend fun awaitClosed() = closed.await()
    @Volatile private var released = false
    private var loaded = false
    val starting get() = preroll
    @Volatile private var preroll = false
    @Volatile private var playWhenReady = false
    val userPaused get() = !playWhenReady
    var continuity: PlaybackContinuity? = null
    private var terminal: PlaybackState? = null

    init {
        check(NativeMpv.beginMedia(handle)) { "libmpv initialization failed." }
    }

    @Synchronized
    fun updateStartup() {
        if (!preroll || released || !NativeMpv.ready(handle)) return
        state.value.subtitleTracks.asReversed().forEach { track ->
            val uri = requireNotNull(track.uri)
            check(NativeMpv.command(handle, "sub-add".encodeToByteArray(), uri.encodeToByteArray()) >= 0)
        }
        preroll = false
        if (playWhenReady) set("pause", "no")
    }

    @Synchronized
    override fun load(item: MediaItem, autoPlay: Boolean) {
        check(!loaded && !released)
        val source = item.url
        require(item.headers.keys.all { it == "User-Agent" || it == "Referer" })
        item.headers["User-Agent"]?.let { set("user-agent", it) }
        item.headers["Referer"]?.let { set("referrer", it) }
        if (item.startPositionMs > 0) set("start", (item.startPositionMs / 1000.0).toString())
        loaded = true
        preroll = true
        playWhenReady = autoPlay
        mutableState.value = PlayerState(playbackState = PlaybackState.BUFFERING, volume = 0.7f, subtitleTracks = item.subtitles)
        // Resume on playback-restart after paused initial load.
        set("pause", "yes")
        setVolume(0.7f)
        set("sub-pos", "80") // Reserve space for the persistent WebView2 controls.
        check(NativeMpv.command(handle, "loadfile".encodeToByteArray(), source.encodeToByteArray()) >= 0) {
            "libmpv rejected the source."
        }
        worker.scheduleWithFixedDelay({
            if (!released) try {
                sample()
            } catch (_: Exception) {
                mutableState.value = mutableState.value.copy(playbackState = PlaybackState.ERROR)
            }
        }, 0, 100, TimeUnit.MILLISECONDS)
    }

    private fun sample() {
        val values = NativeMpv.sample(handle)
        if (values[8] == -2.0) accessDenied = true
        if (values[8] == -3.0) unsupportedFormat = true
        val position = (values[0] * 1000).toLong()
        maxDrops = maxOf(maxDrops, values[7].toLong())
        val duration = (values[1] * 1000).toLong()
        val raw = when {
            values[8] < 0 -> PlaybackState.ERROR.also { terminal = it }
            values[8] > 0 -> PlaybackState.ENDED.also { terminal = it }
            terminal != null -> requireNotNull(terminal)
            else -> nativeMediaState(preroll, duration, values[6] != 0.0, values[4] != 0.0)
        }
        val now = System.nanoTime()
        val monitor = continuity
        val waiting = monitor?.seeking == true
        val playback = monitor?.sample(
            if (!preroll && userPaused && raw == PlaybackState.BUFFERING) PlaybackState.PAUSED else raw,
            position, now, waiting && property("seeking") == "yes"
        ) ?: raw
        val previous = mutableState.value
        mutableState.value = previous.copy(
            playbackState = playback,
            currentPositionMs = position,
            durationMs = if (terminal != null) previous.durationMs else duration,
            volume = (values[2] / 100).toFloat().coerceIn(0f, 1f),
            speed = values[3].takeIf { it > 0 }?.toFloat() ?: 1f,
            isMuted = values[5] != 0.0,
            errorMessage = if (playback == PlaybackState.ERROR) "The media could not be played." else null,
        )
    }

    @Synchronized
    fun set(name: String, value: String) {
        if (!released) NativeMpv.set(handle, name, value)
    }

    @Synchronized
    override fun play() {
        playWhenReady = true
        if (!preroll) set("pause", "no")
    }

    @Synchronized
    override fun pause() {
        playWhenReady = false
        set("pause", "yes")
    }
    @Synchronized
    override fun seekTo(positionMs: Long) {
        val target = positionMs.coerceIn(0, state.value.durationMs.coerceAtLeast(0))
        if (released || !loaded) return
        worker.execute {
            if (released) return@execute
            if (NativeMpv.set(handle, "time-pos", (target / 1000.0).toString()) >= 0) {
                continuity?.seek(target)
            }
        }
    }

    @Synchronized
    fun resize(mode: VideoSize) = !released && NativeMpv.resize(
        handle, mode != VideoSize.Stretch, mode == VideoSize.Fill
    )

    fun publish(packet: String, catalog: Boolean = false) = NativeMpv.publish(handle,packet,catalog)
    fun property(name: String) = NativeMpv.info(handle,name)

    override fun setSpeed(speed: Float) = set("speed", speed.toString())
    override fun setVolume(volume: Float) = set("volume", (volume.coerceIn(0f, 1f) * 100).toString())
    override fun setMute(muted: Boolean) = set("mute", if (muted) "yes" else "no")
    override fun selectVideoTrack(track: VideoTrack?) = set("vid", track?.id ?: "auto")
    override fun selectAudioTrack(track: AudioTrack?) = set("aid", track?.id ?: "auto")
    override fun selectSubtitleTrack(track: SubtitleTrack?) = set("sid", track?.id ?: "no")
    override fun setSubtitleOffset(offsetMs: Long) = set("sub-delay", (offsetMs / 1000.0).toString())

    @Synchronized
    override fun release() {
        if (released) return
        released = true
        worker.execute {
            try {
                NativeMpv.command(handle, "stop".encodeToByteArray(), byteArrayOf())
            } finally {
                NativeMpv.endMedia(handle)
                closed.complete(Unit)
            }
        }
        worker.shutdown()
    }
}
