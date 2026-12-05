package com.lagradost.cloudstream4.accounts

import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.math.BigInteger
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

internal class OAuthGrant(
    val subject: String,
    val refresh: String?,
    val expiresAt: Instant,
    val refreshExpiresAt: Instant?,
    val access: String? = null,
)

internal class OAuthReauthorizationRequired : Exception()
internal class OAuthAuthorizationFailure(val status: String) : Exception()

internal class DesktopOAuth(
    private val clientId: String,
    private val authorize: URI,
    private val token: URI,
    private val revoke: URI,
    private val keys: URI,
    private val issuers: Set<String>,
    private val clientSecret: String? = null,
    private val openBrowser: (URI) -> Unit,
    private val now: () -> Instant = Instant::now,
) {
    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS).retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false).build()
    private val random = SecureRandom()

    fun authorize(reauthorize: Boolean): OAuthGrant {
        val verifier = randomValue()
        val challenge = base64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = randomValue()
        val nonce = randomValue()
        val callback = CompletableFuture<String>()
        val server = try {
            HttpServer.create(InetSocketAddress("127.0.0.1", 0), 4)
        } catch (_: IOException) {
            throw OAuthAuthorizationFailure("Could not start the local Google sign-in callback. Retry sign-in.")
        }
        val redirect = "http://127.0.0.1:${server.address.port}/oauth/callback"
        try {
            server.createContext("/oauth/callback") { exchange ->
                exchange.use {
                    val query = it.requestURI.rawQuery.orEmpty()
                    val parameters = runCatching { parameters(query) }.getOrDefault(emptyMap())
                    val matches = it.requestMethod == "GET" && it.requestURI.rawPath == "/oauth/callback" &&
                        it.requestHeaders.getFirst("Host") == "127.0.0.1:${server.address.port}" &&
                        parameters["state"] == state
                    val code = parameters["code"]
                    val denied = matches && parameters.containsKey("error") && code == null
                    val accepted = matches && code != null && !parameters.containsKey("error") &&
                        !callback.isDone
                    val response = if (accepted) "Authorization received. Return to CloudStream."
                        else if (denied) "Authorization declined. Return to CloudStream." else "Invalid callback."
                    val bytes = response.toByteArray()
                    it.responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
                    it.responseHeaders.set("Cache-Control", "no-store")
                    it.responseHeaders.set("Referrer-Policy", "no-referrer")
                    it.sendResponseHeaders(if (accepted || denied) 200 else 400, bytes.size.toLong())
                    it.responseBody.use { body -> body.write(bytes) }
                    if (accepted) callback.complete(code)
                    if (denied) callback.completeExceptionally(OAuthReauthorizationRequired())
                }
            }
            server.start()
            val request = mutableMapOf(
                "client_id" to clientId, "redirect_uri" to redirect, "response_type" to "code",
                "scope" to "openid", "code_challenge" to challenge, "code_challenge_method" to "S256",
                "state" to state, "nonce" to nonce, "access_type" to "offline",
            )
            if (reauthorize) request["prompt"] = "consent"
            val authorizationUrl = URI.create("$authorize?${form(request)}")
            try {
                openBrowser(authorizationUrl)
            } catch (e: InterruptedException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw OAuthAuthorizationFailure("Could not open the default browser. Check your system browser settings and retry.")
            }
            val code = try {
                callback.get(120, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                throw OAuthAuthorizationFailure("The browser did not return authorization in time. Retry sign-in.")
            } catch (e: ExecutionException) {
                if (e.cause is OAuthReauthorizationRequired) {
                    throw OAuthAuthorizationFailure("Google authorization was declined.")
                }
                throw e
            }
            val reply = exchange(mapOf(
                "grant_type" to "authorization_code", "code" to code,
                "code_verifier" to verifier, "redirect_uri" to redirect,
            ))
            val subject = verifyIdentity(reply.string("id_token") ?: error("Missing ID token"), nonce)
            return grant(reply, subject, null, null)
        } finally {
            server.stop(0)
        }
    }

    fun refresh(subject: String, refresh: String, refreshExpiresAt: Instant?): OAuthGrant {
        if (refreshExpiresAt?.let { it <= now() } == true) throw OAuthReauthorizationRequired()
        val reply = exchange(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh))
        reply.string("id_token")?.let {
            require(verifyIdentity(it, null) == subject)
        }
        return grant(reply, subject, refresh, refreshExpiresAt)
    }

    fun revoke(refresh: String): Boolean = request(revoke, mapOf("token" to refresh)).first == 200

    private fun exchange(values: Map<String, String>): JsonObject {
        val data = values + mapOf("client_id" to clientId) +
            (clientSecret?.let { mapOf("client_secret" to it) } ?: emptyMap())
        val (status, body) = request(token, data)
        val reply = Json.parseToJsonElement(body).jsonObject
        if (status == 400 && reply.string("error") == "invalid_grant") throw OAuthReauthorizationRequired()
        require(status == 200)
        return reply
    }

    private fun grant(reply: JsonObject, subject: String, previous: String?, previousExpiry: Instant?): OAuthGrant {
        val access = reply.string("access_token")?.takeIf { it.isNotBlank() } ?: error("Missing access token")
        require(reply.string("token_type").equals("Bearer", ignoreCase = true))
        require(reply.string("scope")?.split(' ')?.contains("openid") != false)
        val seconds = reply["expires_in"]?.jsonPrimitive?.longOrNull ?: error("Missing expiry")
        require(seconds in 1..86400)
        val refresh = reply.string("refresh_token")?.takeIf { it.isNotBlank() }
        val expiry = reply["refresh_token_expires_in"]?.jsonPrimitive?.longOrNull?.let { now().plusSeconds(it) }
        return OAuthGrant(subject, refresh ?: previous, now().plusSeconds(seconds), expiry ?: previousExpiry, access)
    }

    private fun verifyIdentity(jwt: String, nonce: String?): String {
        val parts = jwt.split('.')
        require(parts.size == 3 && jwt.length <= 16384)
        val decoder = Base64.getUrlDecoder()
        fun decode(part: String) = Json.parseToJsonElement(String(decoder.decode(part), Charsets.UTF_8)).jsonObject
        val header = decode(parts[0])
        val kid = header.string("kid") ?: error("Missing key ID")
        require(header.string("alg") == "RS256")
        val (status, body) = request(keys, null)
        require(status == 200)
        val key = Json.parseToJsonElement(body).jsonObject.getValue("keys").jsonArray.map { it.jsonObject }
            .single { it.string("kid") == kid && it.string("kty") == "RSA" }
        val modulus = BigInteger(1, decoder.decode(key.string("n")))
        val exponent = BigInteger(1, decoder.decode(key.string("e")))
        require(modulus.bitLength() in 2048..4096)
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus, exponent))
        val signature = Signature.getInstance("SHA256withRSA")
        signature.initVerify(publicKey)
        signature.update("${parts[0]}.${parts[1]}".toByteArray(Charsets.US_ASCII))
        require(signature.verify(decoder.decode(parts[2])))
        val claims = decode(parts[1])
        require(claims.string("iss") in issuers)
        val audience = claims["aud"]
        require(if (audience is JsonArray) {
            audience.size == 1 && audience.single().jsonPrimitive.content == clientId
        } else claims.string("aud") == clientId)
        require(claims.string("azp")?.let { it == clientId } != false)
        val current = now().epochSecond
        require((claims["exp"]?.jsonPrimitive?.longOrNull ?: 0) > current)
        require((claims["iat"]?.jsonPrimitive?.longOrNull ?: Long.MAX_VALUE) <= current + 60)
        if (nonce != null) require(claims.string("nonce") == nonce)
        return claims.string("sub")?.takeIf { it.isNotBlank() && it.length <= 255 } ?: error("Missing subject")
    }

    private fun request(uri: URI, values: Map<String, String>?): Pair<Int, String> {
        val request = Request.Builder().url(uri.toString())
        if (values != null) {
            request.post(form(values).toRequestBody("application/x-www-form-urlencoded".toMediaType()))
        }
        http.newCall(request.build()).execute().use { reply ->
            val bytes = reply.body.byteStream().readNBytes(65537)
            require(bytes.size <= 65536)
            return reply.code to String(bytes, Charsets.UTF_8)
        }
    }

    private fun randomValue() = base64(ByteArray(32).also(random::nextBytes))
    private fun base64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    private fun form(data: Map<String, String>) = data.entries.joinToString("&") {
        "${URLEncoder.encode(it.key, Charsets.UTF_8)}=${URLEncoder.encode(it.value, Charsets.UTF_8)}"
    }

    private fun parameters(query: String): Map<String, String> {
        require(query.length in 1..8192)
        val pairs = query.split('&').map {
            val (key, value) = it.split('=', limit = 2)
            URLDecoder.decode(key, Charsets.UTF_8) to URLDecoder.decode(value, Charsets.UTF_8)
        }
        require(pairs.map { it.first }.distinct().size == pairs.size)
        return pairs.toMap()
    }

    private fun JsonObject.string(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
}
