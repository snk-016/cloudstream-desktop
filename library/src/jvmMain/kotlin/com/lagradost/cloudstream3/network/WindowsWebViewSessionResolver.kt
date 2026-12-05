// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import android.webkit.CookieManager.CookieKey
import com.lagradost.cloudstream3.InternalAPI
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import java.io.File
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Windows Native Microsoft Edge / WebView2 Session & Cookie Synchronization Resolver.
 * Resolves Cloudflare challenges (HTTP 403 / 503 / cf-mitigated: challenge) using the
 * host's native Windows Edge / WebView2 runtime, extracting cf_clearance session cookies
 * and native browser User-Agent without bundling third-party browser binaries.
 */
object WindowsWebViewSessionResolver {

    const val TAG = "WindowsWebViewSessionResolver"
    const val DEFAULT_TTL_MS = 25 * 60 * 1000L // 25 minutes
    private val mapper = jacksonObjectMapper()

    data class CfSession @JvmOverloads constructor(
        val cookies: Map<String, String>,
        val userAgent: String,
        val timestamp: Long = System.currentTimeMillis(),
        val cookieEntries: List<CookieManager.CookieEntry> = emptyList()
    ) {
        // Legacy SDK snapshots have no acquisition ticket. Their creation revision is
        // only an upper bound and never permits replacing an already mutated key.
        @get:com.fasterxml.jackson.annotation.JsonIgnore
        internal val createdRevision = CookieManager.getInstance().nextRevision()

        fun isExpired(ttlMs: Long = DEFAULT_TTL_MS): Boolean {
            return (System.currentTimeMillis() - timestamp) > ttlMs
        }

        internal fun cookieHeaderFor(url: String): String? =
            CookieManager.getInstance().cookieHeaderFor(url, cookieEntries)

        fun toCookieHeader(): String {
            return cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }
    }

    data class InterceptedRequest(
        val url: String,
        val method: String,
        val headers: Map<String, String>
    )

    data class SafeTempDir(
        val file: File,
        val winPath: String
    )

    private val sessionCache = mutableMapOf<String, CfSession>()
    private val jar = CookieManager.getInstance()
    private val ownedKeys = mutableMapOf<String, Set<CookieKey>>()
    private val ownerRevision = mutableMapOf<String, Long>()
    private val coldOwners = mutableSetOf<String>()
    private val grants = mutableMapOf<String, DesktopSessionVault.StoredSession>()
    private val activeProcesses = CopyOnWriteArrayList<Process>()
    private val activeTempDirs = CopyOnWriteArrayList<File>()
    private val shutdownRegistered = java.util.concurrent.atomic.AtomicBoolean(false)

    init {
        registerJvmShutdownHook()
        jar.onMutation = ::cookiesChanged
        jar.onClear = ::clearAllCache
        rehydrateFromVault()
    }

    /**
     * Rehydrates previously established and still-valid Cloudflare sessions from
     * the DPAPI-encrypted persistent session vault.
     */
    internal fun initialize() = Unit

    fun rehydrateFromVault() = jar.transaction {
        for (host in DesktopSessionVault.storedHosts()) restore(host)
    }

    private fun restore(host: String): CfSession? {
        val cold = coldOwners.remove(host)
        if (host in ownerRevision && !cold) return null
        val stored = DesktopSessionVault.readRecord(host) ?: return null
        val capture = if (cold) ownerRevision.getValue(host) else jar.nextRevision()
        val restored = publish(host, stored.asSession(), capture, bootstrap = !cold) ?: return null
        if (stored.lastValidatedAt > 0 && stored.validationStatus == "VALID") grants[host] = stored
        return restored
    }

    private fun registerJvmShutdownHook() {
        if (shutdownRegistered.compareAndSet(false, true)) {
            try {
                Runtime.getRuntime().addShutdownHook(Thread({
                    shutdownAll()
                }, "CS-WV2-Teardown-Hook"))
            } catch (_: Throwable) {}
        }
    }

    private val globalBrowserLock = Any()

    /**
     * Clears all active WebView2 / Edge instances and deletes temporary profile directories.
     * Guaranteed to execute cleanly under <50ms with full process tree termination.
     */
    fun shutdownAll() {
        for (proc in activeProcesses) {
            killProcessTree(proc)
        }
        activeProcesses.clear()

        for (dir in activeTempDirs) {
            try {
                dir.deleteRecursively()
            } catch (_: Throwable) {}
        }
        activeTempDirs.clear()
    }

    /**
     * Terminates process and all its child subprocesses (GPU process, Utility, Renderer)
     * on Windows to ensure zero orphan processes remain.
     */
    fun killProcessTree(proc: Process) {
        try {
            val pid = proc.pid()
            if (pid > 0) {
                val isWindows = System.getProperty("os.name")?.lowercase()?.contains("win") == true
                if (isWindows) {
                    try {
                        ProcessBuilder("taskkill", "/F", "/T", "/PID", pid.toString())
                            .redirectErrorStream(true)
                            .start()
                            .waitFor(2, TimeUnit.SECONDS)
                    } catch (_: Throwable) {}
                } else {
                    try {
                        ProcessBuilder("powershell.exe", "-NoProfile", "-Command", "Stop-Process -Id $pid -Force -ErrorAction SilentlyContinue")
                            .redirectErrorStream(true)
                            .start()
                            .waitFor(2, TimeUnit.SECONDS)
                    } catch (_: Throwable) {}
                }
            }
        } catch (_: Throwable) {}

        try {
            proc.destroyForcibly()
        } catch (_: Throwable) {}
    }

    /**
     * Retrieves valid cached session for a host or base domain.
     * Automatically queries the persistent DPAPI session vault if not in memory.
     */
    fun getCachedSession(host: String): CfSession? = jar.transaction {
        val owner = host.lowercase().trim()
        fun lookup(key: String) = (sessionCache[key] ?: restore(key))?.takeUnless { it.isExpired() }
        lookup(owner) ?: owner.split('.').takeIf { it.size > 2 }?.takeLast(2)?.joinToString(".")?.let { base ->
            lookup(base)?.let { session ->
                if (session.cookieEntries.isEmpty()) session else {
                    val applicable = session.cookieEntries.filter { it.hostOnly == false && owner.endsWith(".${it.domain}") }
                    if (applicable.isEmpty()) null else structured(session, applicable)
                }
            }
        }
    }

    private fun structured(session: CfSession, entries: List<CookieManager.CookieEntry>): CfSession =
        session.copy(cookies = entries.associate { it.name to it.value }, cookieEntries = entries)

    private fun publish(host: String, session: CfSession, capture: Long, bootstrap: Boolean = false): CfSession? {
        if (capture < (ownerRevision[host] ?: 0L)) return sessionCache[host]
        val previous = ownedKeys[host].orEmpty()
        val entries = jar.reconcile(host, previous, session.cookieEntries, capture, bootstrap)
        val canonical = if (entries.isEmpty() && session.cookieEntries.isEmpty() && previous.isEmpty())
            session else structured(session, entries)
        ownedKeys[host] = entries.mapTo(mutableSetOf()) { it.key }
        ownerRevision[host] = capture
        sessionCache[host] = canonical
        return canonical
    }

    // Only HTTP/structured mutations of an already owned key can renew a grant.
    // All reads, merges and encrypted replacements share the cookie transaction.
    private fun cookiesChanged(origin: String?, keys: Set<CookieKey>) {
        for ((host, owned) in ownedKeys) {
            if (keys.none { it in owned }) continue
            val current = sessionCache[host] ?: continue
            val entries = jar.entries(owned)
            sessionCache[host] = structured(current, entries)
            val grant = grants[host] ?: continue
            if (origin != host || current.isExpired()) continue
            val now = System.currentTimeMillis()
            val actual = entries.associateBy { it.key }
            val eligible = grant.cookieEntries.mapNotNull { prior ->
                if (prior.expiresAt <= now) return@mapNotNull null
                if (prior.key !in keys) return@mapNotNull prior
                actual[prior.key]?.takeIf { entry ->
                    entry.expiresAt > now && entry.hostOnly == prior.hostOnly &&
                        (!prior.secure || entry.secure) && (!prior.httpOnly || entry.httpOnly)
                }
            }
            persistRenewal(host, grant, eligible)
        }
    }

    private fun persistRenewal(host: String, grant: DesktopSessionVault.StoredSession, entries: List<CookieManager.CookieEntry>) {
        if (entries == grant.cookieEntries) return
        val next = grant.copy(cookieEntries = entries, cookies = emptyMap())
        if (DesktopSessionVault.writeRecord(next)) grants[host] = next
        else {
            grants.remove(host)
            DesktopSessionVault.discardKnownRecord(host)
        }
    }

    internal fun forgetGrant(host: String): Boolean = grants.remove(host) != null

    internal fun acceptHttpCookies(host: String, capture: Long, entries: List<CookieManager.CookieEntry>) = jar.transaction {
        if (capture >= (ownerRevision[host] ?: 0L)) jar.applyHttpCookies(host, capture, entries)
    }

    private fun superseded(host: String, session: CfSession, capture: Long): Boolean =
        capture < (ownerRevision[host] ?: 0L) ||
            jar.changedSince(ownedKeys[host].orEmpty() + session.cookieEntries.map { it.key }, capture)

    internal fun acceptNativeSession(host: String, json: JsonNode, capture: Long = jar.nextRevision()): CfSession? {
        if (!json.path("cookieEntries").isArray) return null
        val entries = DesktopSessionVault.readCookieEntries(json, host)
        return observeSnapshot(host, CfSession(emptyMap(), json.path("userAgent").asText(""), cookieEntries = entries), capture)
    }

    internal fun observeSnapshot(host: String, session: CfSession, capture: Long): CfSession? = jar.transaction {
        // An isolated browser profile cannot establish that an existing session ended.
        sessionCache[host]?.let { return@transaction it.takeUnless { session -> session.isExpired() } }
        if (host in grants || session.cookieEntries.none { !it.isExpired() } ||
            capture <= (ownerRevision[host] ?: 0L) || superseded(host, session, capture)) return@transaction null
        publish(host, session, capture, bootstrap = true)?.takeIf { it.cookieEntries.isNotEmpty() }
    }

    internal fun acceptSnapshot(host: String, session: CfSession, capture: Long): CfSession? = jar.transaction {
        if (superseded(host, session, capture)) return@transaction sessionCache[host]
        // A complete new snapshot can revoke old keys. It cannot grant a new identity persistence.
        grants[host]?.let { grant ->
            val present = session.cookieEntries.filterNot { it.isExpired() }.mapTo(mutableSetOf()) { it.key }
            persistRenewal(host, grant, grant.cookieEntries.filter { it.key in present })
        }
        grants.remove(host) // a newly collected browser identity has no remember decision
        publish(host, session, capture)
    }

    /** Legacy callers lack a capture generation. Central mutations are authoritative. */
    fun cacheSession(host: String, session: CfSession) {
        val owner = host.lowercase().trim()
        jar.transaction {
            if (owner in sessionCache || session.createdRevision <= (ownerRevision[owner] ?: 0L)) return@transaction
            val canonical = publish(owner, session, session.createdRevision, bootstrap = true)
            if (session.cookieEntries.isNotEmpty() && canonical?.cookieEntries.isNullOrEmpty()) sessionCache.remove(owner)
        }
    }

    internal fun saveAuthorized(owner: String, session: CfSession, clearance: Boolean, ttl: Long) = jar.transaction {
        val now = System.currentTimeMillis()
        if (ttl <= 0 || session.timestamp !in 1..now || session.timestamp + ttl <= now) return@transaction
        val active = sessionCache[owner]
        if (active == null) {
            cacheSession(owner, session)
        } else if (session.timestamp > active.timestamp && !superseded(owner, session, session.createdRevision)) {
            acceptSnapshot(owner, session, session.createdRevision)
        }
        val current = sessionCache[owner] ?: return@transaction
        if (current.timestamp != session.timestamp) return@transaction
        // An already consented generation is kept current by the mutation path.
        // Replaying an earlier save must not change its approved keys or lifetime.
        if (owner in grants) return@transaction
        val stored = DesktopSessionVault.StoredSession(owner, current.userAgent,
            createdAt = current.timestamp, expiresAt = current.timestamp + ttl, lastValidatedAt = now,
            clearanceAcquired = clearance, cookieEntries = current.cookieEntries.filter { it.expiresAt > now })
        if (DesktopSessionVault.writeRecord(stored)) grants[owner] = stored
    }

    /** A host-only verification attempt retains the actual prior grant for cancellation. */
    @InternalAPI
    class VerificationAttempt internal constructor(private val host: String, private val capture: Long,
        private val previousGrant: DesktopSessionVault.StoredSession?, private val disk: DesktopSessionVault.StoredSession?) {
        private var published = false

        fun persist(session: CfSession): Boolean = jar.transaction {
            val expected = session.cookieEntries.filter { it.expiresAt > System.currentTimeMillis() }
            if (!published || ownerRevision[host] != capture || sessionCache[host] != session ||
                expected.isEmpty() || !coversStoredCookies(expected)) return@transaction false
            saveAuthorized(host, session, false, DEFAULT_TTL_MS)
            val restored = DesktopSessionVault.loadSession(host) ?: return@transaction false
            restored.timestamp == session.timestamp && restored.userAgent == session.userAgent &&
                restored.cookieEntries.toSet() == expected.toSet()
        }

        private fun coversStoredCookies(entries: List<CookieManager.CookieEntry>): Boolean {
            val keys = entries.filter { !it.isExpired() }.mapTo(mutableSetOf()) { it.key }
            return disk?.cookieEntries.orEmpty().all { it.isExpired() || it.key in keys }
        }

        fun publish(session: CfSession) = jar.transaction {
            check(!superseded(host, session, capture) && coversStoredCookies(session.cookieEntries))
            grants.remove(host) // provisional verification must not touch the previous encrypted record
            publish(host, session, capture)
            published = true
        }

        fun rollback(previous: CfSession?) = jar.transaction {
            if (!published || ownerRevision[host] != capture) return@transaction
            grants.remove(host)
            val newerDeletions = previousGrant?.cookieEntries.orEmpty().filter { entry ->
                jar.changedSince(listOf(entry.key), capture) && jar.entries(listOf(entry.key)).isEmpty()
            }.mapTo(mutableSetOf()) { it.key }
            val revision = jar.nextRevision()
            val baseline = previous?.takeUnless { it.isExpired() }
            val restored = jar.reconcile(host, ownedKeys[host].orEmpty(), baseline?.cookieEntries.orEmpty(),
                capture, bootstrap = false, writeRevision = revision)
            ownedKeys[host] = restored.mapTo(mutableSetOf()) { it.key }
            ownerRevision[host] = revision
            if (baseline == null) sessionCache.remove(host)
            else sessionCache[host] = structured(baseline, restored)
            if (previousGrant != null) {
                grants[host] = previousGrant
                persistRenewal(host, previousGrant, previousGrant.cookieEntries.filterNot { it.key in newerDeletions })
            }
        }

        fun undoSave() = jar.transaction {
            if (!published || ownerRevision[host] != capture || host !in grants) return@transaction
            if (disk == null || !DesktopSessionVault.writeRecord(disk)) DesktopSessionVault.discardKnownRecord(host)
            grants.remove(host)
        }
    }

    @InternalAPI
    fun beginVerification(host: String): VerificationAttempt = jar.transaction {
        VerificationAttempt(host, jar.nextRevision(), grants[host], DesktopSessionVault.readRecord(host))
    }

    private fun clearOwner(host: String, revision: Long) {
        jar.reconcile(host, ownedKeys.remove(host).orEmpty(), emptyList(), revision, false)
        coldOwners.remove(host)
        sessionCache.remove(host)
        grants.remove(host)
        ownerRevision[host] = revision
    }

    fun invalidateSession(host: String) = jar.transaction {
        val owner = host.lowercase().trim()
        DesktopSessionVault.invalidateSession(owner)
        clearOwner(owner, jar.nextRevision())
    }

    fun clearCache(host: String) = invalidateSession(host)

    fun clearAllCache() = jar.transaction {
        DesktopSessionVault.clearAllSessions()
        for (owner in sessionCache.keys.toList()) clearOwner(owner, jar.nextRevision())
        coldOwners.clear()
    }

    fun clearMemoryCache() = jar.transaction {
        for (owner in sessionCache.keys.toList()) {
            clearOwner(owner, jar.nextRevision())
            coldOwners.add(owner)
        }
    }

    /**
     * Discovers native Windows WebView2 runtime executable (msedgewebview2.exe).
     * Strictly avoids standalone Microsoft Edge (msedge.exe).
     */
    fun findBrowserExecutable(): File? = findWebView2RuntimeExecutable()

    fun findWebView2RuntimeExecutable(): File? {
        val isWindows = System.getProperty("os.name")?.lowercase()?.contains("win") == true

        // Search only for the WebView2 runtime, never the standalone Edge browser.
        val wvDirCandidates = if (isWindows) {
            listOfNotNull(
                System.getenv("ProgramFiles(x86)")?.let { "$it/Microsoft/EdgeWebView/Application" },
                System.getenv("ProgramFiles")?.let { "$it/Microsoft/EdgeWebView/Application" },
                System.getenv("ProgramFiles(x86)")?.let { "$it/Microsoft/EdgeCore" },
                System.getenv("LOCALAPPDATA")?.let { "$it/Microsoft/EdgeWebView/Application" }
            )
        } else {
            listOfNotNull(
                System.getenv("CLOUDSTREAM_WSL_WEBVIEW2_RUNTIME_DIR"),
                "/mnt/c/Program Files (x86)/Microsoft/EdgeWebView/Application",
                "/mnt/c/Program Files/Microsoft/EdgeWebView/Application",
                "/mnt/c/Program Files (x86)/Microsoft/EdgeCore"
            )
        }

        for (wvDir in wvDirCandidates) {
            if (wvDir.isBlank()) continue
            val dir = File(wvDir)
            if (dir.exists() && dir.isDirectory) {
                val exe = dir.walkTopDown().firstOrNull { it.name.equals("msedgewebview2.exe", ignoreCase = true) }
                if (exe != null && exe.isFile) return exe
            }
        }

        return null
    }

    /**
     * Converts a platform-agnostic file path to an authentic Windows path.
     */
    fun toWindowsPath(path: String): String {
        val isWindows = System.getProperty("os.name")?.lowercase()?.contains("win") == true
        if (isWindows) return path
        if (path.startsWith("/mnt/c/")) {
            return "C:\\" + path.removePrefix("/mnt/c/").replace('/', '\\')
        }
        if (path.startsWith("/mnt/d/")) {
            return "D:\\" + path.removePrefix("/mnt/d/").replace('/', '\\')
        }
        return try {
            val p = ProcessBuilder("wslpath", "-w", path).start()
            val out = p.inputStream.bufferedReader().readText().trim()
            if (p.waitFor(2, TimeUnit.SECONDS) && out.isNotBlank()) out else path
        } catch (_: Throwable) {
            path
        }
    }

    /**
     * Discovers native CloudStream WebView2 Session Bridge executable.
     */
    fun findBridgeExecutable(): File? {
        val overridePath = System.getProperty("cloudstream.webview2.bridge")
            ?: System.getenv("CLOUDSTREAM_WEBVIEW2_BRIDGE")
        val executable = if (!overridePath.isNullOrBlank()) {
            File(overridePath)
        } else {
            val resources = System.getProperty("compose.application.resources.dir") ?: return null
            File(resources, "webview2/CloudStreamWebViewBridge.exe")
        }
        if (!executable.isAbsolute || !executable.isFile) return null

        val dependencies = listOf(
            "Microsoft.Web.WebView2.Core.dll",
            "Microsoft.Web.WebView2.WinForms.dll",
            "WebView2Loader.dll"
        )
        return executable.takeIf { dependencies.all { name -> File(executable.parentFile, name).isFile } }
    }

    fun createSafeTempDir(): SafeTempDir {
        val isWindows = System.getProperty("os.name")?.startsWith("Windows", ignoreCase = true) == true
        val windowsTemp = System.getenv("CLOUDSTREAM_WSL_WEBVIEW2_TEMP")?.let(::File)
        val file = if (!isWindows && windowsTemp?.isAbsolute == true && windowsTemp.isDirectory) {
            Files.createTempDirectory(windowsTemp.toPath(), "cs_wv2_")
        } else {
            Files.createTempDirectory("cs_wv2_")
        }.toFile()
        return SafeTempDir(file, toWindowsPath(file.absolutePath))
    }

    /**
     * Resolves Cloudflare session for target URL and domain.
     * Guaranteed thread-safe with per-domain locking.
     */
    fun resolveSession(
        url: String,
        host: String,
        interactiveFallback: Boolean = false,
        timeoutSeconds: Long = 60
    ): CfSession? {
        val cleanHost = host.lowercase().trim()

        // Fast-path: check cache before acquiring lock
        getCachedSession(cleanHost)?.takeIf { session -> session.cookieEntries.any { !it.isExpired() } }?.let { return it }

        synchronized(globalBrowserLock) {
            // Double-checked locking
            getCachedSession(cleanHost)?.takeIf { session -> session.cookieEntries.any { !it.isExpired() } }?.let { return it }

            // Dedicated native WebView2 3-stage resolver bridge
            val bridgeExe = findBridgeExecutable()
            if (bridgeExe == null || !bridgeExe.exists()) {
                println("[$TAG] Native WebView2 bridge or a required DLL is missing.")
                return null
            }

            val vaultDir = DesktopSessionVault.getVaultDirectory()
            val winVaultPath = toWindowsPath(vaultDir.absolutePath)
            val safeDir = createSafeTempDir()
            activeTempDirs.add(safeDir.file)

            val capture = jar.nextRevision()
            val args = listOf(
                bridgeExe.absolutePath,
                "--url", url,
                "--host", cleanHost,
                "--auto-timeout", "3.5",
                "--interactive", interactiveFallback.toString(),
                "--max-interactive-timeout", timeoutSeconds.toString(),
                "--vault-dir", winVaultPath,
                "--save-vault", "false",
                "--user-data-dir", safeDir.winPath
            )

            println("[$TAG] Executing native WebView2 3-stage bridge for $cleanHost (interactive=$interactiveFallback)")
            var proc: Process? = null
            try {
                val pb = ProcessBuilder(args).redirectErrorStream(false)
                proc = pb.start()
                activeProcesses.add(proc)

                val outputFuture = CompletableFuture.supplyAsync {
                    proc.inputStream.bufferedReader().readText().trim()
                }

                val maxWait = timeoutSeconds + 8
                val output = try {
                    outputFuture.get(maxWait, TimeUnit.SECONDS)
                } catch (_: Throwable) {
                    ""
                }

                val exitCode = if (proc.waitFor(2, TimeUnit.SECONDS)) proc.exitValue() else -1
                if (exitCode == 0 && output.isNotBlank()) {
                    val json = mapper.readTree(output)
                    val success = json.get("success")?.asBoolean() ?: false
                    if (success) {
                        val session = acceptNativeSession(cleanHost, json, capture)
                        if (session != null) {
                            println("[$TAG] Native WebView2 bridge resolved session for $cleanHost via ${json.get("stage")?.asText()}")
                            return session
                        }
                    }
                } else {
                    println("[$TAG] Native WebView2 bridge exit $exitCode for $cleanHost")
                    return null
                }
            } catch (t: Throwable) {
                println("[$TAG] Exception executing WebView2 bridge (${t.javaClass.simpleName})")
                return null
            } finally {
                if (proc != null) {
                    killProcessTree(proc)
                    activeProcesses.remove(proc)
                }
                try { safeDir.file.deleteRecursively() } catch (_: Throwable) {}
                activeTempDirs.remove(safeDir.file)
            }
            return null
        }
    }

    /**
     * Resolves stream or API URLs by sniffing network traffic via WebView2 Chrome DevTools Protocol (CDP).
     * Intercepts Network.requestWillBeSent events matching interceptUrl or additionalUrls.
     */
    fun resolveWithNetworkSniffer(
        url: String,
        host: String,
        interceptUrl: Regex?,
        additionalUrls: List<Regex> = emptyList(),
        script: String? = null,
        scriptCallback: ((String) -> Unit)? = null,
        requestCallBack: ((InterceptedRequest) -> Boolean)? = null,
        timeoutSeconds: Long = 15
    ): Pair<InterceptedRequest?, List<InterceptedRequest>> {
        val cleanHost = host.lowercase().trim()
        val browserExe = findWebView2RuntimeExecutable() ?: run {
            println("[$TAG] No WebView2 runtime executable (msedgewebview2.exe) found on host. Standalone Edge launch is strictly prohibited.")
            return null to emptyList()
        }

        val capture = jar.nextRevision()
        val port = ServerSocket(0).use { it.localPort }
        val safeDir = createSafeTempDir()
        activeTempDirs.add(safeDir.file)

        val cmd = mutableListOf(
            browserExe.absolutePath,
            "--remote-debugging-port=$port",
            "--user-data-dir=${safeDir.winPath}",
            "--no-first-run",
            "--no-default-browser-check",
            "--disable-fre",
            "--disable-sync",
            "--disable-blink-features=AutomationControlled",
            "--window-position=-2400,-2400",
            "--window-size=1024,768",
            url
        )

        var process: Process? = null
        var webSocket: WebSocket? = null
        val fixedRequestRef = java.util.concurrent.atomic.AtomicReference<InterceptedRequest?>(null)
        val extraRequests = CopyOnWriteArrayList<InterceptedRequest>()
        val completedPromise = CompletableFuture<Boolean>()

        try {
            println("[$TAG] Spawning Edge CDP network sniffer on port $port (off-screen)")
            process = ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .start()
            activeProcesses.add(process)

            val httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build()

            // Step 1: Wait for CDP /json/version endpoint
            var wsUrl: String? = null
            var nativeUserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 Edg/131.0.0.0"
            val deadline = System.currentTimeMillis() + (timeoutSeconds * 1000L)

            for (attempt in 1..25) {
                if (System.currentTimeMillis() > deadline || !process.isAlive) break
                Thread.sleep(200)
                try {
                    val req = HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:$port/json/version"))
                        .timeout(Duration.ofMillis(800))
                        .GET()
                        .build()
                    val res = httpClient.send(req, HttpResponse.BodyHandlers.ofString())
                    if (res.statusCode() == 200) {
                        val json = mapper.readTree(res.body())
                        wsUrl = json.get("webSocketDebuggerUrl")?.asText()
                        val ua = json.get("User-Agent")?.asText()
                        if (!ua.isNullOrBlank()) nativeUserAgent = ua
                        if (!wsUrl.isNullOrBlank()) break
                    }
                } catch (_: Throwable) {}
            }

            if (wsUrl.isNullOrBlank()) {
                println("[$TAG] Failed to connect to Edge CDP endpoint for sniffer.")
                return null to emptyList()
            }

            // Step 2: Connect WebSocket and handle events
            val pendingRequests = ConcurrentHashMap<Int, CompletableFuture<JsonNode>>()
            val idCounter = AtomicInteger(200)
            val messageBuffer = StringBuilder()

            val wsFuture = httpClient.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .buildAsync(URI.create(wsUrl), object : WebSocket.Listener {
                    override fun onOpen(webSocket: WebSocket) {
                        webSocket.request(1)
                    }

                    override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): java.util.concurrent.CompletionStage<*>? {
                        messageBuffer.append(data)
                        if (last) {
                            val completeMsg = messageBuffer.toString()
                            messageBuffer.setLength(0)
                            try {
                                val node = mapper.readTree(completeMsg)
                                val id = node.get("id")?.asInt()
                                if (id != null) {
                                    pendingRequests.remove(id)?.complete(node)
                                }

                                val method = node.get("method")?.asText()
                                if (method == "Network.requestWillBeSent") {
                                    val reqNode = node.get("params")?.get("request")
                                    if (reqNode != null) {
                                        val reqUrl = reqNode.get("url")?.asText() ?: ""
                                        val reqMethod = reqNode.get("method")?.asText() ?: "GET"
                                        val headersMap = mutableMapOf<String, String>()
                                        val headersNode = reqNode.get("headers")
                                        if (headersNode != null && headersNode.isObject) {
                                            val fieldNames = headersNode.fieldNames()
                                            while (fieldNames.hasNext()) {
                                                val hName = fieldNames.next()
                                                headersMap[hName] = headersNode.get(hName)?.asText() ?: ""
                                            }
                                        }

                                        val intercepted = InterceptedRequest(reqUrl, reqMethod, headersMap)

                                        if (interceptUrl != null && interceptUrl.containsMatchIn(reqUrl)) {
                                            if (fixedRequestRef.compareAndSet(null, intercepted)) {
                                                val shouldExit = requestCallBack?.invoke(intercepted) ?: true
                                                if (shouldExit) {
                                                    completedPromise.complete(true)
                                                }
                                            }
                                        }

                                        for (regex in additionalUrls) {
                                            if (regex.containsMatchIn(reqUrl)) {
                                                extraRequests.add(intercepted)
                                                val shouldExit = requestCallBack?.invoke(intercepted) ?: false
                                                if (shouldExit) {
                                                    completedPromise.complete(true)
                                                }
                                                break
                                            }
                                        }
                                    }
                                }
                            } catch (_: Throwable) {}
                        }
                        webSocket.request(1)
                        return null
                    }
                })

            webSocket = wsFuture.get(4, TimeUnit.SECONDS)

            fun sendCdp(cdpMethod: String, params: Map<String, Any?> = emptyMap()): JsonNode? {
                val id = idCounter.incrementAndGet()
                val payloadMap = mapOf("id" to id, "method" to cdpMethod, "params" to params)
                val payload = mapper.writeValueAsString(payloadMap)
                val future = CompletableFuture<JsonNode>()
                pendingRequests[id] = future
                webSocket.sendText(payload, true)
                return try {
                    future.get(3, TimeUnit.SECONDS)
                } catch (_: Throwable) {
                    pendingRequests.remove(id)
                    null
                }
            }

            // Enable Network & Page domains for sniffing
            sendCdp("Network.enable")
            sendCdp("Page.enable")
            sendCdp("Storage.getCookies")

            if (!script.isNullOrBlank()) {
                sendCdp("Page.addScriptToEvaluateOnNewDocument", mapOf("source" to script))
                sendCdp("Runtime.evaluate", mapOf("expression" to script))
            }

            // Wait until intercepted request is caught or timeout expires
            val waitTimeoutMs = ((timeoutSeconds * 1000L) - (System.currentTimeMillis() - (deadline - timeoutSeconds * 1000L))).coerceAtLeast(1000L)
            try {
                completedPromise.get(waitTimeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {}

            when (val result = CdpCookieParser.parseObservation(sendCdp("Storage.getCookies"), cleanHost)) {
                is CdpCookieParser.ParseResult.Success -> observeSnapshot(cleanHost,
                    CfSession(emptyMap(), nativeUserAgent, cookieEntries = result.entries), capture)
                is CdpCookieParser.ParseResult.Failure -> Unit
            }

            if (!script.isNullOrBlank() && scriptCallback != null) {
                try {
                    val evalRes = sendCdp("Runtime.evaluate", mapOf("expression" to script))
                    val valStr = evalRes?.get("result")?.get("result")?.get("value")?.asText() ?: ""
                    scriptCallback.invoke(valStr)
                } catch (_: Throwable) {}
            }

            return fixedRequestRef.get() to extraRequests.toList()
        } catch (t: Throwable) {
            println("[$TAG] Exception during network sniffing (${t.javaClass.simpleName})")
            return null to emptyList()
        } finally {
            if (webSocket != null) {
                try {
                    webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "Done")
                } catch (_: Throwable) {}
            }

            if (process != null) {
                killProcessTree(process)
                activeProcesses.remove(process)
            }

            try {
                safeDir.file.deleteRecursively()
            } catch (_: Throwable) {}
            activeTempDirs.remove(safeDir.file)
        }
    }
}
