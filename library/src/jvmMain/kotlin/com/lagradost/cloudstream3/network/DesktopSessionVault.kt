// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Windows CurrentUser DPAPI persistence for browser sessions. Other platforms use the resolver's memory cache. */
object DesktopSessionVault {

    const val TAG = "DesktopSessionVault"

    private val mapper = jacksonObjectMapper()

    data class StoredSession(
        val host: String = "",
        val userAgent: String = "",
        val cookies: Map<String, String> = emptyMap(),
        val createdAt: Long = 0L,
        val expiresAt: Long = 0L,
        val lastValidatedAt: Long = 0L,
        val validationStatus: String = "VALID",
        val clearanceAcquired: Boolean = false,
        val cookieEntries: List<CookieManager.CookieEntry> = emptyList()
    )

    enum class ValidationResult {
        VALID,
        CHALLENGE_REQUIRED,
        NETWORK_ERROR
    }

    /**
     * Returns the persistent session vault directory in CloudStream's AppData.
     * Path: %LOCALAPPDATA%\CloudStream\sessions\
     */
    fun getVaultDirectory(): File {
        val target = if (isWindows()) {
            val localAppData = System.getenv("LOCALAPPDATA")
                ?: (System.getProperty("user.home", ".") + "\\AppData\\Local")
            File(File(localAppData, "CloudStream"), "sessions")
        } else {
            File(System.getProperty("user.home", "."), ".cloudstream/sessions")
        }

        return target
    }

    fun getSessionFile(host: String): File {
        val clean = requireNotNull(canonicalHost(host)) { "Invalid vault host" }
        return File(getVaultDirectory(), "$clean.session")
    }

    private fun isWindows(): Boolean = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)

    private fun canonicalHost(host: String): String? {
        val clean = host.trim().lowercase()
        if (clean.isEmpty() || clean.endsWith('.') || clean.any { it !in 'a'..'z' && it !in '0'..'9' && it !in ".-" })
            return null
        return "https://$clean/".toHttpUrlOrNull()?.host?.takeIf { it == clean }
    }

    /** Retained for SDK compatibility. Legacy vaults are left untouched. */
    fun migrateExistingSessions(): Int = 0

    /**
     * Keeps a live session in memory and asks the native bridge to persist it when available.
     */
    fun saveSession(
        host: String,
        session: WindowsWebViewSessionResolver.CfSession,
        clearanceAcquired: Boolean = true,
        ttlMs: Long = WindowsWebViewSessionResolver.DEFAULT_TTL_MS
    ) {
        val clean = canonicalHost(host) ?: return
        WindowsWebViewSessionResolver.saveAuthorized(clean, session, clearanceAcquired, ttlMs)
    }

    internal fun writeRecord(stored: StoredSession): Boolean {
        if (!isWindows() || stored.expiresAt <= System.currentTimeMillis()) return false
        return runCatching {
            runBridge("--protect-session", getSessionFile(stored.host), mapper.writeValueAsString(stored)) != null
        }.getOrDefault(false)
    }

    // Called only for a file whose encrypted identity was established by this process.
    internal fun discardKnownRecord(host: String) {
        if (isWindows()) java.nio.file.Files.deleteIfExists(getSessionFile(host).toPath())
    }

    fun replaceSession(host: String, newSession: WindowsWebViewSessionResolver.CfSession, clearanceAcquired: Boolean = true) {
        saveSession(host, newSession, clearanceAcquired)
    }

    /** Loads only authenticated DPAPI data. Legacy plaintext and unreadable files stay untouched. */
    fun loadSession(host: String): WindowsWebViewSessionResolver.CfSession? =
        CookieManager.getInstance().transaction { readRecord(host)?.asSession() }

    internal fun readRecord(host: String): StoredSession? {
        if (!isWindows()) return null
        val clean = canonicalHost(host) ?: return null
        val file = getSessionFile(clean)
        if (!file.isFile) return null
        val json = runBridge("--decrypt-session", file) ?: return null
        return runCatching { parseRecord(mapper.readTree(json), clean) }.getOrNull()
    }

    internal fun readCookieEntries(root: JsonNode, host: String): List<CookieManager.CookieEntry> {
        val entries = root.path("cookieEntries")
        if (!entries.isArray) return emptyList()
        val cleanHost = host.lowercase().trim()
        return entries.mapNotNull { node ->
            val name = node.path("name").takeIf { it.isTextual }?.asText() ?: return@mapNotNull null
            val value = node.path("value").takeIf { it.isTextual }?.asText() ?: return@mapNotNull null
            val domain = node.path("domain").asText("").lowercase()
            val path = node.path("path").asText("")
            val expiry = node.path("expiresAt")
            val secure = node.path("secure")
            val httpOnly = node.path("httpOnly")
            val hostOnly = node.path("hostOnly").takeIf { it.isBoolean }?.booleanValue()
            if (name.isBlank() || name.any { it <= ' ' || it in ";=," } ||
                value.any { it < ' ' || it == ';' || it == '\u007f' } ||
                domain.isBlank() || !(cleanHost == domain ||
                    (hostOnly == false && cleanHost.endsWith(".$domain"))) ||
                !path.startsWith('/') || !expiry.isIntegralNumber || !expiry.canConvertToLong() ||
                !secure.isBoolean || !httpOnly.isBoolean
            ) return@mapNotNull null
            val expiresAt = expiry.longValue()
            if (expiresAt != -1L && expiresAt <= System.currentTimeMillis()) return@mapNotNull null
            CookieManager.CookieEntry(name, value, domain, path, expiresAt, secure.booleanValue(),
                httpOnly.booleanValue(), hostOnly, node.path("sameSite").takeIf { it.isTextual }?.asText())
        }
    }

    internal fun readStoredSession(root: JsonNode, host: String) = parseRecord(root, host)?.asSession()

    private fun parseRecord(root: JsonNode, host: String): StoredSession? {
        val now = System.currentTimeMillis()
        val created = root.path("createdAt").asLong()
        val expiry = root.path("expiresAt").asLong()
        if (root.path("host").asText() != host || expiry <= now || created !in 1..now) return null
        val entries = readCookieEntries(root, host).filter { it.expiresAt > now }
        val legacy = root.path("cookies").fields().asSequence()
            .filter { it.value.isTextual }.associate { it.key to it.value.textValue() }
        return StoredSession(host, root.path("userAgent").asText(""), legacy, created, expiry,
            root.path("lastValidatedAt").asLong(0), root.path("validationStatus").asText(""),
            root.path("clearanceAcquired").asBoolean(), entries)
    }

    /**
     * Performs a lightweight HTTP validity check against the protected site.
     * Distinguishes valid sessions, challenge requirements, and temporary network failures.
     */
    fun validateSession(
        host: String,
        session: WindowsWebViewSessionResolver.CfSession,
        timeoutSec: Long = 5
    ): ValidationResult {
        val cleanHost = host.lowercase().trim()
        val targetUrl = "https://$cleanHost/"

        return try {
            val client = OkHttpClient.Builder()
                .connectTimeout(timeoutSec, TimeUnit.SECONDS)
                .readTimeout(timeoutSec, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()

            val reqBuilder = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", session.userAgent)

            val cookieHeader = session.cookieHeaderFor(targetUrl)
            if (!cookieHeader.isNullOrBlank()) {
                reqBuilder.header("Cookie", cookieHeader)
            }

            val resp = client.newCall(reqBuilder.build()).execute()
            val code = resp.code
            val server = resp.header("Server")?.lowercase().orEmpty()
            val cfMitigated = resp.header("cf-mitigated")?.lowercase().orEmpty()
            val hasCfRay = resp.header("cf-ray") != null
            resp.close()

            val isChallenge = (code in listOf(403, 503) && (server.contains("cloudflare") || hasCfRay))
                || cfMitigated.contains("challenge")

            if (isChallenge) {
                ValidationResult.CHALLENGE_REQUIRED
            } else {
                ValidationResult.VALID
            }
        } catch (e: java.net.SocketTimeoutException) {
            println("[$TAG] Lightweight check for $cleanHost timed out: temporary network latency. Preserving session.")
            ValidationResult.NETWORK_ERROR
        } catch (e: java.net.ConnectException) {
            println("[$TAG] Lightweight check for $cleanHost connection failed: temporary network issue. Preserving session.")
            ValidationResult.NETWORK_ERROR
        } catch (t: Throwable) {
            println("[$TAG] Lightweight check for $cleanHost encountered ${t.javaClass.simpleName}: preserving session.")
            ValidationResult.NETWORK_ERROR
        }
    }

    /**
     * Rehydrates all valid, unexpired sessions from AppData on application startup.
     */
    fun loadAllValidSessions(): List<Pair<String, WindowsWebViewSessionResolver.CfSession>> {
        return storedHosts().mapNotNull { host -> loadSession(host)?.let { host to it } }
    }

    internal fun storedHosts(): List<String> {
        if (!isWindows()) return emptyList()
        return getVaultDirectory().listFiles { f -> f.isFile && f.name.endsWith(".session") }
            .orEmpty().mapNotNull { canonicalHost(it.nameWithoutExtension) }
    }

    fun invalidateSession(host: String) = CookieManager.getInstance().transaction {
        val clean = canonicalHost(host) ?: return@transaction
        val known = WindowsWebViewSessionResolver.forgetGrant(clean)
        if (isWindows() && getSessionFile(clean).isFile && (known || runBridge("--decrypt-session", getSessionFile(clean)) != null))
            discardKnownRecord(clean)
    }

    fun clearAllSessions() = CookieManager.getInstance().transaction {
        for (host in storedHosts()) invalidateSession(host)
    }

    private fun runBridge(command: String, path: File, input: String? = null): String? {
        val bridge = WindowsWebViewSessionResolver.findBridgeExecutable() ?: return null
        val child = try {
            ProcessBuilder(bridge.absolutePath, command, path.absolutePath)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        } catch (_: Exception) {
            return null
        }
        val output = CompletableFuture.supplyAsync {
            child.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
        val request = CompletableFuture.runAsync {
            child.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                if (input != null) writer.write(input)
            }
        }
        return try {
            request.get(2, TimeUnit.SECONDS)
            if (child.waitFor(5, TimeUnit.SECONDS) && child.exitValue() == 0)
                output.get(1, TimeUnit.SECONDS)
            else null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        } catch (_: Exception) {
            null
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
    }
}

internal fun DesktopSessionVault.StoredSession.asSession() = WindowsWebViewSessionResolver.CfSession(
    cookies + cookieEntries.associate { it.name to it.value }, userAgent, createdAt, cookieEntries
)
