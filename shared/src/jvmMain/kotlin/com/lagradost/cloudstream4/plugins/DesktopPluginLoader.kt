package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.extractorApis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStreamReader
import java.net.URLClassLoader
import java.util.concurrent.ConcurrentHashMap

/**
 * JVM Desktop implementation of [IPluginLoader] using [URLClassLoader].
 * Capable of loading standard desktop .jar or .cs3 plugins on Windows and Linux.
 */
class DesktopPluginLoader : IPluginLoader {
    private val mutex = Mutex()
    private val loadedLoaders = ConcurrentHashMap<String, URLClassLoader>()
    private val loadedPlugins = ConcurrentHashMap<String, LoadedPlugin>()

    private val settingsPanels = ConcurrentHashMap<String, DesktopProviderSettings.Panel>()

    override suspend fun loadPlugin(file: File): Result<LoadedPlugin> = loadPlugin(file) { null }

    internal suspend fun loadPlugin(
        file: File,
        settings: (BasePlugin) -> DesktopProviderSettings.Panel?,
    ): Result<LoadedPlugin> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                val absolutePath = file.absolutePath

                // If already loaded, unload first
                if (loadedPlugins.containsKey(absolutePath)) {
                    unloadInternal(absolutePath)
                }

                // Pre-flight check: ensure archive contains JVM bytecode and is not an Android DEX package
                var hasClassFiles = false
                var hasDexFiles = false
                java.util.zip.ZipFile(file).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.name.endsWith(".class")) {
                            hasClassFiles = true
                        }
                        if (entry.name.endsWith(".dex")) {
                            hasDexFiles = true
                        }
                    }
                }

                if (hasDexFiles && !hasClassFiles) {
                    throw IllegalArgumentException("Cannot load '${file.name}': contains Android Dalvik DEX bytecode (classes.dex) and no JVM class files.")
                }

                if (!hasClassFiles) {
                    throw IllegalArgumentException("Cannot load '${file.name}': archive contains no JVM .class files.")
                }

                val url = file.toURI().toURL()
                val parentLoader = Thread.currentThread().contextClassLoader
                    ?: this::class.java.classLoader

                val classLoader = URLClassLoader(arrayOf(url), parentLoader)
                var success = false
                try {
                    // Read manifest.json if present
                    val manifestStream = classLoader.getResourceAsStream("manifest.json")
                    val manifest: BasePlugin.Manifest
                    val className: String

                    if (manifestStream != null) {
                        manifest = manifestStream.use { stream ->
                            InputStreamReader(stream, Charsets.UTF_8).use { reader ->
                                parseJson<BasePlugin.Manifest>(reader.readText())
                            }
                        }
                        className = manifest.pluginClassName
                            ?: throw IllegalArgumentException("No 'pluginClassName' defined in manifest for ${file.name}")
                    } else {
                        // Fallback for official cross-platform JARs: discover BasePlugin implementation
                        var foundClass: String? = null
                        java.util.zip.ZipFile(file).use { zip ->
                            val entries = zip.entries()
                            while (entries.hasMoreElements()) {
                                val entry = entries.nextElement()
                                if (entry.name.endsWith(".class") && !entry.name.contains("$")) {
                                    val testClassName = entry.name
                                        .removeSuffix(".class")
                                        .replace('/', '.')
                                    try {
                                        val loaded = classLoader.loadClass(testClassName)
                                        if (BasePlugin::class.java.isAssignableFrom(loaded)) {
                                            foundClass = testClassName
                                            break
                                        }
                                    } catch (_: Throwable) {}
                                }
                            }
                        }
                        className = foundClass
                            ?: throw IllegalArgumentException("Missing 'manifest.json' and no BasePlugin implementation found in ${file.name}")
                        manifest = BasePlugin.Manifest().apply {
                            name = file.nameWithoutExtension
                            pluginClassName = className
                            version = 1
                        }
                    }

                    @Suppress("UNCHECKED_CAST")
                    val pluginClass = classLoader.loadClass(className).asSubclass(BasePlugin::class.java)
                    val instance = pluginClass.getDeclaredConstructor().newInstance()

                    instance.filename = absolutePath
                    instance.load()

                    val result = LoadedPlugin(
                        manifest = manifest,
                        pluginInstance = instance,
                        filePath = absolutePath
                    )

                    val panel = try {
                        settings(instance)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        println("[DesktopPluginLoader] Provider settings unavailable (${e.javaClass.simpleName})")
                        null
                    } catch (e: LinkageError) {
                        null
                    }
                    if (panel != null) settingsPanels[absolutePath] = panel
                    loadedLoaders[absolutePath] = classLoader
                    loadedPlugins[absolutePath] = result
                    success = true
                    PluginEventManager.notifyPluginsChanged()
                    result
                } catch (t: Throwable) {
                    if (!success) {
                        // Clean up any partial API or extractor mappings registered before failure
                        try {
                            val apisToRemove = APIHolder.apis.filter { it.sourcePlugin == absolutePath || it::class.java.classLoader == classLoader }
                            for (api in apisToRemove) {
                                APIHolder.removePluginMapping(api)
                            }
                            APIHolder.allProviders.withLock {
                                APIHolder.allProviders.removeAll { it.sourcePlugin == absolutePath || it::class.java.classLoader == classLoader }
                            }
                            extractorApis.withLock {
                                extractorApis.removeAll { it.sourcePlugin == absolutePath || it::class.java.classLoader == classLoader }
                            }
                        } catch (_: Throwable) {}

                        // Ensure classloader is closed immediately so file lock on Windows is released
                        try {
                            classLoader.close()
                        } catch (closeErr: Throwable) {
                            println("[DesktopPluginLoader] Error closing classloader on failure for $absolutePath: ${closeErr.javaClass.simpleName}")
                        }
                    }
                    throw t
                }
            }
        }
    }

    override suspend fun unloadPlugin(filePath: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            unloadInternal(filePath)
        }
    }

    private fun unloadInternal(filePath: String): Boolean {
        (settingsPanels.remove(filePath)?.plugin as? com.lagradost.cloudstream4.accounts.YoutubeAccountSettings)?.close()
        val plugin = loadedPlugins.remove(filePath)
        if (plugin != null) {
            try {
                plugin.pluginInstance.beforeUnload()
            } catch (t: Throwable) {
                println("[DesktopPluginLoader] Error in beforeUnload for $filePath: ${t.javaClass.simpleName}")
            }
        }

        val loader = loadedLoaders.remove(filePath)

        // Cleanly unregister all APIs and extractors associated with this plugin or its classloader
        try {
            val apisToRemove = APIHolder.apis.filter { it.sourcePlugin == filePath || (loader != null && it::class.java.classLoader == loader) }
            for (api in apisToRemove) {
                APIHolder.removePluginMapping(api)
                println("[DesktopPluginLoader] Removed APIHolder mapping: ${api.name}")
            }
            APIHolder.allProviders.withLock {
                APIHolder.allProviders.removeAll { it.sourcePlugin == filePath || (loader != null && it::class.java.classLoader == loader) }
            }
            extractorApis.withLock {
                extractorApis.removeAll { it.sourcePlugin == filePath || (loader != null && it::class.java.classLoader == loader) }
            }
        } catch (t: Throwable) {
            println("[DesktopPluginLoader] Error unregistering APIs for $filePath: ${t.javaClass.simpleName}")
        }

        val wasLoaded = (plugin != null || loader != null)
        if (loader != null) {
            try {
                loader.close()
            } catch (t: Throwable) {
                println("[DesktopPluginLoader] Error closing classloader for $filePath: ${t.javaClass.simpleName}")
            }
        }

        if (wasLoaded) {
            PluginEventManager.notifyPluginsChanged()
        }
        return wasLoaded
    }

    internal fun settingsPanel(filePath: String): DesktopProviderSettings.Panel? = settingsPanels[filePath]

    internal suspend fun <T> withSettings(
        filePath: String,
        panel: DesktopProviderSettings.Panel,
        block: () -> T,
    ): T? = withContext(Dispatchers.IO) {
        mutex.withLock { if (settingsPanels[filePath] === panel) block() else null }
    }

    fun getLoadedPlugin(filePath: String): LoadedPlugin? = loadedPlugins[filePath]

    fun readPluginVersion(file: File): Int? {
        val loaded = loadedPlugins[file.absolutePath]
        if (loaded != null) return loaded.manifest.version
        if (!file.exists()) return null
        return runCatching {
            java.util.zip.ZipFile(file).use { zip ->
                val entry = zip.getEntry("manifest.json") ?: return@use null
                zip.getInputStream(entry).use { stream ->
                    InputStreamReader(stream, Charsets.UTF_8).use { reader ->
                        val manifest = parseJson<BasePlugin.Manifest>(reader.readText())
                        manifest.version
                    }
                }
            }
        }.getOrNull()
    }
}
