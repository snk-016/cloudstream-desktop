// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.window

import com.lagradost.cloudstream4.storage.PlatformPaths
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * File-based Single Instance Lock for CloudStream Desktop on Windows/Linux.
 *
 * Prevents multiple JVM instances from running concurrently against the same
 * application directory and configuration, eliminating duplicate process
 * conflicts, corrupt settings.json writes, and ghost background instances.
 */
class DesktopSingleInstanceLock(
    private val lockFile: File = File(PlatformPaths.appDir, ".instance.lock")
) {
    private var fileChannel: FileChannel? = null
    private var fileLock: FileLock? = null
    private val isLocked = AtomicBoolean(false)

    /**
     * Attempts to acquire an exclusive lock on the application lock file.
     * Returns true if lock was successfully acquired (this is the primary instance).
     * Returns false if another instance holds the lock (this is a secondary duplicate).
     */
    fun tryAcquire(): Boolean {
        if (isLocked.get()) return true
        return try {
            val parent = lockFile.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val channel = RandomAccessFile(lockFile, "rw").channel
            val lock = channel.tryLock()
            if (lock != null) {
                fileChannel = channel
                fileLock = lock
                isLocked.set(true)
                try {
                    channel.truncate(0)
                    val pid = ProcessHandle.current().pid()
                    val data = "$pid\n".toByteArray(Charsets.UTF_8)
                    channel.write(ByteBuffer.wrap(data))
                    channel.force(true)
                } catch (_: Throwable) {}
                true
            } else {
                channel.close()
                false
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Releases the lock and cleans up the lock file.
     */
    fun release() {
        if (!isLocked.compareAndSet(true, false)) return
        try {
            fileLock?.release()
        } catch (_: Throwable) {}
        try {
            fileChannel?.close()
        } catch (_: Throwable) {}
        fileLock = null
        fileChannel = null
        try {
            if (lockFile.exists()) {
                lockFile.delete()
            }
        } catch (_: Throwable) {}
    }

    /**
     * Returns whether this lock instance currently holds the lock.
     */
    fun isHoldingLock(): Boolean = isLocked.get()

    /**
     * Reads the PID of the active instance holding the lock, if readable.
     */
    fun getLockHolderPid(): Long? {
        return try {
            if (lockFile.exists() && lockFile.length() > 0) {
                lockFile.readText(Charsets.UTF_8).trim().lines().firstOrNull()?.toLongOrNull()
            } else null
        } catch (_: Throwable) {
            null
        }
    }
}
