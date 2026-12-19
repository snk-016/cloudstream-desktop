package com.lagradost.cloudstream4.ui.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream4.AppSettings
import com.lagradost.cloudstream4.downloader.DesktopDownloadDirectoryManager
import com.lagradost.cloudstream4.downloader.FolderValidationResult
import com.lagradost.cloudstream4.player.ExternalPlayerManager
import com.lagradost.cloudstream4.player.ExternalPlayerType
import com.lagradost.cloudstream4.rememberAppSettings
import com.lagradost.cloudstream4.storage.BackupResult
import com.lagradost.cloudstream4.storage.DesktopBackupManager
import com.lagradost.cloudstream4.storage.PlatformPaths
import com.lagradost.cloudstream4.storage.RestoreResult
import com.lagradost.cloudstream4.ui.components.DesktopFolderPicker
import com.lagradost.cloudstream4.ui.components.TvBadge
import com.lagradost.cloudstream4.ui.components.TvButton
import com.lagradost.cloudstream4.ui.components.TvChip
import com.lagradost.cloudstream4.ui.components.TvConfirmationDialog
import com.lagradost.cloudstream4.ui.components.TvIcons
import com.lagradost.cloudstream4.ui.theme.CsColors
import com.lagradost.cloudstream4.ui.theme.CsDimens
import com.mihon.common.preference.PreferenceData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.io.File
import java.net.URI
import java.util.Locale

/**
 * Authentic CloudStream TV Settings Categories.
 */
enum class SettingsCategory(val title: String, val subtitle: String) {
    PLAYER("Player", "Default player, subtitles, and playback automation"),
    DOWNLOADS("Downloads & Storage", "Storage folders, concurrency limits, and system paths"),
    APPEARANCE("UI & Appearance", "Themes, accent colors, and media details presentation"),
    TMDB("TMDB", "Discovery catalog and personal API key"),
    PROVIDERS("Providers & Network", "DNS over HTTPS, proxy bypass, and content filters"),
    BACKUP_INFO("Backup & About", "Export/restore configuration and community links")
}

/**
 * Authentic CloudStream TV Settings Screen for Desktop.
 * Provides authentic TV tab navigation chips and fully functional, persistent controls.
 */
@Composable
fun SettingsScreen(
    tmdb: com.lagradost.cloudstream3.network.TmdbAccess,
    openTmdb: Boolean,
    testPlayback: (java.io.File) -> Unit,
    checkUpdates: () -> Unit,
    externalPlayerManager: ExternalPlayerManager,
    downloadDirectoryManager: DesktopDownloadDirectoryManager? = null,
    appSettings: AppSettings = rememberAppSettings(),
    modifier: Modifier = Modifier,
) {
    var selectedCategory by remember(openTmdb) { mutableStateOf(if (openTmdb) SettingsCategory.TMDB else SettingsCategory.PLAYER) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CsColors.primaryBlackBackground)
            .padding(horizontal = 28.dp, vertical = 20.dp)
    ) {
        // Section Header
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column {
                Text(
                    text = "Settings & Configuration",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = selectedCategory.subtitle,
                    fontSize = 13.sp,
                    color = CsColors.grayTextColor
                )
            }

            androidx.compose.material3.TextButton(onClick = checkUpdates) {
                Text("Check for Updates  ·  ${com.lagradost.cloudstream4.update.DesktopIdentity.version}", color = Color.White)
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Category Navigation Chips
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingsCategory.entries.forEach { category ->
                TvChip(
                    text = category.title,
                    selected = selectedCategory == category,
                    onClick = { selectedCategory = category }
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Category Content Area
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            contentPadding = PaddingValues(bottom = 48.dp)
        ) {
            when (selectedCategory) {
                SettingsCategory.PLAYER -> {
                    playerCategoryItems(
                        testPlayback,
                        externalPlayerManager = externalPlayerManager,
                        appSettings = appSettings
                    )
                }
                SettingsCategory.DOWNLOADS -> {
                    downloadsCategoryItems(
                        downloadDirectoryManager = downloadDirectoryManager,
                        appSettings = appSettings
                    )
                }
                SettingsCategory.APPEARANCE -> {
                    appearanceCategoryItems(appSettings = appSettings)
                }
                SettingsCategory.TMDB -> item {
                    SettingsCard("The Movie Database") { TmdbSettings(tmdb) }
                }
                SettingsCategory.PROVIDERS -> {
                    providersCategoryItems(appSettings = appSettings)
                }
                SettingsCategory.BACKUP_INFO -> {
                    item { SettingsCard("Catalog credits") { TmdbCredits() } }
                    backupAndAboutCategoryItems()
                }
            }
        }
    }
}

// ==========================================
// 1. PLAYER CATEGORY
// ==========================================

private fun androidx.compose.foundation.lazy.LazyListScope.playerCategoryItems(
    testPlayback: (java.io.File) -> Unit,
    externalPlayerManager: ExternalPlayerManager,
    appSettings: AppSettings
) {
    // Card 1: Default External Player
    item {
        val scope = rememberCoroutineScope()
        val currentConfig by externalPlayerManager.config.collectAsState()
        var customPathInput by remember(currentConfig.customExecutablePath) {
            mutableStateOf(currentConfig.customExecutablePath)
        }
        var testResultText by remember { mutableStateOf<String?>(null) }

        SettingsCard(
            title = "Default Video Player",
            subtitle = "Select which desktop player opens when starting video playback",
            badgeText = currentConfig.playbackLabel
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (System.getProperty("os.name").startsWith("Windows")) {
                    TvRadioRow(
                        title = "Internal player",
                        isSelected = currentConfig.useInternal,
                        badgeText = "EXPERIMENTAL",
                        onClick = { externalPlayerManager.updateConfig(currentConfig.copy(internalWindows = true)) }
                    )
                }
                ExternalPlayerType.entries.forEach { playerType ->
                    val isSelected = !currentConfig.useInternal && currentConfig.playerType == playerType
                    TvRadioRow(
                        title = playerType.displayName,
                        isSelected = isSelected,
                        badgeText = if (playerType == ExternalPlayerType.MPV_NET || playerType == ExternalPlayerType.MPV_ORIGINAL) "RECOMMENDED" else null,
                        onClick = {
                            externalPlayerManager.updateConfig(
                                currentConfig.copy(playerType = playerType, internalWindows = false)
                            )
                        }
                    )
                }
            }

            if (currentConfig.playerType == ExternalPlayerType.CUSTOM) {
                Spacer(modifier = Modifier.height(10.dp))
                Column {
                    Text(
                        text = "Custom Player Executable Path:",
                        fontSize = 12.sp,
                        color = CsColors.grayTextColor
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(42.dp)
                                .clip(CsDimens.smallShape)
                                .background(CsColors.primaryGrayBackground)
                                .border(1.dp, Color(0x33FFFFFF), CsDimens.smallShape)
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            BasicTextField(
                                value = customPathInput,
                                onValueChange = {
                                    customPathInput = it
                                    externalPlayerManager.updateConfig(
                                        currentConfig.copy(customExecutablePath = it)
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                                cursorBrush = SolidColor(Color.White)
                            )
                        }

                        TvButton(
                            text = "Browse...",
                            isPrimary = false,
                            onClick = {
                                scope.launch {
                                    val picked = withContext(Dispatchers.IO) {
                                        DesktopFolderPicker.pickFile(
                                            dialogTitle = "Select External Player Executable",
                                            extension = "exe",
                                            initialDir = File("C:\\Program Files")
                                        )
                                    }
                                    if (picked != null) {
                                        customPathInput = picked.absolutePath
                                        externalPlayerManager.updateConfig(
                                            currentConfig.copy(customExecutablePath = picked.absolutePath)
                                        )
                                    }
                                }
                            }
                        )
                    }

                    // Live executable validation status
                    val customFile = remember(customPathInput) { File(customPathInput.trim()) }
                    val (pathStatusText, pathStatusColor) = when {
                        customPathInput.isBlank() -> "⚠ Enter an executable path or click Browse" to CsColors.grayTextColor
                        customFile.exists() && customFile.isFile -> "✓ Valid executable: ${customFile.name}" to CsColors.statusReadyGreen
                        else -> "⚠ File does not exist at this path" to CsColors.statusAndroidAmber
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = pathStatusText,
                        fontSize = 11.sp,
                        color = pathStatusColor,
                        fontWeight = FontWeight.Medium
                    )

                    var customTemplateInput by remember(currentConfig.customArgumentsTemplate) {
                        mutableStateOf(currentConfig.customArgumentsTemplate)
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "Arguments Template (Optional):",
                        fontSize = 12.sp,
                        color = CsColors.grayTextColor
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(40.dp)
                            .clip(CsDimens.smallShape)
                            .background(CsColors.primaryGrayBackground)
                            .border(1.dp, Color(0x33FFFFFF), CsDimens.smallShape)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        BasicTextField(
                            value = customTemplateInput,
                            onValueChange = {
                                customTemplateInput = it
                                externalPlayerManager.updateConfig(
                                    currentConfig.copy(customArgumentsTemplate = it)
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                            cursorBrush = SolidColor(Color.White)
                        )
                        if (customTemplateInput.isBlank()) {
                            Text(
                                text = "--title=\"{title}\" {url}",
                                color = Color(0x55FFFFFF),
                                fontSize = 12.sp
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = "Available tokens: {url}, {title}, {subtitles}, {user_agent}, {referer}",
                        fontSize = 11.sp,
                        color = Color(0x88FFFFFF)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TvButton(
                    text = "▶ Test Launch Active Player",
                    isPrimary = true,
                    onClick = {
                        scope.launch {
                            testResultText = "Preparing test clip…"
                            try {
                                val clip = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    java.io.File.createTempFile("cs-check-", ".mp4").apply {
                                        deleteOnExit()
                                        checkNotNull(ExternalPlayerManager::class.java.getResourceAsStream("/player-check.mp4"))
                                            .use { input -> outputStream().use { input.copyTo(it) } }
                                    }
                                }
                                testResultText = null
                                testPlayback(clip)
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                testResultText = "Test media unavailable"
                            }
                        }
                    }
                )

                testResultText?.let { feedback ->
                    Text(
                        text = feedback,
                        fontSize = 12.sp,
                        color = Color.White,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }
    }

    // Card 2: Playback Automation & Behavior
    item {
        val autoPlay by appSettings.player.autoPlayEnabled.changes().collectAsState(initial = appSettings.player.autoPlayEnabled.get())
        val episodeSync by appSettings.player.episodeSync.changes().collectAsState(initial = appSettings.player.episodeSync.get())
        val startPaused by appSettings.player.startPaused.changes().collectAsState(initial = appSettings.player.startPaused.get())

        SettingsCard(
            title = "Playback Automation & Progress",
            subtitle = "Control automatic episode transitions and watch history synchronization"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TvSwitchRow(
                    title = "Auto-play Next Episode",
                    subtitle = "Automatically trigger playback of the next sequential episode when video ends",
                    checked = autoPlay,
                    onCheckedChange = { appSettings.player.autoPlayEnabled.set(it) }
                )

                TvSwitchRow(
                    title = "Sync Watch Progress",
                    subtitle = "Record playback timestamps and keep Continue Watching updated in your Library",
                    checked = episodeSync,
                    onCheckedChange = { appSettings.player.episodeSync.set(it) }
                )

                TvSwitchRow(
                    title = "Start Playback Paused",
                    subtitle = "Open the external player in paused state instead of playing immediately",
                    checked = startPaused,
                    onCheckedChange = { appSettings.player.startPaused.set(it) }
                )
            }
        }
    }

    // Card 3: Subtitles Preferences
    item {
        val subtitleLang by appSettings.player.subtitleLanguage.changes().collectAsState(initial = appSettings.player.subtitleLanguage.get())

        val langOptions = listOf(
            "en" to "English",
            "ar" to "Arabic",
            "es" to "Spanish",
            "fr" to "French",
            "de" to "German",
            "ja" to "Japanese",
            "pt" to "Portuguese",
            "all" to "All / Auto"
        )

        SettingsCard(
            title = "Subtitles Configuration",
            subtitle = "Set default subtitle language priority for video streams"
        ) {
            TvOptionPillsRow(
                title = "Preferred Subtitle Language",
                subtitle = "External player will prioritize this language when streams contain multiple subtitle tracks",
                options = langOptions,
                selectedOption = subtitleLang,
                keySelector = { it.first },
                labelSelector = { it.second },
                onSelect = { appSettings.player.subtitleLanguage.set(it.first) }
            )
        }
    }
}

// ==========================================
// 2. DOWNLOADS & STORAGE CATEGORY
// ==========================================

private fun androidx.compose.foundation.lazy.LazyListScope.downloadsCategoryItems(
    downloadDirectoryManager: DesktopDownloadDirectoryManager?,
    appSettings: AppSettings
) {
    if (downloadDirectoryManager != null) {
        item {
            val scope = rememberCoroutineScope()
            val dirState by downloadDirectoryManager.state.collectAsState()
            var folderPathInput by remember(dirState.configuredPath) {
                mutableStateOf(dirState.configuredPath)
            }
            var folderMessage by remember { mutableStateOf<String?>(null) }

            val badgeText = when {
                dirState.isUsingFallback -> "FALLBACK ACTIVE"
                dirState.configuredPath.isNotBlank() -> "CUSTOM"
                else -> "DEFAULT"
            }
            val badgeColor = when {
                dirState.isUsingFallback -> CsColors.statusAndroidAmber
                dirState.configuredPath.isNotBlank() -> CsColors.colorPrimary
                else -> CsColors.whiteAttr20
            }

            SettingsCard(
                title = "Downloads Storage Location",
                subtitle = "Choose where movies and series are saved on your computer",
                badgeText = badgeText,
                badgeColor = badgeColor
            ) {
                // Active resolved folder
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(CsDimens.smallShape)
                        .background(CsColors.primaryGrayBackground)
                        .border(1.dp, Color(0x26FFFFFF), CsDimens.smallShape)
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Column {
                        Text(
                            text = "Active Folder:",
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CsColors.grayTextColor
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = dirState.activeFolder.absolutePath,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Status message & Free space
                val statusColor = if (dirState.isUsingFallback) CsColors.statusAndroidAmber else CsColors.statusReadyGreen
                Text(
                    text = if (dirState.isUsingFallback) "⚠ ${dirState.statusMessage}" else "✓ Status: Writable (${dirState.formattedFreeSpace})",
                    fontSize = 12.sp,
                    color = statusColor,
                    fontWeight = FontWeight.Medium
                )

                Spacer(modifier = Modifier.height(14.dp))

                // Action buttons
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TvButton(
                        text = "Browse Folder...",
                        icon = { TvIcons.Download(size = 16.dp, color = Color.White) },
                        isPrimary = true,
                        onClick = {
                            scope.launch {
                                val picked = withContext(Dispatchers.IO) {
                                    DesktopFolderPicker.pickFolder(dirState.activeFolder)
                                }
                                if (picked != null) {
                                    val res = downloadDirectoryManager.setCustomDirectory(picked.absolutePath)
                                    folderPathInput = picked.absolutePath
                                    folderMessage = when (res) {
                                        is FolderValidationResult.Valid -> "Updated download directory to: ${picked.name}"
                                        is FolderValidationResult.Error -> res.message
                                    }
                                }
                            }
                        }
                    )

                    if (dirState.configuredPath.isNotBlank() || dirState.isUsingFallback) {
                        TvButton(
                            text = "Reset to Default",
                            isPrimary = false,
                            onClick = {
                                downloadDirectoryManager.resetToDefault()
                                folderPathInput = ""
                                folderMessage = "Reset download directory to default location."
                            }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                // Manual Path Input
                Column {
                    Text(
                        text = "Or enter custom path directly:",
                        fontSize = 12.sp,
                        color = CsColors.grayTextColor
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .clip(CsDimens.smallShape)
                                .background(CsColors.primaryGrayBackground)
                                .border(1.dp, Color(0x33FFFFFF), CsDimens.smallShape)
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            BasicTextField(
                                value = folderPathInput,
                                onValueChange = { folderPathInput = it },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                                textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                                cursorBrush = SolidColor(Color.White)
                            )
                        }

                        TvButton(
                            text = "Apply",
                            isPrimary = false,
                            onClick = {
                                val res = downloadDirectoryManager.setCustomDirectory(folderPathInput)
                                folderMessage = when (res) {
                                    is FolderValidationResult.Valid -> "Successfully updated download directory."
                                    is FolderValidationResult.Error -> res.message
                                }
                            }
                        )
                    }
                }

                folderMessage?.let { msg ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = msg,
                        fontSize = 12.sp,
                        color = if (msg.contains("Successfully") || msg.contains("Updated") || msg.contains("Reset")) CsColors.statusReadyGreen else CsColors.colorOngoing,
                        fontWeight = FontWeight.Medium
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "ℹ Note: Changing the download folder applies to all new downloads. Existing completed downloads remain accessible in their original locations without moving.",
                    fontSize = 11.sp,
                    color = CsColors.grayTextColor,
                    lineHeight = 16.sp
                )
            }
        }
    }

    // Card 2: Download Limits & Concurrency
    item {
        val parallel by appSettings.general.parallelDownloads.changes().collectAsState(initial = appSettings.general.parallelDownloads.get())
        val concurrent by appSettings.general.concurrentConnections.changes().collectAsState(initial = appSettings.general.concurrentConnections.get())

        val limitOptions = listOf(1, 2, 3, 5, 8)

        SettingsCard(
            title = "Download Performance & Concurrency",
            subtitle = "Fine-tune network usage and simultaneous download streams"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                TvOptionPillsRow(
                    title = "Parallel Downloads",
                    subtitle = "Maximum number of simultaneous active episode and movie downloads",
                    options = limitOptions,
                    selectedOption = parallel,
                    keySelector = { it },
                    labelSelector = { if (it == 3) "$it (Default)" else "$it" },
                    onSelect = { appSettings.general.parallelDownloads.set(it) }
                )

                TvOptionPillsRow(
                    title = "Concurrent Connections",
                    subtitle = "Number of simultaneous TCP chunks per download stream for faster speeds",
                    options = limitOptions,
                    selectedOption = concurrent,
                    keySelector = { it },
                    labelSelector = { if (it == 3) "$it (Default)" else "$it" },
                    onSelect = { appSettings.general.concurrentConnections.set(it) }
                )
            }
        }
    }

    // Card 3: Platform Storage Directories
    item {
        SettingsCard(
            title = "System Directories & Storage",
            subtitle = "Standard paths used by CloudStream Desktop on this machine"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TvPathRow(label = "Application Config", path = PlatformPaths.configDir.absolutePath)
                TvPathRow(label = "Plugins Directory", path = PlatformPaths.pluginsDir.absolutePath)
                TvPathRow(label = "Cache Directory", path = PlatformPaths.cacheDir.absolutePath)
                TvPathRow(label = "Downloads Directory", path = PlatformPaths.downloadsDir.absolutePath)
            }
        }
    }
}

// ==========================================
// 3. APPEARANCE & UI CATEGORY
// ==========================================

private fun androidx.compose.foundation.lazy.LazyListScope.appearanceCategoryItems(
    appSettings: AppSettings
) {
    // Card 1: Accent Color
    item {
        val currentColor by appSettings.ui.primaryColor.changes().collectAsState(initial = appSettings.ui.primaryColor.get())

        val colorPalettes = listOf(
            "Normal" to ("Signature Blue" to Color(0xFF3D50FA)),
            "Cyan" to ("Cyan Glow" to Color(0xFF00E5FF)),
            "Purple" to ("Purple Nebula" to Color(0xFF7C4DFF)),
            "Red" to ("Crimson Red" to Color(0xFFF53B66)),
            "Green" to ("Emerald Green" to Color(0xFF00E676)),
            "Amber" to ("Amber Gold" to Color(0xFFFFD600))
        )

        SettingsCard(
            title = "Theme Accent Color",
            subtitle = "Primary accent color applied to interactive focus outlines, active buttons, and badges"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    colorPalettes.forEach { (colorKey, details) ->
                        val (label, color) = details
                        val isSelected = currentColor == colorKey
                        val interactionSource = remember { MutableInteractionSource() }
                        val isHovered by interactionSource.collectIsHoveredAsState()
                        val isActive = isHovered || isSelected

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(CsDimens.smallShape)
                                .background(if (isSelected) CsColors.whiteAttr20 else Color(0x0DFFFFFF))
                                .border(
                                    width = if (isSelected) 2.dp else 1.dp,
                                    color = if (isSelected) color else if (isActive) Color(0x33FFFFFF) else Color(0x14FFFFFF),
                                    shape = CsDimens.smallShape
                                )
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable(
                                    interactionSource = interactionSource,
                                    indication = null,
                                    onClick = { appSettings.ui.primaryColor.set(colorKey) }
                                )
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(color)
                                        .border(2.dp, if (isSelected) Color.White else Color(0x33FFFFFF), CircleShape)
                                )
                                Text(
                                    text = label,
                                    fontSize = 11.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (isSelected) Color.White else CsColors.grayTextColor
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Card 2: Content Details Presentation
    item {
        val castEnabled by appSettings.ui.castEnabled.changes().collectAsState(initial = appSettings.ui.castEnabled.get())
        val trailersEnabled by appSettings.ui.trailersEnabled.changes().collectAsState(initial = appSettings.ui.trailersEnabled.get())
        val kitsuEnabled by appSettings.ui.kitsuPostersEnabled.changes().collectAsState(initial = appSettings.ui.kitsuPostersEnabled.get())
        val posterShowHd by appSettings.ui.posterShowHd.changes().collectAsState(initial = appSettings.ui.posterShowHd.get())

        SettingsCard(
            title = "Content Details & Artwork Presentation",
            subtitle = "Customize metadata visibility on media details and card thumbnails"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TvSwitchRow(
                    title = "Show Cast in Details",
                    subtitle = "Display actor, actress, and director credit cards on media details pages",
                    checked = castEnabled,
                    onCheckedChange = { appSettings.ui.castEnabled.set(it) }
                )

                TvSwitchRow(
                    title = "Show Trailers in Details",
                    subtitle = "Include an official trailer preview button when YouTube links are available",
                    checked = trailersEnabled,
                    onCheckedChange = { appSettings.ui.trailersEnabled.set(it) }
                )

                TvSwitchRow(
                    title = "Enhanced Anime Artwork (Kitsu)",
                    subtitle = "Fetch high-resolution poster artwork and metadata from Kitsu for anime titles",
                    checked = kitsuEnabled,
                    onCheckedChange = { appSettings.ui.kitsuPostersEnabled.set(it) }
                )

                TvSwitchRow(
                    title = "Quality Badges on Posters",
                    subtitle = "Show resolution indicators (4K, HD, 1080p) directly on media poster thumbnails",
                    checked = posterShowHd,
                    onCheckedChange = { appSettings.ui.posterShowHd.set(it) }
                )
            }
        }
    }
}

// ==========================================
// 4. PROVIDERS & NETWORK CATEGORY
// ==========================================

private fun androidx.compose.foundation.lazy.LazyListScope.providersCategoryItems(
    appSettings: AppSettings
) {
    // Card 1: DNS over HTTPS & Proxy
    item {
        val currentDns by appSettings.general.dns.changes().collectAsState(initial = appSettings.general.dns.get())
        val jsdelivrProxy by appSettings.general.jsdelivrProxy.changes().collectAsState(initial = appSettings.general.jsdelivrProxy.get())

        val dnsProviders = listOf(
            0 to "Default / System",
            1 to "Google DNS",
            2 to "Cloudflare 1.1.1.1",
            4 to "AdGuard DNS",
            6 to "Quad9 DNS"
        )

        SettingsCard(
            title = "DNS over HTTPS (DoH) & Network Bypass",
            subtitle = "Bypass Internet Service Provider (ISP) blocks and censorship using encrypted DNS"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                TvOptionPillsRow(
                    title = "DNS over HTTPS Provider",
                    subtitle = "Encrypted DoH queries prevent ISP spoofing and resolve blocked streaming domains",
                    options = dnsProviders,
                    selectedOption = currentDns,
                    keySelector = { it.first },
                    labelSelector = { it.second },
                    onSelect = { appSettings.general.dns.set(it.first) }
                )

                TvSwitchRow(
                    title = "jsDelivr GitHub Proxy",
                    subtitle = "Route plugin and repository updates through jsDelivr CDN if raw GitHub is blocked in your country",
                    checked = jsdelivrProxy,
                    onCheckedChange = { appSettings.general.jsdelivrProxy.set(it) }
                )
            }
        }
    }

    // Card 2: Provider Content Filtering
    item {
        val subDubSet by appSettings.provider.displayDubSub.changes().collectAsState(initial = appSettings.provider.displayDubSub.get())
        val extensionLangs by appSettings.provider.extensionLanguages.changes().collectAsState(initial = appSettings.provider.extensionLanguages.get())

        val availableLangs = listOf(
            "all" to "All Languages",
            "en" to "English",
            "ar" to "Arabic",
            "es" to "Spanish",
            "fr" to "French",
            "de" to "German",
            "ja" to "Japanese"
        )

        SettingsCard(
            title = "Content & Language Filtering",
            subtitle = "Filter providers, plugins, and anime audio modes across the application"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // Sub / Dub selector
                Column {
                    Text(
                        text = "Preferred Audio / Subtitle Presentation",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Choose whether to display subbed anime, dubbed anime, or both in search and home rows",
                        fontSize = 12.sp,
                        color = CsColors.grayTextColor
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val hasSub = subDubSet.contains("Subbed")
                        val hasDub = subDubSet.contains("Dubbed")
                        val mode = when {
                            hasSub && hasDub -> "both"
                            hasSub -> "sub"
                            hasDub -> "dub"
                            else -> "both"
                        }

                        TvChip(
                            text = "All (Sub & Dub)",
                            selected = mode == "both",
                            onClick = { appSettings.provider.displayDubSub.set(setOf("Subbed", "Dubbed")) }
                        )
                        TvChip(
                            text = "Subbed Only",
                            selected = mode == "sub",
                            onClick = { appSettings.provider.displayDubSub.set(setOf("Subbed")) }
                        )
                        TvChip(
                            text = "Dubbed Only",
                            selected = mode == "dub",
                            onClick = { appSettings.provider.displayDubSub.set(setOf("Dubbed")) }
                        )
                    }
                }

                // Extension language filter
                Column {
                    Text(
                        text = "Provider Extension Languages",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Select active languages to include in provider searches and repository catalogs",
                        fontSize = 12.sp,
                        color = CsColors.grayTextColor
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        availableLangs.forEach { (code, name) ->
                            val isSelected = extensionLangs.contains(code)
                            TvChip(
                                text = name,
                                selected = isSelected,
                                onClick = {
                                    val newSet = if (isSelected) {
                                        if (extensionLangs.size > 1) extensionLangs - code else extensionLangs
                                    } else {
                                        extensionLangs + code
                                    }
                                    appSettings.provider.extensionLanguages.set(newSet)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

// ==========================================
// 5. BACKUP & ABOUT CATEGORY
// ==========================================

private fun androidx.compose.foundation.lazy.LazyListScope.backupAndAboutCategoryItems() {
    // Card 1: Configuration & Library Backup
    item {
        val scope = rememberCoroutineScope()
        var backupStatusMessage by remember { mutableStateOf<String?>(null) }
        var isSuccess by remember { mutableStateOf(true) }
        var pendingRestoreFile by remember { mutableStateOf<File?>(null) }

        SettingsCard(
            title = "Configuration & Library Backup",
            subtitle = "Export or restore your bookmarks, continue watching history, and settings"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TvButton(
                        text = "Export Backup to JSON",
                        isPrimary = true,
                        onClick = {
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    DesktopBackupManager.createBackup()
                                }
                                when (result) {
                                    is BackupResult.Success -> {
                                        isSuccess = true
                                        backupStatusMessage = "✓ Backup created: ${result.file.name} in Downloads"
                                    }
                                    is BackupResult.Error -> {
                                        isSuccess = false
                                        backupStatusMessage = "✗ Error: ${result.message}"
                                    }
                                }
                            }
                        }
                    )

                    TvButton(
                        text = "Restore Backup (JSON / ZIP / TXT)...",
                        isPrimary = false,
                        onClick = {
                            scope.launch {
                                val pickedFile = withContext(Dispatchers.IO) {
                                    DesktopFolderPicker.pickFile(
                                        dialogTitle = "Select CloudStream Backup (JSON, ZIP, TXT)",
                                        allowedExtensions = listOf("json", "zip", "txt"),
                                        initialDir = PlatformPaths.downloadsDir
                                    )
                                }
                                if (pickedFile != null) {
                                    pendingRestoreFile = pickedFile
                                }
                            }
                        }
                    )
                }

                pendingRestoreFile?.let { file ->
                    TvConfirmationDialog(
                        title = "Restore Backup?",
                        message = "Restoring from '${file.name}' will replace your current settings, bookmarks, and watch history with data from this backup.\n\nDo you want to proceed?",
                        confirmText = "Restore",
                        cancelText = "Cancel",
                        isDestructive = true,
                        onConfirm = {
                            scope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    DesktopBackupManager.restoreBackup(file)
                                }
                                when (result) {
                                    is RestoreResult.Success -> {
                                        isSuccess = true
                                        backupStatusMessage = result.message
                                    }
                                    is RestoreResult.Error -> {
                                        isSuccess = false
                                        backupStatusMessage = "✗ ${result.message}"
                                    }
                                }
                            }
                        },
                        onDismiss = {
                            pendingRestoreFile = null
                        }
                    )
                }

                backupStatusMessage?.let { msg ->
                    Text(
                        text = msg,
                        fontSize = 12.sp,
                        color = if (isSuccess) CsColors.statusReadyGreen else CsColors.colorOngoing,
                        fontWeight = FontWeight.Medium
                    )
                }

                Text(
                    text = "ℹ Backups include settings.json, library.json, and repositories.json. Supports importing legacy CloudStream Android backup ZIP/TXT files as well as Desktop JSON exports.",
                    fontSize = 11.sp,
                    color = CsColors.grayTextColor,
                    lineHeight = 16.sp
                )
            }
        }
    }

    // Card 2: Application Information
    item {
        val osInfo = "${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")})"
        val jvmInfo = "${System.getProperty("java.version")} (${System.getProperty("java.vendor")})"

        SettingsCard(
            title = "Application & Runtime Information",
            subtitle = "Environment details for troubleshooting and diagnostics"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TvPathRow(label = "Application Version", path = "CloudStream Desktop ${com.lagradost.cloudstream4.update.DesktopIdentity.version}")
                TvPathRow(label = "Java Runtime", path = jvmInfo)
                TvPathRow(label = "Operating System", path = osInfo)
            }
        }
    }

    // Card 3: Community & Official Links
    item {
        SettingsCard(
            title = "Community & Documentation",
            subtitle = "Official CloudStream open source repositories, discussions, and wiki"
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TvLinkRow(
                    label = "GitHub Repository",
                    url = "https://github.com/recloudstream/cloudstream"
                )
                TvLinkRow(
                    label = "Discord Community",
                    url = "https://discord.gg/5Hus6fM"
                )
                TvLinkRow(
                    label = "CloudStream Wiki",
                    url = "https://cloudstream.miraheze.org/"
                )
                TvLinkRow(
                    label = "QuickNovel Project",
                    url = "https://github.com/Lagradost/QuickNovel"
                )
            }
        }
    }
}

// ==========================================
// REUSABLE UI COMPONENTS
// ==========================================

@Composable
private fun SettingsCard(
    title: String,
    subtitle: String? = null,
    badgeText: String? = null,
    badgeColor: Color = CsColors.colorPrimary,
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CsDimens.shape)
            .background(CsColors.boxItemBackground)
            .border(1.dp, Color(0x1AFFFFFF), CsDimens.shape)
            .padding(20.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    if (subtitle != null) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = subtitle,
                            fontSize = 12.sp,
                            color = CsColors.grayTextColor
                        )
                    }
                }
                if (badgeText != null) {
                    TvBadge(text = badgeText, backgroundColor = badgeColor)
                }
            }

            content()
        }
    }
}

@Composable
private fun TvSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    val thumbOffset by animateDpAsState(if (checked) 20.dp else 2.dp, tween(120))
    val trackBgColor by animateColorAsState(if (checked) CsColors.colorPrimary else Color(0x26FFFFFF), tween(120))

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CsDimens.smallShape)
            .background(if (isActive) CsColors.whiteAttr20 else Color(0x08FFFFFF))
            .border(
                width = if (isActive) 2.dp else 1.dp,
                color = if (isActive) CsColors.whiteOutline else Color(0x14FFFFFF),
                shape = CsDimens.smallShape
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = { onCheckedChange(!checked) }
            )
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White
                )
                if (subtitle != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        fontSize = 11.sp,
                        color = CsColors.grayTextColor
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // Switch Track & Thumb
            Box(
                modifier = Modifier
                    .width(42.dp)
                    .height(24.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(trackBgColor)
                    .border(1.dp, if (checked) CsColors.colorPrimary else Color(0x40FFFFFF), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.CenterStart
            ) {
                Box(
                    modifier = Modifier
                        .padding(start = thumbOffset)
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                )
            }
        }
    }
}

@Composable
private fun TvRadioRow(
    title: String,
    isSelected: Boolean,
    badgeText: String? = null,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(CsDimens.smallShape)
            .background(if (isActive) CsColors.whiteAttr20 else Color(0x0DFFFFFF))
            .border(
                width = if (isActive) 2.dp else 1.dp,
                color = if (isActive) CsColors.whiteOutline else Color(0x14FFFFFF),
                shape = CsDimens.smallShape
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(if (isSelected) CsColors.colorPrimary else Color.Transparent)
                        .border(2.dp, if (isSelected) CsColors.colorPrimary else CsColors.grayTextColor, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(Color.White)
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                Text(
                    text = title,
                    fontSize = 14.sp,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    color = if (isSelected) Color.White else CsColors.textColor
                )
            }

            if (badgeText != null) {
                TvBadge(text = badgeText, backgroundColor = CsColors.whiteAttr20)
            }
        }
    }
}

@Composable
private fun <T> TvOptionPillsRow(
    title: String,
    subtitle: String? = null,
    options: List<T>,
    selectedOption: Any,
    keySelector: (T) -> Any,
    labelSelector: (T) -> String,
    onSelect: (T) -> Unit
) {
    Column {
        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White
        )
        if (subtitle != null) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = CsColors.grayTextColor
            )
        }
        Spacer(modifier = Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            options.forEach { option ->
                val isSelected = keySelector(option) == selectedOption
                TvChip(
                    text = labelSelector(option),
                    selected = isSelected,
                    onClick = { onSelect(option) }
                )
            }
        }
    }
}

@Composable
private fun TvPathRow(label: String, path: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = CsColors.textColor)
            Text(text = path, fontSize = 11.sp, color = CsColors.grayTextColor)
        }
    }
}

@Composable
private fun TvLinkRow(label: String, url: String) {
    val scope = rememberCoroutineScope()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = CsColors.textColor)
            Text(text = url, fontSize = 11.sp, color = CsColors.grayTextColor)
        }
        TvButton(
            text = "Open Link ↗",
            isPrimary = false,
            onClick = {
                scope.launch(Dispatchers.IO) {
                    try {
                        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                            Desktop.getDesktop().browse(URI.create(url))
                        } else {
                            val os = System.getProperty("os.name", "").lowercase(Locale.ROOT)
                            when {
                                os.contains("win") -> ProcessBuilder("cmd", "/c", "start", url).start()
                                os.contains("mac") -> ProcessBuilder("open", url).start()
                                else -> ProcessBuilder("xdg-open", url).start()
                            }
                        }
                    } catch (_: Throwable) {}
                }
            }
        )
    }
}
