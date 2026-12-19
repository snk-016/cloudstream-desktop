package com.lagradost.cloudstream4.update

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.IOException
import java.math.BigInteger
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.time.Duration
import java.util.Base64
import java.util.Properties
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean

internal const val REPO = "snk-016/cloudstream-desktop"
internal const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"
internal const val MANIFEST = "cloudstream-update.json"
internal const val MAX_PACKAGE = 1024L * 1024 * 1024

internal object DesktopIdentity {
    private val metadata = Properties().apply {
        DesktopIdentity::class.java.getResourceAsStream("/desktop-identity.properties")!!.use { load(it) }
    }
    val version: String = metadata.getProperty("version")
    val installation: String = metadata.getProperty("installation")
    // Owner signing SPKI. See docs/DESKTOP_SIGNING.md for rotation.
    val key: PublicKey by lazy {
        KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(
            "MCowBQYDK2VwAyEARXCufVl96CzqrmZACWTwj7lZbsZEI1QArg7RFZkYGQU="
        )))
    }
}

// Only stable SemVer is eligible. Build identifiers have no precedence.
internal fun stable(value: String): List<BigInteger>? {
    if (value.length > 128 || !Regex("""(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(\+[A-Za-z0-9-]+(\.[A-Za-z0-9-]+)*)?""").matches(value)) return null
    return value.substringBefore('+').split('.').map { it.toBigInteger() }
}

internal fun newer(version: String, installed: String): Boolean {
    val a = stable(version) ?: return false
    val b = stable(installed) ?: return false
    return a.zip(b).firstOrNull { it.first != it.second }?.let { it.first > it.second } == true
}

internal enum class Target(val asset: String, val launcher: String) {
    MSI("CloudStream-windows-x64.msi", "CloudStream Desktop.exe"),
    WINDOWS("CloudStream-windows-x64.zip", "CloudStream.exe"),
    LINUX("CloudStream-linux-x64.zip", "bin/CloudStream");

    companion object {
        fun select(os: String, arch: String, kind: String): Target? = when {
            arch.lowercase() !in setOf("amd64", "x86_64") -> null
            os.startsWith("Windows") && kind == "msi" -> MSI
            os.startsWith("Windows") && kind == "portable" -> WINDOWS
            os == "Linux" && kind == "portable" -> LINUX
            else -> null
        }
    }
}

@Serializable private data class Github(val tag_name: String, val draft: Boolean, val prerelease: Boolean, val body: String? = null)
@Serializable internal data class Asset(val name: String, val size: Long, val sha256: String)
@Serializable private data class Manifest(val repository: String, val tag: String, val expires: Long, val assets: List<Asset>)
internal data class Release(val tag: String, val notes: String) {
    val version = tag.removePrefix("v")
    fun url(name: String) = "https://github.com/$REPO/releases/download/$tag/$name"
}

internal class UpdateFailure(message: String) : IOException(message)
internal fun ensure(valid: Boolean, message: String) {
    if (!valid) throw UpdateFailure(message)
}

internal class Transfer {
    private val stopped = AtomicBoolean()
    @Volatile var abort: (() -> Unit)? = null
    fun cancel() {
        stopped.set(true)
        runCatching { abort?.invoke() }
    }
    fun check() {
        if (stopped.get()) throw CancellationException()
    }
}

internal fun interface Transport {
    fun read(url: String, transfer: Transfer, consume: (InputStream) -> Unit)
}

internal object GithubTransport : Transport {
    private val client by lazy {
        HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).followRedirects(HttpClient.Redirect.NEVER).build()
    }
    private val timer = java.util.Timer("Update timeout", true)
    override fun read(url: String, transfer: Transfer, consume: (InputStream) -> Unit) {
        var uri = URI(url)
        repeat(4) {
            ensure(uri.scheme == "https" && uri.port in listOf(-1, 443) && uri.userInfo == null &&
                uri.host in setOf("api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"),
                "Untrusted update location.")
            transfer.check()
            val request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15))
                .header("User-Agent", "CloudStream-Desktop/" + DesktopIdentity.version).build()
            val pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream())
            transfer.abort = { pending.cancel(true) }
            try {
                transfer.check()
                val response = pending.get()
                response.body().use { stream ->
                    transfer.abort = { stream.close() }
                    transfer.check()
                    when (response.statusCode()) {
                        301, 302, 303, 307, 308 -> uri = uri.resolve(response.headers().firstValue("location").orElseThrow())
                        403, 429 -> throw UpdateFailure("GitHub denied this check or reached its rate limit. Try again later.")
                        404 -> throw UpdateFailure("The release or required signed asset is unavailable.")
                        200 -> {
                            val timeout = object : java.util.TimerTask() { override fun run() { runCatching { stream.close() } } }
                            timer.schedule(timeout, if (url.endsWith(".zip") || url.endsWith(".msi")) 900000L else 20000L)
                            try { consume(stream) } finally { timeout.cancel() }
                            return
                        }
                        else -> throw UpdateFailure("GitHub returned HTTP ${response.statusCode()}. Try again later.")
                    }
                }
            } finally {
                transfer.abort = null
            }
        }
        throw UpdateFailure("Too many redirects.")
    }
}

private val githubJson = Json { ignoreUnknownKeys = true }

internal class Releases(
    private val source: Transport = GithubTransport,
    private val key: PublicKey = DesktopIdentity.key,
    private val installed: String = DesktopIdentity.version,
    private val now: () -> Long = { java.time.Instant.now().epochSecond }
) {
    private fun bytes(url: String, transfer: Transfer, limit: Int): ByteArray {
        var result = byteArrayOf()
        source.read(url, transfer) { result = it.readNBytes(limit + 1) }
        ensure(result.size in 1..limit, "Invalid release metadata size.")
        return result
    }

    fun check(transfer: Transfer): Release? {
        val github = githubJson.decodeFromString<Github>(bytes(LATEST, transfer, 1048576).decodeToString())
        val release = Release(github.tag_name, github.body.orEmpty().take(16000))
        if (github.prerelease || github.draft || '-' in release.version.substringBefore('+')) return null
        ensure(stable(release.version) != null, "Invalid release version.")
        return release.takeIf { newer(it.version, installed) }
    }

    fun verify(data: ByteArray, signature: ByteArray, tag: String, target: Target): Asset {
        val valid = runCatching {
            Signature.getInstance("Ed25519").run { initVerify(key); update(data); verify(signature) }
        }.getOrDefault(false)
        ensure(valid, "Missing or invalid release signature.")
        val manifest = Json.decodeFromString<Manifest>(data.decodeToString(throwOnInvalidSequence = true))
        ensure(manifest.repository == REPO && manifest.tag == tag && newer(tag.removePrefix("v"), installed) &&
            manifest.expires > now(), "Expired, incompatible or outdated release.")
        val asset = manifest.assets.singleOrNull { it.name == target.asset }
            ?: throw UpdateFailure("No unique signed package for this installation.")
        ensure(asset.size in 1..MAX_PACKAGE && asset.sha256.matches(Regex("[0-9a-f]{64}")), "Invalid package metadata.")
        return asset
    }

    fun download(release: Release, target: Target, dir: File, transfer: Transfer, progress: (Float) -> Unit) {
        val data = bytes(release.url(MANIFEST), transfer, 65536)
        val sig = bytes(release.url("$MANIFEST.sig"), transfer, 64)
        val asset = verify(data, sig, release.tag, target)
        val file = dir.resolve(asset.name)
        try {
            source.read(release.url(asset.name), transfer) { input ->
                file.outputStream().use { out ->
                    val buffer = ByteArray(65536)
                    var count = 0L
                    while (true) {
                        transfer.check()
                        val n = input.read(buffer)
                        if (n < 0) break
                        count += n
                        ensure(count <= asset.size, "Package exceeds its signed size.")
                        out.write(buffer, 0, n)
                        progress(count.toFloat() / asset.size)
                    }
                }
            }
            transfer.check()
            asset.validate(file)
            dir.resolve(MANIFEST).writeBytes(data)
            dir.resolve("$MANIFEST.sig").writeBytes(sig)
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }
}

internal fun Asset.validate(file: File) {
    ensure(file.length() == size, "Incomplete download. Retry when connected.")
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { java.security.DigestInputStream(it, digest).copyTo(java.io.OutputStream.nullOutputStream()) }
    ensure(java.util.HexFormat.of().formatHex(digest.digest()) == sha256, "Package integrity check failed.")
}
