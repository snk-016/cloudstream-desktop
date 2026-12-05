// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.player.ipc

/**
 * Agnostic transport abstraction for MPV JSON IPC communication.
 * Decouples JSON message serialization and correlation from the physical transport
 * (e.g. Windows Named Pipes, Unix Domain Sockets, or Mock In-Memory Channels).
 */
interface IMpvIpcTransport : AutoCloseable {
    /**
     * Whether the transport is currently connected to the IPC server.
     */
    val isConnected: Boolean

    /**
     * Connects to the target IPC endpoint (e.g. named pipe path or socket path).
     * @param target Endpoint identifier or path (e.g. `\\.\pipe\cloudstream_ipc_...`)
     * @param timeoutMillis Maximum time to wait for connection
     * @return true if connected successfully, false if timed out or failed
     */
    suspend fun connect(target: String, timeoutMillis: Long = 10_000L): Boolean

    /**
     * Sends a raw line (automatically appends newline if missing) to the IPC server.
     * @return true if sent, false if disconnected or write failed
     */
    suspend fun sendLine(line: String): Boolean

    /**
     * Reads the next newline-delimited line from the IPC server.
     * Suspends until a line is available or returns null upon EOF or disconnection.
     */
    suspend fun readLine(): String?

    /**
     * Closes the transport and releases any underlying system resources.
     */
    override fun close()
}
