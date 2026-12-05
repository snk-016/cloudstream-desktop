package com.lagradost.cloudstream4.accounts

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.time.Instant
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopOAuthTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun browserDispatchFailureReportsStatusAndClosesCallback() {
        val endpoint = URI("https://fixture.invalid/")
        var callback: URI? = null
        val oauth = DesktopOAuth("fixture-client", endpoint, endpoint, endpoint, endpoint, emptySet(),
            openBrowser = { browser ->
                val redirect = browser.rawQuery.split('&').single { it.startsWith("redirect_uri=") }
                callback = URI(URLDecoder.decode(redirect.substringAfter('='), Charsets.UTF_8))
                throw IOException("Fixture browser failure")
            },
        )
        val account = DesktopAccount(oauth, MemoryStore())
        try {
            account.signIn(false)
            waitFor { account.renewal.startsWith("Could not open the default browser.") }
            val address = checkNotNull(callback)
            assertEquals("127.0.0.1", address.host)
            Socket().use { socket ->
                assertThrows(IOException::class.java) {
                    socket.connect(InetSocketAddress(address.host, address.port), 500)
                }
            }
        } finally {
            account.close()
        }
    }

    @Test fun validatesPkceStateNonceAndSignatureAndRefreshesWithRotation() = Issuer().use { fixture ->
        val oauth = fixture.client()
        val initial = oauth.authorize(false)
        assertEquals("fixture-subject", initial.subject)
        assertTrue(fixture.rejectedCallback.get() == 400)
        val refreshed = oauth.refresh(initial.subject, initial.refresh!!, initial.refreshExpiresAt)
        assertNotEquals(initial.refresh, refreshed.refresh)
        assertTrue(oauth.revoke(refreshed.refresh!!))
        assertThrows(OAuthReauthorizationRequired::class.java) {
            oauth.refresh(refreshed.subject, refreshed.refresh, refreshed.refreshExpiresAt)
        }
        assertTrue(fixture.prompt == null)
        fixture.client().authorize(true)
        assertEquals("consent", fixture.prompt)
    }

    @Test fun invalidIdentityAndExpiredRefreshAreRejected(): Unit = Issuer().use { fixture ->
        fixture.badNonce = true
        assertThrows(IllegalArgumentException::class.java) { fixture.client().authorize(false) }
        fixture.badNonce = false
        fixture.badSignature = true
        assertThrows(IllegalArgumentException::class.java) { fixture.client().authorize(false) }
        assertThrows(OAuthReauthorizationRequired::class.java) {
            fixture.client().refresh("fixture-subject", "synthetic", Instant.EPOCH)
        }
        Unit
    }

    @Test fun rememberedGrantRenewsOnRestartAndSignOutDeletesIt() = Issuer().use { fixture ->
        val store = MemoryStore()
        val first = DesktopAccount(fixture.client(), store)
        try {
            first.setRemember(true)
            first.signIn(false)
            waitFor { first.connection == DesktopAccount.Connection.Connected && store.value != null }
        } finally {
            first.close()
        }
        val second = DesktopAccount(fixture.client(), store)
        try {
            second.setRemember(true)
            waitFor { second.renewal == "Authorization renewed" }
            second.signOut(true)
            waitFor { second.renewal == "Authorization revoked" }
            assertNull(store.value)
            assertEquals(DesktopAccount.Connection.SignedOut, second.connection)
        } finally {
            second.close()
        }
    }

    @Test fun missingSecureStorageKeepsTheGrantInMemory() = Issuer().use { fixture ->
        val store = object : AccountCredentialStore {
            override fun read(): String? = null
            override fun write(record: String) = error("Fixture keyring unavailable")
            override fun clear() = Unit
        }
        val account = DesktopAccount(fixture.client(), store)
        try {
            account.setRemember(true)
            account.signIn(false)
            waitFor { account.renewal == "Secure storage unavailable. Session only." }
            assertEquals(DesktopAccount.Connection.Connected, account.connection)
            account.signOut(false)
            assertEquals(DesktopAccount.Connection.SignedOut, account.connection)
        } finally {
            account.close()
        }
    }

    @Test fun windowsDpapiRestartAndSeparation() {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val first = credentialStore(folder.root, "fixture-a")
        val second = credentialStore(folder.root, "fixture-b")
        val synthetic = """{"refresh":"fixture-only"}"""
        first.write(synthetic)
        assertNull(second.read())
        assertEquals(synthetic, credentialStore(folder.root, "fixture-a").read())
        assertFalse(folder.root.resolve("fixture-a.dat").readText().contains("fixture-only"))
        first.clear()
        assertNull(credentialStore(folder.root, "fixture-a").read())
    }

    private class MemoryStore : AccountCredentialStore {
        @Volatile var value: String? = null
        override fun read() = value
        override fun write(record: String) { value = record }
        override fun clear() { value = null }
    }

    private fun waitFor(predicate: () -> Boolean) {
        val deadline = System.nanoTime() + 8_000_000_000L
        while (!predicate() && System.nanoTime() < deadline) Thread.sleep(25)
        assertTrue(predicate())
    }

    private class Issuer : AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 4)
        private val key = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        private val issuer = "http://127.0.0.1:${server.address.port}"
        private var nonce = ""
        private var challenge = ""
        private var redirect = ""
        @Volatile var prompt: String? = null
        @Volatile var badNonce = false
        @Volatile var badSignature = false
        private var revoked = false
        val rejectedCallback = AtomicInteger(0)

        init {
            server.createContext("/keys") { exchange ->
                val public = key.public as RSAPublicKey
                exchange.send(200, Json.encodeToString(mapOf("keys" to listOf(mapOf(
                    "kid" to "fixture", "kty" to "RSA", "n" to base64(public.modulus.toByteArray()),
                    "e" to base64(public.publicExponent.toByteArray()),
                )))))
            }
            server.createContext("/token") { exchange ->
                val args = parameters(exchange.requestBody.bufferedReader().readText())
                if (args["grant_type"] == "authorization_code") {
                    val supplied = base64(MessageDigest.getInstance("SHA-256").digest(args["code_verifier"]!!.toByteArray()))
                    if (args["code"] != "fixture-code" || supplied != challenge || args["redirect_uri"] != redirect) {
                        exchange.send(400, """{"error":"invalid_grant"}""")
                    } else {
                        val identity = jwt()
                        exchange.send(200, """{"access_token":"fixture-access","token_type":"Bearer","refresh_token":"fixture-initial","expires_in":3600,"id_token":"$identity","scope":"openid"}""")
                    }
                } else if (revoked || args["refresh_token"] !in setOf("fixture-initial", "fixture-rotated")) {
                    exchange.send(400, """{"error":"invalid_grant"}""")
                } else {
                    exchange.send(200, """{"access_token":"fixture-next","token_type":"Bearer","refresh_token":"fixture-rotated","expires_in":3600}""")
                }
            }
            server.createContext("/revoke") { exchange ->
                revoked = parameters(exchange.requestBody.bufferedReader().readText())["token"] == "fixture-rotated"
                exchange.send(if (revoked) 200 else 400, "{}")
            }
            server.start()
        }

        fun client() = DesktopOAuth(
            "fixture-client", URI("$issuer/authorize"), URI("$issuer/token"), URI("$issuer/revoke"),
            URI("$issuer/keys"), setOf(issuer), openBrowser = { browser ->
                val args = parameters(browser.rawQuery)
                assertEquals("S256", args["code_challenge_method"])
                assertEquals("offline", args["access_type"])
                prompt = args["prompt"]
                nonce = args.getValue("nonce")
                challenge = args.getValue("code_challenge")
                redirect = args.getValue("redirect_uri")
                fun callback(state: String): Int {
                    val connection = URI("$redirect?code=fixture-code&state=${URLEncoder.encode(state, Charsets.UTF_8)}").toURL().openConnection() as java.net.HttpURLConnection
                    connection.connectTimeout = 2500
                    connection.readTimeout = 2500
                    return try { connection.responseCode } finally { connection.disconnect() }
                }
                rejectedCallback.set(callback("wrong-state"))
                assertEquals(200, callback(args.getValue("state")))
            },
        )

        private fun jwt(): String {
            val header = base64("""{"alg":"RS256","kid":"fixture"}""".toByteArray())
            val issued = Instant.now().epochSecond
            val actualNonce = if (badNonce) "invalid" else nonce
            val claims = base64("""{"iss":"$issuer","aud":"fixture-client","sub":"fixture-subject","nonce":"$actualNonce","iat":$issued,"exp":${issued + 300}}""".toByteArray())
            val signature = Signature.getInstance("SHA256withRSA")
            signature.initSign(key.private)
            signature.update("$header.$claims".toByteArray())
            val bytes = signature.sign()
            if (badSignature) bytes[0] = (bytes[0].toInt() xor 1).toByte()
            return "$header.$claims.${base64(bytes)}"
        }

        private fun parameters(query: String) = query.split('&').associate {
            val (name, value) = it.split('=', limit = 2)
            name to URLDecoder.decode(value, Charsets.UTF_8)
        }

        private fun base64(data: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(data)
        private fun HttpExchange.send(code: Int, text: String) = use {
            val bytes = text.toByteArray()
            sendResponseHeaders(code, bytes.size.toLong())
            responseBody.write(bytes)
        }
        override fun close() = server.stop(0)
    }
}
