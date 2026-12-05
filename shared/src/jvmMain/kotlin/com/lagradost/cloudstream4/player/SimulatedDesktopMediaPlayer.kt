package com.lagradost.cloudstream4.player

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Robust pure Kotlin media player implementation for Desktop development and unit testing.
 * Accurately simulates media playback, seeking, buffering, tracks, and audio volume
 * without requiring host VLC/MPV native binaries to be installed.
 */
class SimulatedDesktopMediaPlayer(
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default)
) : IMediaPlayer {

    private val _state = MutableStateFlow(PlayerState())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    private var playbackJob: Job? = null
    private var currentMediaItem: MediaItem? = null

    override fun load(item: MediaItem, autoPlay: Boolean) {
        currentMediaItem = item
        playbackJob?.cancel()

        // Mock tracks for the media item
        val dummyVideoTracks = listOf(
            VideoTrack(id = "1080p", name = "1080p (FHD)", width = 1920, height = 1080, bitrate = 4500000L),
            VideoTrack(id = "720p", name = "720p (HD)", width = 1280, height = 720, bitrate = 2500000L),
            VideoTrack(id = "480p", name = "480p (SD)", width = 854, height = 480, bitrate = 1000000L)
        )
        val dummyAudioTracks = listOf(
            AudioTrack(id = "audio_en", name = "English [Default]", language = "en", channelCount = 2),
            AudioTrack(id = "audio_ja", name = "Japanese", language = "ja", channelCount = 2)
        )
        val dummySubtitles = item.subtitles.ifEmpty {
            listOf(
                SubtitleTrack(id = "sub_en", name = "English", language = "en"),
                SubtitleTrack(id = "sub_es", name = "Spanish", language = "es")
            )
        }

        _state.update {
            it.copy(
                playbackState = PlaybackState.BUFFERING,
                currentPositionMs = item.startPositionMs,
                durationMs = 120_000L, // 2 minutes default mock stream
                videoTracks = dummyVideoTracks,
                audioTracks = dummyAudioTracks,
                subtitleTracks = dummySubtitles,
                selectedVideoTrack = dummyVideoTracks.first(),
                selectedAudioTrack = dummyAudioTracks.first(),
                selectedSubtitleTrack = dummySubtitles.firstOrNull(),
                errorMessage = null
            )
        }

        scope.launch {
            delay(300) // Simulate network buffering
            _state.update { it.copy(playbackState = PlaybackState.READY) }
            if (autoPlay) {
                play()
            }
        }
    }

    override fun play() {
        if (_state.value.playbackState == PlaybackState.PLAYING) return

        _state.update { it.copy(playbackState = PlaybackState.PLAYING) }
        startPlaybackLoop()
    }

    override fun pause() {
        playbackJob?.cancel()
        _state.update { it.copy(playbackState = PlaybackState.PAUSED) }
    }

    private fun startPlaybackLoop() {
        playbackJob?.cancel()
        playbackJob = scope.launch {
            while (isActive && _state.value.playbackState == PlaybackState.PLAYING) {
                delay(250)
                _state.update { current ->
                    val next = current.currentPositionMs + (250 * current.speed).toLong()
                    if (current.durationMs > 0 && next >= current.durationMs) {
                        current.copy(
                            currentPositionMs = current.durationMs,
                            playbackState = PlaybackState.ENDED
                        )
                    } else {
                        current.copy(currentPositionMs = next)
                    }
                }
            }
        }
    }

    override fun seekTo(positionMs: Long) {
        val duration = _state.value.durationMs
        val target = if (duration > 0) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
        _state.update { it.copy(currentPositionMs = target) }
    }

    override fun setSpeed(speed: Float) {
        _state.update { it.copy(speed = speed) }
    }

    override fun setVolume(volume: Float) {
        _state.update { it.copy(volume = volume.coerceIn(0f, 1f)) }
    }

    override fun setMute(muted: Boolean) {
        _state.update { it.copy(isMuted = muted) }
    }

    override fun selectVideoTrack(track: VideoTrack?) {
        _state.update { it.copy(selectedVideoTrack = track) }
    }

    override fun selectAudioTrack(track: AudioTrack?) {
        _state.update { it.copy(selectedAudioTrack = track) }
    }

    override fun selectSubtitleTrack(track: SubtitleTrack?) {
        _state.update { it.copy(selectedSubtitleTrack = track) }
    }

    override fun setSubtitleOffset(offsetMs: Long) {
        _state.update { it.copy(subtitleOffsetMs = offsetMs) }
    }

    override fun release() {
        playbackJob?.cancel()
        playbackJob = null
        _state.update { PlayerState(playbackState = PlaybackState.IDLE) }
    }
}
