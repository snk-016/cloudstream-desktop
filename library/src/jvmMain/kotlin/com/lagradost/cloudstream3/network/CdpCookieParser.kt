package com.lagradost.cloudstream3.network

import android.webkit.CookieManager
import com.fasterxml.jackson.databind.JsonNode
import java.math.BigDecimal

/**
 * Production CDP Cookie Parser with typed outcome and strict validation.
 * Distinguishes successful snapshots (including empty arrays), CDP errors, and malformed responses.
 */
object CdpCookieParser {

    sealed class ParseResult {
        data class Success(val entries: List<CookieManager.CookieEntry>) : ParseResult()
        data class Failure(val reason: String) : ParseResult()
    }

    /**
     * Parses the JSON node returned by CDP Storage.getCookies into an explicit ParseResult.
     */
    fun parseCdpCookiesResult(cookieRes: JsonNode?, targetHost: String): ParseResult =
        parse(cookieRes, targetHost, requireScope = false)

    internal fun parseObservation(cookieRes: JsonNode?, targetHost: String): ParseResult =
        parse(cookieRes, targetHost, requireScope = true)

    private fun parse(cookieRes: JsonNode?, targetHost: String, requireScope: Boolean): ParseResult {
        if (cookieRes == null) {
            return ParseResult.Failure("Null CDP response object")
        }

        if (cookieRes.has("error")) {
            val errMsg = cookieRes.get("error")?.get("message")?.asText() ?: "Unknown CDP error"
            return ParseResult.Failure("CDP error response: $errMsg")
        }

        val resultNode = cookieRes.get("result")
        val cookiesArray = if (resultNode != null && resultNode.isObject) {
            resultNode.get("cookies")
        } else {
            null
        }

        if (cookiesArray == null || !cookiesArray.isArray) {
            return ParseResult.Failure("Missing or malformed result/cookies array in CDP response")
        }

        val entries = mutableListOf<CookieManager.CookieEntry>()
        val cleanTargetHost = targetHost.lowercase().trim()

        for (item in cookiesArray) {
            try {
                if (item.hasNonNull("partitionKey") || item.path("partitionKeyOpaque").asBoolean()) continue
                if (requireScope && (!item.path("value").isTextual || !item.path("path").asText().startsWith('/') ||
                    !item.path("secure").isBoolean || !item.path("httpOnly").isBoolean ||
                    !item.path("session").isBoolean)) continue
                val nameNode = item.get("name")
                if (nameNode == null || !nameNode.isTextual) continue
                val name = nameNode.asText()

                val valueNode = item.get("value")
                val value = if (valueNode != null && valueNode.isTextual) valueNode.asText() else ""

                val domainNode = item.get("domain")
                if (domainNode == null || !domainNode.isTextual) continue
                val rawDomain = domainNode.asText().lowercase().trim()
                if (rawDomain.isBlank()) continue

                val pathNode = item.get("path")
                val path = if (pathNode != null && pathNode.isTextual && pathNode.asText().isNotBlank()) {
                    pathNode.asText()
                } else {
                    "/"
                }

                val sessionNode = item.get("session")
                val isExplicitSession = sessionNode != null && sessionNode.isBoolean && sessionNode.asBoolean()

                val expiresNode = item.get("expires")

                // Precise BigDecimal based expiry calculation and boundary validation
                val expiresAt: Long = if (isExplicitSession) {
                    -1L
                } else if (expiresNode != null && expiresNode.isNumber) {
                    val rawNumStr = expiresNode.asText()
                    val bdSec = try {
                        BigDecimal(rawNumStr)
                    } catch (_: NumberFormatException) {
                        continue // Reject unparseable numeric expires
                    }

                    if (bdSec <= BigDecimal.ZERO || bdSec.signum() <= 0) {
                        continue // Reject non-positive expiry for persistent cookies
                    }

                    // Convert seconds to milliseconds via BigDecimal: seconds * 1000
                    // Note: toLong() truncates fractional milliseconds; this is intentional
                    // for whole-second precision CDP responses, but may lose <1s granularity
                    // from fractional expiry values.
                    val bdMillis = bdSec.multiply(BigDecimal.valueOf(1000L))

                    // Check bounds against Long.MIN_VALUE and Long.MAX_VALUE precisely
                    val minLong = BigDecimal.valueOf(Long.MIN_VALUE)
                    val maxLong = BigDecimal.valueOf(Long.MAX_VALUE)

                    if (bdMillis < minLong || bdMillis > maxLong) {
                        continue // Reject out-of-range expiry (no overflow/clamping)
                    }

                    bdMillis.toLong()
                } else {
                    // Missing or non-numeric expiry when session is not explicitly true -> reject record (never silently assume session)
                    continue
                }

                val secure = item.get("secure")?.asBoolean() == true
                val httpOnly = item.get("httpOnly")?.asBoolean() == true

                val sameSiteNode = item.get("sameSite")
                val sameSite = if (sameSiteNode != null && sameSiteNode.isTextual) {
                    sameSiteNode.asText()
                } else {
                    null
                }

                val hostOnlyNode = item.get("hostOnly")
                val hostOnly: Boolean? = if (hostOnlyNode != null && hostOnlyNode.isBoolean) {
                    hostOnlyNode.asBoolean()
                } else {
                    null // Unknown state
                }

                if (requireScope && (name.isBlank() || name.any { it <= ' ' || it in ";=," || it.code == 127 } ||
                    value.any { it < ' ' || it == ';' || it.code == 127 } ||
                    path.any { it < ' ' || it.code == 127 })) continue

                val domain = rawDomain.trimStart('.')
                val hostMatches = cleanTargetHost == domain || cleanTargetHost.endsWith(".$domain")
                if (!hostMatches) {
                    continue
                }

                // Host-only cookies must match the exact host only; domain cookies may match subdomains.
                // Never infer host-only status from a leading dot unless verified by WebView2/CDP semantics.
                val effectiveHostOnly: Boolean? = if (hostOnly == null) {
                    // Unknown hostOnly: conservative exact-host matching (no subdomain leakage).
                    true
                } else {
                    hostOnly
                }

                if (effectiveHostOnly == true && cleanTargetHost != domain) {
                    continue
                }

                entries.add(
                    CookieManager.CookieEntry(
                        name = name,
                        value = value,
                        domain = domain,
                        path = path,
                        expiresAt = expiresAt,
                        secure = secure,
                        httpOnly = httpOnly,
                        hostOnly = hostOnly,
                        sameSite = sameSite
                    )
                )
            } catch (e: Exception) {
                // Skip malformed individual cookie records safely
            }
        }

        return ParseResult.Success(entries)
    }
}
