package com.lagradost.cloudstream4.ui.extensions

import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.lagradost.cloudstream4.plugins.DesktopRepositoryManager
import com.lagradost.cloudstream4.ui.components.TvBadge
import com.lagradost.cloudstream4.ui.components.TvButton
import com.lagradost.cloudstream4.ui.components.TvChip
import com.lagradost.cloudstream4.ui.components.TvIcons
import com.lagradost.cloudstream4.ui.theme.CsColors
import com.lagradost.cloudstream4.ui.theme.CsDimens
import com.lagradost.cloudstream4.viewmodels.ExtensionPlatformCompatibility
import com.lagradost.cloudstream4.viewmodels.ExtensionsAction
import com.lagradost.cloudstream4.viewmodels.ExtensionsViewModel2
import com.lagradost.cloudstream4.viewmodels.PackageIntegrity
import com.lagradost.cloudstream4.viewmodels.Plugin
import com.lagradost.cloudstream4.viewmodels.PluginStatus
import com.lagradost.cloudstream4.viewmodels.Repository
import com.lagradost.cloudstream4.viewmodels.RepositoryStatus

/**
 * Authentic CloudStream Android TV Extensions Screen (matches repository_item_tv.xml).
 * Authentic TV tab navigation, extension cards, hover outlines,
 * Desktop Ready / Android Only compatibility badges, download progress,
 * error state reporting, and destructive operation confirmation dialogs.
 */
@Composable
fun ExtensionsScreen(
    viewModel: ExtensionsViewModel2,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    var selectedTab by remember { mutableStateOf(0) } // 0: Available, 1: Installed, 2: Repositories
    var searchQuery by remember { mutableStateOf("") }
    var showAddRepoDialog by remember { mutableStateOf(false) }
    var newRepoUrlInput by remember { mutableStateOf("") }
    var addRepoErrorMessage by remember { mutableStateOf<String?>(null) }

    // Destructive operation confirmation targets
    var pluginToUninstall by remember { mutableStateOf<Plugin?>(null) }
    var repoToRemove by remember { mutableStateOf<Repository?>(null) }
    var repoToAllowLegacy by remember { mutableStateOf<Repository?>(null) }
    var pluginToConfirm by remember { mutableStateOf<Plugin?>(null) }

    LaunchedEffect(Unit) {
        if (state.plugins.data.isEmpty()) {
            viewModel.onAction(ExtensionsAction.Init)
        }
    }

    val allPlugins = state.plugins.data.values.toList()
    val installedPlugins = allPlugins.filter { it.downloadLocation != null }
        .sortedByDescending { it.source != null }
        .distinctBy { it.downloadLocation }
    val availablePlugins = allPlugins.filter { it.downloadLocation == null }
    val configuredRepositories = state.repositories.data.values
    val installedUpdatesCount = installedPlugins.count {
        it.info.hasUpdate && it.source?.integrity == PackageIntegrity.Advertised
    }

    fun requestInstall(plugin: Plugin) {
        if (plugin.source?.integrity == PackageIntegrity.Missing) pluginToConfirm = plugin
        else viewModel.onAction(ExtensionsAction.DownloadPlugin(plugin.uuid))
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CsColors.primaryBlackBackground)
            .padding(horizontal = 28.dp, vertical = 20.dp)
    ) {
        // Top Header & Controls Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // TV Tab Navigation Chips
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TvChip(
                    text = "Available",
                    count = availablePlugins.size,
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 }
                )
                TvChip(
                    text = "Installed",
                    count = installedPlugins.size,
                    badgeCount = if (installedUpdatesCount > 0) installedUpdatesCount else null,
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 }
                )
                TvChip(
                    text = "Repositories",
                    count = configuredRepositories.size,
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 }
                )
            }

            // Top Action Buttons
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (selectedTab == 2 || configuredRepositories.isEmpty()) {
                    TvButton(
                        text = "+ Add Repository",
                        isPrimary = true,
                        onClick = {
                            newRepoUrlInput = ""
                            addRepoErrorMessage = null
                            viewModel.onAction(ExtensionsAction.SetRepositoryDialog(null))
                            showAddRepoDialog = true
                        }
                    )
                }

                TvButton(
                    text = if (selectedTab == 1) {
                        if (installedUpdatesCount > 0) "Update All ($installedUpdatesCount)" else "Check Updates"
                    } else {
                        "Refresh"
                    },
                    isPrimary = selectedTab == 1 && installedUpdatesCount > 0,
                    icon = { TvIcons.Refresh(size = 16.dp) },
                    onClick = {
                        if (selectedTab == 1 && installedUpdatesCount > 0) {
                            viewModel.onAction(ExtensionsAction.UpdateAllPlugins)
                        } else {
                            viewModel.onAction(ExtensionsAction.Init)
                        }
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Search / Filter Input for Plugins
        if (selectedTab != 2) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(CsDimens.shape)
                    .background(CsColors.primaryGrayBackground)
                    .border(1.dp, Color(0x22FFFFFF), CsDimens.shape)
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TvIcons.Search(color = CsColors.grayTextColor, size = 18.dp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Box(modifier = Modifier.weight(1f)) {
                        if (searchQuery.isEmpty()) {
                            Text(
                                text = "Filter extensions by title, provider, or language...",
                                color = CsColors.grayTextColor,
                                fontSize = 13.sp
                            )
                        }
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            textStyle = TextStyle(
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium
                            ),
                            cursorBrush = SolidColor(Color.White)
                        )
                    }
                    if (searchQuery.isNotEmpty()) {
                        Text(
                            text = "✕",
                            color = CsColors.grayTextColor,
                            fontSize = 12.sp,
                            modifier = Modifier
                                .pointerHoverIcon(PointerIcon.Hand)
                                .clickable { searchQuery = "" }
                                .padding(4.dp)
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Main List Content Area
        Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            when (selectedTab) {
                0 -> {
                    // Available Tab
                    val filtered = availablePlugins.filter { plugin ->
                        searchQuery.isBlank() ||
                            plugin.info.name.contains(searchQuery, ignoreCase = true) ||
                            (plugin.info.language?.contains(searchQuery, ignoreCase = true) == true) ||
                            (plugin.info.description?.contains(searchQuery, ignoreCase = true) == true)
                    }

                    if (configuredRepositories.isEmpty()) {
                        TvEmptyCoreOnboardingState(
                            onAddRepository = {
                                newRepoUrlInput = ""
                                addRepoErrorMessage = null
                                viewModel.onAction(ExtensionsAction.SetRepositoryDialog(null))
                                showAddRepoDialog = true
                            },
                            onSelectSuggested = { url ->
                                newRepoUrlInput = url
                                addRepoErrorMessage = null
                                viewModel.onAction(ExtensionsAction.SetRepositoryDialog(null))
                                showAddRepoDialog = true
                            }
                        )
                    } else if (allPlugins.isEmpty()) {
                        TvLoadingState(text = "Fetching repository plugins...")
                    } else if (filtered.isEmpty()) {
                        TvEmptyState(
                            title = "No Available Extensions Found",
                            subtitle = if (searchQuery.isNotBlank()) "No extensions matched '$searchQuery'" else "All extensions from added repositories are currently installed."
                        )
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 32.dp)
                        ) {
                            items(filtered, key = { it.uuid.toString() }) { plugin ->
                                TvExtensionCard(
                                    plugin = plugin,
                                    allowUnverified = state.repositories[plugin.repository]?.info?.allowUnverifiedManualInstalls == true,
                                    onInstall = { requestInstall(plugin) },
                                    onUninstall = { pluginToUninstall = plugin }
                                )
                            }
                        }
                    }
                }
                1 -> {
                    // Installed Tab
                    val filtered = installedPlugins.filter { plugin ->
                        searchQuery.isBlank() ||
                            plugin.info.name.contains(searchQuery, ignoreCase = true) ||
                            (plugin.info.language?.contains(searchQuery, ignoreCase = true) == true) ||
                            (plugin.info.description?.contains(searchQuery, ignoreCase = true) == true)
                    }

                    if (filtered.isEmpty()) {
                        TvEmptyState(
                            title = "No Extensions Installed",
                            subtitle = if (configuredRepositories.isEmpty()) {
                                "Add an external community repository to discover and install extensions."
                            } else {
                                "Switch to the 'Available' tab to install extensions for CloudStream Desktop."
                            }
                        )
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 32.dp)
                        ) {
                            items(filtered, key = { it.uuid.toString() }) { plugin ->
                                TvExtensionCard(
                                    plugin = plugin,
                                    allowUnverified = state.repositories[plugin.repository]?.info?.allowUnverifiedManualInstalls == true,
                                    onInstall = { requestInstall(plugin) },
                                    onUninstall = { pluginToUninstall = plugin }
                                )
                            }
                        }
                    }
                }
                2 -> {
                    // Repositories Tab
                    if (configuredRepositories.isEmpty()) {
                        TvEmptyCoreOnboardingState(
                            onAddRepository = {
                                newRepoUrlInput = ""
                                addRepoErrorMessage = null
                                viewModel.onAction(ExtensionsAction.SetRepositoryDialog(null))
                                showAddRepoDialog = true
                            },
                            onSelectSuggested = { url ->
                                newRepoUrlInput = url
                                addRepoErrorMessage = null
                                viewModel.onAction(ExtensionsAction.SetRepositoryDialog(null))
                                showAddRepoDialog = true
                            }
                        )
                    } else {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(bottom = 32.dp)
                        ) {
                            items(configuredRepositories.toList(), key = { it.uuid.toString() }) { repo ->
                                val repoPluginCount = allPlugins.count { it.repository == repo.uuid }
                                TvRepositoryCard(
                                    repo = repo,
                                    pluginCount = repoPluginCount,
                                    onRefresh = { viewModel.onAction(ExtensionsAction.ReloadRepository(repo.uuid)) },
                                    onToggleLegacy = {
                                        if (repo.info.allowUnverifiedManualInstalls) {
                                            viewModel.onAction(ExtensionsAction.SetUnverifiedManualInstalls(repo.uuid, false))
                                        } else repoToAllowLegacy = repo
                                    },
                                    onDelete = { repoToRemove = repo }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Add Repository Dialog (Binds local state & ViewModel state for real-time validation and error reporting)
    val addDialogState = state.addDialog
    val isDialogVisible = showAddRepoDialog || (addDialogState != null)

    if (isDialogVisible) {
        val isLoading = addDialogState?.loading == true
        val vmError = addDialogState?.error
        val effectiveErrorMessage = addRepoErrorMessage ?: vmError?.let { err ->
            val msg = err.message ?: ""
            when {
                msg.contains("404") -> "Repository not found (HTTP 404). Check the URL points to a raw repo.json manifest."
                msg.contains("403") -> "Access denied (HTTP 403). The repository host blocked the request."
                err is java.net.UnknownHostException -> "Host unreachable. Verify URL or check your internet connection."
                err is java.net.SocketTimeoutException -> "Connection timed out. The server took too long to respond."
                err is kotlinx.serialization.SerializationException -> "Invalid repository format: manifest is not valid CloudStream repo.json."
                else -> err.message ?: "Failed to connect to repository."
            }
        }

        AlertDialog(
            onDismissRequest = {
                if (!isLoading) {
                    showAddRepoDialog = false
                    addRepoErrorMessage = null
                    viewModel.onAction(ExtensionsAction.SetRepositoryDialog(null))
                }
            },
            title = {
                Text(
                    text = "Add Extension Repository",
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            },
            text = {
                Column {
                    Text(
                        text = "Enter a raw repository JSON URL (supports https://, http://, or cloudstreamrepo://):",
                        fontSize = 13.sp,
                        color = CsColors.grayTextColor
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp)
                            .clip(CsDimens.smallShape)
                            .background(CsColors.primaryGrayBackground)
                            .border(1.dp, Color(0x33FFFFFF), CsDimens.smallShape)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        BasicTextField(
                            value = newRepoUrlInput,
                            onValueChange = {
                                if (!isLoading) {
                                    newRepoUrlInput = it
                                    addRepoErrorMessage = null
                                    if (addDialogState?.error != null) {
                                        viewModel.onAction(ExtensionsAction.SetRepositoryDialog(null))
                                    }
                                }
                            },
                            enabled = !isLoading,
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            textStyle = TextStyle(color = if (isLoading) CsColors.grayTextColor else Color.White, fontSize = 13.sp),
                            cursorBrush = SolidColor(Color.White)
                        )
                    }

                    // Suggested Community Repositories quick-fill chips
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Suggested Community Repositories:",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CsColors.grayTextColor
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        TvChip(
                            text = "Re-3arabi (Desktop Community)",
                            selected = false,
                            onClick = {
                                if (!isLoading) {
                                    newRepoUrlInput = DesktopRepositoryManager.SUGGESTED_REPOSITORIES.firstOrNull()?.url ?: ""
                                    addRepoErrorMessage = null
                                    if (addDialogState?.error != null) {
                                        viewModel.onAction(ExtensionsAction.SetRepositoryDialog(null))
                                    }
                                }
                            }
                        )
                        TvChip(
                            text = "Official Community",
                            selected = false,
                            onClick = {
                                if (!isLoading) {
                                    newRepoUrlInput = DesktopRepositoryManager.SUGGESTED_REPOSITORIES.getOrNull(1)?.url ?: ""
                                    addRepoErrorMessage = null
                                    if (addDialogState?.error != null) {
                                        viewModel.onAction(ExtensionsAction.SetRepositoryDialog(null))
                                    }
                                }
                            }
                        )
                    }

                    // Loading State indicator
                    if (isLoading) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                color = CsColors.colorPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "Validating and fetching repository manifest...",
                                color = CsColors.colorPrimary,
                                fontSize = 12.sp
                            )
                        }
                    }

                    // Actionable Error Message Display
                    effectiveErrorMessage?.let { err ->
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(text = err, color = CsColors.statusIncompatibleRed, fontSize = 12.sp)
                    }
                }
            },
            confirmButton = {
                TvButton(
                    text = if (isLoading) "Adding..." else "Add",
                    isPrimary = true,
                    onClick = {
                        if (!isLoading) {
                            val trimmed = newRepoUrlInput.trim()
                            val normalized = DesktopRepositoryManager.normalizeUrl(trimmed)
                            if (normalized.startsWith("http://") || normalized.startsWith("https://")) {
                                val isDuplicate = configuredRepositories.any {
                                    DesktopRepositoryManager.normalizeUrl(it.info.url).equals(normalized, ignoreCase = true)
                                }
                                if (isDuplicate) {
                                    val dupName = configuredRepositories.firstOrNull {
                                        DesktopRepositoryManager.normalizeUrl(it.info.url).equals(normalized, ignoreCase = true)
                                    }?.info?.name ?: "Existing"
                                    addRepoErrorMessage = "This repository is already configured ('$dupName')."
                                } else {
                                    addRepoErrorMessage = null
                                    viewModel.onAction(ExtensionsAction.DownloadRepositoryWithDialog(trimmed))
                                    showAddRepoDialog = false
                                }
                            } else {
                                addRepoErrorMessage = "URL must start with http://, https://, or cloudstreamrepo://"
                            }
                        }
                    }
                )
            },
            dismissButton = {
                TvButton(
                    text = "Cancel",
                    onClick = {
                        if (!isLoading) {
                            showAddRepoDialog = false
                            addRepoErrorMessage = null
                            viewModel.onAction(ExtensionsAction.SetRepositoryDialog(null))
                        }
                    }
                )
            },
            containerColor = CsColors.boxItemBackground,
            shape = CsDimens.shape
        )
    }

    // Confirmation Dialog before Destructive Plugin Uninstallation
    pluginToUninstall?.let { plugin ->
        AlertDialog(
            onDismissRequest = { pluginToUninstall = null },
            title = {
                Text(
                    text = "Uninstall Extension",
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            },
            text = {
                Text(
                    text = "Are you sure you want to uninstall \"${plugin.info.name}\"?\nAll providers and extractors registered by this extension will be unloaded from CloudStream Desktop.",
                    fontSize = 13.sp,
                    color = CsColors.grayTextColor
                )
            },
            confirmButton = {
                TvButton(
                    text = "Uninstall",
                    isPrimary = true,
                    onClick = {
                        viewModel.onAction(ExtensionsAction.DeletePlugin(plugin.uuid))
                        pluginToUninstall = null
                    }
                )
            },
            dismissButton = {
                TvButton(
                    text = "Cancel",
                    onClick = { pluginToUninstall = null }
                )
            },
            containerColor = CsColors.boxItemBackground,
            shape = CsDimens.shape
        )
    }

    // Confirmation Dialog before Destructive Repository Removal
    repoToRemove?.let { repo ->
        AlertDialog(
            onDismissRequest = { repoToRemove = null },
            title = {
                Text(
                    text = "Remove Repository",
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            },
            text = {
                Text(
                    text = "Are you sure you want to remove \"${repo.info.name}\"?\nExtensions already installed from this repository will remain installed.",
                    fontSize = 13.sp,
                    color = CsColors.grayTextColor
                )
            },
            confirmButton = {
                TvButton(
                    text = "Remove",
                    isPrimary = true,
                    onClick = {
                        viewModel.onAction(ExtensionsAction.DeleteRepository(repo.uuid))
                        repoToRemove = null
                    }
                )
            },
            dismissButton = {
                TvButton(
                    text = "Cancel",
                    onClick = { repoToRemove = null }
                )
            },
            containerColor = CsColors.boxItemBackground,
            shape = CsDimens.shape
        )
    }

    repoToAllowLegacy?.let { repo ->
        AlertDialog(
            onDismissRequest = { repoToAllowLegacy = null },
            title = { Text("Allow legacy installs?") },
            text = {
                Text("Allow manual installs without a checksum from ${repo.info.name}. Each install still requires confirmation. Extensions run with the application's privileges.")
            },
            confirmButton = {
                TvButton(text = "Allow for this repository", isPrimary = true, onClick = {
                    viewModel.onAction(ExtensionsAction.SetUnverifiedManualInstalls(repo.uuid, true))
                    repoToAllowLegacy = null
                })
            },
            dismissButton = { TvButton(text = "Cancel", onClick = { repoToAllowLegacy = null }) },
            containerColor = CsColors.boxItemBackground,
            shape = CsDimens.shape
        )
    }

    pluginToConfirm?.let { plugin ->
        AlertDialog(
            onDismissRequest = { pluginToConfirm = null },
            title = { Text("Install without checksum verification?") },
            text = { Text("${plugin.info.name} v${plugin.info.version} has no JVM SHA-256 checksum. Install it only if you trust the repository and extension.") },
            confirmButton = {
                TvButton(text = "Install unverified", isPrimary = true, onClick = {
                    plugin.source?.let { source ->
                        viewModel.onAction(ExtensionsAction.ConfirmUnverifiedPlugin(plugin.uuid, source, plugin.info.version))
                    }
                    pluginToConfirm = null
                })
            },
            dismissButton = { TvButton(text = "Cancel", onClick = { pluginToConfirm = null }) },
            containerColor = CsColors.boxItemBackground,
            shape = CsDimens.shape
        )
    }

    // Update All Plugins Progress / Results Dialog
    state.updateAllPluginsDialog?.let { dialogState ->
        val isFinished = dialogState.total == 0 || dialogState.progress >= dialogState.total
        val progressFraction = if (dialogState.total > 0) {
            (dialogState.progress.toFloat() / dialogState.total.toFloat()).coerceIn(0f, 1f)
        } else {
            1f
        }

        AlertDialog(
            onDismissRequest = {
                viewModel.onAction(ExtensionsAction.CancelPluginsUpdate)
            },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TvIcons.Refresh(
                        size = 20.dp,
                        color = if (isFinished) CsColors.statusReadyGreen else CsColors.colorPrimary
                    )
                    Text(
                        text = if (isFinished) "Extension Updates Complete" else "Updating Extensions...",
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (dialogState.total == 0) {
                        Text(
                            text = "No installed extensions found to update.",
                            fontSize = 13.sp,
                            color = CsColors.grayTextColor
                        )
                    } else {
                        Text(
                            text = if (isFinished) {
                                "Processed ${dialogState.total} extensions: ${dialogState.downloaded} updated, ${dialogState.failed} failed."
                            } else {
                                "Updating ${dialogState.progress} of ${dialogState.total} extensions..."
                            },
                            fontSize = 13.sp,
                            color = CsColors.textColor
                        )

                        // Visual progress bar
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(CsColors.whiteAttr20)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(fraction = progressFraction)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(
                                        if (dialogState.failed > 0 && isFinished) CsColors.statusAndroidAmber
                                        else CsColors.colorPrimary
                                    )
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "✓ ${dialogState.downloaded} updated",
                                fontSize = 12.sp,
                                color = CsColors.statusReadyGreen
                            )
                            if (dialogState.failed > 0) {
                                Text(
                                    text = "✗ ${dialogState.failed} failed",
                                    fontSize = 12.sp,
                                    color = CsColors.statusIncompatibleRed
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (isFinished) {
                    TvButton(
                        text = "Done",
                        isPrimary = true,
                        onClick = { viewModel.onAction(ExtensionsAction.CancelPluginsUpdate) }
                    )
                }
            },
            dismissButton = {
                if (!isFinished) {
                    TvButton(
                        text = "Cancel",
                        onClick = { viewModel.onAction(ExtensionsAction.CancelPluginsUpdate) }
                    )
                }
            },
            containerColor = CsColors.boxItemBackground,
            shape = CsDimens.shape
        )
    }
}

/**
 * Authentic CloudStream Android TV Extension Card (matches repository_item_tv.xml).
 */
@Composable
private fun TvExtensionCard(
    plugin: Plugin,
    allowUnverified: Boolean,
    onInstall: () -> Unit,
    onUninstall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val integrity = plugin.source?.integrity
    val canInstall = integrity == PackageIntegrity.Advertised || integrity == PackageIntegrity.Missing && allowUnverified
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    val scale by animateFloatAsState(
        targetValue = if (isActive) 1.01f else 1.0f,
        animationSpec = tween(120)
    )

    Box(
        modifier = modifier
            .fillMaxWidth()
            .scale(scale)
            .clip(CsDimens.shape)
            .background(CsColors.boxItemBackground)
            .then(
                if (isActive) Modifier.border(2.dp, CsColors.whiteOutline, CsDimens.shape)
                else Modifier.border(1.dp, Color(0x1AFFFFFF), CsDimens.shape)
            )
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Extension Icon
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CsDimens.smallShape)
                    .background(Color(0xFF222630))
                    .border(1.dp, Color(0x22FFFFFF), CsDimens.smallShape),
                contentAlignment = Alignment.Center
            ) {
                if (!plugin.info.iconUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = plugin.info.iconUrl,
                        contentDescription = plugin.info.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    TvIcons.Extensions(size = 20.dp, color = CsColors.grayTextColor)
                }
            }

            Spacer(modifier = Modifier.width(16.dp))

            // Details Column
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = plugin.info.name,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    Text(
                        text = "v${plugin.info.version}",
                        fontSize = 12.sp,
                        color = CsColors.grayTextColor
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                // Badges Row (Languages + Desktop Platform Compatibility + Update Info)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    // Language Badge
                    val langText = plugin.info.language ?: "All"
                    TvBadge(text = langText, backgroundColor = CsColors.whiteAttr20)

                    // Desktop Compatibility Badge
                    when (plugin.info.compatibility) {
                        ExtensionPlatformCompatibility.DesktopCompatible -> {
                            TvBadge(text = "Desktop Ready", backgroundColor = CsColors.statusReadyGreen)
                        }
                        ExtensionPlatformCompatibility.AndroidOnly -> {
                            TvBadge(text = "Android Only", backgroundColor = CsColors.statusAndroidAmber)
                        }
                        ExtensionPlatformCompatibility.Invalid -> {
                            TvBadge(text = "Incompatible", backgroundColor = CsColors.statusIncompatibleRed)
                        }
                    }

                    if (plugin.downloadLocation != null && plugin.info.compatibility == ExtensionPlatformCompatibility.DesktopCompatible) {
                        TvBadge(
                            text = if (plugin.info.installedChecksumVerified) "Checksum verified" else "Installed · unverified",
                            backgroundColor = if (plugin.info.installedChecksumVerified) CsColors.statusReadyGreen else CsColors.statusAndroidAmber
                        )
                    }
                    // Update Notice Badge
                    if (plugin.info.hasUpdate && plugin.info.installedVersion != null) {
                        TvBadge(
                            text = "Update: v${plugin.info.installedVersion} → v${plugin.info.version}",
                            backgroundColor = CsColors.colorPrimary
                        )
                    }
                }

                if (plugin.downloadLocation == null || plugin.info.hasUpdate) {
                    val integrityText = when (integrity) {
                        PackageIntegrity.Advertised -> "SHA-256 provided"
                        PackageIntegrity.Missing -> if (allowUnverified) "No JVM checksum · manual confirmation required"
                            else "No JVM checksum · installation blocked"
                        PackageIntegrity.Invalid -> "Invalid JVM checksum · installation blocked"
                        null -> null
                    }
                    if (integrityText != null) Text(integrityText, fontSize = 11.sp, color = CsColors.grayTextColor)
                }

                // Error Message if failed
                if (plugin.status is PluginStatus.Failed) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Install failed: ${(plugin.status as PluginStatus.Failed).cause.message ?: "Unknown error"}",
                        fontSize = 11.sp,
                        color = CsColors.statusIncompatibleRed,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(16.dp))

            // Action Buttons
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (plugin.status is PluginStatus.Downloading) {
                    val dl = plugin.status as PluginStatus.Downloading
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            color = CsColors.colorPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(22.dp)
                        )
                        val total = dl.total
                        val progressText = if (total != null && total > 0) {
                            "${(dl.progress * 100 / total)}%"
                        } else {
                            "${dl.progress / 1024} KB"
                        }
                        Text(text = progressText, fontSize = 12.sp, color = CsColors.colorPrimary)
                    }
                } else if (plugin.status is PluginStatus.Failed && canInstall) {
                    TvButton(
                        text = "Retry",
                        isPrimary = true,
                        onClick = onInstall
                    )
                } else if (plugin.downloadLocation != null) {
                    if (plugin.info.hasUpdate && canInstall) {
                        TvButton(
                            text = if (integrity == PackageIntegrity.Missing) "Review unverified update" else "Update",
                            isPrimary = true,
                            onClick = onInstall
                        )
                    }
                    TvButton(
                        text = "Uninstall",
                        onClick = onUninstall
                    )
                } else if (canInstall) {
                    TvButton(
                        text = if (integrity == PackageIntegrity.Missing) "Review unverified install" else "Install",
                        isPrimary = true,
                        onClick = onInstall
                    )
                }
            }
        }
    }
}

/**
 * TV-styled Repository Card displaying status, plugin count, and individual refresh/remove controls.
 */
@Composable
private fun TvRepositoryCard(
    repo: Repository,
    pluginCount: Int,
    onRefresh: () -> Unit,
    onToggleLegacy: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(CsDimens.shape)
            .background(CsColors.boxItemBackground)
            .border(1.dp, Color(0x1AFFFFFF), CsDimens.shape)
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = repo.info.name,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    // Repository Status Badge
                    when (repo.status) {
                        is RepositoryStatus.Loading -> {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                CircularProgressIndicator(color = CsColors.colorPrimary, strokeWidth = 2.dp, modifier = Modifier.size(12.dp))
                                Text(text = "Refreshing", fontSize = 11.sp, color = CsColors.colorPrimary)
                            }
                        }
                        is RepositoryStatus.Failure -> {
                            TvBadge(text = "Error / Unreachable", backgroundColor = CsColors.statusIncompatibleRed)
                        }
                        is RepositoryStatus.Success -> {
                            TvBadge(text = "$pluginCount plugins", backgroundColor = CsColors.whiteAttr20)
                        }
                    }
                }

                repo.info.description?.let { desc ->
                    if (desc.isNotBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = desc,
                            fontSize = 12.sp,
                            color = CsColors.textColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = DesktopRepositoryManager.redactRepositoryUrl(repo.info.url),
                    fontSize = 11.sp,
                    color = CsColors.grayTextColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (repo.info.allowUnverifiedManualInstalls) {
                    Text("Legacy manual installs allowed", fontSize = 11.sp, color = CsColors.colorOngoing)
                }

                if (repo.status is RepositoryStatus.Failure) {
                    val errMessage = (repo.status as RepositoryStatus.Failure).cause.message ?: "Failed to connect to repository"
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Error: $errMessage",
                        fontSize = 11.sp,
                        color = CsColors.colorOngoing,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.width(16.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TvButton(
                    text = if (repo.status is RepositoryStatus.Failure) "Retry" else "Refresh",
                    icon = { TvIcons.Refresh(size = 14.dp) },
                    onClick = onRefresh
                )
                if (!repo.isLocal) {
                    TvButton(
                        text = if (repo.info.allowUnverifiedManualInstalls) "Revoke legacy exception" else "Allow legacy installs",
                        onClick = onToggleLegacy
                    )
                }
                TvButton(
                    text = "Remove",
                    onClick = onDelete
                )
            }
        }
    }
}

@Composable
private fun TvLoadingState(text: String) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator(
                color = CsColors.colorPrimary,
                strokeWidth = 3.dp,
                modifier = Modifier.size(44.dp)
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(text = text, color = CsColors.grayTextColor, fontSize = 14.sp)
        }
    }
}

@Composable
private fun TvEmptyCoreOnboardingState(
    onAddRepository: () -> Unit,
    onSelectSuggested: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .width(580.dp)
                .clip(CsDimens.shape)
                .background(CsColors.boxItemBackground)
                .border(1.dp, Color(0x22FFFFFF), CsDimens.shape)
                .padding(28.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF222630))
                    .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(14.dp)),
                contentAlignment = Alignment.Center
            ) {
                TvIcons.Extensions(size = 28.dp, color = CsColors.colorPrimary)
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "No Repositories Configured",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "CloudStream Desktop is an empty-core media application with zero bundled content providers.\n\nTo discover, install, and update community extensions, add an external repository.",
                fontSize = 13.sp,
                color = CsColors.grayTextColor,
                lineHeight = 18.sp,
                modifier = Modifier.padding(horizontal = 12.dp)
            )

            Spacer(modifier = Modifier.height(20.dp))

            TvButton(
                text = "+ Add Repository",
                isPrimary = true,
                onClick = onAddRepository
            )

            Spacer(modifier = Modifier.height(22.dp))

            Text(
                text = "Suggested Community Repositories:",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = CsColors.grayTextColor
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TvChip(
                    text = "Re-3arabi (Desktop)",
                    selected = false,
                    onClick = {
                        val url = DesktopRepositoryManager.SUGGESTED_REPOSITORIES.firstOrNull()?.url ?: ""
                        onSelectSuggested(url)
                    }
                )
                TvChip(
                    text = "Official Community",
                    selected = false,
                    onClick = {
                        val url = DesktopRepositoryManager.SUGGESTED_REPOSITORIES.getOrNull(1)?.url ?: ""
                        onSelectSuggested(url)
                    }
                )
            }
        }
    }
}

@Composable
private fun TvEmptyState(title: String, subtitle: String) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            Text(
                text = title,
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = CsColors.textColor
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                fontSize = 13.sp,
                color = CsColors.grayTextColor
            )
        }
    }
}
