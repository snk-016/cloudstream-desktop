package com.lagradost.cloudstream4

import com.lagradost.cloudstream4.ui.providersettings.LocalProviderSettingsRepository
import com.lagradost.cloudstream4.ui.providersettings.LocalProviderSettingsChanges
import com.lagradost.cloudstream4.ui.providersettings.rememberProviderSettingsChanges
import com.lagradost.cloudstream3.network.installDesktopSessionCookies
import com.lagradost.cloudstream4.images.desktopImageLoader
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
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.network.DesktopNewPipe
import com.lagradost.cloudstream4.compose.LocalFocusOutlineDefault
import com.lagradost.cloudstream4.generated.resources.Res
import com.lagradost.cloudstream4.generated.resources.default_icon
import com.lagradost.cloudstream4.downloader.DesktopDownloadDirectoryManager
import com.lagradost.cloudstream4.downloader.DesktopDownloadFileService
import com.lagradost.cloudstream4.downloader.DesktopDownloadQueueManager
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.navigation.DesktopNavTab
import com.lagradost.cloudstream4.navigation.ScreenStack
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
import com.lagradost.cloudstream4.ui.theme.CsColors
import com.lagradost.cloudstream4.ui.theme.CsDimens
import com.lagradost.cloudstream4.ui.theme.LocalPrimaryColor
import com.lagradost.cloudstream4.viewmodels.DownloadsViewModel
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction
import com.lagradost.cloudstream4.viewmodels.ExtensionsViewModel2
import com.lagradost.cloudstream4.viewmodels.HomeViewModel
import com.lagradost.cloudstream4.viewmodels.LibraryViewModel
import com.lagradost.cloudstream4.viewmodels.ResultViewModel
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
        .installDesktopSessionCookies()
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

    coil3.SingletonImageLoader.setSafe(::desktopImageLoader)

    application {
        // Persistent storage engine
        val settingsFile = File(PlatformPaths.configDir, "settings.json")
        val persistentStore = remember { JsonPreferenceStore(settingsFile) }
        val appSettings = rememberAppSettings()

        // Repository manager & ViewModels
        val repoManager = remember { DesktopRepositoryManager() }
        val providerSettingsChanges = rememberProviderSettingsChanges()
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
        val verificationPolicy = remember {
            com.lagradost.cloudstream4.verification.VerificationOriginPolicy(
                System.getProperty("cloudstream.acceptance.verificationOrigin")
            )
        }
        val verificationController = remember {
            com.lagradost.cloudstream4.verification.WindowsVerificationController(verificationPolicy)
        }
        val searchViewModel = remember {
            SearchViewModel(historyProvider = searchHistoryManager, verificationController = verificationController, originPolicy = verificationPolicy)
        }
        val resultViewModel = remember { ResultViewModel() }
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

        val screenStack = remember { ScreenStack() }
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
                    verificationController.close()
                    resultViewModel.dispose()
                } catch (_: Throwable) {}
            }
            DesktopShutdownCoordinator.registerHook("ExternalPlayer") {
                try { externalPlayerManager.close() } catch (_: Throwable) {}
            }
            onDispose {}
        }

        Window(
            onCloseRequest = {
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
            },
        state = windowState,
        title = "CloudStream",
        icon = painterResource(Res.drawable.default_icon),
        onKeyEvent = { keyEvent ->
            if (keyEvent.type == KeyEventType.KeyDown) {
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
                    Key.Escape -> {
                        // Natural Windows & Leanback TV Back Navigation
                        if (selectedMedia != null) {
                            val popped = screenStack.pop()
                            if (popped) {
                                screenStack.currentMedia?.let { previousMedia ->
                                    resultViewModel.load(previousMedia)
                                }
                            }
                            true
                        } else if (windowState.placement == WindowPlacement.Fullscreen) {
                            windowState.placement = if (previousPlacement == WindowPlacement.Fullscreen) {
                                WindowPlacement.Maximized
                            } else {
                                previousPlacement
                            }
                            true
                        } else {
                            val popped = screenStack.pop()
                            if (popped) {
                                screenStack.currentMedia?.let { previousMedia ->
                                    resultViewModel.load(previousMedia)
                                }
                            }
                            true
                        }
                    }
                    else -> false
                }
            } else if (keyEvent.type == KeyEventType.KeyUp && (keyEvent.key == Key.Escape || keyEvent.key == Key.F11)) {
                true
            } else {
                false
            }
        }
    ) {
        // AWT Global Mouse Back Button Listener (catches Button 4 / XButton1 everywhere in the window)
        DisposableEffect(screenStack) {
            val mouseListener = java.awt.event.AWTEventListener { event ->
                if (event is java.awt.event.MouseEvent && event.id == java.awt.event.MouseEvent.MOUSE_RELEASED) {
                    if (event.button == 4) { // XButton1 / Mouse Back
                        val popped = screenStack.pop()
                        if (popped) {
                            screenStack.currentMedia?.let { previousMedia ->
                                resultViewModel.load(previousMedia)
                            }
                        }
                    }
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
                LocalFocusOutlineDefault provides false,
                LocalProviderSettingsRepository provides repoManager,
                LocalProviderSettingsChanges provides providerSettingsChanges,
            ) {
                val coroutineScope = rememberCoroutineScope()
                var lastStatusMessage by remember { mutableStateOf<String?>(null) }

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
                            if (selectedMedia != null) {
                                ResultDetailsScreen(
                                    viewModel = resultViewModel,
                                    queueManager = downloadQueueManager,
                                    libraryManager = libraryManager,
                                    onBack = {
                                        val popped = screenStack.pop()
                                        if (popped) {
                                            screenStack.currentMedia?.let { previousMedia ->
                                                resultViewModel.load(previousMedia)
                                            }
                                        }
                                    },
                                    onSelectMedia = { recMedia ->
                                        screenStack.pushMedia(recMedia)
                                        resultViewModel.load(recMedia)
                                    },
                                    onLaunchPlayer = { mediaItem, format ->
                                        coroutineScope.launch {
                                            val result = externalPlayerManager.launch(mediaItem, format)
                                            lastStatusMessage = when (result) {
                                                is ExternalPlayerLaunchResult.Success ->
                                                    "Streaming '${mediaItem.title}' in ${result.playerType.displayName}"
                                                is ExternalPlayerLaunchResult.Error -> result.message
                                            }
                                        }
                                    },
                                    onLaunchLocalFile = { file, title ->
                                        coroutineScope.launch {
                                            val result = externalPlayerManager.launchLocalFile(file, title)
                                            lastStatusMessage = "Playing '$title' offline in ${externalPlayerManager.config.value.playerType.displayName}"
                                        }
                                    },
                                    onStatusMessage = { message ->
                                        lastStatusMessage = message
                                    }
                                )
                            } else {
                                when (currentTab) {
                                    DesktopNavTab.HOME -> HomeScreen(
                                        viewModel = homeViewModel,
                                        libraryManager = libraryManager,
                                        onSelectMedia = { media ->
                                            screenStack.pushMedia(media)
                                            resultViewModel.load(media)
                                        },
                                        onQuickSearch = {
                                            screenStack.switchTab(DesktopNavTab.SEARCH)
                                        },
                                        onOpenExtensions = {
                                            screenStack.switchTab(DesktopNavTab.EXTENSIONS)
                                        }
                                    )
                                    DesktopNavTab.SEARCH -> SearchScreen(
                                        viewModel = searchViewModel,
                                        onSelectMedia = { media ->
                                            screenStack.pushMedia(media)
                                            resultViewModel.load(media)
                                        }
                                    )
                                    DesktopNavTab.LIBRARY -> LibraryScreen(
                                        viewModel = libraryViewModel,
                                        onSelectMedia = { media ->
                                            screenStack.pushMedia(media)
                                            resultViewModel.load(media)
                                        }
                                    )
                                    DesktopNavTab.DOWNLOADS -> DownloadsScreen(
                                        viewModel = downloadsViewModel,
                                        onPlayCompleted = { item ->
                                            coroutineScope.launch {
                                                val file = File(item.destinationPath)
                                                if (file.exists()) {
                                                    val epKey = DesktopLibraryManager.generateEpisodeKey(item.season, item.episode, null)
                                                    val result = externalPlayerManager.launchLocalFile(
                                                        file = file,
                                                        title = item.title,
                                                        mediaId = item.id,
                                                        episodeKey = epKey
                                                    )
                                                    lastStatusMessage = "Playing '${item.title}' offline in ${externalPlayerManager.config.value.playerType.displayName}"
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
                                        externalPlayerManager = externalPlayerManager,
                                        downloadDirectoryManager = downloadDirectoryManager,
                                        appSettings = appSettings
                                    )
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
                        text = "Player: ${playerConfig.playerType.displayName}",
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
                    text = playerConfig.playerType.displayName.take(3).uppercase(),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = CsColors.colorPrimary
                )
            }
        }
    }
}
