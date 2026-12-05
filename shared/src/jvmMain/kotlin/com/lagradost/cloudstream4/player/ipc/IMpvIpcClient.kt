// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.player.ipc

import kotlinx.coroutines.flow.StateFlow

/**
 * Interface for MPV JSON IPC Client.
 * Connects to an external MPV/mpv.net process, queries playback properties,
 * listens for player events, and publishes strongly typed playback progress.
 */
interface IMpvIpcClient : AutoCloseable {
    /**
     * Current connection state of the IPC client.
     */
    val state: StateFlow<MpvIpcConnectionState>

    /**
     * Reactive stream of genuine playback progress updates.
     */
    val progress: StateFlow<MpvPlaybackProgress?>

    /**
     * Reactive stream of unsolicited player events (e.g. end-file, pause).
     */
    val lastEvent: StateFlow<MpvIpcEvent?>

    /**
     * Starts the IPC connection to the target endpoint (named pipe or socket).
     * Begins the background message listener on successful connection.
     * @param target Endpoint identifier (e.g. `\\.\pipe\cloudstream_ipc_...`)
     * @param timeoutMillis Connection timeout in milliseconds
     * @return true if successfully connected and initialized, false otherwise
     */
    suspend fun start(target: String, timeoutMillis: Long = 15_000L): Boolean

    /**
     * Polls the current playback progress (time-pos, duration, and pause) as an atomic snapshot.
     * Discards any "property unavailable" without corrupting prior valid progress.
     */
    suspend fun pollPlaybackProgress(): MpvPlaybackProgress?

    /**
     * Queries the current playback position in seconds (`time-pos`).
     * Returns null if property is unavailable or query fails.
     */
    suspend fun queryTimePos(): Double?

    /**
     * Queries the total stream duration in seconds (`duration`).
     * Returns null if property is unavailable or query fails.
     */
    suspend fun queryDuration(): Double?

    /**
     * Queries whether playback is currently paused (`pause`).
     * Returns null if property is unavailable or query fails.
     */
    suspend fun queryPause(): Boolean?

    /**
     * Issues an arbitrary JSON IPC command to MPV and awaits the correlated response.
     */
    suspend fun sendCommand(command: List<String>, timeoutMillis: Long = 5000L): MpvIpcResponse

    /**
     * Stops the IPC client, terminates background workers, and disconnects.
     */
    fun stop()

    /**
     * Closes the client and releases all resources.
     */
    override fun close()
}
