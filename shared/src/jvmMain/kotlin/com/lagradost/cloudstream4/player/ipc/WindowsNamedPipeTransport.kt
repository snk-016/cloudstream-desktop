// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.player.ipc

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Windows Named Pipe Transport implementation for MPV JSON IPC.
 *
 * Implements [IMpvIpcTransport] as a pure JVM client connecting to a named pipe
 * created by external `mpv.exe` or `mpv.net` (e.g. `\\.\pipe\cs_ipc_...`).
 *
 * Critical Transport Rules:
 * 1. CloudStream is strictly a CLIENT. The server pipe is created by MPV via `--input-ipc-server`.
 * 2. Opening mode is strictly "rw" on a single RandomAccessFile to avoid multiple instance collision.
 * 3. Never call `length()` or `seek()` on a named pipe (throws Win32 ERROR_INVALID_FUNCTION).
 * 4. Cooperative polling with backoff is used to connect, waiting for mpv.net window initialization.
 * 5. Uses PeekNamedPipe via FileInputStream.available() to avoid synchronous kernel-level ReadFile
 *    deadlocks, permitting instantaneous concurrent writes.
 */
class WindowsNamedPipeTransport : IMpvIpcTransport {

    private val _isConnected = AtomicBoolean(false)
    override val isConnected: Boolean get() = _isConnected.get()

    private var pipeFile: RandomAccessFile? = null
    private var fis: FileInputStream? = null
    private val writeLock = Any()
    private val bufferLock = Any()
    private val lineBuffer = ByteArrayOutputStream()
    private val pendingLines = ArrayDeque<String>()
    private val byteBuf = ByteArray(2048)

    override suspend fun connect(target: String, timeoutMillis: Long): Boolean = withContext(Dispatchers.IO) {
        if (_isConnected.get()) return@withContext true

        val deadline = System.currentTimeMillis() + timeoutMillis
        val file = File(target)
        println("[WindowsNamedPipeTransport] Attempting to connect to named pipe: $target")

        while (System.currentTimeMillis() < deadline) {
            try {
                // Open named pipe in duplex read-write mode
                val raf = RandomAccessFile(file, "rw")
                pipeFile = raf
                fis = FileInputStream(raf.fd)
                _isConnected.set(true)
                println("[WindowsNamedPipeTransport] Connected successfully to: $target")
                return@withContext true
            } catch (fnf: FileNotFoundException) {
                // Pipe not yet created by MPV (normal during startup)
                delay(200)
            } catch (ioe: IOException) {
                // Pipe busy or still initializing
                delay(200)
            } catch (t: Throwable) {
                println("[WindowsNamedPipeTransport] Error connecting to $target: ${t.message}")
                delay(200)
            }
        }

        println("[WindowsNamedPipeTransport] Connection timed out for: $target")
        _isConnected.set(false)
        false
    }

    override suspend fun sendLine(line: String): Boolean = withContext(Dispatchers.IO) {
        if (!_isConnected.get()) return@withContext false
        val formatted = if (line.endsWith("\n")) line else "$line\n"
        val bytes = formatted.toByteArray(Charsets.UTF_8)

        val raf = pipeFile ?: return@withContext false
        synchronized(writeLock) {
            try {
                raf.write(bytes)
                true
            } catch (_: IOException) {
                _isConnected.set(false)
                false
            }
        }
    }

    override suspend fun readLine(): String? {
        if (!_isConnected.get()) return null

        while (_isConnected.get()) {
            synchronized(bufferLock) {
                if (pendingLines.isNotEmpty()) {
                    return pendingLines.removeFirst()
                }
            }

            val inStream = fis ?: return null
            val raf = pipeFile ?: return null

            val available = try {
                inStream.available()
            } catch (_: IOException) {
                _isConnected.set(false)
                return null
            }

            if (available > 0) {
                val toRead = minOf(available, byteBuf.size)
                val readCount = try {
                    raf.read(byteBuf, 0, toRead)
                } catch (_: IOException) {
                    _isConnected.set(false)
                    return null
                }
                if (readCount == -1) {
                    _isConnected.set(false)
                    return null
                }

                synchronized(bufferLock) {
                    for (i in 0 until readCount) {
                        val b = byteBuf[i]
                        if (b == '\n'.code.toByte()) {
                            val line = lineBuffer.toString("UTF-8").trim()
                            lineBuffer.reset()
                            if (line.isNotEmpty()) {
                                pendingLines.add(line)
                            }
                        } else if (b != '\r'.code.toByte()) {
                            lineBuffer.write(b.toInt())
                        }
                    }
                    if (pendingLines.isNotEmpty()) {
                        return pendingLines.removeFirst()
                    }
                }
            } else {
                delay(20)
            }
        }

        synchronized(bufferLock) {
            if (pendingLines.isNotEmpty()) {
                return pendingLines.removeFirst()
            }
        }
        return null
    }

    override fun close() {
        _isConnected.set(false)
        try {
            fis?.close()
        } catch (_: Throwable) {}
        try {
            pipeFile?.close()
        } catch (_: Throwable) {}
        fis = null
        pipeFile = null
        synchronized(bufferLock) {
            lineBuffer.reset()
            pendingLines.clear()
        }
    }
}
