// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream3.network

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

enum class TmdbSource { LOADING, SECURE, SESSION, ENVIRONMENT, NONE }
enum class TmdbResult { VALID, INVALID, OFFLINE, TIMEOUT, LIMITED, UNAVAILABLE, REMOVED, STORAGE_ERROR }
internal interface TmdbStore {
    fun read(): String?
    fun write(value: String): Boolean
    fun remove(): Boolean
}

private val mapper = jacksonObjectMapper()

// Keep this file outside the browser session directory and cookie cleanup.
internal class TmdbVault : TmdbStore {
    private val windows = System.getProperty("os.name").startsWith("Windows")
    private val file = File(DesktopSessionVault.getVaultDirectory().parentFile, "credentials/tmdb.dpapi")
    private val attributes = listOf("application", "cloudstream-desktop", "service", "tmdb-v3")

    private fun secretTool(operation: String, input: String? = null): String? {
        if (!System.getProperty("os.name").startsWith("Linux") || !File("/usr/bin/secret-tool").canExecute()) return null
        val args = mutableListOf("/usr/bin/secret-tool", operation)
        if (input != null) args.add("--label=CloudStream Desktop TMDB")
        val process = ProcessBuilder(args + attributes).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        return try {
            process.outputStream.bufferedWriter().use { if (input != null) it.write(input) }
            if (process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0)
                process.inputStream.bufferedReader().use { it.readText().trim() }
            else null
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    // Credential operations must use the packaged bridge, never a browser override.
    private fun bundledBridge(): Boolean {
        val resources = System.getProperty("compose.application.resources.dir") ?: return false
        val expected = File(resources, "webview2/CloudStreamWebViewBridge.exe")
        return WindowsWebViewSessionResolver.findBridgeExecutable() == expected
    }

    override fun read(): String? {
        if (!windows) return secretTool("lookup")
        if (!file.isFile || !bundledBridge()) return null
        val data = DesktopSessionVault.runBridge("--decrypt-session", file) ?: error("Secure storage unavailable")
        return mapper.readTree(data).path("credential").asText().takeIf { it.isNotBlank() }
    }

    override fun write(value: String): Boolean {
        if (!windows) return secretTool("store", value) != null
        if (!bundledBridge()) return false
        val input = mapper.writeValueAsString(mapOf("host" to "tmdb", "credential" to value))
        return DesktopSessionVault.runBridge("--protect-session", file, input) != null
    }

    override fun remove(): Boolean = if (windows) {
        Files.deleteIfExists(file.toPath())
        !file.exists()
    } else secretTool("clear") != null
}

// Separate client without logging interceptors, redirects, shared cookies or disk cache.
private val client by lazy {
    OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(12, TimeUnit.SECONDS).build()
}
private fun request(key: String, path: String, params: Map<String, String>): Request {
    val url = "https://api.themoviedb.org/3/".toHttpUrl().newBuilder()
        .addPathSegments(path.trimStart('/')).addQueryParameter("api_key", key)
    params.forEach { (name, value) -> url.addQueryParameter(name, value) }
    return Request.Builder().url(url.build()).build()
}

internal fun validateTmdb(key: String, transport: okhttp3.Call.Factory = client): TmdbResult = try {
    transport.newCall(request(key, "authentication", emptyMap())).execute().use { response ->
        when (response.code) {
            401, 403 -> TmdbResult.INVALID
            408, 504 -> TmdbResult.TIMEOUT
            429 -> TmdbResult.LIMITED
            200 -> if (runCatching { mapper.readTree(response.peekBody(8192).string()).path("success").asBoolean() }
                    .getOrDefault(false)) TmdbResult.VALID else TmdbResult.UNAVAILABLE
            else -> TmdbResult.UNAVAILABLE
        }
    }
} catch (_: InterruptedIOException) { TmdbResult.TIMEOUT }
catch (_: IOException) { TmdbResult.OFFLINE }
catch (_: Exception) { TmdbResult.UNAVAILABLE }

actual class TmdbAccess internal constructor(
    private val vault: TmdbStore,
    private val environment: () -> String?,
    private val validate: (String) -> TmdbResult
) {
    actual constructor() : this(TmdbVault(), { System.getenv("CLOUDSTREAM_TMDB_API_KEY") }, { validateTmdb(it) })

    private val mutex = Mutex()
    private val current = MutableStateFlow(TmdbSource.LOADING)
    val source = current.asStateFlow()
    private val changes = MutableStateFlow(0)
    val revision = changes.asStateFlow()
    @Volatile private var local: String? = null
    private var persisted = false
    private fun effective() = local ?: environment()?.trim().orEmpty()
    private fun fallback() = if (effective().isBlank()) TmdbSource.NONE else TmdbSource.ENVIRONMENT

    suspend fun restore() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (current.value != TmdbSource.LOADING) return@withLock
            local = runCatching { vault.read() }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            persisted = local != null
            current.value = if (persisted) TmdbSource.SECURE else fallback()
        }
    }

    suspend fun check(input: String, save: Boolean): TmdbResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val key = if (!save && input.isBlank()) effective() else input.trim()
            if (key.isEmpty() || key.length > 256 || key.any { !it.isLetterOrDigit() }) return@withLock TmdbResult.INVALID
            val result = try { validate(key) } catch (_: Exception) { TmdbResult.UNAVAILABLE }
            ensureActive()
            if (save && result == TmdbResult.VALID) {
                val saved = runCatching { vault.write(key) }.getOrDefault(false)
                if (saved) persisted = true
                local = key
                current.value = if (saved) TmdbSource.SECURE else TmdbSource.SESSION
                changes.value++
            }
            result
        }
    }

    suspend fun remove() = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (persisted && !runCatching { vault.remove() }.getOrDefault(false)) return@withLock TmdbResult.STORAGE_ERROR
            persisted = false
            local = null
            current.value = fallback()
            changes.value++
            TmdbResult.REMOVED
        }
    }

    internal actual suspend fun fetch(path: String, params: Map<String, String>): String = withContext(Dispatchers.IO) {
        val key = effective()
        check(key.isNotBlank()) { "Configure TMDB in Settings." }
        try {
            client.newCall(request(key, path, params)).execute().use {
                if (!it.isSuccessful) throw IOException()
                it.body.string()
            }
        } catch (_: Exception) {
            throw IOException("TMDB request failed. Check the connection in Settings.")
        }
    }
}
