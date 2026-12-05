package android.webkit

import com.fasterxml.jackson.annotation.JsonIgnore
import com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver

import java.math.BigInteger
import java.net.URI
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoField
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Enhanced JVM CookieManager implementing strict RFC 6265 domain scoping,
 * RFC 6265 §5.1.4 path matching, duplicate cookie preservation across paths/domains,
 * robust HTTP date parsing for Expires (RFC 1123, RFC 850 with 70-99/00-69 year mapping, ANSI C asctime in GMT),
 * overflow-safe BigInteger Max-Age parsing, valid empty-value retention,
 * secure/httpOnly attribute enforcement, SameSite support, unknown hostOnly handling, and thread-safe atomic snapshot synchronization.
 */
open class CookieManager {
    companion object {
        private val instance = CookieManager()
        @JvmStatic
        fun getInstance(): CookieManager = instance

        private val UTC_ZONE = ZoneId.of("GMT")

        private val RFC850_FORMATTER = DateTimeFormatterBuilder()
            .appendPattern("EEEE, dd-MMM-")
            .appendValueReduced(ChronoField.YEAR, 2, 2, 1970)
            .appendPattern(" HH:mm:ss z")
            .toFormatter(Locale.ENGLISH)
            .withZone(UTC_ZONE)

        private val RFC850_ALT_FORMATTER = DateTimeFormatterBuilder()
            .appendPattern("EEE, dd-MMM-")
            .appendValueReduced(ChronoField.YEAR, 2, 2, 1970)
            .appendPattern(" HH:mm:ss z")
            .toFormatter(Locale.ENGLISH)
            .withZone(UTC_ZONE)

        private val DATE_FORMATTERS = listOf(
            DateTimeFormatter.RFC_1123_DATE_TIME.withZone(UTC_ZONE),
            DateTimeFormatter.ofPattern("EEE, dd-MMM-yyyy HH:mm:ss z", Locale.ENGLISH).withZone(UTC_ZONE),
            DateTimeFormatter.ofPattern("EEE dd MMM yyyy HH:mm:ss z", Locale.ENGLISH).withZone(UTC_ZONE),
            RFC850_FORMATTER,
            RFC850_ALT_FORMATTER,
            DateTimeFormatter.ofPattern("EEE MMM  d HH:mm:ss yyyy", Locale.ENGLISH).withZone(UTC_ZONE),
            DateTimeFormatter.ofPattern("EEE MMM dd HH:mm:ss yyyy", Locale.ENGLISH).withZone(UTC_ZONE)
        )

        fun parseHttpDate(dateStr: String): Long? {
            val clean = dateStr.trim()
            for (formatter in DATE_FORMATTERS) {
                try {
                    val zdt = ZonedDateTime.parse(clean, formatter)
                    return zdt.toInstant().toEpochMilli()
                } catch (_: DateTimeParseException) {
                } catch (_: Throwable) {}
            }
            return null
        }
    }

    data class CookieKey(
        val name: String,
        val domain: String,
        val path: String
    )

    data class CookieEntry(
        val name: String,
        val value: String,
        val domain: String,
        val path: String = "/",
        val expiresAt: Long = -1L, // -1 means session cookie
        val secure: Boolean = false,
        val httpOnly: Boolean = false,
        val hostOnly: Boolean? = null, // null represents unknown hostOnly state per architecture security rules
        val sameSite: String? = null
    ) {
        @get:JsonIgnore
        val key: CookieKey get() = CookieKey(name, domain, path)

        @JsonIgnore
        fun isExpired(): Boolean {
            if (expiresAt == -1L) return false
            return System.currentTimeMillis() >= expiresAt
        }
    }

    private val cookieStore = ConcurrentHashMap<CookieKey, CookieEntry>()
    private val storeLock = ReentrantLock()

    // Every browser capture reserves its sequence before leaving the JVM. A deleted key
    // retains only its revision so a delayed publication cannot recreate its value.
    private var sequence = 0L
    private var clearedAt = 0L
    private val revisions = mutableMapOf<CookieKey, Long>()
    internal var onMutation: ((String?, Set<CookieKey>) -> Unit)? = null
    internal var onClear: (() -> Unit)? = null

    internal fun <T> transaction(action: () -> T): T {
        initializeSessionStore()
        return storeLock.withLock(action)
    }
    internal fun nextRevision(): Long = storeLock.withLock { ++sequence }

    internal fun entries(keys: Collection<CookieKey>): List<CookieEntry> = storeLock.withLock {
        keys.mapNotNull { cookieStore[it]?.takeUnless(CookieEntry::isExpired) }
    }

    internal fun changedSince(keys: Collection<CookieKey>, capture: Long): Boolean =
        clearedAt > capture || keys.any { (revisions[it] ?: 0L) > capture }

    private fun write(key: CookieKey, entry: CookieEntry?, revision: Long) {
        revisions[key] = revision
        if (entry == null || entry.isExpired()) cookieStore.remove(key) else cookieStore[key] = entry
    }

    internal fun reconcile(owner: String, previous: Set<CookieKey>, fresh: List<CookieEntry>,
                           capture: Long, bootstrap: Boolean, writeRevision: Long = capture): List<CookieEntry> = storeLock.withLock {
        val incoming = fresh.filter { matchesDomain(owner, it) }.associateBy { it.key }
        val keys = previous + incoming.keys
        for (key in keys) {
            val last = revisions[key] ?: 0L
            // Unticketed SDK callers may initialize untouched keys. Only a capture
            // started by the host can supersede an observed mutation or tombstone.
            if (capture >= clearedAt && last <= capture && (!bootstrap || last == 0L)) {
                write(key, incoming[key], writeRevision)
            }
        }
        entries(keys)
    }

    private fun initializeSessionStore() {
        if (this === instance) WindowsWebViewSessionResolver.initialize()
    }

    private fun extractHost(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return try {
            val cleanUrl = if (!url.startsWith("http://") && !url.startsWith("https://")) {
                "https://$url"
            } else {
                url
            }
            URI(cleanUrl).host?.lowercase()?.trim()
        } catch (_: Throwable) {
            null
        }
    }

    private fun isHttps(url: String?): Boolean {
        return url?.lowercase()?.startsWith("https://") == true
    }

    private fun extractRequestPath(url: String?): String {
        if (url.isNullOrBlank()) return "/"
        return try {
            val cleanUrl = if (!url.startsWith("http://") && !url.startsWith("https://")) {
                "https://$url"
            } else {
                url
            }
            URI(cleanUrl).rawPath?.ifBlank { "/" } ?: "/"
        } catch (_: Throwable) {
            "/"
        }
    }

    private fun computeDefaultCookiePath(url: String?): String {
        val rawPath = extractRequestPath(url)
        if (rawPath == "/" || !rawPath.startsWith("/")) return "/"
        val lastSlash = rawPath.lastIndexOf('/')
        if (lastSlash <= 0) {
            return "/"
        }
        return rawPath.substring(0, lastSlash)
    }

    private fun matchesDomain(requestHost: String, cookieEntry: CookieEntry): Boolean {
        val cleanHost = requestHost.lowercase().trimStart('.')
        val cleanCookieDomain = cookieEntry.domain.lowercase().trimStart('.')

        if (cookieEntry.hostOnly == true) {
            return cleanHost == cleanCookieDomain
        } else if (cookieEntry.hostOnly == false) {
            if (cleanHost == cleanCookieDomain) return true
            if (cleanHost.endsWith(".$cleanCookieDomain")) return true
            return false
        } else {
            // Unknown hostOnly state: conservative match — exact host only only.
            // Do NOT match subdomains when hostOnly is unknown, to prevent cookie leakage
            // to unrelated subdomains per security requirement.
            return cleanHost == cleanCookieDomain
        }
    }

    private fun matchesPath(requestPath: String, cookiePath: String): Boolean {
        val reqPath = if (requestPath.isBlank()) "/" else requestPath
        val cPath = if (cookiePath.isBlank()) "/" else cookiePath

        if (reqPath == cPath) return true
        if (cPath == "/") return true

        if (reqPath.startsWith(cPath)) {
            if (cPath.endsWith("/")) return true
            val nextChar = reqPath.getOrNull(cPath.length)
            if (nextChar == '/') return true
        }
        return false
    }

    open fun getCookie(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return transaction { cookieHeaderAt(url, System.currentTimeMillis()) }
    }

    internal fun cookieHeaderAt(url: String, now: Long): String? {
        cookieStore.entries.removeIf { it.value.isExpiredAt(now) }
        return cookieHeaderFor(url, cookieStore.values, now)
    }

    internal fun cookieRevision(key: CookieKey): Long? = revisions[key]

    internal fun scopedCookieRevisions(host: String, names: Set<String>, now: Long): Map<CookieEntry, Long> =
        cookieStore.values.asSequence()
            .filter { it.name in names && !it.isExpiredAt(now) && matchesDomain(host, it) }
            .associate { it.copy(value = "") to revisions.getValue(it.key) }

    /** Detects cookies that may apply only to a child stream path. */
    @com.lagradost.cloudstream3.InternalAPI
    fun hasPlaybackCookies(host: String): Boolean = transaction {
        cookieStore.values.any { !it.isExpired() && matchesDomain(host, it) }
    }

    /** Captures matching domain entries for one playback, keeping path and expiry checks per request. */
    fun snapshotForPlayback(host: String): (String) -> String? {
        initializeSessionStore()
        val entries = storeLock.withLock {
            cookieStore.values.filter { !it.isExpired() && matchesDomain(host, it) }
        }
        return { url -> cookieHeaderFor(url, entries) }
    }

    internal fun matchesCookieScope(url: String, entry: CookieEntry): Boolean =
        extractHost(url)?.let { matchesScope(it, extractRequestPath(url), isHttps(url), entry) } == true

    private fun matchesScope(host: String, path: String, secure: Boolean, entry: CookieEntry): Boolean =
        matchesDomain(host, entry) && matchesPath(path, entry.path) && (!entry.secure || secure)

    private fun CookieEntry.isExpiredAt(now: Long): Boolean = expiresAt != -1L && expiresAt <= now

    internal fun cookieHeaderFor(
        url: String, entries: Collection<CookieEntry>, now: Long = System.currentTimeMillis()
    ): String? {
        val host = extractHost(url) ?: return null
        val path = extractRequestPath(url)
        val secure = isHttps(url)
        return entries.asSequence()
            .filter { !it.isExpiredAt(now) && matchesScope(host, path, secure, it) }
            .sortedByDescending { it.path.length }
            .joinToString("; ") { "${it.name}=${it.value}" }
            .ifEmpty { null }
    }

    fun setCookieEntry(entry: CookieEntry) {
        mutate(entry.domain, entry)
    }

    private fun mutate(owner: String, entry: CookieEntry, insecureOrigin: Boolean = false) {
        initializeSessionStore()
        storeLock.withLock {
            if (insecureOrigin && (entry.secure || cookieStore[entry.key]?.secure == true)) return
            write(entry.key, entry, ++sequence)
            onMutation?.invoke(owner, setOf(entry.key))
        }
    }

    internal fun applyHttpCookies(owner: String, capture: Long, entries: List<CookieEntry>) = transaction {
        val changed = mutableSetOf<CookieKey>()
        for (entry in entries) {
            val key = entry.key
            if (changedSince(listOf(key), capture)) continue
            if (owner != key.domain && cookieStore[key]?.hostOnly != false && cookieStore.containsKey(key)) continue
            write(key, entry, capture)
            changed.add(key)
        }
        if (changed.isNotEmpty()) onMutation?.invoke(owner, changed)
    }

    /**
     * Synchronizes a browser session snapshot atomically for an isolated session base domain under lock protection.
     */
    fun synchronizeSessionSnapshot(sessionOwnerDomain: String, freshEntries: List<CookieEntry>) {
        initializeSessionStore()
        storeLock.withLock {
            val cleanOwner = sessionOwnerDomain.lowercase().trimStart('.')

            val existingKeysForSessionOwner = cookieStore.keys.filter { key ->
                val d = key.domain.lowercase().trimStart('.')
                d == cleanOwner || d.endsWith(".$cleanOwner")
            }.toSet()

            val scoped = freshEntries.filter {
                val domain = it.domain.lowercase().trimStart('.')
                domain == cleanOwner || domain.endsWith(".$cleanOwner")
            }.associateBy { it.key }
            val changed = existingKeysForSessionOwner + scoped.keys
            val revision = ++sequence
            for (key in changed) write(key, scoped[key], revision)
            onMutation?.invoke(cleanOwner, changed)
        }
    }

    open fun setCookie(url: String?, value: String?) {
        if (url.isNullOrBlank() || value.isNullOrBlank()) return
        val host = extractHost(url) ?: url.substringBefore("/").substringBefore(":").lowercase()
        val defaultPath = computeDefaultCookiePath(url)

        val parts = value.split(";")
        val mainPair = parts.firstOrNull()?.trim() ?: return
        val eqIdx = mainPair.indexOf('=')
        if (eqIdx <= 0) return
        val name = mainPair.substring(0, eqIdx).trim()
        val cookieVal = mainPair.substring(eqIdx + 1).trim()

        var cookieDomain = host
        var cookiePath = defaultPath
        var secure = false
        var httpOnly = false
        var hostOnly: Boolean? = true
        var sameSite: String? = null

        var maxAgeExpiresAt: Long? = null
        var expiresExpiresAt: Long? = null

        for (i in 1 until parts.size) {
            val p = parts[i].trim()
            if (p.startsWith("domain=", ignoreCase = true)) {
                val rawDomain = p.substring(7).trim().lowercase().trimStart('.')
                if (rawDomain.isNotBlank()) {
                    val dotCount = rawDomain.count { it == '.' }
                    if (dotCount < 1 || rawDomain == "co.uk" || rawDomain == "com.br" || rawDomain == "net.nz") {
                        return
                    }
                    if (host == rawDomain || host.endsWith(".$rawDomain")) {
                        cookieDomain = rawDomain
                        hostOnly = false
                    } else {
                        return
                    }
                }
            } else if (p.startsWith("path=", ignoreCase = true)) {
                val pVal = p.substring(5).trim()
                if (pVal.isNotBlank() && pVal.startsWith("/")) {
                    cookiePath = pVal
                }
            } else if (p.startsWith("max-age=", ignoreCase = true)) {
                try {
                    val rawNum = p.substring(8).trim()
                    val bigSeconds = BigInteger(rawNum)
                    if (bigSeconds <= BigInteger.ZERO) {
                        maxAgeExpiresAt = 1L
                    } else {
                        val bigMillis = bigSeconds.multiply(BigInteger.valueOf(1000L))
                        val bigTarget = BigInteger.valueOf(System.currentTimeMillis()).add(bigMillis)
                        maxAgeExpiresAt = if (bigTarget > BigInteger.valueOf(Long.MAX_VALUE)) {
                            Long.MAX_VALUE
                        } else {
                            bigTarget.toLong()
                        }
                    }
                } catch (_: Throwable) {}
            } else if (p.startsWith("expires=", ignoreCase = true)) {
                val dateStr = p.substring(8).trim()
                val parsedEpoch = parseHttpDate(dateStr)
                if (parsedEpoch != null) {
                    expiresExpiresAt = parsedEpoch.coerceAtLeast(1L)
                }
            } else if (p.equals("secure", ignoreCase = true)) {
                secure = true
            } else if (p.equals("httponly", ignoreCase = true)) {
                httpOnly = true
            } else if (p.startsWith("samesite=", ignoreCase = true)) {
                sameSite = p.substring(9).trim().ifBlank { null }
            }
        }

        val expiresAt = if (maxAgeExpiresAt != null) {
            maxAgeExpiresAt
        } else {
            expiresExpiresAt ?: -1L
        }

        mutate(host, CookieEntry(name, cookieVal, cookieDomain, cookiePath, expiresAt, secure, httpOnly, hostOnly, sameSite),
            insecureOrigin = !isHttps(url))
    }

    open fun removeAllCookies(callback: Any?) {
        initializeSessionStore()
        storeLock.withLock {
            clearedAt = ++sequence
            revisions.clear()
            cookieStore.clear()
            onClear?.invoke()
        }
    }

    open fun flush() {}
    open fun setAcceptCookie(accept: Boolean) {}
    open fun setAcceptThirdPartyCookies(view: Any?, accept: Boolean) {}
}
