package com.lagradost.cloudstream4.player

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

/**
 * Agnostic media item representing a streamable or playable source
 */
@Immutable
@Serializable
data class MediaItem(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val title: String? = null,
    val description: String? = null,
    val posterUrl: String? = null,
    val startPositionMs: Long = 0L,
    val subtitles: List<SubtitleTrack> = emptyList(),
    val mediaId: String? = null,
    val episodeKey: String? = null,
    val apiName: String? = null,
    @kotlinx.serialization.Transient
    val libraryItem: com.lagradost.cloudstream4.library.DesktopLibraryItem? = null,
    val contentType: com.lagradost.cloudstream3.TvType? = libraryItem?.tvType,
)

enum class PlaybackState {
    IDLE,
    BUFFERING,
    READY,
    PLAYING,
    PAUSED,
    ENDED,
    ERROR,
}

/**
 * Strict external playback lifecycle states.
 * LAUNCHED means the external process was successfully started.
 * It does NOT claim that video playback was verified inside the player.
 */
enum class ExternalPlayerLaunchState {
    IDLE,
    PREPARING,
    LAUNCHING,
    LAUNCHED,
    ERROR
}

@Immutable
@Serializable
sealed interface Track {
    val id: String
    val name: String
    val language: String?
}

@Immutable
@Serializable
data class VideoTrack(
    override val id: String,
    override val name: String,
    override val language: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val bitrate: Long? = null,
) : Track

@Immutable
@Serializable
data class AudioTrack(
    override val id: String,
    override val name: String,
    override val language: String? = null,
    val channelCount: Int? = null,
    val sampleRate: Int? = null,
) : Track

@Immutable
@Serializable
data class SubtitleTrack(
    override val id: String,
    override val name: String,
    override val language: String? = null,
    val uri: String? = null,
    val isExternal: Boolean = false,
    @kotlinx.serialization.Transient val headers: Map<String, String> = emptyMap(),
) : Track

@Immutable
data class PlayerState(
    val playbackState: PlaybackState = PlaybackState.IDLE,
    val currentPositionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1.0f,
    val volume: Float = 1.0f,
    val isMuted: Boolean = false,
    val videoTracks: List<VideoTrack> = emptyList(),
    val audioTracks: List<AudioTrack> = emptyList(),
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    val selectedVideoTrack: VideoTrack? = null,
    val selectedAudioTrack: AudioTrack? = null,
    val selectedSubtitleTrack: SubtitleTrack? = null,
    val subtitleOffsetMs: Long = 0L,
    val errorMessage: String? = null,
) {
    val isPlaying: Boolean get() = playbackState == PlaybackState.PLAYING
    val isBuffering: Boolean get() = playbackState == PlaybackState.BUFFERING
    val progressFraction: Float
        get() = if (durationMs > 0) (currentPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
}
