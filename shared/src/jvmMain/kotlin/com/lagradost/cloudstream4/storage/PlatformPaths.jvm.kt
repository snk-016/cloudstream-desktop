package com.lagradost.cloudstream4.storage

import java.io.File
import java.util.Locale

actual object PlatformPaths {
    private val osName = System.getProperty("os.name", "").lowercase(Locale.ROOT)
    private val userHome = System.getProperty("user.home", ".")

    private val isWindows: Boolean = osName.contains("win")
    private val isMac: Boolean = osName.contains("mac") || osName.contains("darwin")
    private val isLinux: Boolean = !isWindows && !isMac

    actual val appDir: File by lazy {
        val path = when {
            isWindows -> {
                val appData = System.getenv("APPDATA") ?: "$userHome/AppData/Roaming"
                File(appData, "CloudStream")
            }
            isMac -> {
                File(userHome, "Library/Application Support/CloudStream")
            }
            else -> {
                // Linux / BSD XDG data home
                val xdgData = System.getenv("XDG_DATA_HOME") ?: "$userHome/.local/share"
                File(xdgData, "cloudstream")
            }
        }
        path.apply { mkdirs() }
    }

    actual val configDir: File by lazy {
        val path = when {
            isWindows -> appDir
            isMac -> File(userHome, "Library/Preferences/CloudStream")
            else -> {
                // Linux XDG config home
                val xdgConfig = System.getenv("XDG_CONFIG_HOME") ?: "$userHome/.config"
                File(xdgConfig, "cloudstream")
            }
        }
        path.apply { mkdirs() }
    }

    actual val cacheDir: File by lazy {
        val path = when {
            isWindows -> {
                val localAppData = System.getenv("LOCALAPPDATA") ?: "$userHome/AppData/Local"
                File(localAppData, "CloudStream/cache")
            }
            isMac -> {
                File(userHome, "Library/Caches/CloudStream")
            }
            else -> {
                // Linux XDG cache home
                val xdgCache = System.getenv("XDG_CACHE_HOME") ?: "$userHome/.cache"
                File(xdgCache, "cloudstream")
            }
        }
        path.apply { mkdirs() }
    }

    actual val pluginsDir: File by lazy {
        File(appDir, "plugins").apply { mkdirs() }
    }

    actual val downloadsDir: File by lazy {
        val defaultDownloads = File(userHome, "Downloads")
        val target = if (defaultDownloads.exists()) {
            File(defaultDownloads, "CloudStream")
        } else {
            File(appDir, "downloads")
        }
        target.apply { mkdirs() }
    }

    actual fun init(context: Any?) {
        // Ensure standard directories are pre-created
        appDir
        configDir
        cacheDir
        pluginsDir
        downloadsDir
    }
}
