package com.lagradost.cloudstream4.player

import com.lagradost.cloudstream3.plugins.ManagedDashManifest
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import android.webkit.CookieManager
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.player.ipc.IMpvIpcClient
import com.lagradost.cloudstream4.player.ipc.IMpvIpcTransport
import com.lagradost.cloudstream4.player.ipc.MpvIpcClient
import com.lagradost.cloudstream4.player.ipc.MpvIpcConnectionState
import com.lagradost.cloudstream4.player.ipc.MpvPlaybackProgress
import com.lagradost.cloudstream4.player.ipc.WindowsNamedPipeTransport
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import com.lagradost.cloudstream4.storage.PlatformPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.awt.Desktop
import java.io.File
import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Interface dedicated strictly to external player launching.
 * Follows clean interface separation: does not expose mock playback controls
 * (such as seek, pause, volume) that external processes cannot provide.
 */
interface IExternalPlayerLauncher {
    val state: StateFlow<ExternalPlayerLaunchState>
    val currentProcess: Process?
    val config: StateFlow<ExternalPlayerConfig>

    fun updateConfig(newConfig: ExternalPlayerConfig)
    fun detectExecutable(type: ExternalPlayerType): File?
    suspend fun launch(item: MediaItem): ExternalPlayerLaunchResult
    suspend fun launchLocalFile(file: File, title: String? = null): ExternalPlayerLaunchResult
    fun stop()
}

/**
 * Robust Windows 10 x64 External Player Integration Manager.
 * Handles executable detection, discrete ProcessBuilder argument construction,
 * subtitle downloading, sensitive header redaction, and process lifecycle monitoring.
 */
class ExternalPlayerManager(
    private val preferenceStore: JsonPreferenceStore,
    private val libraryManager: DesktopLibraryManager? = null,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default),
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    },
    internal val transportFactory: () -> IMpvIpcTransport = { WindowsNamedPipeTransport() }
) : IExternalPlayerLauncher {

    private val _state = MutableStateFlow(ExternalPlayerLaunchState.IDLE)
    override val state: StateFlow<ExternalPlayerLaunchState> = _state.asStateFlow()

    private val _config: MutableStateFlow<ExternalPlayerConfig>
    override val config: StateFlow<ExternalPlayerConfig>

    private var _currentProcess: Process? = null
    override val currentProcess: Process? get() = _currentProcess

    private val _currentIpcProgress = MutableStateFlow<MpvPlaybackProgress?>(null)
    val currentIpcProgress: StateFlow<MpvPlaybackProgress?> = _currentIpcProgress.asStateFlow()

    var onProgressUpdate: (suspend (MediaItem, MpvPlaybackProgress) -> Unit)? = null

    var subtitleCacheManager: SubtitleCacheManager = SubtitleCacheManager(
        cacheDir = File(PlatformPaths.cacheDir, "subtitles")
    )
    private var currentActiveSubtitleFile: File? = null

    private val sessionCounter = AtomicLong(0L)
    val currentSessionId: Long get() = sessionCounter.get()
    internal var currentIpcClient: IMpvIpcClient? = null
    private val ipcLock = Any()

    internal var openRelay: (String, Map<String, String>, (String) -> String) -> ProgressivePlaybackRelay =
        { url, headers, cookies -> ProgressivePlaybackRelay.open(url, headers, cookies) }
    internal var openHlsRelay: (String, Map<String, String>) -> ProgressivePlaybackRelay =
        { url, headers -> ProgressivePlaybackRelay.openHls(url, headers) }
    private val closed = AtomicBoolean()
    private val relaySessions = ConcurrentHashMap<Process, Closeable>()
    private val dashLock = Any()
    private var dashEpoch = 0L
    internal var openDashManifest: (String) -> DashManifestSession = { DashManifestSession(it) }

    init {
        val savedRaw = preferenceStore.getString(ExternalPlayerConfig.PREF_KEY, "").get()
        val initialConfig = if (savedRaw.isNotBlank()) {
            runCatching { json.decodeFromString<ExternalPlayerConfig>(savedRaw) }
                .getOrElse { ExternalPlayerConfig() }
        } else {
            ExternalPlayerConfig()
        }
        _config = MutableStateFlow(initialConfig)
        config = _config.asStateFlow()
    }

    override fun updateConfig(newConfig: ExternalPlayerConfig) {
        _config.value = newConfig
        val rawJson = json.encodeToString(ExternalPlayerConfig.serializer(), newConfig)
        preferenceStore.getString(ExternalPlayerConfig.PREF_KEY, "").set(rawJson)
    }

    /**
     * Resolves the executable for the given player type on Windows 10 x64.
     * Scans distinct candidate paths for mpv.net, standard MPV, VLC, and custom paths.
     */
    override fun detectExecutable(type: ExternalPlayerType): File? {
        val userHome = System.getProperty("user.home", ".")
        val localAppData = System.getenv("LOCALAPPDATA") ?: "$userHome/AppData/Local"
        val programFiles = System.getenv("ProgramFiles") ?: "C:\\Program Files"
        val programFilesX86 = System.getenv("ProgramFiles(x86)") ?: "C:\\Program Files (x86)"
        val programData = System.getenv("ProgramData") ?: "C:\\ProgramData"

        val candidatePaths = when (type) {
            ExternalPlayerType.SYSTEM_DEFAULT -> emptyList()

            ExternalPlayerType.MPV_NET -> listOf(
                File("$localAppData\\Programs\\mpv.net\\mpvnet.exe"),
                File("$userHome\\AppData\\Local\\Programs\\mpv.net\\mpvnet.exe"),
                File("$programFiles\\mpv.net\\mpvnet.exe"),
                File("$programFilesX86\\mpv.net\\mpvnet.exe"),
                File("$userHome\\scoop\\apps\\mpv.net\\current\\mpvnet.exe"),
                File("$programData\\chocolatey\\bin\\mpvnet.exe"),
                File("C:\\Tools\\mpv.net\\mpvnet.exe")
            )

            ExternalPlayerType.MPV_ORIGINAL -> listOf(
                File("$programFiles\\mpv\\mpv.exe"),
                File("$programFilesX86\\mpv\\mpv.exe"),
                File("$localAppData\\Programs\\mpv\\mpv.exe"),
                File("$userHome\\AppData\\Local\\Programs\\mpv\\mpv.exe"),
                File("$userHome\\scoop\\apps\\mpv\\current\\mpv.exe"),
                File("$programData\\chocolatey\\bin\\mpv.exe"),
                File("C:\\Tools\\mpv\\mpv.exe")
            )

            ExternalPlayerType.VLC -> listOf(
                File("$programFiles\\VideoLAN\\VLC\\vlc.exe"),
                File("$programFilesX86\\VideoLAN\\VLC\\vlc.exe")
            )

            ExternalPlayerType.CUSTOM -> {
                val customPath = config.value.customExecutablePath
                if (customPath.isNotBlank()) {
                    listOf(File(customPath))
                } else {
                    emptyList()
                }
            }
        }

        // 1. Check known filesystem candidate locations
        for (candidate in candidatePaths) {
            if (candidate.exists() && candidate.isFile) {
                return candidate
            }
        }

        // 2. Fall back to scanning the system PATH environment variable
        if (type.executableName.isNotBlank()) {
            val pathDirs = System.getenv("PATH")?.split(File.pathSeparator) ?: emptyList()
            for (dir in pathDirs) {
                val candidate = File(dir, type.executableName)
                if (candidate.exists() && candidate.isFile) {
                    return candidate
                }
            }
        }

        return null
    }

    /**
     * Prepares and launches the external player with discrete ProcessBuilder arguments.
     */
    override suspend fun launch(item: MediaItem): ExternalPlayerLaunchResult = launch(item, null)

    suspend fun launch(item: MediaItem, format: ExtractorLinkType?): ExternalPlayerLaunchResult {
        val owned = AtomicReference<Process?>()
        val epoch = synchronized(dashLock) {
            if (ManagedDashManifest.isTicket(item.url)) ++dashEpoch else dashEpoch
        }
        try {
            return launchOnIo(item, format, epoch, owned)
        } catch (cancelled: CancellationException) {
            if (ManagedDashManifest.isTicket(item.url)) ManagedDashManifest.discard(item.url)
            owned.get()?.let { process ->
                relaySessions.remove(process)?.close()
                process.destroy()
            }
            throw cancelled
        }
    }

    private suspend fun launchOnIo(
        item: MediaItem,
        format: ExtractorLinkType?,
        epoch: Long,
        ownedDashProcess: AtomicReference<Process?>,
    ): ExternalPlayerLaunchResult = withContext(Dispatchers.IO) {
        val currentCfg = config.value
        val type = currentCfg.playerType
        if (closed.get()) return@withContext ExternalPlayerLaunchResult.Error(type, "Playback manager is closed.")
        val ticket = ManagedDashManifest.isTicket(item.url)
        if (ticket) {
            synchronized(dashLock) {
                if (dashEpoch != epoch) {
                    ManagedDashManifest.discard(item.url)
                    return@withContext ExternalPlayerLaunchResult.Error(type, "DASH playback was superseded or stopped.")
                }
                _state.value = ExternalPlayerLaunchState.PREPARING
            }
        } else _state.value = ExternalPlayerLaunchState.PREPARING
        val destination = if (ticket) null else parseValidHttpDestination(item.url)
        val leaf = destination?.normalizedUrl?.substringBefore('?')?.lowercase().orEmpty()
        val hls = format == ExtractorLinkType.M3U8 || leaf.endsWith(".m3u8") || leaf.endsWith(".m3u")
        val dash = ticket || format == ExtractorLinkType.DASH || leaf.endsWith(".mpd")
        if (ticket && type !in setOf(ExternalPlayerType.MPV_NET, ExternalPlayerType.MPV_ORIGINAL, ExternalPlayerType.VLC)) {
            _state.value = ExternalPlayerLaunchState.ERROR
            return@withContext ExternalPlayerLaunchResult.Error(type, "Choose mpv.net, mpv or VLC for this DASH source.")
        }
        val origin = if (currentCfg.passHttpHeaders && (format == ExtractorLinkType.VIDEO || hls || dash)) {
            try {
                ProgressivePlaybackRelay.playbackOrigin(item.headers)
            } catch (_: IllegalArgumentException) {
                _state.value = ExternalPlayerLaunchState.ERROR
                return@withContext ExternalPlayerLaunchResult.Error(type,
                    if (hls || dash) "Invalid playback Origin header." else "Invalid Origin header for progressive playback.")
            }
        } else null
        val authorization = item.header("Authorization")
        val session = if (currentCfg.passHttpHeaders && destination != null)
            WindowsWebViewSessionResolver.getCachedSession(destination.asciiHost) else null
        val jar = CookieManager.getInstance()
        val structured = if (currentCfg.passHttpHeaders && destination != null)
            jar.snapshotForPlayback(destination.asciiHost) else { _: String -> null }
        val explicit = if (currentCfg.passHttpHeaders) explicitPlaybackCookies(item) else linkedMapOf()
        val initialCookie = destination?.let { composeCookies(explicit, structured(it.normalizedUrl)) }.orEmpty()
        val adaptiveSession = currentCfg.passHttpHeaders && (hls || dash) && destination != null &&
            (jar.hasPlaybackCookies(destination.asciiHost) || !item.header("Cookie").isNullOrBlank())
        val requiresRelay = currentCfg.passHttpHeaders && (origin != null || initialCookie.isNotEmpty() ||
            !authorization.isNullOrBlank() || explicit.isNotEmpty() || adaptiveSession)
        val supportedHls = hls && !dash && destination?.scheme == "https" &&
            type in setOf(ExternalPlayerType.MPV_NET, ExternalPlayerType.MPV_ORIGINAL) &&
            item.header("Cookie").isNullOrBlank() && authorization.isNullOrBlank()
        if (requiresRelay && (destination == null || type == ExternalPlayerType.CUSTOM || type == ExternalPlayerType.SYSTEM_DEFAULT ||
                if (hls || dash) !supportedHls else format != null && format != ExtractorLinkType.VIDEO)
        ) {
            _state.value = ExternalPlayerLaunchState.ERROR
            return@withContext ExternalPlayerLaunchResult.Error(
                type, "Secure external streaming requires a supported progressive media source or clear HTTPS HLS with managed cookies."
            )
        }

        if (type == ExternalPlayerType.SYSTEM_DEFAULT) return@withContext launchSystemDefault(item)

        // Validate executable path
        val executableFile = if (currentCfg.playerType == ExternalPlayerType.CUSTOM) {
            val path = currentCfg.customExecutablePath.trim()
            if (path.isBlank()) {
                _state.value = ExternalPlayerLaunchState.ERROR
                return@withContext ExternalPlayerLaunchResult.Error(
                    currentCfg.playerType,
                    "Custom player executable path is not configured. Please select or enter a valid executable in Settings."
                )
            }
            val custom = File(path)
            if (!custom.exists() || !custom.isFile) {
                _state.value = ExternalPlayerLaunchState.ERROR
                return@withContext ExternalPlayerLaunchResult.Error(
                    currentCfg.playerType,
                    "Custom executable not found: '$path'"
                )
            }
            custom
        } else {
            val detected = detectExecutable(currentCfg.playerType)
            if (detected == null || !detected.exists() || !detected.isFile) {
                _state.value = ExternalPlayerLaunchState.ERROR
                return@withContext ExternalPlayerLaunchResult.Error(
                    currentCfg.playerType,
                    "${currentCfg.playerType.displayName} executable not found on system. Please select its location manually."
                )
            }
            detected
        }

        // Optional subtitle downloading
        var localSubtitlePath: String? = null
        if (!(requiresRelay && hls) && currentCfg.downloadSubtitles && item.subtitles.isNotEmpty()) {
            localSubtitlePath = prepareSubtitle(item)
        }

        // Generate dynamic IPC server pipe target if player type supports MPV JSON IPC
        val ipcTarget = if (isIpcSupported(currentCfg.playerType)) {
            generateIpcServerTarget()
        } else {
            null
        }

        var relay: ProgressivePlaybackRelay? = null
        var manifest: DashManifestSession? = null
        if (!ticket) _state.value = ExternalPlayerLaunchState.LAUNCHING
        return@withContext try {
            if (requiresRelay && destination != null) {
                val upstreamHeaders = mapOf(
                    "Origin" to origin,
                    "Authorization" to authorization,
                    "User-Agent" to (item.header("User-Agent") ?: session?.userAgent),
                    "Referer" to item.header("Referer")
                ).mapNotNull { (name, value) -> value?.takeIf { it.isNotBlank() }?.let { name to it } }.toMap()
                relay = if (hls) openHlsRelay(item.url, upstreamHeaders)
                    else openRelay(item.url, upstreamHeaders) { url -> composeCookies(explicit, structured(url)) }
            }
            if (ticket) {
                val xml = ManagedDashManifest.take(item.url) ?: run {
                    _state.value = ExternalPlayerLaunchState.ERROR
                    return@withContext ExternalPlayerLaunchResult.Error(type, "DASH source expired or was already used. Reload the sources.")
                }
                currentCoroutineContext().ensureActive()
                synchronized(dashLock) {
                    check(dashEpoch == epoch && !closed.get())
                    _state.value = ExternalPlayerLaunchState.LAUNCHING
                }
                manifest = openDashManifest(xml)
            }
            val playback = relay?.let { item.copy(url = it.url, headers = emptyMap(), title = null) }
                ?: manifest?.let { item.copy(url = it.url) } ?: item
            val playerConfig = if (relay != null) currentCfg.copy(passHttpHeaders = false) else currentCfg
            val baseTokens = buildExecutionTokens(executableFile, playerConfig, playback, localSubtitlePath, ipcTarget,
                substituteProviderHeaders = relay == null)
            val commandTokens = if (relay == null && manifest == null) baseTokens else when (type) {
                ExternalPlayerType.MPV_NET ->
                    baseTokens.take(1) + listOf("--process-instance=multi", "--no-ytdl") +
                        baseTokens.drop(1).filterNot { it.startsWith("--process-instance=") || it == "--ytdl" || it.startsWith("--ytdl=") }
                ExternalPlayerType.MPV_ORIGINAL ->
                    baseTokens.take(1) + "--no-ytdl" +
                        baseTokens.drop(1).filterNot { it == "--ytdl" || it.startsWith("--ytdl=") }
                ExternalPlayerType.VLC ->
                    baseTokens.take(1) + "--no-one-instance" + baseTokens.drop(1).filterNot { it == "--one-instance" }
                else -> baseTokens
            }
            if (relay == null && manifest == null) {
                val logTokens = commandTokens.map { it.replace(item.url, "[media URL]") }
                println(sanitizeCommandForLogging(executableFile.name, logTokens, item.headers))
            } else {
                println("[ExternalPlayerManager] Starting ${executableFile.name} through the local playback relay")
            }
            val builder = ProcessBuilder(commandTokens)
                .directory(executableFile.parentFile ?: PlatformPaths.appDir)
            if (relay != null) {
                builder.environment().keys.removeIf {
                    it.lowercase() in setOf("http_proxy", "https_proxy", "all_proxy", "no_proxy")
                }
                builder.environment()["NO_PROXY"] = "127.0.0.1"
                builder.environment()["no_proxy"] = "127.0.0.1"
            } else if (manifest != null) {
                val environment = builder.environment()
                val bypass = listOfNotNull(environment["no_proxy"], environment["NO_PROXY"], "127.0.0.1")
                    .filter(String::isNotBlank).distinct().joinToString(",")
                environment["NO_PROXY"] = bypass
                environment["no_proxy"] = bypass
            }
            val process = if (manifest != null) {
                currentCoroutineContext().ensureActive()
                synchronized(dashLock) {
                    check(dashEpoch == epoch && !closed.get())
                    builder.start().also(ownedDashProcess::set)
                }
            } else builder.start()
            val track = { resource: Closeable ->
                relaySessions[process] = resource
                process.onExit().thenRun { relaySessions.remove(process)?.close() }
            }
            val sessionId = if (manifest != null) {
                synchronized(dashLock) {
                    if (closed.get() || dashEpoch != epoch || !process.isAlive) {
                        process.destroy()
                        throw IllegalStateException("DASH playback was superseded or stopped")
                    }
                    relaySessions.entries.filter { it.value is DashManifestSession }.forEach { (owner, _) ->
                        relaySessions.remove(owner)?.close()
                        owner.destroy()
                    }
                    track(manifest)
                    _currentProcess = process
                    _state.value = ExternalPlayerLaunchState.LAUNCHED
                    _currentIpcProgress.value = null
                    sessionCounter.incrementAndGet()
                }
            } else {
                relay?.let { resource ->
                    track(resource)
                    if (closed.get()) {
                        relaySessions.remove(process)?.close()
                        process.destroy()
                        throw IllegalStateException("Playback manager is closed")
                    }
                }
                _currentProcess = process
                _state.value = ExternalPlayerLaunchState.LAUNCHED
                _currentIpcProgress.value = null
                sessionCounter.incrementAndGet()
            }

            // Asynchronously launch IPC session if supported
            if (ipcTarget != null) {
                scope.launch(Dispatchers.IO) {
                    startIpcSession(sessionId, ipcTarget, item, useMpvNetFullscreenBinding = type == ExternalPlayerType.MPV_NET)
                }
            }

            // Monitor process termination asynchronously
            scope.launch {
                try {
                    val exitCode = process.waitFor()
                    if (_currentProcess === process && _state.value == ExternalPlayerLaunchState.LAUNCHED) {
                        _state.value = ExternalPlayerLaunchState.IDLE
                    }
                    println("[ExternalPlayerManager] Player process '${executableFile.name}' exited with code $exitCode")
                } catch (_: InterruptedException) {
                    // Normal cancel
                } finally {
                    if (_currentProcess === process) {
                        sessionCounter.compareAndSet(sessionId, sessionId + 1)
                        currentActiveSubtitleFile?.let { subtitleCacheManager.markInactive(it) }
                        currentActiveSubtitleFile = null
                    }
                }
            }

            ExternalPlayerLaunchResult.Success(
                playerType = currentCfg.playerType,
                process = process,
                message = "Launched ${currentCfg.playerType.displayName} (${executableFile.name})"
            )
        } catch (t: Throwable) {
            relay?.close()
            manifest?.close()
            if (t is CancellationException) throw t
            if (ticket) {
                synchronized(dashLock) {
                    if (epoch == dashEpoch && !closed.get()) _state.value = ExternalPlayerLaunchState.ERROR
                }
            } else _state.value = ExternalPlayerLaunchState.ERROR
            ExternalPlayerLaunchResult.Error(
                playerType = currentCfg.playerType,
                message = if (ticket) "Managed DASH playback could not start."
                    else if (requiresRelay) "Secure playback could not start."
                    else "Failed to launch ${executableFile.name}: ${t.message}",
                cause = t.takeUnless { requiresRelay || ticket }
            )
        }
    }

    override suspend fun launchLocalFile(file: File, title: String?): ExternalPlayerLaunchResult {
        return launchLocalFile(file, title, null, null, null)
    }

    suspend fun launchLocalFile(
        file: File,
        title: String? = null,
        mediaId: String? = null,
        episodeKey: String? = null,
        apiName: String? = null
    ): ExternalPlayerLaunchResult {
        require(file.exists()) { "File does not exist: ${file.absolutePath}" }
        val mediaItem = MediaItem(
            url = file.absolutePath,
            title = title ?: file.nameWithoutExtension,
            headers = emptyMap(),
            subtitles = emptyList(),
            mediaId = mediaId,
            episodeKey = episodeKey,
            apiName = apiName
        )
        return launch(mediaItem)
    }

    private fun launchSystemDefault(item: MediaItem): ExternalPlayerLaunchResult {
        return try {
            _state.value = ExternalPlayerLaunchState.LAUNCHING
            var launchedViaDesktop = false

            val localFile = File(item.url)
            val isLocalFile = localFile.exists() && localFile.isFile

            if (isLocalFile) {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                    try {
                        Desktop.getDesktop().open(localFile)
                        launchedViaDesktop = true
                    } catch (t: Throwable) {
                        println("[ExternalPlayerManager] Desktop.open failed: ${t.message}. Falling back to explorer.")
                    }
                }
                if (!launchedViaDesktop) {
                    val process = ProcessBuilder("explorer.exe", localFile.absolutePath).start()
                    _currentProcess = process
                    launchedViaDesktop = true
                }
            } else {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    try {
                        Desktop.getDesktop().browse(URI.create(item.url))
                        launchedViaDesktop = true
                    } catch (t: Throwable) {
                        println("[ExternalPlayerManager] Desktop.browse failed: ${t.message}. Falling back to rundll32.")
                    }
                }

                if (!launchedViaDesktop) {
                    // Windows protocol handler fallback
                    val process = ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", item.url).start()
                    _currentProcess = process
                }
            }

            _state.value = ExternalPlayerLaunchState.LAUNCHED
            ExternalPlayerLaunchResult.Success(
                playerType = ExternalPlayerType.SYSTEM_DEFAULT,
                process = _currentProcess,
                message = if (isLocalFile) "Opened local media in default player" else "Opened in Windows default application"
            )
        } catch (t: Throwable) {
            _state.value = ExternalPlayerLaunchState.ERROR
            ExternalPlayerLaunchResult.Error(
                playerType = ExternalPlayerType.SYSTEM_DEFAULT,
                message = "Failed to launch system default player: ${t.message}",
                cause = t
            )
        }
    }

    private suspend fun prepareSubtitle(item: MediaItem): String? {
        if (item.subtitles.isEmpty()) return null

        val preferredLang = try {
            preferenceStore.getString("player_subtitles_language_key", "en").get()
        } catch (_: Throwable) {
            "en"
        }

        val sub = if (preferredLang.equals("all", ignoreCase = true)) {
            item.subtitles.firstOrNull()
        } else {
            item.subtitles.firstOrNull {
                it.language.equals(preferredLang, ignoreCase = true) ||
                it.name.contains(preferredLang, ignoreCase = true)
            } ?: item.subtitles.firstOrNull()
        } ?: return null
        val subUri = sub.uri ?: return null

        if (!subUri.startsWith("http://") && !subUri.startsWith("https://")) {
            // Already a local file
            val file = File(subUri)
            return if (file.exists()) file.absolutePath else null
        }

        return try {
            val safeTitle = (item.title ?: "stream").replace("[^a-zA-Z0-9.-]".toRegex(), "_")
            val cached = subtitleCacheManager.getCachedSubtitle(safeTitle, sub.id)
            if (cached != null) {
                subtitleCacheManager.markActive(cached)
                currentActiveSubtitleFile = cached
                return cached.absolutePath
            }

            val response = app.get(subUri)
            val subFile = subtitleCacheManager.saveSubtitle(safeTitle, sub.id, response.body.bytes())
            currentActiveSubtitleFile = subFile
            subtitleCacheManager.cleanCacheAsync(scope)
            println("[ExternalPlayerManager] Subtitle successfully cached at: ${subFile.name}")
            subFile.absolutePath
        } catch (t: Throwable) {
            // Non-fatal: do not abort video launch if subtitle download fails
            println("[ExternalPlayerManager] Failed to cache playback subtitle")
            null
        }
    }

    /**
     * Builds discrete execution tokens for ProcessBuilder.
     */
    internal fun buildExecutionTokens(
        executableFile: File,
        currentCfg: ExternalPlayerConfig,
        item: MediaItem,
        localSubtitlePath: String? = null,
        ipcPipeTarget: String? = null,
        substituteProviderHeaders: Boolean = true
    ): List<String> {
        val commandTokens = mutableListOf<String>()
        commandTokens.add(executableFile.absolutePath)

        val template = currentCfg.customArgumentsTemplate.ifBlank {
            ExternalPlayerConfig.defaultArgumentsTemplate(currentCfg.playerType)
        }

        val destination = parseValidHttpDestination(item.url)
        val host = destination?.asciiHost

        val cachedSession = if (host != null && substituteProviderHeaders) WindowsWebViewSessionResolver.getCachedSession(host) else null

        val userAgent = if (substituteProviderHeaders) item.header("User-Agent") ?: cachedSession?.userAgent.orEmpty() else ""
        val referer = if (substituteProviderHeaders) item.header("Referer").orEmpty() else ""
        val safeTitle = (item.title ?: "CloudStream Video").replace("\"", "")

        // Parse template tokens respecting quotes
        val rawTokens = tokenizeArguments(template)
        for (token in rawTokens) {
            val replaced = token
                .replace("{url}", item.url)
                .replace("{title}", safeTitle)
                .replace("{subtitles}", localSubtitlePath ?: "")
                .replace("{user_agent}", userAgent)
                .replace("{referer}", referer)

            // Skip empty subtitle or header tokens if value was blank
            if (token.contains("{subtitles}") && localSubtitlePath.isNullOrBlank()) continue
            if (token.contains("{user_agent}") && userAgent.isBlank()) continue
            if (token.contains("{referer}") && referer.isBlank()) continue

            commandTokens.add(replaced)
        }

        // If template did not specify {url}, append the stream URL automatically
        if (commandTokens.none { it.contains(item.url) }) {
            commandTokens.add(item.url)
        }

        // Add player-specific header flags if enabled
        if (currentCfg.passHttpHeaders) {
            when (currentCfg.playerType) {
                ExternalPlayerType.MPV_NET, ExternalPlayerType.MPV_ORIGINAL -> {
                    if (userAgent.isNotBlank() && commandTokens.none { it.startsWith("--user-agent=") }) {
                        commandTokens.add("--user-agent=$userAgent")
                    }
                    if (referer.isNotBlank() && commandTokens.none { it.startsWith("--referrer=") }) {
                        commandTokens.add("--referrer=$referer")
                    }
                }
                ExternalPlayerType.VLC -> {
                    if (userAgent.isNotBlank() && commandTokens.none { it.startsWith(":http-user-agent=") }) {
                        commandTokens.add(":http-user-agent=$userAgent")
                    }
                    if (referer.isNotBlank() && commandTokens.none { it.startsWith(":http-referrer=") }) {
                        commandTokens.add(":http-referrer=$referer")
                    }
                }
                else -> { /* Custom or system default */ }
            }
        }

        // Add subtitle flag if not already present in template
        if (!localSubtitlePath.isNullOrBlank()) {
            when (currentCfg.playerType) {
                ExternalPlayerType.MPV_NET, ExternalPlayerType.MPV_ORIGINAL -> {
                    if (commandTokens.none { it.startsWith("--sub-file=") }) {
                        commandTokens.add("--sub-file=$localSubtitlePath")
                    }
                }
                ExternalPlayerType.VLC -> {
                    if (commandTokens.none { it.startsWith(":input-slave=") && it.startsWith("--sub-file=") }) {
                        commandTokens.add("--sub-file=$localSubtitlePath")
                    }
                }
                else -> { /* Custom */ }
            }
        }

        // Add start-paused flag if enabled in player preferences
        val startPaused = try {
            preferenceStore.getBoolean("player_start_paused_key", false).get()
        } catch (_: Throwable) {
            false
        }
        if (startPaused) {
            when (currentCfg.playerType) {
                ExternalPlayerType.MPV_NET, ExternalPlayerType.MPV_ORIGINAL -> {
                    if (commandTokens.none { it == "--pause" }) {
                        commandTokens.add("--pause")
                    }
                }
                ExternalPlayerType.VLC -> {
                    if (commandTokens.none { it == "--start-paused" }) {
                        commandTokens.add("--start-paused")
                    }
                }
                else -> { /* Custom or system default */ }
            }
        }

        // Add IPC pipe target if provided and player type supports MPV JSON IPC
        if (!ipcPipeTarget.isNullOrBlank() && isIpcSupported(currentCfg.playerType)) {
            if (commandTokens.none { it.startsWith("--input-ipc-server=") }) {
                commandTokens.add("--input-ipc-server=$ipcPipeTarget")
            }
            if (currentCfg.playerType == ExternalPlayerType.MPV_NET && commandTokens.none { it.startsWith("--process-instance=") }) {
                commandTokens.add("--process-instance=multi")
            }
        }

        return commandTokens
    }

    fun isIpcSupported(playerType: ExternalPlayerType): Boolean {
        return playerType == ExternalPlayerType.MPV_NET || playerType == ExternalPlayerType.MPV_ORIGINAL
    }

    fun generateIpcServerTarget(): String {
        val isWindows = System.getProperty("os.name", "").contains("Windows", ignoreCase = true)
        val pid = try { ProcessHandle.current().pid() } catch (_: Throwable) { 0L }
        val uuid = UUID.randomUUID().toString().replace("-", "").take(16)
        return if (isWindows) {
            "\\\\.\\pipe\\cs_ipc_${pid}_$uuid"
        } else {
            val tmpDir = System.getenv("XDG_RUNTIME_DIR") ?: System.getProperty("java.io.tmpdir", "/tmp")
            File(tmpDir, "cs_ipc_${pid}_$uuid.sock").absolutePath
        }
    }

    internal suspend fun startIpcSession(
        sessionId: Long,
        pipeTarget: String,
        item: MediaItem,
        useMpvNetFullscreenBinding: Boolean = false,
    ) {
        val transport = transportFactory()
        val client = MpvIpcClient(transport = transport, scope = CoroutineScope(Dispatchers.IO))

        synchronized(ipcLock) {
            if (sessionId != sessionCounter.get()) {
                transport.close()
                return
            }
            currentIpcClient = client
        }

        println("[ExternalPlayerManager] startIpcSession: connecting to pipe target: $pipeTarget")
        val connected = client.start(pipeTarget, timeoutMillis = 15_000L)
        println("[ExternalPlayerManager] startIpcSession: client.start returned $connected")
        if (!connected) {
            println("[ExternalPlayerManager] Notice: IPC connection to player timed out or was not accepted. Playback continues normally.")
            return
        }

        var lastPersistedPositionMs = 0L
        val minUpdateIntervalMs = 10_000L
        var fullscreenScript: File? = null

        try {
            if (useMpvNetFullscreenBinding) {
                try {
                    val resource = ExternalPlayerManager::class.java.getResourceAsStream("/player/mpvnet-fullscreen.lua")
                        ?: throw IOException("Fullscreen binding resource missing")
                    resource.use { input ->
                        val script = File.createTempFile("cloudstream-mpvnet-fullscreen-", ".lua")
                        fullscreenScript = script
                        script.outputStream().use { input.copyTo(it) }
                        if (!client.sendCommand(listOf("load-script", script.absolutePath)).isSuccess) {
                            println("[ExternalPlayerManager] mpv.net fullscreen binding was not loaded.")
                        }
                    }
                } catch (_: IOException) {
                    println("[ExternalPlayerManager] mpv.net fullscreen binding could not be staged.")
                } catch (_: SecurityException) {
                    println("[ExternalPlayerManager] mpv.net fullscreen binding could not be staged.")
                }
            }
            while (client.state.value == MpvIpcConnectionState.CONNECTED && sessionId == sessionCounter.get()) {
                delay(1500L)
                if (sessionId != sessionCounter.get()) break

                val progress = client.pollPlaybackProgress()
                if (progress == null) continue

                val posMs = progress.toPositionMillis() ?: continue
                val durMs = progress.toDurationMillis()

                _currentIpcProgress.value = progress

                val isCompleted = progress.isEffectivelyCompleted()
                val timeSinceLastPersist = kotlin.math.abs(posMs - lastPersistedPositionMs)
                val shouldPersist = isCompleted || timeSinceLastPersist >= minUpdateIntervalMs

                if (shouldPersist && item.mediaId != null && libraryManager != null) {
                    lastPersistedPositionMs = posMs
                    libraryManager.updatePlaybackProgress(
                        mediaId = item.mediaId,
                        positionMillis = posMs,
                        durationMillis = durMs
                    )
                    if (isCompleted && item.episodeKey != null) {
                        libraryManager.setEpisodeWatched(item.mediaId, item.episodeKey, true)
                    }
                }

                onProgressUpdate?.invoke(item, progress)
            }
        } catch (_: CancellationException) {
            // Normal cancel
        } catch (t: Throwable) {
            println("[ExternalPlayerManager] IPC session encountered error: ${t.message}")
        } finally {
            try {
                val finalProgress = client.progress.value
                val finalPos = finalProgress?.toPositionMillis()
                val finalDur = finalProgress?.toDurationMillis()
                if (finalPos != null && finalPos > 0L && item.mediaId != null && libraryManager != null) {
                    libraryManager.updatePlaybackProgress(
                        mediaId = item.mediaId,
                        positionMillis = finalPos,
                        durationMillis = finalDur
                    )
                    if (finalProgress.isEffectivelyCompleted() && item.episodeKey != null) {
                        libraryManager.setEpisodeWatched(item.mediaId, item.episodeKey, true)
                    }
                }
            } catch (_: Throwable) {}

            synchronized(ipcLock) {
                if (sessionCounter.get() == sessionId) {
                    currentIpcClient = null
                }
            }
            client.close()
            fullscreenScript?.delete()
        }
    }

    /**
     * Splits argument strings into discrete tokens respecting quotes.
     */
    internal fun tokenizeArguments(commandLine: String): List<String> {
        val tokens = mutableListOf<String>()
        val currentToken = StringBuilder()
        var inQuotes = false

        for (ch in commandLine.trim()) {
            when {
                ch == '"' -> inQuotes = !inQuotes
                ch.isWhitespace() && !inQuotes -> {
                    if (currentToken.isNotEmpty()) {
                        tokens.add(currentToken.toString())
                        currentToken.clear()
                    }
                }
                else -> currentToken.append(ch)
            }
        }
        if (currentToken.isNotEmpty()) {
            tokens.add(currentToken.toString())
        }
        return tokens
    }

    /**
     * Produces a sanitized command line string for logging, redacting sensitive headers (Authorization, Cookie, Token).
     */
    internal fun sanitizeCommandForLogging(exeName: String, tokens: List<String>, headers: Map<String, String>): String {
        val sensitiveKeys = setOf("authorization", "cookie", "token")
        val sensitiveValues = headers.entries
            .filter { it.key.lowercase() in sensitiveKeys && it.value.isNotBlank() }
            .map { it.value }

        val sanitizedTokens = tokens.map { token ->
            var sanitized = token
            for (value in sensitiveValues) {
                if (sanitized.contains(value)) {
                    sanitized = sanitized.replace(value, "[REDACTED]")
                }
            }
            if (sanitized.startsWith("--http-header-fields=Cookie:", ignoreCase = true)) {
                sanitized = "--http-header-fields=Cookie: [REDACTED]"
            } else if (sanitized.startsWith(":http-header-fields=Cookie:", ignoreCase = true)) {
                sanitized = ":http-header-fields=Cookie: [REDACTED]"
            }
            sanitized
        }
        return "[ExternalPlayerManager] Starting $exeName with arguments: ${sanitizedTokens.drop(1).joinToString(" ")}"
    }

    internal data class ValidHttpDestination(
        val normalizedUrl: String,
        val asciiHost: String,
        val scheme: String,
        val port: Int
    )

    /**
     * Parses and validates an HTTP(S) playback destination URL, failing closed on invalid URLs,
     * non-HTTP(S) schemes (e.g., local paths, file://, ftp://), empty/malformed hosts, or invalid ports.
     * Normalizes internationalized hostnames (IDN) to ASCII punycode for safe host/cookie scoping.
     */
    internal fun parseValidHttpDestination(rawUrl: String): ValidHttpDestination? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.any { it.code < 0x20 || it.code == 0x7F || it.isWhitespace() }) return null

        val schemePrefix = trimmed.substringBefore("://", missingDelimiterValue = "").lowercase()
        if (schemePrefix != "http" && schemePrefix != "https") return null

        val uri = try {
            URI(trimmed)
        } catch (_: Throwable) {
            return null
        }
        if (!uri.scheme.equals(schemePrefix, ignoreCase = true)) return null
        val rawAuthority = uri.rawAuthority?.takeIf { it.isNotBlank() } ?: return null
        if (rawAuthority.contains('\\') || rawAuthority.any { it.isWhitespace() }) return null

        val hostCandidate: String
        val portCandidate: Int
        if (uri.host != null) {
            hostCandidate = uri.host
            portCandidate = uri.port
        } else {
            val parsedUrl = try {
                URL(trimmed)
            } catch (_: Throwable) {
                return null
            }
            if (!parsedUrl.protocol.equals(schemePrefix, ignoreCase = true)) return null
            hostCandidate = parsedUrl.host
            portCandidate = parsedUrl.port
            val afterUserInfo = rawAuthority.substringAfter('@')
            if (!afterUserInfo.startsWith("[") && afterUserInfo.contains(':')) {
                val portStr = afterUserInfo.substringAfter(':', "")
                val parsedPort = portStr.toIntOrNull() ?: return null
                if (parsedPort !in 1..65535) return null
            }
        }

        if (portCandidate != -1 && portCandidate !in 1..65535) return null
        if (hostCandidate.isBlank()) return null
        if (hostCandidate.any { it in "@\\/?#;," || it.isWhitespace() || it.code < 0x20 || it.code == 0x7F }) {
            return null
        }

        val asciiHost = if (hostCandidate.startsWith("[") || hostCandidate.endsWith("]")) {
            if (!hostCandidate.startsWith("[") || !hostCandidate.endsWith("]") || hostCandidate.length <= 2) {
                return null
            }
            val addr = try {
                InetAddress.getByName(hostCandidate)
            } catch (_: Throwable) {
                return null
            }
            if (addr !is Inet6Address) return null
            hostCandidate.lowercase()
        } else {
            if (hostCandidate.split('.').any { it.isEmpty() }) return null
            val punycode = try {
                IDN.toASCII(hostCandidate).lowercase()
            } catch (_: Throwable) {
                return null
            }
            if (punycode.isBlank() || punycode.length > 253) return null
            val labels = punycode.split('.')
            val validLabels = labels.all { label ->
                label.length in 1..63 &&
                    !label.startsWith('-') &&
                    !label.endsWith('-') &&
                    label.all { ch -> ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' }
            }
            if (!validLabels) return null
            punycode
        }

        val portSuffix = if (portCandidate != -1) ":$portCandidate" else ""
        val rawPath = uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/"
        val rawQuery = uri.rawQuery?.let { "?$it" } ?: ""
        val normalizedUrl = "$schemePrefix://$asciiHost$portSuffix$rawPath$rawQuery"

        return ValidHttpDestination(
            normalizedUrl = normalizedUrl,
            asciiHost = asciiHost,
            scheme = schemePrefix,
            port = portCandidate
        )
    }

    /**
     * Resolves a single deterministic Cookie header value for a single playback launch.
     *
     * Rules:
     * 1. Fails closed (empty) if [destination] is null (invalid or non-HTTP(S) URL).
     * 2. Parses and validates both structured CookieManager cookies and explicit MediaItem Cookie
     *    headers, deduplicating names deterministically and rejecting malformed/injected values.
     * 3. Never writes explicit cookies into the global CookieManager or shares them across items.
     * 4. When both sources are present:
     *    - If names are disjoint (or shared names have identical values), composes both so WebView2
     *      session cookies (e.g. cf_clearance) and explicit provider playback tokens coexist.
     *    - If any same-name conflict with differing values (or case-insensitive name collision) exists,
     *      safe composition with remaining CookieManager cookies cannot be guaranteed because raw
     *      Cookie headers lack session-coupling metadata; conservatively prefers explicit cookies alone.
     */
    internal fun resolvePlaybackCookieHeader(
        item: MediaItem,
        destination: ValidHttpDestination? = parseValidHttpDestination(item.url)
    ): String {
        if (destination == null) return ""

        WindowsWebViewSessionResolver.getCachedSession(destination.asciiHost)
        return composeCookies(explicitPlaybackCookies(item), CookieManager.getInstance().getCookie(destination.normalizedUrl))
    }

    private fun MediaItem.header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun explicitPlaybackCookies(item: MediaItem): LinkedHashMap<String, String> {
        val explicitCookies = linkedMapOf<String, String>()
        for ((key, value) in item.headers) {
            if (!key.equals("cookie", ignoreCase = true) || value.isBlank()) continue
            val parsed = parseCookiePairs(value) ?: continue
            for ((name, cookie) in parsed) explicitCookies.putIfAbsent(name, cookie)
        }
        return explicitCookies
    }

    private fun composeCookies(explicitCookies: Map<String, String>, rawStructured: String?): String {
        val structuredCookies = if (!rawStructured.isNullOrBlank()) {
            parseCookiePairs(rawStructured) ?: linkedMapOf()
        } else {
            linkedMapOf()
        }

        if (explicitCookies.isEmpty() && structuredCookies.isEmpty()) return ""
        if (explicitCookies.isEmpty()) return formatCookiePairs(structuredCookies)
        if (structuredCookies.isEmpty()) return formatCookiePairs(explicitCookies)

        val hasConflict = explicitCookies.any { (expName, expVal) ->
            val exactMatch = structuredCookies[expName]
            if (exactMatch != null && exactMatch != expVal) {
                true
            } else {
                structuredCookies.keys.any { structName ->
                    structName != expName && structName.equals(expName, ignoreCase = true)
                }
            }
        }

        if (hasConflict) {
            return formatCookiePairs(explicitCookies)
        }

        val composed = LinkedHashMap<String, String>(structuredCookies.size + explicitCookies.size)
        composed.putAll(structuredCookies)
        for ((name, value) in explicitCookies) {
            composed.putIfAbsent(name, value)
        }
        return formatCookiePairs(composed)
    }

    /**
     * Parses a raw Cookie header string into an ordered deduplicated map of validated name=value pairs.
     * Returns null if the header contains control characters (CR/LF/NUL) indicating injection.
     * Skips malformed individual segments (missing '=', invalid token name, invalid/comma value).
     */
    internal fun parseCookiePairs(rawCookieHeader: String): LinkedHashMap<String, String>? {
        if (rawCookieHeader.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            return null
        }
        val parsed = linkedMapOf<String, String>()
        for (segment in rawCookieHeader.split(';')) {
            val trimmed = segment.trim()
            if (trimmed.isEmpty()) continue
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) continue

            val name = trimmed.substring(0, eqIdx).trim()
            val value = trimmed.substring(eqIdx + 1).trim()
            if (!isValidCookieName(name) || !isValidCookieValue(value)) continue

            parsed.putIfAbsent(name, value)
        }
        return parsed
    }

    private fun isValidCookieName(name: String): Boolean {
        if (name.isEmpty()) return false
        return name.all { ch ->
            ch in '0'..'9' ||
                ch in 'a'..'z' ||
                ch in 'A'..'Z' ||
                ch in "!#$%&'*+-.^_`|~"
        }
    }

    private fun isValidCookieValue(value: String): Boolean {
        if (value.isEmpty()) return true
        val inner = if (value.length >= 2 && value.startsWith('"') && value.endsWith('"')) {
            value.substring(1, value.length - 1)
        } else {
            value
        }
        return inner.all { ch ->
            val code = ch.code
            code in 0x21..0x7E &&
                ch != '"' &&
                ch != ',' &&
                ch != ';' &&
                ch != '\\'
        }
    }

    private fun formatCookiePairs(cookies: Map<String, String>): String {
        if (cookies.isEmpty()) return ""
        return cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    override fun stop() {
        val proc = synchronized(dashLock) {
            dashEpoch++
            relaySessions.entries.filter { it.value is DashManifestSession }.forEach { (process, _) ->
                relaySessions.remove(process)?.close()
                process.destroy()
            }
            _currentProcess
        }
        sessionCounter.incrementAndGet()
        synchronized(ipcLock) {
            try { currentIpcClient?.stop() } catch (_: Throwable) {}
            currentIpcClient = null
        }
        currentActiveSubtitleFile?.let { subtitleCacheManager.markInactive(it) }
        currentActiveSubtitleFile = null
        if (proc != null) relaySessions.remove(proc)?.close()
        if (proc != null && proc.isAlive) {
            try {
                proc.descendants().forEach { child ->
                    try { child.destroy() } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {}
            try {
                proc.destroy()
            } catch (_: Throwable) {}
            _currentProcess = null
        }
        _state.value = ExternalPlayerLaunchState.IDLE
    }

    fun close() {
        closed.set(true)
        ManagedDashManifest.discardPending()
        stop()
        relaySessions.forEach { (process, relay) ->
            relay.close()
            if (process.isAlive) process.destroy()
        }
        relaySessions.clear()
        try {
            scope.cancel()
        } catch (_: Throwable) {}
    }
}
