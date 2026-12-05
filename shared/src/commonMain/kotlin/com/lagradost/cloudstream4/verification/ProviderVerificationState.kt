package com.lagradost.cloudstream4.verification

import com.lagradost.cloudstream3.MainAPI

/** Host-only protocol carried by the existing SDK ErrorLoadingException/Resource.Failure. */
class VerificationOriginPolicy(private val trustedFixtureOrigin: String? = null) {
    companion object {
        const val REQUIRED = "CS_VERIFY_V1|"
        const val DENIED = "CS_DENIED_V1|"
        const val NETWORK = "CS_NETWORK_V1|"
        private val originPattern = Regex("^(https?)://([a-zA-Z0-9.-]+)(?::([0-9]{1,5}))?$", RegexOption.IGNORE_CASE)
    }

    fun origin(base: String): String? {
        if (base.length > 2048 || base.any { it <= ' ' || it == '\\' } || '@' in base || '#' in base || '?' in base) return null
        val start = base.indexOf("://")
        if (start < 0) return null
        val authority = base.substring(0, start + 3) + base.substring(start + 3).substringBefore('/')
        val m = originPattern.matchEntire(authority) ?: return null
        val scheme = m.groupValues[1].lowercase()
        val host = m.groupValues[2].lowercase()
        if (!host.contains('.') || (scheme == "https" && host.substringAfterLast('.').all { it.isDigit() })) return null
        val port = m.groupValues[3].takeIf { it.isNotEmpty() }?.toIntOrNull() ?: if (scheme == "https") 443 else 80
        if (port !in 1..65535 || host.length > 253 || host.endsWith('.') || host.split('.').any {
                it.isEmpty() || it.length > 63 || it.first() == '-' || it.last() == '-'
            }) return null
        val normalized = "$scheme://$host" + if (port == if (scheme == "https") 443 else 80) "" else ":$port"
        if (scheme != "https" && !(host == "127.0.0.1" && port != 80 && normalized == trustedFixtureOrigin)) return null
        // Local HTTP is available only to the explicitly pinned, launcher-owned fixture.
        if (scheme == "https" && (host == "localhost" || host == "0.0.0.0" || host.startsWith("127.") ||
                    host.startsWith("10.") || host.startsWith("192.168.") || host.startsWith("169.254.") ||
                    (host.startsWith("172.") && host.split('.').getOrNull(1)?.toIntOrNull() in 16..31))) return null
        return normalized
    }

    fun signalOrigin(message: String, configuredBase: String, prefix: String = REQUIRED): String? {
        if (message.length > 512 || !message.startsWith(prefix)) return null
        val supplied = message.removePrefix(prefix)
        val canonical = origin(supplied) ?: return null
        if (supplied != canonical || origin(configuredBase) != canonical) return null
        return canonical
    }

    fun isFixture(origin: String) = origin == trustedFixtureOrigin && origin.startsWith("http://127.0.0.1:")
}

enum class VerificationPhase { REQUIRED, VERIFYING, ACCEPTED, DENIED, CANCELLED, TIMED_OUT, FAILED }

/** Contains no request URL, cookie, CSRF, token, or raw session object. */
class ProviderVerification(val api: MainAPI, val origin: String, val phase: VerificationPhase = VerificationPhase.REQUIRED,
                           val explicit: Boolean = false) {
    override fun toString() = "ProviderVerification(origin=$origin, phase=$phase)"
}

data class VerificationSummary(val validCookies: Int = 0, val persistentCookies: Int = 0, val persisted: Boolean = false)
data class VerificationResult(val phase: VerificationPhase, val summary: VerificationSummary = VerificationSummary())

interface ProviderVerificationController {
    suspend fun verify(
        request: ProviderVerification,
        remember: Boolean,
        stillCurrent: () -> Boolean,
        retry: suspend () -> Boolean
    ): VerificationResult
    fun cancel()
    fun close() = cancel()
}
