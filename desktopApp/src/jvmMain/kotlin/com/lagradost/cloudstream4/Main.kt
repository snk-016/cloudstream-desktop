package com.lagradost.cloudstream4

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.lagradost.cloudstream3.network.DesktopNewPipe
import com.lagradost.cloudstream4.compose.LocalFocusOutlineDefault
import com.lagradost.cloudstream4.generated.resources.Res
import com.lagradost.cloudstream4.generated.resources.default_icon
import com.lagradost.cloudstream4.downloader.DesktopDownloadDirectoryManager
import com.lagradost.cloudstream4.downloader.DesktopDownloadFileService
import com.lagradost.cloudstream4.downloader.DesktopDownloadQueueManager
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.navigation.DesktopNavTab
import com.lagradost.cloudstream4.player.localMedia
import com.lagradost.cloudstream4.player.MediaItem
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream4.ui.player.windows.WindowsPlayback
import com.lagradost.cloudstream4.player.ExternalPlayerLaunchResult
import com.lagradost.cloudstream4.player.ExternalPlayerManager
import com.lagradost.cloudstream4.plugins.DesktopRepositoryManager
import com.lagradost.cloudstream4.storage.DesktopSearchHistoryManager
import com.lagradost.cloudstream4.storage.JsonPreferenceStore
import com.lagradost.cloudstream4.storage.PlatformPaths
import com.lagradost.cloudstream4.theme.CloudStreamTheme
import com.lagradost.cloudstream4.theme.CloudStreamThemeMode
import com.lagradost.cloudstream4.ui.components.TvIcons
import com.lagradost.cloudstream4.ui.downloads.DownloadsScreen
import com.lagradost.cloudstream4.ui.extensions.ExtensionsScreen
import com.lagradost.cloudstream4.ui.home.HomeScreen
import com.lagradost.cloudstream4.ui.library.LibraryScreen
import com.lagradost.cloudstream4.ui.result.ResultDetailsScreen
import com.lagradost.cloudstream4.ui.search.SearchScreen
import com.lagradost.cloudstream4.ui.settings.SettingsScreen
import com.lagradost.cloudstream4.update.*
import com.lagradost.cloudstream4.ui.theme.CsColors
import com.lagradost.cloudstream4.ui.theme.CsDimens
import com.lagradost.cloudstream4.ui.theme.LocalPrimaryColor
import com.lagradost.cloudstream4.viewmodels.DownloadsViewModel
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction
import com.lagradost.cloudstream4.viewmodels.ExtensionsViewModel2
import com.lagradost.cloudstream4.viewmodels.HomeViewModel
import com.lagradost.cloudstream4.viewmodels.LibraryViewModel
import com.lagradost.cloudstream4.viewmodels.SearchViewModel
import com.lagradost.cloudstream4.window.DesktopSavedWindowState
import com.lagradost.cloudstream4.window.DesktopShutdownCoordinator
import com.lagradost.cloudstream4.window.DesktopSingleInstanceLock
import com.lagradost.cloudstream4.window.DesktopWindowStateManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource
import java.io.File

fun main() {
    if (runUpdateHelper()) return
    // JDK HTTP server limits apply before accepting requests, including incomplete headers.
    System.setProperty("jdk.httpserver.maxConnections", "32")
    System.setProperty("sun.net.httpserver.maxReqHeaderSize", "16384")
    System.setProperty("sun.net.httpserver.maxReqTime", "10")
    System.setProperty("sun.net.httpserver.maxRspTime", "1800")

    // 1. Initialize decoupled platform engine & directories
    PlatformPaths.init()

    // 2. Single-Instance protection: prevent duplicate concurrent processes
    val singleInstanceLock = DesktopSingleInstanceLock()
    if (!singleInstanceLock.tryAcquire()) {
        val holderPid = singleInstanceLock.getLockHolderPid()
        println("[SingleInstance] Another CloudStream Desktop instance (PID: $holderPid) is already active.")
        println("[SingleInstance] Exiting secondary instance cleanly to prevent duplicate state corruption.")
        kotlin.system.exitProcess(0)
    }

    // 3. Register global JVM Shutdown Hook guaranteeing teardown on external termination
    DesktopShutdownCoordinator.initJvmShutdownHook()
    DesktopShutdownCoordinator.registerHook("SingleInstanceLock") {
        singleInstanceLock.release()
    }

    // 4. Configure standard desktop browser headers and timeouts for provider network reliability
    com.lagradost.cloudstream3.app.defaultHeaders = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
        "Accept-Language" to "en-US,en;q=0.5"
    )
    com.lagradost.cloudstream3.app.baseClient = com.lagradost.cloudstream3.app.baseClient.newBuilder()
        .addInterceptor(com.lagradost.cloudstream3.network.CloudflareKiller())
        .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    DesktopNewPipe.initialize(com.lagradost.cloudstream3.app.defaultHeaders["User-Agent"])

    // 5. Register Networking cleanup hook
    DesktopShutdownCoordinator.registerHook("Networking") {
        DesktopNewPipe.shutdown()
        try {
            com.lagradost.cloudstream3.network.WindowsWebViewSessionResolver.shutdownAll()
        } catch (t: Throwable) {
            println("[Lifecycle] Error shutting down WebView resolver: ${t.message}")
        }
        try {
            com.lagradost.cloudstream3.app.baseClient.dispatcher.cancelAll()
            com.lagradost.cloudstream3.app.baseClient.connectionPool.evictAll()
            com.lagradost.cloudstream3.app.baseClient.dispatcher.executorService.shutdown()
        } catch (t: Throwable) {
            println("[Lifecycle] Error closing app network client: ${t.message}")
        }
        try {
            com.lagradost.cloudstream3.insecureApp.baseClient.dispatcher.cancelAll()
            com.lagradost.cloudstream3.insecureApp.baseClient.connectionPool.evictAll()
            com.lagradost.cloudstream3.insecureApp.baseClient.dispatcher.executorService.shutdown()
        } catch (t: Throwable) {
            println("[Lifecycle] Error closing insecure network client: ${t.message}")
        }
    }

    application {
        // Persistent storage engine
        val settingsFile = File(PlatformPaths.configDir, "settings.json")
        val persistentStore = remember { JsonPreferenceStore(settingsFile) }
        val appSettings = rememberAppSettings()

        // Repository manager & ViewModels
        val repoManager = remember { DesktopRepositoryManager() }
        val extensionsViewModel = remember {
            ExtensionsViewModel2(
                settings = appSettings,
                manager = repoManager
            ).apply {
                onAction(ExtensionsAction.Init)
            }
        }
        val homeViewModel = remember { HomeViewModel(settings = appSettings) }
        val searchHistoryManager = remember { DesktopSearchHistoryManager() }
        val searchViewModel = remember { SearchViewModel(historyProvider = searchHistoryManager) }
        val tmdb = repoManager.tmdbAccess
        var openTmdb by remember { mutableStateOf(false) }
        val tmdbSource by tmdb.source.collectAsState()
        LaunchedEffect(tmdb) {
            tmdb.restore()
            tmdb.revision.collect { revision ->
                val selected = searchViewModel.state.selectedApi
                val previous = homeViewModel.state.currentApi
                repoManager.registerBuiltinProviders()
                if (revision > 0 && previous === homeViewModel.state.currentApi && previous?.name == "TMDB")
                    homeViewModel.refreshApisAndLoad(forceReload = true)
                if (selected === searchViewModel.state.selectedApi && searchViewModel.state.query.isNotBlank())
                    searchViewModel.executeSearch(force = true, recordHistory = false)
            }
        }
        val downloadFileService = remember { DesktopDownloadFileService() }
        val downloadDirectoryManager = remember {
            DesktopDownloadDirectoryManager(
                preferenceStore = persistentStore,
                fileService = downloadFileService
            )
        }
        val downloadQueueManager = remember { DesktopDownloadQueueManager(fileService = downloadFileService) }
        val downloadsViewModel = remember { DownloadsViewModel(queueManager = downloadQueueManager) }
        val libraryManager = remember { DesktopLibraryManager() }
        val libraryViewModel = remember { LibraryViewModel(libraryManager = libraryManager) }

        // External Player Manager (Windows 10 x64)
        val externalPlayerManager = remember {
            ExternalPlayerManager(
                preferenceStore = persistentStore,
                libraryManager = libraryManager
            )
        }

        val savedWindowState = remember { DesktopWindowStateManager.load() }
        val savedX = savedWindowState.x
        val savedY = savedWindowState.y
        val windowState = rememberWindowState(
            placement = if (savedWindowState.isMaximized) WindowPlacement.Maximized else WindowPlacement.Floating,
            size = DpSize(savedWindowState.width.dp, savedWindowState.height.dp),
            position = if (savedX != null && savedY != null) {
                WindowPosition(savedX.dp, savedY.dp)
            } else {
                WindowPosition.PlatformDefault
            }
        )
        var previousPlacement by remember {
            mutableStateOf(if (savedWindowState.isMaximized) WindowPlacement.Maximized else WindowPlacement.Floating)
        }

        val savedScreens = rememberSaveableStateHolder()
        val screenStack = remember { DetailNavigation(savedScreens) }
        val currentTab = screenStack.currentTab
        val selectedMedia = screenStack.currentMedia

        // Register subsystem lifecycle hooks
        DisposableEffect(Unit) {
            DesktopShutdownCoordinator.registerHook("WindowState") {
                try {
                    val currentPlacement = windowState.placement
                    val isMax = currentPlacement == WindowPlacement.Maximized ||
                            (currentPlacement == WindowPlacement.Fullscreen && previousPlacement == WindowPlacement.Maximized)
                    val pos = windowState.position
                    val x = if (pos.isSpecified) pos.x.value.toInt() else null
                    val y = if (pos.isSpecified) pos.y.value.toInt() else null
                    DesktopWindowStateManager.save(
                        DesktopSavedWindowState(
                            width = windowState.size.width.value.toInt(),
                            height = windowState.size.height.value.toInt(),
                            x = x,
                            y = y,
                            isMaximized = isMax
                        )
                    )
                } catch (t: Throwable) {
                    println("[Lifecycle] Error saving window state: ${t.message}")
                }
            }
            DesktopShutdownCoordinator.registerHook("ExtensionsViewModel") {
                try { extensionsViewModel.dispose() } catch (_: Throwable) {}
            }
            DesktopShutdownCoordinator.registerHook("DownloadQueue") {
                try { downloadQueueManager.close() } catch (_: Throwable) {}
            }
            DesktopShutdownCoordinator.registerHook("DownloadsViewModel") {
                try { downloadsViewModel.close() } catch (_: Throwable) {}
            }
            DesktopShutdownCoordinator.registerHook("Library") {
                try {
                    libraryViewModel.close()
                    libraryManager.close()
                } catch (_: Throwable) {}
            }
            DesktopShutdownCoordinator.registerHook("UIViewModels") {
                try {
                    homeViewModel.dispose()
                    searchViewModel.dispose()
                    screenStack.dispose()
                } catch (_: Throwable) {}
            }
            DesktopShutdownCoordinator.registerHook("ExternalPlayer") {
                try { externalPlayerManager.close() } catch (_: Throwable) {}
            }
            onDispose {}
        }

        var internalRequest by remember { mutableStateOf<Pair<MediaItem, ExtractorLinkType?>?>(null) }
        var closing by remember { mutableStateOf(false) }
        val finishApp: () -> Unit = {
                DesktopShutdownCoordinator.initiateShutdown("WindowClose")

                // Brief 1000ms watchdog ensures clean JVM termination if any daemon/non-daemon thread lingers
                val watchdog = Thread({
                    try {
                        Thread.sleep(1000)
                        println("[Lifecycle] Watchdog triggering clean system exit")
                        kotlin.system.exitProcess(0)
                    } catch (_: InterruptedException) {}
                }, "CS-Shutdown-Watchdog").apply { isDaemon = true }
                watchdog.start()

                exitApplication()
        }
        LaunchedEffect(closing, internalRequest == null) {
            if (closing && internalRequest == null) finishApp()
        }
        fun navigateBack() {
            if (internalRequest != null || closing) return
            if (screenStack.currentMedia == null && windowState.placement == WindowPlacement.Fullscreen) {
                windowState.placement = if (previousPlacement == WindowPlacement.Fullscreen)
                    WindowPlacement.Maximized else previousPlacement
            } else {
                screenStack.back()
            }
        }
        Window(
            onCloseRequest = {
                if (internalRequest != null) closing = true else if (!closing) finishApp()
            },
        state = windowState,
        title = "CloudStream",
        icon = painterResource(Res.drawable.default_icon),
        onPreviewKeyEvent = { event ->
            // Focus traversal can consume Alt+Left before it reaches the window.
            event.key == Key.DirectionLeft && event.handleDesktopBack(::navigateBack)
        },
        onKeyEvent = { keyEvent ->
            if (keyEvent.handleDesktopBack(::navigateBack)) true
            else if (keyEvent.type == KeyEventType.KeyDown) {
                when (keyEvent.key) {
                    Key.F11 -> {
                        // Desktop F11 Fullscreen Toggle
                        if (windowState.placement == WindowPlacement.Fullscreen) {
                            windowState.placement = if (previousPlacement == WindowPlacement.Fullscreen) {
                                WindowPlacement.Maximized
                            } else {
                                previousPlacement
                            }
                        } else {
                            previousPlacement = if (windowState.placement == WindowPlacement.Fullscreen) {
                                WindowPlacement.Maximized
                            } else {
                                windowState.placement
                            }
                            windowState.placement = WindowPlacement.Fullscreen
                        }
                        true
                    }
                    else -> false
                }
            } else if (keyEvent.type == KeyEventType.KeyUp && keyEvent.key == Key.F11) {
                true
            } else {
                false
            }
        }
    ) {
        // AWT Global Mouse Back Button Listener (catches Button 4 / XButton1 everywhere in the window)
        DisposableEffect(screenStack, previousPlacement) {
            val mouseListener = java.awt.event.AWTEventListener { event ->
                if (event is java.awt.event.MouseEvent && event.id == java.awt.event.MouseEvent.MOUSE_RELEASED) {
                    if (event.button == 4 && window.isActive &&
                        javax.swing.SwingUtilities.getWindowAncestor(event.component) === window
                    ) navigateBack()
                }
            }
            java.awt.Toolkit.getDefaultToolkit().addAWTEventListener(
                mouseListener,
                java.awt.AWTEvent.MOUSE_EVENT_MASK
            )
            onDispose {
                java.awt.Toolkit.getDefaultToolkit().removeAWTEventListener(mouseListener)
            }
        }

        val primaryColorKey by appSettings.ui.primaryColor.changes().collectAsState(initial = appSettings.ui.primaryColor.get())
        val primaryAccentColor = remember(primaryColorKey) {
            when (primaryColorKey) {
                "Cyan" -> Color(0xFF00E5FF)
                "Purple" -> Color(0xFF7C4DFF)
                "Red" -> Color(0xFFF53B66)
                "Green" -> Color(0xFF00E676)
                "Amber" -> Color(0xFFFFD600)
                else -> Color(0xFF3D50FA)
            }
        }

        CloudStreamTheme(mode = CloudStreamThemeMode.Dark) {
            CompositionLocalProvider(
                LocalPrimaryColor provides primaryAccentColor,
                LocalFocusOutlineDefault provides false
            ) {
                val coroutineScope = rememberCoroutineScope()
                val updates = remember { UpdateController(coroutineScope) }
                DisposableEffect(updates) { onDispose { updates.cancel() } }
                LaunchedEffect(updates) {
                    // Wait until composition has delivered the initial frame.
                    androidx.compose.runtime.withFrameNanos { }
                    reportHealthy()
                    if (System.getenv("CLOUDSTREAM_UPDATE_FAILED") == "1") {
                        updates.status = "Installation failed. The previous version has reopened."
                        updates.failed = true
                        updates.visible = true
                    } else {
                        delay(3000)
                        if (!updates.visible && !updates.checked) updates.check(false)
                    }
                }
                if (!closing && internalRequest == null) {
                    UpdateDialog(updates, idle = {
                        internalRequest == null && externalPlayerManager.currentProcess?.isAlive != true &&
                            downloadQueueManager.queueState.value.items.none { it.state.isPausable }
                    }, locations = {
                        listOf(PlatformPaths.appDir, PlatformPaths.configDir, PlatformPaths.pluginsDir,
                            PlatformPaths.cacheDir, downloadDirectoryManager.state.value.activeFolder) +
                            downloadQueueManager.queueState.value.items.flatMap { listOf(File(it.destinationFilePath), File(it.partFilePath)) }
                    }, close = { closing = true })
                }
                var lastStatusMessage by remember { mutableStateOf<String?>(null) }

                fun play(item: MediaItem, format: ExtractorLinkType?, local: File? = null, testing: Boolean = false) {
                    if (closing || internalRequest != null) return
                    if (externalPlayerManager.config.value.useInternal) {
                        internalRequest = item to format
                    } else coroutineScope.launch {
                        val result = if (local == null) externalPlayerManager.launch(item, format)
                            else externalPlayerManager.launchLocalFile(local, item.title, item.mediaId, item.episodeKey, item.apiName)
                        if (testing && result is ExternalPlayerLaunchResult.Success &&
                            externalPlayerManager.isIpcSupported(result.playerType)) {
                            val session = externalPlayerManager.currentSessionId
                            val process = externalPlayerManager.currentProcess
                            var previous = 0L
                            lastStatusMessage = "Checking ${result.playerType.displayName} playback…"
                            repeat(20) {
                                delay(500)
                                if (session != externalPlayerManager.currentSessionId) return@launch
                                val position = externalPlayerManager.currentIpcProgress.value?.toPositionMillis()
                                if (process?.isAlive == true && position != null) {
                                    if (previous > 0 && position > previous) {
                                        lastStatusMessage = "Playback confirmed in ${result.playerType.displayName}"
                                        return@launch
                                    }
                                    previous = position
                                }
                            }
                            lastStatusMessage = "Playback could not be confirmed"
                            return@launch
                        }
                        lastStatusMessage = when (result) {
                            is ExternalPlayerLaunchResult.Success -> if (testing)
                                "Playback unverified · check ${result.playerType.displayName}"
                            else "Opened ${result.playerType.displayName}"
                            is ExternalPlayerLaunchResult.Error -> result.message
                        }
                    }
                }

                internalRequest?.let { request ->
                    WindowsPlayback(window, externalPlayerManager, request.first, request.second, closing,
                        screenStack.model.state, downloadQueueManager.queueState.value.items, libraryManager, persistentStore) { error ->
                        internalRequest = null
                        lastStatusMessage = error
                        window.requestFocus()
                        window.contentPane.requestFocusInWindow()
                    }
                }

                // Transient status message timeout: auto-dismiss after ~4 seconds
                LaunchedEffect(lastStatusMessage) {
                    if (lastStatusMessage != null) {
                        delay(4000L)
                        lastStatusMessage = null
                    }
                }

                Scaffold(
                    containerColor = CsColors.primaryBlackBackground,
                    contentColor = CsColors.textColor
                ) { paddingValues ->
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(paddingValues)
                    ) {
                        // Authentic CloudStream Android TV Navigation Rail (activity_main_tv.xml)
                        TvNavigationRail(
                            currentTab = currentTab,
                            onTabSelected = { tab ->
                                openTmdb = false
                                screenStack.switchTab(tab)
                                if (tab == DesktopNavTab.SEARCH) {
                                    searchViewModel.refreshApis()
                                } else if (tab == DesktopNavTab.HOME) {
                                    homeViewModel.refreshApisAndLoad(forceReload = false)
                                }
                            },
                            externalPlayerManager = externalPlayerManager
                        )

                        // 1dp Vertical Divider
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .fillMaxHeight()
                                .background(CsColors.iconGrayBackground)
                        )

                        // Main Content Screen Area
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        ) {
                            screenStack.Content {
                                if (selectedMedia != null) {
                                    ResultDetailsScreen(
                                        internalPlayback = externalPlayerManager.config.collectAsState().value.useInternal,
                                        viewModel = screenStack.model,
                                        queueManager = downloadQueueManager,
                                        libraryManager = libraryManager,
                                        onBack = ::navigateBack,
                                        onSelectMedia = screenStack::open,
                                        navigation = screenStack,
                                        onLaunchPlayer = { item, format -> play(item, format) },
                                        onLaunchLocalFile = { file, title, metadata ->
                                            play(metadata.localMedia(file).copy(title = title), null, file)
                                        },
                                        onStatusMessage = { message ->
                                            lastStatusMessage = message
                                        }
                                    )
                                } else {
                                    when (currentTab) {
                                        DesktopNavTab.HOME -> HomeScreen(
                                            viewModel = homeViewModel,
                                            configureTmdb = if (tmdbSource == com.lagradost.cloudstream3.network.TmdbSource.NONE) ({
                                                openTmdb = true
                                                screenStack.switchTab(DesktopNavTab.SETTINGS)
                                            }) else null,
                                            libraryManager = libraryManager,
                                            onSelectMedia = screenStack::open,
                                            onQuickSearch = {
                                                searchViewModel.selectApi(homeViewModel.state.currentApi)
                                                screenStack.switchTab(DesktopNavTab.SEARCH)
                                            },
                                            onOpenExtensions = {
                                                screenStack.switchTab(DesktopNavTab.EXTENSIONS)
                                            }
                                        )
                                        DesktopNavTab.SEARCH -> SearchScreen(
                                            viewModel = searchViewModel,
                                            onSelectMedia = screenStack::open
                                        )
                                        DesktopNavTab.LIBRARY -> LibraryScreen(
                                            viewModel = libraryViewModel,
                                            onSelectMedia = screenStack::open
                                        )
                                        DesktopNavTab.DOWNLOADS -> DownloadsScreen(
                                            viewModel = downloadsViewModel,
                                            onPlayCompleted = { item ->
                                                coroutineScope.launch {
                                                    val file = File(item.destinationPath)
                                                    if (file.exists()) {
                                                        val metadata = downloadQueueManager.queueState.value.items
                                                            .firstOrNull { it.id == item.id }?.metadata
                                                        if (metadata != null) play(metadata.localMedia(file), null, file)
                                                        else lastStatusMessage = "Download record unavailable"
                                                    } else {
                                                        lastStatusMessage = "Media file not found on disk: ${file.name}"
                                                    }
                                                }
                                            }
                                        )
                                        DesktopNavTab.EXTENSIONS -> ExtensionsScreen(
                                            viewModel = extensionsViewModel
                                        )
                                        DesktopNavTab.SETTINGS -> SettingsScreen(
                                            tmdb = tmdb,
                                            openTmdb = openTmdb,
                                            testPlayback = { file ->
                                                play(MediaItem(url = file.absolutePath, title = "Player check"), null, file, testing = true)
                                            },
                                            checkUpdates = { updates.check(true) },
                                            externalPlayerManager = externalPlayerManager,
                                            downloadDirectoryManager = downloadDirectoryManager,
                                            appSettings = appSettings
                                        )
                                    }
                                }
                            }

                            // Transient status overlay at bottom right
                            lastStatusMessage?.let { status ->
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(24.dp)
                                        .clip(CsDimens.shape)
                                        .background(CsColors.primaryGrayBackground)
                                        .border(1.dp, CsColors.colorPrimary, CsDimens.shape)
                                        .padding(horizontal = 16.dp, vertical = 10.dp)
                                        .pointerHoverIcon(PointerIcon.Hand)
                                        .clickable { lastStatusMessage = null }
                                ) {
                                    Text(
                                        text = status,
                                        fontSize = 12.sp,
                                        color = Color.White,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
}

/**
 * Authentic CloudStream Android TV Navigation Rail.
 * Direct Compose implementation of NavigationRailView in activity_main_tv.xml:
 * 68dp width, primaryGrayBackground, CloudStream logo mark header,
 * CustomIndicator active indicator pills, and player footer avatar.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TvNavigationRail(
    currentTab: DesktopNavTab,
    onTabSelected: (DesktopNavTab) -> Unit,
    externalPlayerManager: ExternalPlayerManager,
) {
    val playerConfig by externalPlayerManager.config.collectAsState()

    Column(
        modifier = Modifier
            .width(CsDimens.navRailWidth)
            .fillMaxHeight()
            .background(CsColors.primaryGrayBackground)
            .padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        // Rail Header: CloudStream TV Logo
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            TvIcons.CloudStreamLogo(size = 36.dp)
            Spacer(modifier = Modifier.height(28.dp))

            // Centered Navigation Items
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                DesktopNavTab.entries.forEach { tab ->
                    val isSelected = currentTab == tab
                    val interactionSource = remember { MutableInteractionSource() }
                    val isHovered by interactionSource.collectIsHoveredAsState()
                    val isFocused by interactionSource.collectIsFocusedAsState()
                    val isActive = isHovered || isFocused

                    // Active indicator style matching CustomIndicator
                    val bgColor by animateColorAsState(
                        targetValue = when {
                            isSelected -> CsColors.white
                            isActive -> CsColors.whiteAttr20
                            else -> Color.Transparent
                        },
                        animationSpec = tween(120)
                    )

                    val iconColor by animateColorAsState(
                        targetValue = when {
                            isSelected -> CsColors.primaryBlackBackground
                            isActive -> Color.White
                            else -> CsColors.textColor
                        },
                        animationSpec = tween(120)
                    )

                    TooltipArea(
                        tooltip = {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(CsColors.primaryGrayBackground)
                                    .border(1.dp, CsColors.whiteAttr20, RoundedCornerShape(4.dp))
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = tab.label,
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        },
                        delayMillis = 300
                    ) {
                        Box(
                            modifier = Modifier
                                .size(46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(bgColor)
                                .then(
                                    if (isActive && !isSelected) Modifier.border(2.dp, CsColors.whiteOutline, RoundedCornerShape(14.dp))
                                    else Modifier
                                )
                                .focusable(interactionSource = interactionSource)
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(
                                    interactionSource = interactionSource,
                                    indication = null,
                                    onClick = { onTabSelected(tab) }
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            when (tab) {
                                DesktopNavTab.HOME -> TvIcons.Home(color = iconColor, size = 22.dp, filled = isSelected)
                                DesktopNavTab.SEARCH -> TvIcons.Search(color = iconColor, size = 22.dp)
                                DesktopNavTab.LIBRARY -> TvIcons.Library(color = iconColor, size = 22.dp, filled = isSelected)
                                DesktopNavTab.DOWNLOADS -> TvIcons.Download(color = iconColor, size = 22.dp)
                                DesktopNavTab.EXTENSIONS -> TvIcons.Extensions(color = iconColor, size = 22.dp)
                                DesktopNavTab.SETTINGS -> TvIcons.Settings(color = iconColor, size = 22.dp, filled = isSelected)
                            }
                        }
                    }
                }
            }
        }

        // Rail Footer: Active Player Indicator (matches nav_footer_profile_card)
        TooltipArea(
            tooltip = {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(CsColors.primaryGrayBackground)
                        .border(1.dp, CsColors.whiteAttr20, RoundedCornerShape(4.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = "Player: ${playerConfig.playbackLabel}",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            },
            delayMillis = 300
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(CsColors.boxItemBackground)
                    .border(1.dp, CsColors.whiteAttr40, CircleShape)
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { onTabSelected(DesktopNavTab.SETTINGS) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = playerConfig.playbackLabel.take(3).uppercase(),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = CsColors.colorPrimary
                )
            }
        }
    }
}
