package com.lagradost.cloudstream4.player

import kotlinx.coroutines.flow.StateFlow

/**
 * Universal media player interface for CloudStream.
 * Abstracts video playback logic away from Android-specific ExoPlayer,
 * allowing native desktop backends (such as LibVLC via VLCJ or MPV via libmpv)
 * and mobile backends (Media3/ExoPlayer) to share identical state and UI bindings.
 */
interface IMediaPlayer {
    /**
     * Observable state of the player
     */
    val state: StateFlow<PlayerState>

    /**
     * Loads a media source into the player
     */
    fun load(item: MediaItem, autoPlay: Boolean = true)

    /**
     * Resumes playback
     */
    fun play()

    /**
     * Pauses playback
     */
    fun pause()

    /**
     * Toggles play/pause state
     */
    fun togglePlayPause() {
        if (state.value.isPlaying) pause() else play()
    }

    /**
     * Seeks to absolute timestamp in milliseconds
     */
    fun seekTo(positionMs: Long)

    /**
     * Seeks relative by offset (+ms forward, -ms backward)
     */
    fun seekTime(offsetMs: Long) {
        val current = state.value.currentPositionMs
        val target = (current + offsetMs).coerceAtLeast(0L)
        seekTo(target)
    }

    /**
     * Sets playback speed multiplier (e.g. 0.5f, 1.0f, 1.5f, 2.0f)
     */
    fun setSpeed(speed: Float)

    /**
     * Sets audio volume (0.0f to 1.0f)
     */
    fun setVolume(volume: Float)

    /**
     * Toggles mute on/off
     */
    fun setMute(muted: Boolean)

    /**
     * Switches active video track
     */
    fun selectVideoTrack(track: VideoTrack?)

    /**
     * Switches active audio track
     */
    fun selectAudioTrack(track: AudioTrack?)

    /**
     * Switches active subtitle track
     */
    fun selectSubtitleTrack(track: SubtitleTrack?)

    /**
     * Sets subtitle synchronization offset in milliseconds
     */
    fun setSubtitleOffset(offsetMs: Long)

    /**
     * Stops playback and releases native/platform resources
     */
    fun release()
}
