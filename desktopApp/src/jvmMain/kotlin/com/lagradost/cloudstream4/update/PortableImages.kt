package com.lagradost.cloudstream4.update

import java.io.File
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.*
import java.util.UUID

// A crash before the single commit leaves the previous selection and launcher intact.
private const val IMAGES = ".cloudstream-images"
private val slot = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

internal fun portableBase(root: File): File =
    if (root.parentFile?.name == IMAGES && slot.matches(root.name)) root.parentFile.parentFile else root

internal class PortableImages(private val base: File, private val target: Target) {
    private val images = base.resolve(IMAGES)
    private val active = images.resolve("active").toPath()

    private fun valid(image: File): Boolean {
        val marker = image.resolve("desktop-image.txt")
        val exe = image.resolve(target.launcher)
        return image.canonicalFile == image && exe.canonicalFile == exe && exe.isFile && exe.canExecute() &&
            marker.canonicalFile == marker && marker.isFile && marker.length() in 1..255 &&
            marker.readText().trim().let { it.endsWith(" " + target.name) && stable(it.substringBefore(' ')) != null }
    }

    fun selected(): File {
        if (images.canonicalFile != images || !Files.isRegularFile(active, NOFOLLOW_LINKS) ||
            Files.size(active) != 36L) return base
        val id = Files.readString(active)
        if (!slot.matches(id)) return base
        return images.resolve(id).takeIf(::valid) ?: base
    }

    fun install(current: File, stage: (File) -> Unit, start: (File) -> Boolean) {
        ensure(images.canonicalFile == images, "Invalid portable image location.")
        Files.createDirectories(images.toPath())
        FileChannel.open(images.resolve("lock").toPath(), CREATE, WRITE, NOFOLLOW_LINKS).use { channel ->
            val lock = channel.tryLock() ?: throw UpdateFailure("Another update is active.")
            lock.use {
                ensure(selected() == current, "The active version changed.")
                val next = images.resolve(UUID.randomUUID().toString())
                stage(next)
                ensure(valid(next), "Invalid replacement launcher.")
                val pending = images.resolve(next.name + ".pending").toPath()
                FileChannel.open(pending, CREATE_NEW, WRITE).use { file ->
                    val bytes = ByteBuffer.wrap(next.name.toByteArray())
                    while (bytes.hasRemaining()) file.write(bytes)
                    file.force(true)
                }
                ensure(start(next), "Updated application did not start.")
                Files.move(pending, active, ATOMIC_MOVE, REPLACE_EXISTING)
                if (target == Target.LINUX) runCatching {
                    FileChannel.open(images.toPath(), READ).use { it.force(true) }
                }
            }
        }
    }
}
