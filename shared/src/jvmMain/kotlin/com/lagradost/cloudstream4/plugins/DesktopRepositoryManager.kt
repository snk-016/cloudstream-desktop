package com.lagradost.cloudstream4.plugins

import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream4.accounts.YoutubeAccountSettings
import com.lagradost.cloudstream4.storage.PlatformPaths
import com.lagradost.cloudstream4.viewmodels.DigestPair
import com.lagradost.cloudstream4.viewmodels.PackageIntegrity
import com.lagradost.cloudstream4.viewmodels.Plugin
import com.lagradost.cloudstream4.viewmodels.PluginDownloadSource
import com.lagradost.cloudstream4.viewmodels.PluginInfo
import com.lagradost.cloudstream4.viewmodels.PluginStatus
import com.lagradost.cloudstream4.viewmodels.RepositoryInfo
import com.lagradost.cloudstream4.viewmodels.RepositoryManager
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

/**
 * Storage representation of an installed repository persisted on disk
 */
@Serializable
data class StoredRepository(
    val name: String,
    val url: String,
    val iconUrl: String? = null,
    val description: String? = null,
    val allowUnverifiedManualInstalls: Boolean = false,
)

/**
 * Desktop implementation of [RepositoryManager] targeting Windows and Linux platforms.
 * Manages repository manifest fetching, plugin list parsing, file downloading,
 * SHA-256 checksum verification, dynamic classloader loading, atomic updates, and disk persistence.
 */
class DesktopRepositoryManager(
    private val pluginLoader: IPluginLoader = DesktopPluginLoader(),
    private val configDir: File = PlatformPaths.configDir,
    private val pluginsDir: File = PlatformPaths.pluginsDir,
    private val cacheDir: File = PlatformPaths.cacheDir,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }
) : RepositoryManager {

    private val mutex = Mutex()
    private val pluginInstallMutex = Mutex()
    private val installedRepositories = ConcurrentHashMap<String, RepositoryInfo>()
    private val repoConfigFile = File(configDir, "repositories.json")
    private val providerSettings by lazy {
        DesktopProviderSettings(File(configDir, "provider-settings"), ::writeAtomically)
    }

    companion object {
        fun normalizeUrl(url: String): String {
            val trimmed = url.trim()
            return if (trimmed.startsWith("cloudstreamrepo://")) {
                "https://" + trimmed.removePrefix("cloudstreamrepo://")
            } else if (trimmed.startsWith("https://cs.repo/?")) {
                "https://" + trimmed.removePrefix("https://cs.repo/?")
            } else {
                trimmed
            }
        }

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { fis ->
                val buf = ByteArray(8192)
                var read = fis.read(buf)
                while (read != -1) {
                    digest.update(buf, 0, read)
                    read = fis.read(buf)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        fun validateInternalName(internalName: String): String {
            if (internalName.isBlank()) {
                throw IllegalArgumentException("Plugin internalName cannot be blank.")
            }
            if (internalName != internalName.trim() || internalName.endsWith(" ") || internalName.endsWith(".")) {
                throw IllegalArgumentException("Plugin internalName cannot have leading/trailing whitespace or end with a period.")
            }
            val trimmed = internalName.trim()
            // Reject path traversal and path separators
            if (trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("..")) {
                throw IllegalArgumentException("Plugin internalName contains forbidden path separators or traversal sequences.")
            }
            // Reject absolute paths (POSIX root, Windows drive letters C:, UNC paths)
            if (trimmed.startsWith("/") || trimmed.startsWith("\\") || (trimmed.length >= 2 && trimmed[1] == ':')) {
                throw IllegalArgumentException("Plugin internalName cannot be an absolute path.")
            }
            // Reject Windows reserved characters: < > : " / \ | ? * and ASCII control characters
            val illegalChars = setOf('<', '>', ':', '"', '/', '\\', '|', '?', '*', '\u0000')
            if (trimmed.any { it in illegalChars || it.code < 32 }) {
                throw IllegalArgumentException("Plugin internalName contains invalid filename characters.")
            }
            // Reject Windows reserved device names (e.g. CON, PRN, AUX, NUL, COM1..9, LPT1..9)
            val baseUpper = trimmed.substringBefore('.').uppercase()
            val reservedNames = setOf(
                "CON", "PRN", "AUX", "NUL",
                "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
                "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
            )
            if (baseUpper in reservedNames) {
                throw IllegalArgumentException("Plugin internalName is a reserved device name.")
            }
            return trimmed
        }

        fun createPluginTempFile(internalName: String, cacheDir: File): File {
            val safePart = internalName.filter { it.isLetterOrDigit() }.ifEmpty { "pkg" }
            val prefix = "cs_pkg_${safePart}_".take(24)
            cacheDir.mkdirs()
            return File.createTempFile(prefix, ".tmp", cacheDir)
        }

        private fun packagePath(url: String): String = url.substringBefore('#').substringBefore('?')

        fun redactRepositoryUrl(url: String): String =
            normalizeUrl(url).toHttpUrlOrNull()?.redact() ?: "Repository address hidden"

        fun detectCompatibility(sitePlugin: SitePlugin): CompatibilityResult {
            val jarUrl = sitePlugin.jarUrl?.trim()
            val rawUrl = sitePlugin.url.trim()

            // 0. Validate internalName against dangerous path traversal or illegal characters
            val rawInternalName = sitePlugin.internalName.ifBlank { sitePlugin.name.trim() }
            val validatedName = runCatching { validateInternalName(rawInternalName) }.getOrNull()
            if (validatedName == null) {
                return CompatibilityResult(
                    compatibility = com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility.Invalid,
                    downloadUrl = null,
                    hash = null,
                    size = null,
                    reason = "Invalid or dangerous plugin internal name"
                )
            }

            // 1. Valid jarUrl explicitly provided in manifest (produced by isCrossPlatform = true)
            if (jarUrl != null && packagePath(jarUrl).endsWith(".jar", ignoreCase = true)) {
                return CompatibilityResult(
                    compatibility = com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility.DesktopCompatible,
                    downloadUrl = jarUrl,
                    hash = sitePlugin.jarHash,
                    size = sitePlugin.jarFileSize,
                    reason = "Native Desktop JVM package available"
                )
            }

            // 2. Primary url is directly a .jar
            if (packagePath(rawUrl).endsWith(".jar", ignoreCase = true)) {
                return CompatibilityResult(
                    compatibility = com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility.DesktopCompatible,
                    downloadUrl = rawUrl,
                    hash = sitePlugin.fileHash,
                    size = sitePlugin.fileSize,
                    reason = "Native Desktop JVM package available"
                )
            }

            // 3. Android .cs3 or .zip package (Dalvik DEX bytecode)
            if (packagePath(rawUrl).let { it.endsWith(".cs3", ignoreCase = true) || it.endsWith(".zip", ignoreCase = true) }) {
                return CompatibilityResult(
                    compatibility = com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility.AndroidOnly,
                    downloadUrl = null,
                    hash = null,
                    size = null,
                    reason = "Android package (.cs3 Dalvik DEX). Maintainer has not published a Desktop JVM .jar."
                )
            }

            // 4. Malformed or unrecognized package
            return CompatibilityResult(
                compatibility = com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility.Invalid,
                downloadUrl = null,
                hash = null,
                size = null,
                reason = "Unsupported or malformed package URL"
            )
        }
    }

    data class CompatibilityResult(
        val compatibility: com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility,
        val downloadUrl: String?,
        val hash: String?,
        val size: Long?,
        val reason: String?
    )

    init {
        cleanupStaleTempFiles()
        loadPersistedRepositories()
        registerBuiltinProviders()
        loadInstalledPlugins()
    }

    private fun cleanupStaleTempFiles() {
        try {
            if (!cacheDir.exists()) return
            val prefix = "cs_pkg_"
            val now = System.currentTimeMillis()
            val staleThreshold = TimeUnit.HOURS.toMillis(1)
            cacheDir.listFiles { _, name -> name.startsWith(prefix) && name.endsWith(".tmp") }?.forEach { f ->
                if (now - f.lastModified() > staleThreshold) {
                    f.delete()
                }
            }
        } catch (_: Throwable) {}
    }

    private fun loadPersistedRepositories() {
        if (repoConfigFile.exists()) {
            try {
                val text = repoConfigFile.readText()
                val list = json.decodeFromString<List<StoredRepository>>(text)
                for (repo in list) {
                    installedRepositories[repo.url] = RepositoryInfo(
                        iconUrl = repo.iconUrl,
                        name = repo.name,
                        url = repo.url,
                        description = repo.description,
                        allowUnverifiedManualInstalls = repo.allowUnverifiedManualInstalls,
                    )
                }
                println("[DesktopRepositoryManager] Loaded ${list.size} repositories from ${repoConfigFile.absolutePath}")
            } catch (t: Throwable) {
                println("[DesktopRepositoryManager] Failed to load repositories.json: ${t.javaClass.simpleName}")
            }
        }

        // Genuine empty-core architecture: if no repositories configured, start with empty catalog
        // Do NOT silently inject third-party repositories on first run.
    }

    private fun persistRepositories(repositories: Collection<RepositoryInfo>) {
        val list = repositories.map {
            StoredRepository(it.name, it.url, it.iconUrl, it.description, it.allowUnverifiedManualInstalls)
        }
        val text = json.encodeToString(kotlinx.serialization.builtins.ListSerializer(StoredRepository.serializer()), list)
        try {
            writeAtomically(repoConfigFile, text)
        } catch (_: IOException) {
            throw IOException("Could not save repository settings")
        }
    }

    private fun storeRepository(repository: RepositoryInfo): RepositoryInfo {
        val current = installedRepositories[repository.url]
        val merged = repository.copy(allowUnverifiedManualInstalls = current?.allowUnverifiedManualInstalls == true)
        if (merged != current) {
            persistRepositories(installedRepositories.values.filterNot { it.url == merged.url } + merged)
            installedRepositories[merged.url] = merged
        }
        return merged
    }

    private fun writeAtomically(target: File, text: String) {
        target.parentFile.mkdirs()
        val temporary = Files.createTempFile(target.parentFile.toPath(), "cs-settings-", ".tmp")
        try {
            Files.writeString(temporary, text)
            try {
                Files.move(temporary, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
    }

    private fun checksumFile(packageFile: File) =
        File(File(configDir, "installed-package-checksums"), "${packageFile.name}.sha256")

    private fun readInstalledChecksum(packageFile: File): String? {
        val path = checksumFile(packageFile).toPath()
        return runCatching {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) != 64L) null
            else Files.readString(path).takeIf { it.matches(Regex("[0-9a-f]{64}")) }
        }.getOrNull()
    }

    override fun isInstalledPackageVerified(location: String): Boolean {
        val file = File(location)
        return runCatching {
            file.canonicalFile.parentFile == pluginsDir.canonicalFile &&
                readInstalledChecksum(file)?.let { it == sha256Hex(file) } == true
        }.getOrDefault(false)
    }

    private fun settingsOriginFile(file: File) =
        File(configDir, "provider-settings-origin/${file.name}.txt")

    private fun settingsOrigin(file: File): String? = runCatching {
        val record = settingsOriginFile(file)
        if (record.length() != 129L) return@runCatching null
        val (digest, origin) = record.readText().split(' ', limit = 2)
        origin.takeIf { it.matches(Regex("[0-9a-f]{64}")) && digest == sha256Hex(file) }
    }.getOrNull()

    private fun settingsIdentity(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private suspend fun activatePlugin(file: File, origin: String? = null): LoadedPlugin {
        val loader = pluginLoader as? DesktopPluginLoader ?: return pluginLoader.loadPlugin(file).getOrThrow()
        return loader.loadPlugin(file) { plugin ->
            val packageDigest by lazy { sha256Hex(file) }
            val provider = plugin as? com.lagradost.cloudstream3.plugins.ProviderSettings
            val hasAccount = YoutubeAccountSettings.matches(plugin.javaClass.name) { packageDigest }
            if (provider == null && !hasAccount) return@loadPlugin null
            val owner = origin ?: settingsOrigin(file) ?: "local-$packageDigest"
            val identity = settingsIdentity("$owner/${file.name}/${plugin.javaClass.name}")
            val capability = provider ?: YoutubeAccountSettings.open(configDir, owner, identity)
            try {
                providerSettings.attach(capability, identity).also {
                    if (it == null) (capability as? YoutubeAccountSettings)?.close()
                }
            } catch (failure: Throwable) {
                (capability as? YoutubeAccountSettings)?.close()
                throw failure
            }
        }.getOrThrow()
    }

    fun settingsPanel(path: String?): DesktopProviderSettings.Panel? =
        path?.let { (pluginLoader as? DesktopPluginLoader)?.settingsPanel(it) }

    suspend fun readSettings(path: String, panel: DesktopProviderSettings.Panel): DesktopProviderSettings.State? =
        (pluginLoader as? DesktopPluginLoader)?.withSettings(path, panel) { providerSettings.snapshot(panel) }

    suspend fun saveSettings(path: String, panel: DesktopProviderSettings.Panel, values: Map<String, Map<String, String>>): Boolean =
        (pluginLoader as? DesktopPluginLoader)?.withSettings(path, panel) { providerSettings.save(panel, values) } != null

    suspend fun runSettingsAction(path: String, panel: DesktopProviderSettings.Panel, section: String, action: String): Boolean =
        (pluginLoader as? DesktopPluginLoader)?.withSettings(path, panel) { providerSettings.action(panel, section, action) } != null

    fun registerBuiltinProviders() {
        if (System.getenv("CLOUDSTREAM_TMDB_API_KEY").isNullOrBlank()) return
        try {
            com.lagradost.cloudstream3.APIHolder.allProviders.withLock {
                val existingTmdb = com.lagradost.cloudstream3.APIHolder.allProviders.firstOrNull {
                    it is com.lagradost.cloudstream3.metaproviders.TmdbProvider || it.name == "TMDB"
                }
                if (existingTmdb == null) {
                    val tmdb = object : com.lagradost.cloudstream3.metaproviders.TmdbProvider() {
                        override val useMetaLoadResponse = true
                    }.apply {
                        name = "TMDB"
                    }
                    com.lagradost.cloudstream3.APIHolder.allProviders.add(tmdb)
                    com.lagradost.cloudstream3.APIHolder.addPluginMapping(tmdb)
                    println("[DesktopRepositoryManager] Registered built-in TMDB provider with name TMDB")
                } else {
                    if (existingTmdb.name != "TMDB") {
                        existingTmdb.name = "TMDB"
                    }
                    val hasMapping = com.lagradost.cloudstream3.APIHolder.apis.any { it == existingTmdb }
                    if (!hasMapping) {
                        com.lagradost.cloudstream3.APIHolder.addPluginMapping(existingTmdb)
                    }
                }
            }
            PluginEventManager.notifyPluginsChanged()
        } catch (t: Throwable) {
            println("[DesktopRepositoryManager] Failed to register built-in TMDB provider: ${t.javaClass.simpleName}")
        }
    }

    fun loadInstalledPlugins() {
        pluginsDir.mkdirs()
        val files = pluginsDir.listFiles { _, name -> name.endsWith(".jar") } ?: return
        for (file in files) {
            try {
                val loaded = kotlinx.coroutines.runBlocking {
                    activatePlugin(file)
                }
                println("[DesktopRepositoryManager] Loaded installed plugin: ${file.name} (Plugin: ${loaded.manifest.name})")
            } catch (t: Throwable) {
                println("[DesktopRepositoryManager] Failed to load installed plugin ${file.name}: ${t.javaClass.simpleName}")
            }
        }
    }

    override fun getRepositories(): List<RepositoryInfo> {
        return installedRepositories.values.toList()
    }

    override suspend fun getPlugins(
        repository: RepositoryInfo,
        repositoryUuid: Uuid
    ): Pair<RepositoryInfo, List<Plugin>> = withContext(Dispatchers.IO) {
        val targetUrl = normalizeUrl(repository.url)
        println("[DesktopRepositoryManager] Fetching repository")
        val parsedRepo = try {
            val response = app.get(targetUrl, cacheTime = 10, cacheUnit = TimeUnit.MINUTES).text
            json.decodeFromString<Repository>(response)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw IOException("Could not fetch or parse the repository manifest")
        }

        val fetchedInfo = RepositoryInfo(
            name = parsedRepo.name.ifBlank { repository.name },
            url = repository.url,
            iconUrl = parsedRepo.iconUrl ?: repository.iconUrl,
            description = parsedRepo.description ?: repository.description
        )
        val updatedInfo = mutex.withLock { storeRepository(fetchedInfo) }

        val pluginsList = mutableListOf<Plugin>()

        for (pluginListUrl in parsedRepo.pluginLists) {
            try {
                val listUrl = if (pluginListUrl.startsWith("http")) pluginListUrl else {
                    // Resolve relative URL against repository URL base
                    val baseUrl = packagePath(targetUrl).substringBeforeLast("/")
                    "$baseUrl/$pluginListUrl"
                }
                println("[DesktopRepositoryManager] Fetching plugin list")
                val pluginListResponse = app.get(listUrl, cacheTime = 10, cacheUnit = TimeUnit.MINUTES).text
                val sitePlugins = json.decodeFromString<List<SitePlugin>>(pluginListResponse)

                for (sitePlugin in sitePlugins) {
                    val rawInternalName = sitePlugin.internalName.ifBlank { sitePlugin.name.trim() }
                    val validName = runCatching { validateInternalName(rawInternalName) }.getOrNull()
                    val safeInternalName = validName ?: rawInternalName
                    val name = sitePlugin.name.ifBlank { safeInternalName }

                    val compatibilityResult = detectCompatibility(sitePlugin)
                    val localTargetFile = validName?.let { File(pluginsDir, "$it.jar") }
                        ?.takeIf { it.isFile && it.canonicalFile.parentFile == pluginsDir.canonicalFile }

                    val installedVersion = if (localTargetFile != null) {
                        (pluginLoader as? DesktopPluginLoader)?.readPluginVersion(localTargetFile) ?: 1
                    } else null

                    val hasUpdate = installedVersion != null && sitePlugin.version > installedVersion

                    val mappedTvTypes = sitePlugin.tvTypes?.mapNotNull { typeStr ->
                        runCatching { TvType.valueOf(typeStr) }.getOrNull()
                    } ?: emptyList()

                    val rawHash = compatibilityResult.hash
                    val parsedDigest = DigestPair.parse(rawHash)

                    val resolvedDownloadUrl = compatibilityResult.downloadUrl?.let { dUrl ->
                        if (dUrl.startsWith("http://", ignoreCase = true) || dUrl.startsWith("https://", ignoreCase = true)) {
                            dUrl
                        } else {
                            val baseListDir = packagePath(listUrl).substringBeforeLast("/")
                            "$baseListDir/${dUrl.removePrefix("/")}"
                        }
                    }

                    val plugin = Plugin(
                        info = PluginInfo(
                            name = name,
                            internalName = safeInternalName,
                            version = sitePlugin.version,
                            tvTypes = mappedTvTypes.toPersistentList(),
                            authors = sitePlugin.authors.toPersistentList(),
                            status = sitePlugin.status,
                            iconUrl = sitePlugin.iconUrl,
                            language = sitePlugin.language,
                            description = sitePlugin.description,
                            repositoryUrl = sitePlugin.repositoryUrl ?: repository.url,
                            repositoryName = updatedInfo.name,
                            compatibility = compatibilityResult.compatibility,
                            compatibilityReason = compatibilityResult.reason,
                            installedVersion = installedVersion,
                            hasUpdate = hasUpdate,
                            installedChecksumVerified = localTargetFile?.let { isInstalledPackageVerified(it.path) } == true,
                        ),
                        source = if (resolvedDownloadUrl != null) {
                            PluginDownloadSource(
                                size = compatibilityResult.size,
                                internalName = safeInternalName,
                                pluginUrl = resolvedDownloadUrl,
                                repositoryUrl = repository.url,
                                digest = parsedDigest,
                                rawHash = rawHash,
                            )
                        } else null,
                        status = PluginStatus.Idle,
                        downloadLocation = localTargetFile?.absolutePath,
                        repository = repositoryUuid
                    )
                    pluginsList.add(plugin)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Exception) {
                println("[DesktopRepositoryManager] Error fetching plugin list (${t.javaClass.simpleName})")
            }
        }

        updatedInfo to pluginsList
    }

    override fun getLocalPlugins(localUuid: Uuid): List<Plugin> {
        val files = pluginsDir.listFiles { _, name -> name.endsWith(".jar") || name.endsWith(".cs3") }
            ?: return emptyList()

        return files.map { file ->
            val baseName = file.nameWithoutExtension
            val isJar = file.name.endsWith(".jar", ignoreCase = true)
            val version = if (isJar) {
                (pluginLoader as? DesktopPluginLoader)?.readPluginVersion(file) ?: 1
            } else 1

            Plugin(
                info = PluginInfo(
                    name = baseName,
                    internalName = baseName,
                    version = version,
                    tvTypes = emptyList<TvType>().toPersistentList(),
                    authors = emptyList<String>().toPersistentList(),
                    status = 1,
                    iconUrl = null,
                    language = null,
                    description = "Local extension plugin from ${file.name}",
                    repositoryUrl = null,
                    repositoryName = "Local Storage",
                    compatibility = if (isJar) com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility.DesktopCompatible
                        else com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility.AndroidOnly,
                    compatibilityReason = if (isJar) "Local JVM package" else "Local Android DEX package",
                    installedVersion = version,
                    hasUpdate = false,
                    installedChecksumVerified = isJar && isInstalledPackageVerified(file.path),
                ),
                source = null,
                status = PluginStatus.Idle,
                downloadLocation = file.absolutePath,
                repository = localUuid
            )
        }
    }

    override suspend fun downloadPlugin(
        source: PluginDownloadSource,
        downloadProgress: (Long, Long?) -> Unit,
    ): String = installPackage(source, confirmedUnverified = false, downloadProgress)

    override suspend fun downloadUnverifiedPlugin(
        source: PluginDownloadSource,
        downloadProgress: (Long, Long?) -> Unit,
    ): String {
        require(source.integrity == PackageIntegrity.Missing) {
            "A checksum exception applies only when the feed omits a checksum."
        }
        return installPackage(source, confirmedUnverified = true, downloadProgress)
    }

    private fun checkUnverifiedPermission(source: PluginDownloadSource, confirmedUnverified: Boolean) {
        require(confirmedUnverified && installedRepositories[source.repositoryUrl]?.allowUnverifiedManualInstalls == true) {
            "A JVM SHA-256 checksum is required. Legacy installs need a repository exception and manual confirmation."
        }
    }

    private suspend fun installPackage(
        source: PluginDownloadSource,
        confirmedUnverified: Boolean,
        downloadProgress: (Long, Long?) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        val packageUrl = source.pluginUrl.toHttpUrlOrNull()
        require(packageUrl != null && packageUrl.encodedPath.endsWith(".jar", ignoreCase = true)) {
            "Refusing to download non-JVM package on Desktop."
        }

        val safeInternalName = validateInternalName(source.internalName)
        val expectedChecksum = when (source.integrity) {
            PackageIntegrity.Invalid -> throw IllegalArgumentException(
                "Repository digest is invalid or malformed. Refusing to install JVM package."
            )
            PackageIntegrity.Missing -> {
                checkUnverifiedPermission(source, confirmedUnverified)
                null
            }
            PackageIntegrity.Advertised -> requireNotNull(source.digest).digest.joinToString("") { "%02x".format(it) }
        }

        pluginsDir.mkdirs()
        cacheDir.mkdirs()

        val targetFile = File(pluginsDir, "$safeInternalName.jar")
        val canonicalPluginsDir = pluginsDir.canonicalFile
        if (targetFile.canonicalFile.parentFile != canonicalPluginsDir) {
            throw SecurityException("Path traversal detected: target file '${targetFile.canonicalFile}' escapes plugins directory '$canonicalPluginsDir'")
        }

        val backupFile = File(pluginsDir, "$safeInternalName.jar.bak")
        if (backupFile.canonicalFile.parentFile != canonicalPluginsDir) {
            throw SecurityException("Path traversal detected: backup file '${backupFile.canonicalFile}' escapes plugins directory '$canonicalPluginsDir'")
        }

        // Ensure temp file prefix is at least 3 characters and free of path separators
        val tempFile = createPluginTempFile(safeInternalName, cacheDir)
        if (tempFile.canonicalFile.parentFile != cacheDir.canonicalFile) {
            throw SecurityException("Path traversal detected: temp file '${tempFile.canonicalFile}' escapes cache directory '${cacheDir.canonicalFile}'")
        }

        println("[DesktopRepositoryManager] Downloading JVM package")

        try {
            val response = try {
                app.get(packageUrl.toString())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw IOException("Could not download the JVM package")
            }
            if (!response.isSuccessful) {
                response.okhttpResponse.close()
                throw IOException("JVM package request returned HTTP ${response.code}")
            }
            val body = response.body
            val contentLength = body.contentLength()

            try {
                tempFile.outputStream().use { fos ->
                    body.byteStream().use { fis ->
                        val buffer = ByteArray(8192)
                        var bytesRead: Int
                        var totalRead = 0L
                        while (fis.read(buffer).also { bytesRead = it } != -1) {
                            fos.write(buffer, 0, bytesRead)
                            totalRead += bytesRead
                            downloadProgress(totalRead, if (contentLength > 0) contentLength else null)
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                throw IOException("Could not read the JVM package")
            }

            if (expectedChecksum != null) {
                check(sha256Hex(tempFile) == expectedChecksum) {
                    "Extension digest mismatch. Refusing to install JVM package."
                }
            }

            // Pre-flight check: ensure archive contains valid JVM bytecode and NOT Dalvik DEX
            var hasClassFiles = false
            var hasDexFiles = false
            java.util.zip.ZipFile(tempFile).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.name.endsWith(".class")) hasClassFiles = true
                    if (entry.name.endsWith(".dex")) hasDexFiles = true
                }
            }
            if (hasDexFiles && !hasClassFiles) {
                tempFile.delete()
                throw IllegalArgumentException("Refusing to install Android Dalvik DEX package on Desktop.")
            }
            if (!hasClassFiles) {
                tempFile.delete()
                throw IllegalArgumentException("Archive contains no JVM .class files.")
            }

            pluginInstallMutex.withLock {
                if (expectedChecksum == null) checkUnverifiedPermission(source, confirmedUnverified)
                // If target file already exists, backup before replacing (atomic update with rollback support)
                val isUpdate = targetFile.exists()
                val previousVersion = if (isUpdate) {
                    (pluginLoader as? DesktopPluginLoader)?.readPluginVersion(targetFile)
                } else null

                if (isUpdate) targetFile.copyTo(backupFile, overwrite = true)
                val marker = checksumFile(targetFile)
                val previousChecksum = readInstalledChecksum(targetFile)
                Files.deleteIfExists(marker.toPath())

                try {
                    if (isUpdate) {
                        pluginLoader.unloadPlugin(targetFile.absolutePath)
                        check(targetFile.delete()) { "Could not replace the installed JVM package" }
                    }
                    if (!tempFile.renameTo(targetFile)) tempFile.copyTo(targetFile, overwrite = true)

                    val newVersion = (pluginLoader as? DesktopPluginLoader)?.readPluginVersion(targetFile)
                    println("[DesktopRepositoryManager] Activating JVM package v$newVersion (previous: v$previousVersion)")
                    val origin = settingsIdentity(source.repositoryUrl)
                    activatePlugin(targetFile, origin)
                    if (settingsPanel(targetFile.absolutePath) != null) {
                        writeAtomically(settingsOriginFile(targetFile), "${sha256Hex(targetFile)} $origin")
                    }
                } catch (t: Throwable) {
                    println("[DesktopRepositoryManager] Package activation failed (${t.javaClass.simpleName})")
                    if (isUpdate) {
                        val restored = withContext(NonCancellable) {
                            runCatching {
                                pluginLoader.unloadPlugin(targetFile.absolutePath)
                                backupFile.copyTo(targetFile, overwrite = true)
                                activatePlugin(targetFile)
                            }.isSuccess
                        }
                        if (restored) {
                            backupFile.delete()
                            if (previousChecksum != null) runCatching { writeAtomically(marker, previousChecksum) }
                        }
                    } else {
                        withContext(NonCancellable) { pluginLoader.unloadPlugin(targetFile.absolutePath) }
                        targetFile.delete()
                    }
                    if (t is CancellationException) throw t
                    throw IllegalStateException("Failed to load plugin bytecode after installation")
                }
                if (isUpdate) backupFile.delete()
                if (expectedChecksum != null) runCatching { writeAtomically(marker, expectedChecksum) }
            }

            println("[DesktopRepositoryManager] Extension successfully loaded: ${targetFile.name}")
            targetFile.absolutePath
        } finally {
            tempFile.delete()
        }
    }

    override suspend fun deletePlugin(location: String) = withContext(Dispatchers.IO) {
        pluginInstallMutex.withLock {
            val file = File(location)
            if (file.canonicalFile.parentFile != pluginsDir.canonicalFile) {
                throw SecurityException("Refusing to delete file outside plugins directory")
            }
            val loader = pluginLoader as? DesktopPluginLoader
            val panel = loader?.settingsPanel(location)
            if (panel != null) loader.withSettings(location, panel) {
                (panel.plugin as? YoutubeAccountSettings)?.remove()
            }
            pluginLoader.unloadPlugin(location)
            Files.deleteIfExists(file.toPath())
            Files.deleteIfExists(checksumFile(file).toPath())
            Files.deleteIfExists(settingsOriginFile(file).toPath())
            Files.deleteIfExists(File("$location.bak").toPath())
            Unit
        }
    }

    override suspend fun deleteRepository(repository: RepositoryInfo) = withContext(Dispatchers.IO) {
        pluginInstallMutex.withLock {
            mutex.withLock {
                persistRepositories(installedRepositories.values.filterNot { it.url == repository.url })
                installedRepositories.remove(repository.url)
                Unit
            }
        }
    }

    override suspend fun setUnverifiedManualInstalls(repositoryUrl: String, allowed: Boolean): RepositoryInfo =
        withContext(Dispatchers.IO) {
            pluginInstallMutex.withLock {
                mutex.withLock {
                    val current = installedRepositories[repositoryUrl]
                        ?: throw IllegalArgumentException("Repository is no longer configured")
                    val updated = current.copy(allowUnverifiedManualInstalls = allowed)
                    persistRepositories(installedRepositories.values.filterNot { it.url == repositoryUrl } + updated)
                    installedRepositories[repositoryUrl] = updated
                    updated
                }
            }
        }

    override suspend fun updateRepositoryInfo(repository: RepositoryInfo) {
        withContext(Dispatchers.IO) { mutex.withLock { storeRepository(repository) } }
    }
}
