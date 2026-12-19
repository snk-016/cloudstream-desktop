package com.lagradost.cloudstream4.update

import java.io.*
import java.nio.file.Files
import java.security.*
import java.util.HexFormat
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*

class UpdateTest {
    private val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    private val tag = "v1.10.0"
    private val target = Target.LINUX
    private val release = Release(tag, "notes")

    private fun image(name: String = "CloudStream/bin/CloudStream", identity: String = "1.10.0 LINUX") =
        ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { output ->
                output.putNextEntry(ZipEntry(name))
                output.write("fixture".toByteArray())
                output.putNextEntry(ZipEntry("CloudStream/desktop-image.txt"))
                output.write(identity.toByteArray())
            }
        }.toByteArray()

    private val pkg = image()
    private val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pkg))
    private val manifest = """{"repository":"$REPO","tag":"$tag","expires":2000,"assets":[{"name":"${target.asset}","size":${pkg.size},"sha256":"$hash"}]}""".toByteArray()
    private val signature = sign(manifest)
    private fun sign(data: ByteArray) = Signature.getInstance("Ed25519").run {
        initSign(pair.private)
        update(data)
        sign()
    }

    private fun client(transport: Transport) = Releases(transport, pair.public, "1.9.0") { 1000 }
    private fun server(payload: ByteArray = pkg, sig: ByteArray = signature) = client { url, _, consume ->
        consume(when (url) {
            release.url(MANIFEST) -> manifest
            release.url("$MANIFEST.sig") -> sig
            release.url(target.asset) -> payload
            else -> error("Unexpected request")
        }.inputStream())
    }
    private fun temp(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("cs-test-").toFile()
        try { block(dir) } finally { dir.deleteRecursively() }
    }

    @Test fun versionRules() {
        assertNotNull(stable(DesktopIdentity.version))
        assertTrue(newer("1.10.0", "1.9.99"))
        assertTrue(newer("2.0.0+build-1", "1.99.99"))
        listOf("1.0", "1.2.3-rc.1", "1.2.4+bad..build", "01.2.4", "1.2.3+new", "0.9.99").forEach {
            assertFalse(newer(it, "1.2.3"))
        }
    }

    @Test fun discovery() {
        fun response(tag: String, draft: Boolean = false, prerelease: Boolean = false) = client { url, _, receive ->
            assertEquals(LATEST, url)
            receive("""{"tag_name":"$tag","draft":$draft,"prerelease":$prerelease,"body":"notes","extra":0}""".byteInputStream())
        }.check(Transfer())
        assertEquals(release, response(tag))
        assertNull(response(tag, draft = true))
        assertNull(response(tag, prerelease = true))
        assertNull(response("v2.0.0-beta"))
        assertNull(response("v1.8.0"))
    }

    @Test fun transportFailures() {
        listOf(java.net.UnknownHostException(), java.net.http.HttpTimeoutException("timeout"), UpdateFailure("rate limit")).forEach { error ->
            assertFailsWith<IOException> { client { _, _, _ -> throw error }.check(Transfer()) }
        }
        for (url in listOf("http://github.com", "https://github.com.example.net", "https://evil@github.com")) {
            assertFailsWith<UpdateFailure> { GithubTransport.read(url, Transfer()) {} }
        }
    }

    @Test fun helperCopiesTheInstalledLauncher() {
        val root = Files.createTempDirectory("cs-test-msi").toFile()
        try {
            root.resolve("CloudStream Desktop.exe").writeText("installed")
            root.resolve("app").mkdir()
            root.resolve("runtime").mkdir()
            val helper = root.resolve("helper")
            copyHelper(root, Target.MSI, helper, Transfer())
            assertEquals("installed", helper.resolve(Target.MSI.launcher).readText())
            assertFalse(helper.resolve(Target.WINDOWS.launcher).exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun exactTargets() {
        assertEquals(Target.MSI, Target.select("Windows 10", "amd64", "msi"))
        assertEquals(Target.WINDOWS, Target.select("Windows 11", "amd64", "portable"))
        assertEquals(target, Target.select("Linux", "x86_64", "portable"))
        assertNull(Target.select("Linux", "amd64", "msi"))
        assertNull(Target.select("Windows 10", "arm64", "portable"))
        assertFailsWith<UpdateFailure> { server().verify(manifest, signature, tag, Target.MSI) }
    }

    @Test fun authenticity() {
        for (sig in listOf(ByteArray(0), ByteArray(64), sign(pkg))) {
            assertFailsWith<UpdateFailure> { server().verify(manifest, sig, tag, target) }
        }
        assertFailsWith<UpdateFailure> { Releases().verify(manifest, signature, tag, target) }
        assertFailsWith<UpdateFailure> { server().verify(manifest + 0.toByte(), signature, tag, target) }
        for ((from, to) in listOf(REPO to "other", "2000" to "999", tag to "v1.0.0", tag to "v1.9.0")) {
            val modified = manifest.decodeToString().replace(from, to).toByteArray()
            assertFailsWith<UpdateFailure> {
                server().verify(modified, sign(modified), if (from == tag) to else tag, target)
            }
        }
    }

    @Test fun damagedAndInterrupted() = temp { dir ->
        for (payload in listOf(pkg.copyOf(pkg.size - 1), pkg + 1.toByte(), ByteArray(pkg.size))) {
            assertFailsWith<UpdateFailure> { server(payload).download(release, target, dir, Transfer()) {} }
            assertTrue(dir.listFiles()!!.isEmpty())
        }
        val transfer = Transfer()
        assertFailsWith<java.util.concurrent.CancellationException> {
            server().download(release, target, dir, transfer) { transfer.cancel() }
        }
        assertTrue(dir.listFiles()!!.isEmpty())
    }

    @Test fun overlappingProfileAndStagedTamper() = temp { dir ->
        val root = dir.resolve("CloudStream")
        checkDataLocations(root, listOf(dir.resolve("profile")))
        assertFailsWith<UpdateFailure> { checkDataLocations(root, listOf(root.resolve("my-downloads"))) }
        val asset = server().verify(manifest, signature, tag, target)
        val file = dir.resolve(asset.name).apply { writeBytes(pkg + 0.toByte()) }
        assertFailsWith<UpdateFailure> { unpack(file, dir.resolve("next"), target, release.version, asset) }
    }

    @Test fun archiveSafety() = temp { dir ->
        listOf(image("CloudStream/../outside"), image("CloudStream/C:/evil"), image(identity = "1.10.0 WINDOWS")).forEachIndexed { i, bytes ->
            val archive = dir.resolve("update.zip").apply { writeBytes(bytes) }
            assertFailsWith<UpdateFailure> { unpack(archive, dir.resolve("new$i"), target, release.version,
                Asset(target.asset, bytes.size.toLong(), HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)))) }
            assertFalse(dir.resolve("outside").exists())
        }
    }

    @Test fun portableSuccessAndRollback() = temp { dir ->
        var progress = 0f
        server().download(release, target, dir, Transfer()) { progress = it }
        assertEquals(1f, progress)
        val profile = dir.resolve("profile").apply { mkdir() }
        val names = listOf("settings", "providers", "sessions", "library", "history", "downloads")
        names.forEach { profile.resolve(it).writeText("preserve-$it") }
        val root = dir.resolve("CloudStream").apply { mkdir() }
        root.resolve("original").writeText("old")
        val images = PortableImages(root, target)
        val stage = { next: File ->
            unpack(dir.resolve(target.asset), next, target, release.version, server().verify(manifest, signature, tag, target))
        }
        assertFailsWith<UpdateFailure> { images.install(root, stage) { false } }
        assertEquals(root, images.selected())
        images.install(root, stage) { true }
        val active = images.selected()
        assertEquals("fixture", active.resolve(target.launcher).readText())
        assertEquals(root, portableBase(active))
        assertEquals("old", root.resolve("original").readText())
        assertFailsWith<UpdateFailure> { images.install(root, stage) { true } }
        assertFailsWith<IOException> { images.install(active, stage) { throw IOException("restart failed") } }
        assertEquals(active, PortableImages(root, target).selected())
        images.install(active, stage) { true }
        assertNotEquals(active, images.selected())
        assertTrue(active.resolve(target.launcher).exists())
        names.forEach { assertEquals("preserve-$it", profile.resolve(it).readText()) }
    }
}
