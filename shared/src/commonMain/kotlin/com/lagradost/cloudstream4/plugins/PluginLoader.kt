package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.plugins.BasePlugin
import java.io.File

/**
 * Result of loading an extension plugin bytecode package
 */
data class LoadedPlugin(
    val manifest: BasePlugin.Manifest,
    val pluginInstance: BasePlugin,
    val filePath: String,
)

/**
 * Multiplatform abstraction for dynamic plugin loading.
 * On Desktop JVM, uses [URLClassLoader] to load compiled JARs.
 * On Android, uses [PathClassLoader] to load DEX APK/ZIPs.
 */
interface IPluginLoader {
    /**
     * Loads a plugin package from [file].
     * Reads manifest.json, instantiates [BasePlugin], and executes plugin.load().
     *
     * @return [LoadedPlugin] on success, or null/exception on failure.
     */
    suspend fun loadPlugin(file: File): Result<LoadedPlugin>

    /**
     * Unloads a previously loaded plugin by file path or instance.
     */
    suspend fun unloadPlugin(filePath: String): Boolean
}
