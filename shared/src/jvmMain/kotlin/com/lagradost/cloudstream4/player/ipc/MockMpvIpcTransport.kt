// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.player.ipc

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * In-memory Mock Transport for isolated testing of the MPV JSON IPC client.
 * Simulates server responses, asynchronous events, connection latency, timeouts, and EOF disconnections.
 */
class MockMpvIpcTransport : IMpvIpcTransport {

    private val _isConnected = AtomicBoolean(false)
    override val isConnected: Boolean get() = _isConnected.get()

    var shouldConnectSucceed: Boolean = true
    var connectDelayMillis: Long = 0L

    private val serverToClientChannel = Channel<String>(Channel.UNLIMITED)
    private val clientToServerChannel = Channel<String>(Channel.UNLIMITED)
    private val sentLines = CopyOnWriteArrayList<String>()

    override suspend fun connect(target: String, timeoutMillis: Long): Boolean {
        if (connectDelayMillis > 0) {
            kotlinx.coroutines.delay(connectDelayMillis)
        }
        if (!shouldConnectSucceed) {
            _isConnected.set(false)
            return false
        }
        _isConnected.set(true)
        return true
    }

    override suspend fun sendLine(line: String): Boolean {
        if (!_isConnected.get()) return false
        val cleanLine = if (line.endsWith("\n")) line.trimEnd('\n', '\r') else line
        sentLines.add(cleanLine)
        clientToServerChannel.send(cleanLine)
        return true
    }

    override suspend fun readLine(): String? {
        if (!_isConnected.get()) return null
        return try {
            val result = serverToClientChannel.receiveCatching()
            if (result.isSuccess) {
                result.getOrNull()
            } else {
                // Channel closed (EOF)
                _isConnected.set(false)
                null
            }
        } catch (_: ClosedReceiveChannelException) {
            _isConnected.set(false)
            null
        } catch (_: Throwable) {
            _isConnected.set(false)
            null
        }
    }

    /**
     * Simulates MPV sending a response or event to the client.
     */
    suspend fun simulateServerResponse(json: String) {
        val cleanLine = if (json.endsWith("\n")) json.trimEnd('\n', '\r') else json
        serverToClientChannel.send(cleanLine)
    }

    /**
     * Simulates MPV sending an event.
     */
    suspend fun simulateServerEvent(eventJson: String) {
        simulateServerResponse(eventJson)
    }

    /**
     * Simulates the MPV process terminating or closing its end of the pipe (EOF).
     */
    fun simulateEof() {
        _isConnected.set(false)
        serverToClientChannel.close()
    }

    /**
     * Simulates a pipe failure or I/O error.
     */
    fun simulateError(cause: Throwable) {
        _isConnected.set(false)
        serverToClientChannel.close(cause)
    }

    /**
     * Returns all lines received from the client.
     */
    fun getSentLines(): List<String> = sentLines.toList()

    /**
     * Suspends until the client sends a line or timeout is reached.
     */
    suspend fun awaitSentLine(timeoutMillis: Long = 5000L): String? {
        return withTimeoutOrNull(timeoutMillis) {
            clientToServerChannel.receive()
        }
    }

    /**
     * Clears all recorded sent lines.
     */
    fun clearSentLines() {
        sentLines.clear()
    }

    override fun close() {
        _isConnected.set(false)
        serverToClientChannel.close()
        clientToServerChannel.close()
    }
}
