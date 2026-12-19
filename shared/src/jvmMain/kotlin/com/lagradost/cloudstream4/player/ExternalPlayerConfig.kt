package com.lagradost.cloudstream4.player

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Supported external player backends on Windows 10 x64.
 */
@Serializable
enum class ExternalPlayerType(val displayName: String, val executableName: String) {
    @SerialName("SYSTEM_DEFAULT")
    SYSTEM_DEFAULT("Windows System Default", ""),

    @SerialName("MPV_NET")
    MPV_NET("mpv.net", "mpvnet.exe"),

    @SerialName("MPV_ORIGINAL")
    MPV_ORIGINAL("Original MPV", "mpv.exe"),

    @SerialName("VLC")
    VLC("VLC Media Player", "vlc.exe"),

    @SerialName("CUSTOM")
    CUSTOM("Custom Executable", "")
}

/**
 * Result of attempting to launch media in an external player process.
 */
sealed class ExternalPlayerLaunchResult {
    data class Success(
        val playerType: ExternalPlayerType,
        val process: Process?,
        val message: String
    ) : ExternalPlayerLaunchResult()

    data class Error(
        val playerType: ExternalPlayerType,
        val message: String,
        val cause: Throwable? = null
    ) : ExternalPlayerLaunchResult()
}

/**
 * Persistent configuration data for external player launching.
 */
@Serializable
data class ExternalPlayerConfig(
    val playerType: ExternalPlayerType = ExternalPlayerType.SYSTEM_DEFAULT,
    val customExecutablePath: String = "",
    val customArgumentsTemplate: String = "{url}",
    val downloadSubtitles: Boolean = true,
    val passHttpHeaders: Boolean = true,
    val internalWindows: Boolean = false
) {
    val useInternal: Boolean
        get() = internalWindows && System.getProperty("os.name").startsWith("Windows")

    val playbackLabel: String get() = if (useInternal) "Internal (experimental)" else playerType.displayName

    companion object {
        const val PREF_KEY = "external_player_config_v1"

        /**
         * Standard CLI argument templates per player.
         * Placeholders: {url}, {title}, {subtitles}, {user_agent}, {referer}
         */
        fun defaultArgumentsTemplate(type: ExternalPlayerType): String = when (type) {
            ExternalPlayerType.SYSTEM_DEFAULT -> "{url}"
            ExternalPlayerType.MPV_NET -> "{url}"
            ExternalPlayerType.MPV_ORIGINAL -> "{url}"
            ExternalPlayerType.VLC -> "{url}"
            ExternalPlayerType.CUSTOM -> "{url}"
        }
    }
}
