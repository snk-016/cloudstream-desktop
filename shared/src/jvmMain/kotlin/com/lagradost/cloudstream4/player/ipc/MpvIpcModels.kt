// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.player.ipc

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Connection states for the MPV JSON IPC client.
 */
enum class MpvIpcConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

/**
 * Standard MPV JSON IPC request format.
 * Encodes command tokens and a correlated request ID.
 */
@Serializable
data class MpvIpcRequest(
    val command: List<String>,
    @SerialName("request_id") val requestId: Long
)

/**
 * Standard MPV JSON IPC response format.
 * Correlates back to the issuing request via [requestId].
 */
@Serializable
data class MpvIpcResponse(
    val data: JsonElement? = null,
    @SerialName("request_id") val requestId: Long? = null,
    val error: String = "success"
) {
    val isSuccess: Boolean get() = error.equals("success", ignoreCase = true)
    val isPropertyUnavailable: Boolean get() = error.equals("property unavailable", ignoreCase = true)
}

/**
 * Unsolicited MPV JSON IPC event notification.
 */
@Serializable
data class MpvIpcEvent(
    val event: String,
    val name: String? = null,
    val reason: String? = null,
    val id: Long? = null,
    val data: JsonElement? = null
) {
    val isEndOfFile: Boolean get() = event.equals("end-file", ignoreCase = true)
    val isEofReason: Boolean get() = reason.equals("eof", ignoreCase = true)
    val isShutdown: Boolean get() = event.equals("shutdown", ignoreCase = true)
}

/**
 * Strongly typed snapshot of genuine playback progress polled from MPV via IPC.
 * Avoids any fabricated or assumed timestamps.
 */
data class MpvPlaybackProgress(
    val positionSeconds: Double?,
    val durationSeconds: Double?,
    val isPaused: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis()
) {
    /**
     * Converts position in seconds to milliseconds. Returns null if position is null or invalid.
     */
    fun toPositionMillis(): Long? {
        val pos = positionSeconds ?: return null
        if (pos.isNaN() || pos.isInfinite() || pos < 0.0) return null
        return (pos * 1000.0).toLong()
    }

    /**
     * Converts total duration in seconds to milliseconds. Returns null if duration is unknown or non-positive.
     */
    fun toDurationMillis(): Long? {
        val dur = durationSeconds ?: return null
        if (dur.isNaN() || dur.isInfinite() || dur <= 0.0) return null
        return (dur * 1000.0).toLong()
    }

    /**
     * Returns true if both position and duration are valid, positive numbers.
     */
    fun isValid(): Boolean {
        val pos = positionSeconds ?: return false
        val dur = durationSeconds ?: return false
        return dur > 0.0 && pos >= 0.0 && !pos.isNaN() && !dur.isNaN() && !pos.isInfinite() && !dur.isInfinite()
    }

    /**
     * Calculates the genuine playback progress ratio in range [0.0f, 1.0f], or null if invalid.
     */
    fun calculateProgressRatio(): Float? {
        if (!isValid()) return null
        val pos = positionSeconds!!
        val dur = durationSeconds!!
        return (pos / dur).coerceIn(0.0, 1.0).toFloat()
    }

    /**
     * Returns true if playback is effectively finished (default threshold: 95% or greater).
     */
    fun isEffectivelyCompleted(threshold: Float = 0.95f): Boolean {
        val ratio = calculateProgressRatio() ?: return false
        return ratio >= threshold
    }
}
