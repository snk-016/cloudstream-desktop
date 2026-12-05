// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.player.ipc

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure Kotlin MPV JSON IPC Client.
 *
 * Implements bidirectional inter-process communication with external MPV/mpv.net instances.
 * Features:
 * - Request-response correlation using atomic IDs
 * - Safe parsing of JSON Lines with non-crashing tolerance for malformed lines
 * - Strong data integrity: never interprets "property unavailable" as 0
 * - Zero-overwrite protection preventing accidental clobbering of saved progress
 * - Bounded non-blocking coroutine execution
 */
class MpvIpcClient(
    private val transport: IMpvIpcTransport,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default),
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
) : IMpvIpcClient {

    private val _state = MutableStateFlow(MpvIpcConnectionState.DISCONNECTED)
    override val state: StateFlow<MpvIpcConnectionState> = _state.asStateFlow()

    private val _progress = MutableStateFlow<MpvPlaybackProgress?>(null)
    override val progress: StateFlow<MpvPlaybackProgress?> = _progress.asStateFlow()

    private val _lastEvent = MutableStateFlow<MpvIpcEvent?>(null)
    override val lastEvent: StateFlow<MpvIpcEvent?> = _lastEvent.asStateFlow()

    private val requestIdCounter = AtomicLong(1L)
    private val pendingRequests = ConcurrentHashMap<Long, CompletableDeferred<MpvIpcResponse>>()
    private var readerJob: Job? = null
    private val isClosed = AtomicBoolean(false)

    override suspend fun start(target: String, timeoutMillis: Long): Boolean {
        if (isClosed.get()) return false
        if (_state.value == MpvIpcConnectionState.CONNECTED) return true

        _state.value = MpvIpcConnectionState.CONNECTING
        val connected = transport.connect(target, timeoutMillis)
        if (!connected) {
            _state.value = MpvIpcConnectionState.ERROR
            return false
        }

        _state.value = MpvIpcConnectionState.CONNECTED
        readerJob = scope.launch {
            runReaderLoop()
        }
        return true
    }

    private suspend fun runReaderLoop() {
        try {
            while (scope.isActive && transport.isConnected) {
                val line = transport.readLine() ?: break
                if (line.isBlank()) continue

                processIncomingLine(line)
            }
        } catch (_: CancellationException) {
            // Normal coroutine cancellation
        } catch (_: IOException) {
            // Pipe broken or disconnected
        } finally {
            handleDisconnection()
        }
    }

    internal fun processIncomingLine(line: String) {
        try {
            val rootObj = json.parseToJsonElement(line).jsonObject

            // 1. Check for unsolicited event
            if (rootObj.containsKey("event")) {
                val event = json.decodeFromJsonElement(MpvIpcEvent.serializer(), rootObj)
                _lastEvent.value = event

                // If end-file with eof reason, update progress to completed if duration is known
                if (event.isEndOfFile && event.isEofReason) {
                    val current = _progress.value
                    if (current?.durationSeconds != null && current.durationSeconds > 0.0) {
                        _progress.value = current.copy(
                            positionSeconds = current.durationSeconds,
                            isPaused = true,
                            timestampMillis = System.currentTimeMillis()
                        )
                    }
                }
                return
            }

            // 2. Check for correlated response
            if (rootObj.containsKey("request_id") || rootObj.containsKey("error")) {
                val response = json.decodeFromJsonElement(MpvIpcResponse.serializer(), rootObj)
                val reqId = response.requestId
                if (reqId != null) {
                    val deferred = pendingRequests.remove(reqId)
                    deferred?.complete(response)
                }
                return
            }
        } catch (t: Throwable) {
            // Malformed JSON must not crash reader loop
            System.err.println("[MpvIpcClient] Warning: Failed to parse a player IPC message")
        }
    }

    private fun handleDisconnection() {
        _state.value = MpvIpcConnectionState.DISCONNECTED
        val ex = IOException("MPV IPC transport disconnected")
        pendingRequests.values.forEach { it.completeExceptionally(ex) }
        pendingRequests.clear()
    }

    override suspend fun sendCommand(command: List<String>, timeoutMillis: Long): MpvIpcResponse {
        if (_state.value != MpvIpcConnectionState.CONNECTED) {
            return MpvIpcResponse(error = "Client is not connected")
        }

        val reqId = requestIdCounter.getAndIncrement()
        val request = MpvIpcRequest(command = command, requestId = reqId)
        val payload = json.encodeToString(MpvIpcRequest.serializer(), request) + "\n"

        val deferred = CompletableDeferred<MpvIpcResponse>()
        pendingRequests[reqId] = deferred

        val sent = transport.sendLine(payload)
        if (!sent) {
            pendingRequests.remove(reqId)
            return MpvIpcResponse(requestId = reqId, error = "Failed to send command over transport")
        }

        val resp = withTimeoutOrNull(timeoutMillis) {
            try {
                deferred.await()
            } catch (e: Throwable) {
                MpvIpcResponse(requestId = reqId, error = "Request failed: ${e.message}")
            }
        } ?: run {
            pendingRequests.remove(reqId)
            MpvIpcResponse(requestId = reqId, error = "IPC request timed out after ${timeoutMillis}ms")
        }
        return resp
    }

    override suspend fun queryTimePos(): Double? {
        val resp = sendCommand(listOf("get_property", "time-pos"))
        if (!resp.isSuccess) return null
        val value = resp.data?.jsonPrimitive?.doubleOrNull ?: return null
        if (value.isNaN() || value.isInfinite() || value < 0.0) return null
        return value
    }

    override suspend fun queryDuration(): Double? {
        val resp = sendCommand(listOf("get_property", "duration"))
        if (!resp.isSuccess) return null
        val value = resp.data?.jsonPrimitive?.doubleOrNull ?: return null
        if (value.isNaN() || value.isInfinite() || value <= 0.0) return null
        return value
    }

    override suspend fun queryPause(): Boolean? {
        val resp = sendCommand(listOf("get_property", "pause"))
        if (!resp.isSuccess) return null
        return resp.data?.jsonPrimitive?.booleanOrNull
    }

    override suspend fun pollPlaybackProgress(): MpvPlaybackProgress? {
        if (_state.value != MpvIpcConnectionState.CONNECTED) return null

        val posSec = queryTimePos()
        val durSec = queryDuration()
        val paused = queryPause() ?: false

        // If both properties are unavailable (e.g. player buffering or switching streams),
        // return previously known progress without fabricating zeroes
        if (posSec == null && durSec == null) {
            return _progress.value
        }

        // Retain previously known duration if current query was null (e.g. during seek)
        val effectiveDuration = durSec ?: _progress.value?.durationSeconds

        // Zero-overwrite guard: do not overwrite established progress with 0.0s during player startup
        val currentProgress = _progress.value
        val effectivePosition = if (posSec == 0.0 && currentProgress != null && (currentProgress.positionSeconds ?: 0.0) > 5.0) {
            currentProgress.positionSeconds
        } else {
            posSec
        }

        val snapshot = MpvPlaybackProgress(
            positionSeconds = effectivePosition,
            durationSeconds = effectiveDuration,
            isPaused = paused,
            timestampMillis = System.currentTimeMillis()
        )

        if (snapshot.isValid()) {
            _progress.value = snapshot
        }

        return snapshot
    }

    override fun stop() {
        if (isClosed.compareAndSet(false, true)) {
            _state.value = MpvIpcConnectionState.DISCONNECTED
            readerJob?.cancel()
            val ex = CancellationException("MpvIpcClient stopped")
            pendingRequests.values.forEach { it.completeExceptionally(ex) }
            pendingRequests.clear()
            transport.close()
            scope.cancel()
        }
    }

    override fun close() {
        stop()
    }
}
