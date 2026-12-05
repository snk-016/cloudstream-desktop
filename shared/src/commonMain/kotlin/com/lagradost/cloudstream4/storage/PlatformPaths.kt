package com.lagradost.cloudstream4.storage

import java.io.File

/**
 * Multiplatform path abstraction for persistent data, configuration, cache, and extensions.
 */
expect object PlatformPaths {
    val appDir: File
    val cacheDir: File
    val configDir: File
    val pluginsDir: File
    val downloadsDir: File

    fun init(context: Any? = null)
}
