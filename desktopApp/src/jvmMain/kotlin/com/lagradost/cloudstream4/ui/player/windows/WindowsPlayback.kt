// SPDX-License-Identifier: GPL-3.0-only
// 2026-12-16 lifecycle revision of the 2026-12-15 adaptation of errorcode26/cloudstream-desktop-unofficial
// BaseMpvPlayer and ComposeNativeWebPlayer. One persistent host with serial media sessions.
package com.lagradost.cloudstream4.ui.player.windows

import androidx.compose.runtime.*
import androidx.compose.ui.awt.ComposeWindow
import com.lagradost.cloudstream4.player.*
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import java.io.File
import com.lagradost.cloudstream4.downloader.DesktopDownloadQueueItem
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import com.lagradost.cloudstream4.viewmodels.ResultUiState
import kotlinx.coroutines.*
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

@Composable
internal fun WindowsPlayback(
    window: ComposeWindow, manager: ExternalPlayerManager, item: MediaItem,
    format: ExtractorLinkType?, shutdown: Boolean,
    details: ResultUiState, downloads: List<DesktopDownloadQueueItem>,
    library: DesktopLibraryManager, store: JsonPreferenceStore, onClose: (String?) -> Unit,
) {
    val stopping by rememberUpdatedState(shutdown)
    val close by rememberUpdatedState(onClose)
    LaunchedEffect(window, item) {
        val catalog = PlayerCatalog(item,format,details,downloads,library)
        var host = 0L
        var error: String? = null
        try {
            val directory = File(checkNotNull(System.getProperty("compose.application.resources.dir")), "player")
            val hwnd = window.windowHandle
            withContext(Dispatchers.IO) {
                NativeMpv.loadLibrary(directory)
                host = NativeMpv.create(hwnd)
                check(host != 0L)
            }
            PlaybackController(host, catalog, manager, Overlay(store)) { stopping }.run()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: LinkageError) {
            error = "Internal runtime unavailable."
        } catch (failure: Exception) {
            error = "Internal player unavailable."
        } finally {
            if (host != 0L) {
                NativeMpv.fullscreen(host, false)
                withContext(NonCancellable + Dispatchers.IO) { NativeMpv.close(host) }
            }
        }
        close(error)
    }
}

private enum class Outcome { PLAY, FAILED, WAIT, BACK }

/** One window and one command consumer. An attempt always drains before the next starts. */
private class PlaybackController(
    private val host: Long,
    private val catalog: PlayerCatalog,
    private val manager: ExternalPlayerManager,
    private val overlay: Overlay,
    private val stopping: () -> Boolean
) {
    private var cycle = catalog.recovery()
    private var fullscreen = false
    private var volume = 0.7f
    private var muted = false
    private var automatic = false
    // Owner-controlled diagnostic runs must never advance to an unselected source.

    private var failure = PlaybackFailure.UNKNOWN

    private fun name(index: Int) = label(cycle.candidates[index].name, "Source ${index + 1}")

    private fun screen(message: String, waiting: Boolean) {
        NativeMpv.publish(host, buildJsonObject {
            put("recovery", message)
            put("waiting", waiting)
            put("current", name(cycle.selected))
            put("series", catalog.index >= 0)
            if (waiting) cycle.lastWorking?.takeIf { it != cycle.selected }?.let {
                put("restore", it)
                put("restoreName", name(it))
            }
        }.toString(), false)
    }

    private suspend fun publishCatalog() {
        val packet = withContext(Dispatchers.IO) { catalog.metadata(cycle.failedIndices) }
        NativeMpv.publish(host, packet, true)
    }

    private fun choose(index: Int, manual: Boolean): Outcome {
        cycle.select(index, manual)
        catalog.select(index)
        automatic = !manual
        return Outcome.PLAY
    }

    private fun action(): Int {
        val code = NativeMpv.action(host)
        check(code >= 0) { "Native host failed" }
        when (code) {
            5 -> fullscreen = NativeMpv.fullscreen(host, !fullscreen)
            6 -> if (fullscreen) fullscreen = NativeMpv.fullscreen(host, false)
        }
        return code
    }

    suspend fun run() {
        // A corrupt file can fail before WebView2 has even created its controls.
        // Don't spend the user's cancellation window waiting for the first page.
        val deadline = System.nanoTime() + 15_000_000_000L
        while (!NativeMpv.controlsReady(host)) {
            if (stopping() || action() == 7) return
            check(System.nanoTime() < deadline) { "Player controls unavailable" }
            delay(20)
        }
        var outcome = Outcome.PLAY
        while (!stopping() && outcome != Outcome.BACK) {
            outcome = when (outcome) {
                Outcome.PLAY -> attempt()
                Outcome.FAILED -> awaitChoice(true)
                Outcome.WAIT -> awaitChoice(false)
                Outcome.BACK -> return
            }
        }
    }

    private fun changeEpisode(commit: () -> Unit): Outcome {
        commit()
        cycle = catalog.recovery()
        automatic = false
        return Outcome.PLAY
    }

    private suspend fun awaitChoice(failed: Boolean): Outcome = coroutineScope {
        val next = if (failed) cycle.next() else null
        val reason = if (failed) failure.description + " " else ""
        val message = reason + when {
            !failed || cycle.denied -> "Automatic recovery stopped."
            next == null -> "Automatic attempts exhausted."
            next == cycle.lastWorking -> "Returning to ${name(next)}…"
            else -> "Trying ${name(next)}…"
        }
        screen(message, next == null)
        publishCatalog()
        val deadline = System.nanoTime() + 2_000_000_000L
        var pending: Deferred<(() -> Unit)?>? = null
        try {
            while (!stopping()) {
                when (val code = action()) {
                    7 -> return@coroutineScope Outcome.BACK
                    33 -> if (next == null) {
                        cycle.retry()
                        catalog.select(cycle.selected)
                        automatic = false
                        return@coroutineScope Outcome.PLAY
                    }
                    34,35 -> if (next != null || pending != null) return@coroutineScope Outcome.WAIT
                    in 1400..1463 -> if (cycle.sameItem(code-1400))
                        return@coroutineScope choose(code-1400,true)
                    2997,2998,2999 -> {
                        if (pending == null) {
                            if (code == 2997) catalog.reverseOrder()
                            else catalog.turnPage(if (code == 2998) -1 else 1)
                        }
                        publishCatalog()
                    }
                    in 2000..2099 -> catalog.episodeSlot(code)?.let { index ->
                        if (index != catalog.index && pending == null) {
                            screen("Loading episode…", false)
                            pending = async(Dispatchers.IO) { loadEpisode(index) }
                        }
                    }
                    0 -> if (next != null && pending == null && System.nanoTime() >= deadline)
                        return@coroutineScope choose(next,false)
                }
                val job = pending
                if (job != null && job.isCompleted) {
                    pending = null
                    val commit = job.await()
                    if (commit != null) return@coroutineScope changeEpisode(commit)
                    screen("Episode unavailable. Select another source or episode.", true)
                }
                delay(20)
            }
            Outcome.BACK
        } finally {
            pending?.cancel()
        }
    }

    private suspend fun loadEpisode(index: Int) = try {
        catalog.episode(index)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) { null }

    private suspend fun attempt(): Outcome = coroutineScope {
        val token = cycle.begin()
        val source = catalog.current
        val attemptCycle = cycle
        var session: InternalPlayback? = null
        var owned: WindowsMpvPlayer? = null
        var pending: Deferred<(() -> Unit)?>? = null
        var confirmed: PlayerState? = null
        fun failed(reason: PlaybackFailure? = null): Outcome {
            failure = when {
                session?.accessDenied == true || owned?.accessDenied == true -> PlaybackFailure.ACCESS
                session?.failure == PlaybackFailure.ENCRYPTION -> PlaybackFailure.ENCRYPTION
                session?.failure == PlaybackFailure.HLS -> PlaybackFailure.HLS
                session?.failure == PlaybackFailure.SERVICE -> PlaybackFailure.SERVICE
                owned?.unsupportedFormat == true -> PlaybackFailure.FORMAT
                else -> reason ?: session?.failure ?: PlaybackFailure.UNKNOWN
            }
            attemptCycle.fail(token, failure == PlaybackFailure.ACCESS)
            return Outcome.FAILED
        }
        try {
            screen(if (automatic) "Recovering playback…" else "Loading source…", false)
            publishCatalog()
            // No player is created for a source rejected by the shared transport policy.
            try {
                withContext(Dispatchers.IO) {
                    session = manager.prepareInternal(source.item.copy(startPositionMs=cycle.position), source.type)
                }
            } catch (unsupported: UnsupportedPlayback) {
                return@coroutineScope failed(unsupported.reason)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                return@coroutineScope failed()
            }
            val active = requireNotNull(session)
            if (stopping() || !active.current) return@coroutineScope Outcome.BACK
            withContext(Dispatchers.IO) {
                val engine = WindowsMpvPlayer(host)
                owned = engine
                overlay.restoreResize(engine)
            }
            val player = requireNotNull(owned)
            try {
                if (active.hlsActivity != null) player.continuity = PlaybackContinuity()
                player.load(active.item, !cycle.paused)
                player.setVolume(volume)
                player.setMute(muted)
                overlay.reset(player, active.item.contentType)
            } catch (_: Exception) {
                return@coroutineScope failed()
            }
            var lastSave = 0L
            var nextUpdate = 0L
            var noticeUntil = 0L
            var stalledSince = 0L
            var stalledPosition = -1L
            var startupNotice = false
            var testConfirmed = false
            while (!stopping() && active.current) {
                val now = System.nanoTime()
                val code = action()
                if (code == 7) return@coroutineScope Outcome.BACK
                if (player.starting && code in 34..35) return@coroutineScope Outcome.WAIT
                if (code in 1400..1463 && cycle.sameItem(code-1400) &&
                    code-1400 != catalog.selected) return@coroutineScope choose(code-1400,true)
                val state = player.state.value
                val continuity = player.continuity
                if ((continuity != null || state.playbackState == PlaybackState.BUFFERING) &&
                    (active.accessDenied || player.accessDenied))
                    return@coroutineScope failed()
                if (active.failure == PlaybackFailure.INTERRUPTED)
                    return@coroutineScope failed(PlaybackFailure.INTERRUPTED)
                if (state.playbackState == PlaybackState.ERROR ||
                    (player.starting && state.playbackState == PlaybackState.ENDED)) return@coroutineScope failed()
                val buffering = state.playbackState == PlaybackState.BUFFERING && pending == null
                if (!buffering) stalledSince = 0L
                else if (stalledSince == 0L || (continuity == null && stalledPosition != state.currentPositionMs)) {
                    stalledSince = now
                    stalledPosition = state.currentPositionMs
                }
                val stall = if (stalledSince == 0L) 0L else now - stalledSince
                if (stall >= 5_000_000_000L && code == 33)
                    return@coroutineScope choose(catalog.selected, true)
                if (continuity != null && !player.userPaused &&
                    continuity.timedOut(now, stall, active.hlsActivity ?: now))
                    return@coroutineScope failed(active.failure ?: PlaybackFailure.STALLED)
                if (continuity == null && !player.starting && confirmed != null && stall >= 30_000_000_000L &&
                    !cycle.paused && cycle.next() != null) return@coroutineScope failed()
                // A slow initial load or paused-for-cache is not proof of failure.
                if (player.starting) {
                    if (!startupNotice && stall >= 5_000_000_000L) {
                        screen("Still loading. Retry or select another source.", true)
                        startupNotice = true
                    }
                    try { player.updateStartup() } catch (_: Exception) { return@coroutineScope failed() }
                    delay(20)
                    continue
                }
                if (state.playbackState == PlaybackState.PLAYING || state.playbackState == PlaybackState.PAUSED ||
                    state.playbackState == PlaybackState.ENDED) {
                    val decoded = confirmed != null ||
                        player.property("video-params/h").toIntOrNull()?.let { it > 0 } == true ||
                        player.property("audio-params/samplerate").toIntOrNull()?.let { it > 0 } == true
                    if (decoded && (continuity == null || (!player.userPaused && state.playbackState == PlaybackState.PLAYING)) &&
                        cycle.observe(token, state)) {
                        if (source.type == null && source.item.title == "Player check" &&
                            state.playbackState == PlaybackState.PLAYING && state.currentPositionMs >= 500 &&
                            state.currentPositionMs > (confirmed?.currentPositionMs ?: 0) &&
                            player.property("video-params/h").toIntOrNull()?.let { it > 0 } == true)
                            testConfirmed = true
                        confirmed = state
                        volume = state.volume
                        muted = state.isMuted
                        if (now-lastSave >= 5_000_000_000L) {
                            withContext(Dispatchers.IO) { active.confirm(state) }
                            lastSave = now
                        }
                    }
                }
                val job = pending
                if (job != null && job.isCompleted) {
                    pending = null
                    val commit = job.await()
                    if (commit != null) {
                        return@coroutineScope changeEpisode(commit)
                    }
                    noticeUntil = now + 3_000_000_000L
                }
                var target = -1
                if (now >= nextUpdate || code != 0) {
                    if (overlay.update(player,fullscreen,pending!=null,
                            when {
                                now < noticeUntil -> "Episode unavailable"
                                testConfirmed -> "Video playback confirmed"
                                else -> ""
                            }, stall >= 5_000_000_000L) && pending==null && catalog.hasNext)
                        target = catalog.index+1
                    nextUpdate = now + 100_000_000L
                }
                if (pending == null) {
                    when (code) {
                        1 -> if (continuity == null) player.togglePlayPause() else {
                            if (player.userPaused) player.play() else player.pause()
                            cycle.pauseIntent(token, player.userPaused)
                        }
                        2 -> player.seekTime(-10000)
                        3 -> player.seekTime(10000)
                        4 -> player.setMute(!state.isMuted)
                        10 -> target = catalog.index-1
                        11 -> if(catalog.hasNext) target = catalog.index+1
                        2997 -> {
                            catalog.reverseOrder()
                            target = -1
                            publishCatalog()
                        }
                        2998, 2999 -> {
                            catalog.turnPage(if (code == 2998) -1 else 1)
                            publishCatalog()
                        }
                        in 2000..2996 -> catalog.episodeSlot(code)?.let { target = it }
                        in 100..1100 -> player.seekTo(state.durationMs * (code - 100) / 1000)
                        else -> if(code!=0 && overlay.command(code,player,catalog.hasNext)) target = catalog.index+1
                    }
                }
                else if (code in 2997..2999) publishCatalog()
                if (target >= 0 && target != catalog.index) {
                    val requested = target
                    pending = async(Dispatchers.IO) { loadEpisode(requested) }
                }
                delay(20)
            }
            Outcome.BACK
        } finally {
            pending?.cancel()
            withContext(NonCancellable + Dispatchers.IO) {
                try {
                    owned?.let { it.release(); it.awaitClosed() }
                    confirmed?.let { session?.confirm(it) }
                } finally {
                    session?.close()
                }
            }
        }
    }
}
