package com.lagradost.cloudstream4.update

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

internal val platform get() = Target.select(System.getProperty("os.name"), System.getProperty("os.arch"), DesktopIdentity.installation)
private const val HELPER = "CLOUDSTREAM_UPDATE_PARENT"
private const val HEALTH = "CLOUDSTREAM_UPDATE_HEALTH"

private fun launcherRoot(executable: File, target: Target): File {
    val root = if (target == Target.LINUX) executable.parentFile.parentFile else executable.parentFile
    ensure(root.resolve(target.launcher) == executable && root.parentFile != null, "Unsupported application location.")
    return root
}

internal fun installedRoot(target: Target): File {
    val path = System.getProperty("jpackage.app-path") ?: throw UpdateFailure("Installation requires a packaged application.")
    return launcherRoot(File(path).canonicalFile, target)
}

internal fun copyHelper(root: File, target: Target, helper: File, transfer: Transfer) {
    Files.createDirectory(helper.toPath())
    val parts = if (target == Target.LINUX) listOf("bin", "lib") else listOf(target.launcher, "app", "runtime")
    for (name in parts) {
        val base = root.resolve(name)
        ensure(base.exists(), "Incomplete application image.")
        Files.walk(base.toPath()).use { paths ->
            paths.forEach { path ->
                transfer.check()
                ensure(!Files.isSymbolicLink(path), "Linked application files cannot be updated safely.")
                val dest = helper.resolve(path.toFile().relativeTo(root))
                if (Files.isDirectory(path)) Files.createDirectories(dest.toPath())
                else Files.copy(path, dest.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
            }
        }
    }
}

internal fun unpack(archive: File, next: File, target: Target, version: String, asset: Asset) {
    // Hash exactly the compressed stream from which the files are extracted.
    val digest = MessageDigest.getInstance("SHA-256")
    ensure(next.mkdir(), "Cannot create replacement image.")
    var expanded = 0L
    var count = 0
    val input = DigestInputStream(archive.inputStream().buffered(), digest)
    ZipInputStream(input).use { zip ->
        val buffer = ByteArray(65536)
        while (true) {
            val entry = zip.nextEntry ?: break
            val name = entry.name.removeSuffix("/")
            if (entry.isDirectory) ensure(zip.read() == -1, "Directory contains data.")
            if (name == "CloudStream" && entry.isDirectory) continue
            ensure(++count <= 50000 && name.startsWith("CloudStream/") && name.length <= 512 &&
                name.split('/').all { it.isNotBlank() && !it.endsWith('.') && !it.endsWith(' ') &&
                    '\\' !in it && ':' !in it && it.none(Char::isISOControl) }, "Unsafe archive entry.")
            val relative = name.removePrefix("CloudStream/")
            val file = next.resolve(relative)
            ensure(file.canonicalFile.toPath().startsWith(next.canonicalFile.toPath()), "Invalid destination.")
            if (entry.isDirectory) {
                ensure(entry.size <= 0, "Invalid directory entry.")
                Files.createDirectories(file.toPath())
                continue
            }
            Files.createDirectories(file.parentFile.toPath())
            Files.newOutputStream(file.toPath(), java.nio.file.StandardOpenOption.CREATE_NEW).use { output ->
                while (true) {
                    val n = zip.read(buffer)
                    if (n < 0) break
                    expanded += n
                    ensure(expanded <= 3 * MAX_PACKAGE, "Expanded update exceeds size limit.")
                    output.write(buffer, 0, n)
                }
            }
            if (target == Target.LINUX && (relative == target.launcher || relative.startsWith("lib/runtime/bin/") ||
                    relative.endsWith("/jspawnhelper") || relative.endsWith("/jexec") || relative == "lib/libapplauncher.so")) {
                ensure(file.setExecutable(true), "Cannot set executable permissions.")
            }
        }
        input.copyTo(java.io.OutputStream.nullOutputStream())
    }
    ensure(java.util.HexFormat.of().formatHex(digest.digest()) == asset.sha256, "Package changed during extraction.")
    val marker = next.resolve("desktop-image.txt")
    ensure(next.resolve(target.launcher).isFile && marker.isFile && marker.length() < 256 &&
        marker.readText().trim() == "$version ${target.name}", "Image version or platform mismatch.")
}

// Linux jpackage inherits this flag from its first exec. A new launcher must read its own cfg.
private fun launcher(exe: File, cwd: File) = ProcessBuilder(exe.absolutePath).directory(cwd).apply {
    environment().remove("_JPACKAGE_LAUNCHER")
    environment().remove(HELPER)
    environment().remove(HEALTH)
    environment().remove("CLOUDSTREAM_UPDATE_FAILED")
}

private fun launch(exe: File, health: String? = null): Process {
    val builder = launcher(exe, exe.parentFile)
    builder.environment().apply {
        if (health != null) put(HEALTH, health)
    }
    return builder.start()
}

private fun startAndCheck(child: Process, dir: File, version: String): Boolean {
    repeat(120) {
        if (!child.isAlive) return false
        if (runCatching { dir.resolve("healthy").readTextOrNull() }.getOrNull() == version) return true
        Thread.sleep(500)
    }
    return false
}

private fun stopCandidate(child: Process) {
    if (!child.isAlive) return
    // On Windows the jpackage wrapper can own a second JVM process.
    val children = child.descendants().filter { it.info().command() == child.info().command() }.toList()
    children.forEach { it.destroy() }
    child.destroy()
    if (!child.waitFor(10, TimeUnit.SECONDS)) {
        child.destroyForcibly()
        child.waitFor()
    }
    children.filter { it.isAlive }.forEach { it.destroyForcibly() }
}

private fun File.readTextOrNull() = if (isFile && length() < 256) readText() else null

internal fun reportHealthy() {
    val token = System.getenv(HEALTH) ?: return
    if (!token.matches(Regex("cs-update-[0-9]+"))) return
    val dir = File(System.getProperty("java.io.tmpdir"), token)
    if (dir.isDirectory) dir.resolve("healthy").writeText(DesktopIdentity.version)
}

internal fun checkDataLocations(root: File, locations: List<File>) {
    val app = root.canonicalFile.toPath()
    ensure(locations.none { it.absoluteFile.toPath().normalize().startsWith(app) ||
        it.canonicalFile.toPath().startsWith(app) }, "Move profile or download data out of the application folder before updating.")
}

internal class PendingInstall(val dir: File, val release: Release, val target: Target) {
    fun prepare(transfer: Transfer) {
        val root = installedRoot(target)
        ensure(!dir.canonicalFile.toPath().startsWith(root.toPath()), "Temporary directory overlaps the application.")
        if (target != Target.MSI) {
            ensure(portableBase(root).canWrite(), "The portable installation directory is read-only.")
            ensure(root.resolve("desktop-image.txt").readTextOrNull()?.trim() == "${DesktopIdentity.version} ${target.name}",
                "Portable image identity is missing. Use a complete portable archive.")
        }
        val helper = dir.resolve("helper")
        copyHelper(root, target, helper, transfer)
        dir.resolve("tag").writeText(release.tag)
    }

    fun handoff(): Process {
        val helper = dir.resolve("helper")
        val builder = launcher(helper.resolve(target.launcher), helper)
        builder.environment()[HELPER] = ProcessHandle.current().pid().toString()
        return builder.start()
    }
}

// Run before profile initialization. Only the live original launcher can supply the target path.
internal fun runUpdateHelper(): Boolean {
    val pid = System.getenv(HELPER)?.toLongOrNull()
    val target = platform ?: return pid != null
    if (pid == null) {
        if (target == Target.MSI || System.getProperty("jpackage.app-path") == null) return false
        val root = installedRoot(target)
        if (portableBase(root) != root) return false
        return runCatching {
            val selected = PortableImages(root, target).selected()
            if (selected == root) return false
            launch(selected.resolve(target.launcher))
            true
        }.getOrDefault(false)
    }
    val helper = installedRoot(target)
    val dir = helper.parentFile
    val parent = ProcessHandle.of(pid).orElseThrow()
    val root = launcherRoot(File(parent.info().command().orElseThrow()).canonicalFile, target)
    // Windows jpackage may spawn a second copy of the same executable for the JVM.
    val immediate = ProcessHandle.current().parent().orElseThrow()
    val wrapper = immediate.info().command().orElse(null)?.let { File(it).canonicalFile }
    require(immediate.pid() == pid || (wrapper == helper.resolve(target.launcher) &&
        immediate.parent().orElseThrow().pid() == pid))
    val originalWrapper = parent.parent().orElse(null)?.takeIf {
        it.info().command().orElse(null)?.let { path -> File(path).canonicalFile } == root.resolve(target.launcher)
    }
    require(helper.name == "helper" && dir.name.matches(Regex("cs-update-[0-9]+")) && root != helper)
    val tag = dir.resolve("tag").readTextOrNull() ?: return true
    require(dir.resolve(MANIFEST).length() in 1..65536 && dir.resolve("$MANIFEST.sig").length() == 64L)
    val asset = Releases().verify(dir.resolve(MANIFEST).readBytes(), dir.resolve("$MANIFEST.sig").readBytes(), tag, target)
    val file = dir.resolve(asset.name)
    asset.validate(file)
    dir.resolve("ready").createNewFile()
    parent.onExit().get(90, TimeUnit.SECONDS)
    originalWrapper?.onExit()?.get(20, TimeUnit.SECONDS)
    if (!dir.resolve("consent").isFile) return true
    val exe = root.resolve(target.launcher)
    var trial: Process? = null
    try {
        if (target == Target.MSI) {
            val installer = File(System.getenv("SystemRoot"), "System32/msiexec.exe")
            ensure(installer.isFile, "Windows Installer unavailable.")
            // On Windows deny writes, renames and deletion from final hash through msiexec exit.
            val code = Files.newByteChannel(file.toPath(), java.nio.file.StandardOpenOption.READ,
                com.sun.nio.file.ExtendedOpenOption.NOSHARE_WRITE,
                com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE).use {
                asset.validate(file)
                ProcessBuilder(installer.absolutePath, "/i", file.absolutePath, "/norestart")
                    .directory(installer.parentFile).start().waitFor()
            }
            ensure(code == 0 || code == 3010, "Windows Installer did not complete.")
            if (code == 0) launch(exe)
        } else {
            val version = tag.removePrefix("v")
            PortableImages(portableBase(root), target).install(root, { next ->
                unpack(file, next, target, version, asset)
            }) { next ->
                val child = launch(next.resolve(target.launcher), dir.name)
                trial = child
                startAndCheck(child, dir, version)
            }
        }
    } catch (failure: Exception) {
        trial?.let(::stopCandidate)
        if (exe.isFile) {
            val restart = launcher(exe, root)
            restart.environment()["CLOUDSTREAM_UPDATE_FAILED"] = "1"
            restart.start()
        }
    } finally {
        file.delete()
    }
    return true
}
