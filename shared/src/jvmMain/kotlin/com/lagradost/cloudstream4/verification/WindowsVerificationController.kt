package com.lagradost.cloudstream4.verification

import android.webkit.CookieManager
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver
import com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver.CfSession
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Host-owned state. No provider SDK classes or signatures are changed. */
interface VerificationSessionStore {
    fun begin(host: String) {}
    fun end(host: String) {}
    fun current(host: String): CfSession?
    fun publish(host: String, session: CfSession)
    fun rollback(host: String, previous: CfSession?)
    fun persist(host: String, session: CfSession): Boolean
    fun undoPersistence(host: String, saved: CfSession, previous: CfSession?)
}

class DesktopVerificationSessionStore : VerificationSessionStore {
    override fun current(host: String) = WindowsWebViewSessionResolver.getCachedSession(host)?.takeIf { session ->
        // The SDK also has base-domain aliases. An unrelated alias is not this origin's session.
        session.cookieEntries.all { it.domain == host || (it.hostOnly == false && host.endsWith(".${it.domain}")) }
    }
    private val attempts = java.util.concurrent.ConcurrentHashMap<String, WindowsWebViewSessionResolver.VerificationAttempt>()

    private val pending = java.util.concurrent.ConcurrentHashMap<String, WindowsWebViewSessionResolver.VerificationAttempt>()

    override fun begin(host: String) {
        pending[host] = WindowsWebViewSessionResolver.beginVerification(host)
    }

    override fun end(host: String) { attempts.remove(host); pending.remove(host) }

    override fun publish(host: String, session: CfSession) {
        val attempt = pending.remove(host) ?: WindowsWebViewSessionResolver.beginVerification(host)
        attempts[host] = attempt
        attempt.publish(session)
    }

    override fun rollback(host: String, previous: CfSession?) {
        attempts.remove(host)?.rollback(previous)
    }
    override fun persist(host: String, session: CfSession): Boolean =
        attempts[host]?.persist(session) ?: false

    override fun undoPersistence(host: String, saved: CfSession, previous: CfSession?) {
        attempts[host]?.undoSave()
    }
}

sealed class BrowserCandidate {
    class Collected(val session: CfSession) : BrowserCandidate()
    data object Cancelled : BrowserCandidate()
    data object TimedOut : BrowserCandidate()
    data object Unavailable : BrowserCandidate()
}

/** No raw session object or cookie/header value crosses the GUI boundary. */
class WindowsVerificationController(
    private val policy: VerificationOriginPolicy = VerificationOriginPolicy(),
    private val store: VerificationSessionStore = DesktopVerificationSessionStore(),
    private val humanTimeoutMs: Long = 120_000L,
    private val browser: (suspend (ProviderVerification) -> BrowserCandidate)? = null
) : ProviderVerificationController {
    private val lock = Mutex()
    private val epoch = AtomicLong()
    private val active = AtomicReference<Process?>()
    private val mapper = jacksonObjectMapper()

    override fun cancel() {
        epoch.incrementAndGet()
        active.getAndSet(null)?.let { WindowsWebViewSessionResolver.killProcessTree(it) }
    }

    override suspend fun verify(request: ProviderVerification, remember: Boolean, stillCurrent: () -> Boolean,
                                retry: suspend () -> Boolean): VerificationResult = withContext(Dispatchers.IO) {
        val ticket = epoch.get()
        lock.withLock {
            fun current() = epoch.get() == ticket && stillCurrent() && policy.origin(request.api.mainUrl) == request.origin
            if (!current()) return@withLock VerificationResult(VerificationPhase.CANCELLED)
            val url = request.origin.toHttpUrlOrNull() ?: return@withLock VerificationResult(VerificationPhase.FAILED)
            val previous = store.current(url.host)
            store.begin(url.host)
            var published = false
            var committed = false
            var saveAttempt: CfSession? = null
            try {
                val candidate = withTimeoutOrNull(humanTimeoutMs) { browser?.invoke(request) ?: acquire(request) }
                if (!current()) return@withLock VerificationResult(VerificationPhase.CANCELLED)
                when (candidate) {
                    null, BrowserCandidate.TimedOut -> return@withLock VerificationResult(VerificationPhase.TIMED_OUT)
                    BrowserCandidate.Cancelled -> return@withLock VerificationResult(VerificationPhase.CANCELLED)
                    BrowserCandidate.Unavailable -> return@withLock VerificationResult(VerificationPhase.FAILED)
                    is BrowserCandidate.Collected -> {
                        if (!validSession(candidate.session, request.origin)) return@withLock VerificationResult(VerificationPhase.FAILED)
                        store.publish(url.host, candidate.session)
                        published = true
                    }
                }
                // Exactly one ordinary operation; a native candidate/title/cookie never proves access.
                if (!current() || !retry() || !current()) return@withLock VerificationResult(VerificationPhase.DENIED)
                val accepted = store.current(url.host) ?: return@withLock VerificationResult(VerificationPhase.FAILED)
                if (!validSession(accepted, request.origin)) return@withLock VerificationResult(VerificationPhase.FAILED)
                val persistent = accepted.cookieEntries.count { it.expiresAt > System.currentTimeMillis() }
                val persisted = if (remember && persistent > 0 && current()) {
                    saveAttempt = accepted
                    store.persist(url.host, accepted)
                } else false
                if (!current()) return@withLock VerificationResult(VerificationPhase.CANCELLED)
                committed = true
                VerificationResult(VerificationPhase.ACCEPTED, VerificationSummary(accepted.cookieEntries.count { !it.isExpired() }, persistent, persisted))
            } catch (e: CancellationException) { throw e }
            catch (_: Throwable) { VerificationResult(VerificationPhase.FAILED) }
            finally {
                withContext(NonCancellable) {
                    active.getAndSet(null)?.let { WindowsWebViewSessionResolver.killProcessTree(it) }
                    if (!committed) {
                        saveAttempt?.let { runCatching { store.undoPersistence(url.host, it, previous) } }
                        if (published) runCatching { store.rollback(url.host, previous) }
                    }
                    store.end(url.host)
                }
            }
        }
    }

    fun validSession(session: CfSession, origin: String): Boolean {
        val host = origin.toHttpUrlOrNull()?.host ?: return false
        val now = System.currentTimeMillis()
        if (session.timestamp > now || session.isExpired() || session.userAgent.isBlank() || session.userAgent.length > 1024 ||
            session.userAgent.any { it.code !in 32..126 } || session.cookieEntries.size !in 1..64 ||
            session.cookieEntries.map { it.key }.toSet().size != session.cookieEntries.size) return false
        return session.cookieEntries.all { c ->
            val domain = c.domain.trimStart('.').lowercase()
            val allowed = domain == host || (c.hostOnly == false && host.endsWith(".$domain") &&
                "https://$domain/".toHttpUrlOrNull()?.topPrivateDomain() != null)
            allowed && c.hostOnly != null && c.domain == domain && c.name.isNotEmpty() && c.name.length <= 256 &&
                c.name.none { it <= ' ' || it in ";=," || it.code == 127 } && c.value.length <= 4096 &&
                c.value.none { it < ' ' || it == ';' || it.code == 127 } && c.path.startsWith('/') && c.path.length <= 2048 &&
                c.path.none { it < ' ' || it.code == 127 } && !c.isExpired() && (c.expiresAt == -1L || c.expiresAt > now)
        }
    }

    private suspend fun acquire(request: ProviderVerification): BrowserCandidate {
        if (!System.getProperty("os.name").startsWith("Windows", true)) return BrowserCandidate.Unavailable
        val bridge = WindowsWebViewSessionResolver.findBridgeExecutable() ?: return BrowserCandidate.Unavailable
        requireCPath(bridge.toPath())
        requireCPath(File(System.getProperty("java.io.tmpdir")).toPath())
        currentCoroutineContext().ensureActive()
        val temp = WindowsWebViewSessionResolver.createSafeTempDir()
        try {
            // Strictly local C: owned temporary path; do not follow a reparse/symbolic ancestor.
            requireCPath(File(temp.winPath).toPath())
            val args = mutableListOf(bridge.absolutePath, "--manual-verification", "--url", request.origin + "/",
                "--host", request.origin.toHttpUrlOrNull()!!.host, "--interactive", "true", "--save-vault", "false",
                "--max-interactive-timeout", (humanTimeoutMs / 1000L).toString(), "--user-data-dir", temp.winPath)
            if (policy.isFixture(request.origin)) args.addAll(listOf("--fixture-origin", request.origin))
            val process = ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).start()
            active.set(process)
            val output = CompletableFuture.supplyAsync {
                process.inputStream.bufferedReader().use { reader ->
                    val data = StringBuilder(); val buf = CharArray(2048)
                    while (true) { val n = reader.read(buf); if (n < 0) break; if (data.length + n > 524288) throw IllegalStateException("Oversized candidate"); data.append(buf, 0, n) }
                    data.toString()
                }
            }
            try {
                while (process.isAlive) { currentCoroutineContext().ensureActive(); delay(75) }
                val raw = output.get(2, TimeUnit.SECONDS)
                val json = mapper.readTree(raw)
                if (json.path("stage").asText() == "MANUAL_TIMEOUT") return BrowserCandidate.TimedOut
                if (json.path("stage").asText() == "MANUAL_CANCELLED") return BrowserCandidate.Cancelled
                if (process.exitValue() != 0 || !json.path("candidateCollected").asBoolean(false) ||
                    json.path("stage").asText() != "MANUAL_CANDIDATE" || json.path("host").asText() != request.origin.toHttpUrlOrNull()!!.host) return BrowserCandidate.Unavailable
                val list = json.path("cookieEntries")
                if (!list.isArray || list.size() > 64) return BrowserCandidate.Unavailable
                val cookies = list.map { n ->
                    if (!n.path("name").isTextual || !n.path("value").isTextual || !n.path("domain").isTextual ||
                        !n.path("path").isTextual || !n.path("expiresAt").isIntegralNumber || !n.path("secure").isBoolean ||
                        !n.path("httpOnly").isBoolean || !n.path("hostOnly").isBoolean) return BrowserCandidate.Unavailable
                    CookieManager.CookieEntry(n.path("name").asText(), n.path("value").asText(), n.path("domain").asText(),
                        n.path("path").asText(), n.path("expiresAt").asLong(), n.path("secure").asBoolean(), n.path("httpOnly").asBoolean(),
                        n.path("hostOnly").asBoolean(), n.path("sameSite").takeIf { it.isTextual }?.asText())
                }
                val session = CfSession(emptyMap(), json.path("userAgent").asText(), cookieEntries = cookies)
                return if (validSession(session, request.origin)) BrowserCandidate.Collected(session) else BrowserCandidate.Unavailable
            } finally { active.compareAndSet(process, null); WindowsWebViewSessionResolver.killProcessTree(process) }
        } finally { temp.file.deleteRecursively() }
    }

    private fun requireCPath(path: Path) {
        val p = path.toAbsolutePath().normalize().toString()
        require(p.startsWith("C:\\", true))
        val literal = p.replace("'", "''")
        val script = "\$ErrorActionPreference='Stop'; \$p='$literal'; while (\$p) { " +
            "if (Test-Path -LiteralPath \$p) { if ((Get-Item -LiteralPath \$p -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { exit 2 } }; " +
            "\$p=[IO.Path]::GetDirectoryName(\$p) }; exit 0"
        val process = ProcessBuilder("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe", "-NoProfile", "-NonInteractive", "-Command", script)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        active.set(process)
        try { require(process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0) }
        finally { active.compareAndSet(process, null); process.destroyForcibly() }
    }
}
