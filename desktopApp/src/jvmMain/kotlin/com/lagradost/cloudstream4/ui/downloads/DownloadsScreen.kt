// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.ui.downloads

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import com.lagradost.cloudstream4.downloader.RecoveredVideo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.lagradost.cloudstream4.downloader.DownloadQueueState
import com.lagradost.cloudstream4.ui.components.TvBadge
import com.lagradost.cloudstream4.ui.components.TvButton
import com.lagradost.cloudstream4.ui.components.TvIcons
import com.lagradost.cloudstream4.ui.components.tvHoverFocusable
import com.lagradost.cloudstream4.ui.theme.CsColors
import com.lagradost.cloudstream4.ui.theme.CsDimens
import com.lagradost.cloudstream4.viewmodels.DownloadEntryUiState
import com.lagradost.cloudstream4.viewmodels.DownloadItemUiState
import com.lagradost.cloudstream4.viewmodels.DownloadsViewModel
import com.lagradost.cloudstream4.viewmodels.SeasonGroupUiState

/**
 * Authentic CloudStream Android TV Downloads Screen.
 * Implements the TV downloads interface (fragment_download_tv.xml / fragment_download.xml)
 * with TV header bar, active download management, and completed offline content presentation.
 */
@Composable
fun DownloadsScreen(
    viewModel: DownloadsViewModel,
    onPlayCompleted: ((DownloadItemUiState) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CsColors.primaryBlackBackground)
    ) {
        // Authentic TV Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = "Downloads",
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )

                val badgeText = when {
                    uiState.totalCount == 0 -> "0 items"
                    uiState.totalActiveCount > 0 && uiState.totalCompletedCount > 0 ->
                        "${uiState.totalActiveCount} active • ${uiState.totalCompletedCount} completed"
                    uiState.totalActiveCount > 0 -> "${uiState.totalActiveCount} active"
                    else -> "${uiState.totalCompletedCount} completed"
                }

                TvBadge(
                    text = badgeText,
                    backgroundColor = CsColors.whiteAttr20,
                    textColor = CsColors.textColor
                )
            }

            RescanDownloads(viewModel)
            // Clear Completed action (only shown when completed items exist)
            if (uiState.totalCompletedCount > 0) {
                TvButton(
                    text = "Clear Completed",
                    onClick = { viewModel.clearCompletedHistory() },
                    icon = {
                        TvIcons.Trash(
                            size = 14.dp,
                            color = CsColors.textColor
                        )
                    }
                )
            }
        }

        // 1dp Divider matching TV layout
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(CsColors.iconGrayBackground)
        )

        // Main Body: Empty State or Active/Completed Lists
        if (uiState.totalCount == 0) {
            EmptyDownloadsState()
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp),
                contentPadding = PaddingValues(vertical = 24.dp)
            ) {
                if (uiState.activeEntries.isNotEmpty()) {
                    item { SectionHeader("Active Downloads", uiState.totalActiveCount) }
                    downloadEntries(uiState.activeEntries, viewModel, active = true)
                }
                if (uiState.completedEntries.isNotEmpty()) {
                    item {
                        SectionHeader(
                            "Completed Downloads",
                            uiState.totalCompletedCount,
                            if (uiState.activeEntries.isEmpty()) Modifier else Modifier.padding(top = 24.dp)
                        )
                    }
                    downloadEntries(uiState.completedEntries, viewModel, active = false, onPlayCompleted = onPlayCompleted)
                }
            }
        }
    }
}

/**
 * Section Title Header with count.
 */
@Composable
private fun SectionHeader(
    title: String,
    count: Int,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = title,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = Color.White
        )
        TvBadge(
            text = "$count",
            backgroundColor = CsColors.whiteAttr20,
            textColor = CsColors.textColor
        )
    }
}

/**
 * Active Download Card displaying state, progress, speed, and lifecycle controls.
 */
@Composable
private fun ActiveDownloadCard(
    item: DownloadItemUiState,
    viewModel: DownloadsViewModel,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(CsDimens.shape)
            .background(CsColors.boxItemBackground)
            .tvHoverFocusable(shape = CsDimens.shape)
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Poster thumbnail
            ThumbnailBox(
                posterUrl = item.posterUrl,
                title = item.title
            )

            Spacer(modifier = Modifier.width(16.dp))

            // Details and Progress Column
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Title & State Badge
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = item.title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )

                    DownloadStateBadge(state = item.state)
                }

                // Episode Information
                val episodeInfo = item.episodeInfo
                if (episodeInfo != null) {
                    Text(
                        text = episodeInfo,
                        fontSize = 12.sp,
                        color = CsColors.grayTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Progress Bar
                DownloadProgressBar(
                    progressPercentage = item.progressPercentage,
                    isActive = item.isActive
                )

                // Metrics Row (Size, Speed, Percent)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = item.sizeText,
                            fontSize = 12.sp,
                            color = CsColors.grayTextColor
                        )

                        if (item.speedText.isNotBlank()) {
                            Text(
                                text = "•  ${item.speedText}",
                                fontSize = 12.sp,
                                color = CsColors.colorAccent,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    val progressPercentage = item.progressPercentage
                    if (progressPercentage != null) {
                        Text(
                            text = "${progressPercentage.toInt()}%",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }

                // Error message banner (if present)
                val errorMessage = item.errorMessage
                if (!errorMessage.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(4.dp))
                            .background(CsColors.statusIncompatibleRed.copy(alpha = 0.15f))
                            .border(1.dp, CsColors.statusIncompatibleRed.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = errorMessage,
                            fontSize = 12.sp,
                            color = Color(0xFFFF8888),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Action Controls
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (item.canPause) {
                    TvButton(
                        text = "Pause",
                        onClick = { viewModel.pause(item.id) },
                        icon = { TvIcons.Pause(size = 14.dp, color = CsColors.textColor) }
                    )
                }

                if (item.canResume) {
                    TvButton(
                        text = "Resume",
                        onClick = { viewModel.resume(item.id) },
                        isPrimary = true,
                        icon = { TvIcons.Play(size = 14.dp, color = Color.White) }
                    )
                }

                if (item.canCancel) {
                    TvButton(
                        text = "Cancel",
                        onClick = { viewModel.cancel(item.id) },
                        icon = { TvIcons.Close(size = 14.dp, color = CsColors.textColor) }
                    )
                }

                if (item.canRetry) {
                    TvButton(
                        text = "Retry",
                        onClick = { viewModel.retry(item.id) },
                        isPrimary = true,
                        icon = { TvIcons.Refresh(size = 14.dp, color = Color.White) }
                    )
                }

                if (item.canRemove && (item.isCancelled || item.isFailed)) {
                    TvButton(
                        text = "Remove",
                        onClick = { viewModel.removeFromHistory(item.id) },
                        icon = { TvIcons.Trash(size = 14.dp, color = CsColors.textColor) }
                    )
                }
            }
        }
    }
}

/**
 * Completed Download Card displaying metadata, file size, folder action, and remove history.
 */
@Composable
private fun CompletedDownloadCard(
    item: DownloadItemUiState,
    viewModel: DownloadsViewModel,
    onPlayCompleted: ((DownloadItemUiState) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(CsDimens.shape)
            .background(CsColors.boxItemBackground)
            .tvHoverFocusable(shape = CsDimens.shape)
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Poster thumbnail
            ThumbnailBox(
                posterUrl = item.posterUrl,
                title = item.title
            )

            Spacer(modifier = Modifier.width(16.dp))

            // Details Column
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Title & Completed Badge
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = item.title,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )

                    TvBadge(
                        text = "COMPLETED",
                        backgroundColor = CsColors.statusReadyGreen
                    )
                }

                // Episode Information
                val episodeInfo = item.episodeInfo
                if (episodeInfo != null) {
                    Text(
                        text = episodeInfo,
                        fontSize = 12.sp,
                        color = CsColors.grayTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // File Size & Location
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = item.downloadedBytesText,
                        fontSize = 12.sp,
                        color = CsColors.grayTextColor,
                        fontWeight = FontWeight.Medium
                    )

                    Text(
                        text = "•  ${item.destinationPath}",
                        fontSize = 11.sp,
                        color = CsColors.grayTextColor.copy(alpha = 0.6f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Action Controls: Play Offline, Open Folder & Remove from History
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (onPlayCompleted != null) {
                    TvButton(
                        text = "Play",
                        isPrimary = true,
                        onClick = { onPlayCompleted(item) },
                        icon = { TvIcons.Play(size = 14.dp, color = Color.White) }
                    )
                }

                TvButton(
                    text = "Open Folder",
                    onClick = { viewModel.openFolder(item.id) },
                    icon = { TvIcons.Folder(size = 14.dp, color = CsColors.textColor) }
                )

                TvButton(
                    text = "Remove",
                    onClick = { viewModel.removeFromHistory(item.id) },
                    icon = { TvIcons.Trash(size = 14.dp, color = CsColors.textColor) }
                )
            }
        }
    }
}

/**
 * Thumbnail poster box with fallback placeholder.
 */
@Composable
private fun ThumbnailBox(
    posterUrl: String?,
    title: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(width = 56.dp, height = 78.dp)
            .clip(CsDimens.smallShape)
            .background(CsColors.iconGrayBackground),
        contentAlignment = Alignment.Center
    ) {
        if (!posterUrl.isNullOrBlank()) {
            AsyncImage(
                model = posterUrl,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            TvIcons.Download(
                size = 28.dp,
                color = CsColors.grayTextColor
            )
        }
    }
}

/**
 * State badge with authentic CloudStream TV colors.
 */
@Composable
private fun DownloadStateBadge(state: DownloadQueueState) {
    val (text, bgColor) = when (state) {
        DownloadQueueState.DOWNLOADING -> "DOWNLOADING" to CsColors.colorPrimary
        DownloadQueueState.PENDING -> "PENDING" to CsColors.whiteAttr40
        DownloadQueueState.PAUSED -> "PAUSED" to CsColors.statusAndroidAmber
        DownloadQueueState.COMPLETED -> "COMPLETED" to CsColors.statusReadyGreen
        DownloadQueueState.FAILED -> "FAILED" to CsColors.statusIncompatibleRed
        DownloadQueueState.CANCELLED -> "CANCELLED" to CsColors.grayTextColor
    }

    TvBadge(
        text = text,
        backgroundColor = bgColor
    )
}

/**
 * Sleek progress bar supporting determinate percentages and indeterminate streaming.
 */
@Composable
private fun DownloadProgressBar(
    progressPercentage: Float?,
    isActive: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(3.dp))
            .background(CsColors.iconGrayBackground)
    ) {
        if (progressPercentage != null) {
            val fraction = (progressPercentage / 100f).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fraction)
                    .background(CsColors.colorPrimary)
            )
        } else if (isActive) {
            // Indeterminate animation for unknown size streaming
            val transition = rememberInfiniteTransition()
            val alpha by transition.animateFloat(
                initialValue = 0.3f,
                targetValue = 0.9f,
                animationSpec = infiniteRepeatable(
                    animation = tween(800),
                    repeatMode = RepeatMode.Reverse
                )
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(CsColors.colorPrimary.copy(alpha = alpha))
            )
        }
    }
}

/**
 * Authentic CloudStream Empty State when queue is empty.
 */
@Composable
private fun EmptyDownloadsState() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .clip(CsDimens.shape)
                    .background(CsColors.boxItemBackground),
                contentAlignment = Alignment.Center
            ) {
                TvIcons.Download(
                    size = 40.dp,
                    color = CsColors.textColor
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            Text(
                text = "No Downloads",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "Download movies and TV shows from providers to watch offline.",
                fontSize = 14.sp,
                color = CsColors.textColor
            )
        }
    }
}

// Keep episodes in the outer viewport. A Column inside a lazy item would
// compose and measure the entire season before the first row could appear.
private fun LazyListScope.downloadEntries(
    entries: List<DownloadEntryUiState>,
    viewModel: DownloadsViewModel,
    active: Boolean,
    onPlayCompleted: ((DownloadItemUiState) -> Unit)? = null
) {
    val card = Modifier.padding(top = 24.dp)
    entries.forEach { entry ->
        when (entry) {
            is DownloadEntryUiState.Standalone -> item("movie:${entry.id}", "movie:$active") {
                if (active) ActiveDownloadCard(entry.item, viewModel, card)
                else CompletedDownloadCard(entry.item, viewModel, onPlayCompleted, card)
            }
            is DownloadEntryUiState.SeriesGroup -> {
                seriesRows(entry, viewModel, active, onPlayCompleted)
            }
        }
    }
}

private fun LazyListScope.seriesRows(
    group: DownloadEntryUiState.SeriesGroup,
    viewModel: DownloadsViewModel,
    active: Boolean,
    onPlayCompleted: ((DownloadItemUiState) -> Unit)?
) {
    // A series can have both active and completed episodes.
    val key = "$active:${group.id}"
    item(key, "series:$active") {
        SeriesGroupCard(group, viewModel, active, Modifier.padding(top = 24.dp))
    }
    if (!group.isExpanded) return

    group.seasons.forEach { seasonGroup ->
        if (group.seasons.size > 1 || seasonGroup.seasonNumber > 0) {
            item("season:${seasonGroup.seasonNumber}:$key", "season") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CsColors.boxItemBackground)
                        .padding(horizontal = 16.dp)
                        .padding(top = 14.dp, bottom = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = seasonGroup.seasonName,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = CsColors.textColor
                    )
                    Text(
                        text = "(${seasonGroup.episodes.size} episodes)",
                        fontSize = 11.sp,
                        color = CsColors.grayTextColor
                    )
                }
            }
        }
        items(
            items = seasonGroup.episodes,
            key = { "episode:${it.id}" },
            contentType = { "episode:$active" }
        ) { episode ->
            val row = Modifier
                .background(CsColors.boxItemBackground)
                .padding(horizontal = 16.dp)
                .padding(top = 10.dp)
            if (active) ActiveEpisodeItemRow(episode, viewModel, row)
            else CompletedEpisodeItemRow(episode, viewModel, onPlayCompleted, row)
        }
    }
    item("end:$key", "seriesEnd") {
        Spacer(Modifier.fillMaxWidth().height(16.dp).background(CsColors.boxItemBackground))
    }
}

/**
 * Grouped TV Series Card displaying series title, poster, aggregate stats,
 * and the expansion toggle for its lazy episode rows.
 */
@Composable
private fun SeriesGroupCard(
    group: DownloadEntryUiState.SeriesGroup,
    viewModel: DownloadsViewModel,
    isActiveGroup: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(CsDimens.shape)
            .background(CsColors.boxItemBackground)
            .border(1.dp, Color(0x1AFFFFFF), CsDimens.shape)
            .padding(16.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // Series Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ThumbnailBox(
                    posterUrl = group.posterUrl,
                    title = group.seriesTitle
                )

                Spacer(modifier = Modifier.width(16.dp))

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = group.seriesTitle,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )

                        TvBadge(
                            text = if (isActiveGroup) "SERIES QUEUE" else "TV SERIES",
                            backgroundColor = if (isActiveGroup) CsColors.colorPrimary else CsColors.whiteAttr20,
                            textColor = if (isActiveGroup) Color.White else CsColors.textColor
                        )
                    }

                    // Series stats summary
                    val statsText = if (isActiveGroup) {
                        val activeInfo = buildList {
                            if (group.activeCount > 0) add("${group.activeCount} downloading")
                            if (group.pausedCount > 0) add("${group.pausedCount} paused")
                            if (group.failedCount > 0) add("${group.failedCount} failed")
                            add("${group.totalEpisodes} episodes")
                        }.joinToString(" • ")
                        "$activeInfo • ${group.downloadedBytesText} / ${group.totalBytesText ?: "Unknown"}"
                    } else {
                        "${group.totalEpisodes} episodes • ${group.downloadedBytesText}"
                    }

                    Text(
                        text = statsText,
                        fontSize = 12.sp,
                        color = CsColors.grayTextColor
                    )

                    // Aggregate Progress Bar if active
                    val aggProgress = group.aggregateProgressPercentage
                    if (isActiveGroup && aggProgress != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(CsColors.iconGrayBackground)
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(fraction = (aggProgress / 100f).coerceIn(0f, 1f))
                                    .background(CsColors.colorPrimary)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                // Expand / Collapse Action Button
                TvButton(
                    text = if (group.isExpanded) "Collapse" else "Expand",
                    onClick = { viewModel.toggleSeriesExpanded(group.id) },
                    icon = {
                        if (group.isExpanded) {
                            TvIcons.ChevronUp(size = 14.dp, color = CsColors.textColor)
                        } else {
                            TvIcons.ChevronDown(size = 14.dp, color = CsColors.textColor)
                        }
                    }
                )
            }
        }
    }
}

/**
 * Compact Episode row for Active Downloads inside a TV series group.
 */
@Composable
private fun ActiveEpisodeItemRow(
    item: DownloadItemUiState,
    viewModel: DownloadsViewModel,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(CsDimens.smallShape)
            .background(CsColors.primaryGrayBackground)
            .border(1.dp, Color(0x1AFFFFFF), CsDimens.smallShape)
            .padding(12.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f, fill = false)
                ) {
                    val epBadge = if (item.season != null && item.episode != null) "S${item.season}:E${item.episode}"
                    else if (item.episode != null) "EP ${item.episode}"
                    else "EP"

                    TvBadge(text = epBadge, backgroundColor = CsColors.whiteAttr20)

                    Text(
                        text = item.episodeName?.takeIf { it.isNotBlank() } ?: item.title,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                DownloadStateBadge(state = item.state)
            }

            // Progress bar
            DownloadProgressBar(
                progressPercentage = item.progressPercentage,
                isActive = item.isActive
            )

            // Metrics & Actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = item.sizeText,
                        fontSize = 11.sp,
                        color = CsColors.grayTextColor
                    )
                    if (item.speedText.isNotBlank()) {
                        Text(
                            text = "•  ${item.speedText}",
                            fontSize = 11.sp,
                            color = CsColors.colorAccent,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                // Controls
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (item.canPause) {
                        TvButton(
                            text = "Pause",
                            onClick = { viewModel.pause(item.id) },
                            icon = { TvIcons.Pause(size = 12.dp, color = CsColors.textColor) }
                        )
                    }
                    if (item.canResume) {
                        TvButton(
                            text = "Resume",
                            onClick = { viewModel.resume(item.id) },
                            isPrimary = true,
                            icon = { TvIcons.Play(size = 12.dp, color = Color.White) }
                        )
                    }
                    if (item.canCancel) {
                        TvButton(
                            text = "Cancel",
                            onClick = { viewModel.cancel(item.id) },
                            icon = { TvIcons.Close(size = 12.dp, color = CsColors.textColor) }
                        )
                    }
                    if (item.canRetry) {
                        TvButton(
                            text = "Retry",
                            onClick = { viewModel.retry(item.id) },
                            isPrimary = true,
                            icon = { TvIcons.Refresh(size = 12.dp, color = Color.White) }
                        )
                    }
                    if (item.canRemove && (item.isCancelled || item.isFailed)) {
                        TvButton(
                            text = "Remove",
                            onClick = { viewModel.removeFromHistory(item.id) },
                            icon = { TvIcons.Trash(size = 12.dp, color = CsColors.textColor) }
                        )
                    }
                }
            }

            // Error message if any
            item.errorMessage?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = err,
                    fontSize = 11.sp,
                    color = Color(0xFFFF8888),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Compact Episode row for Completed Downloads inside a TV series group.
 */
@Composable
private fun CompletedEpisodeItemRow(
    item: DownloadItemUiState,
    viewModel: DownloadsViewModel,
    onPlayCompleted: ((DownloadItemUiState) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .clip(CsDimens.smallShape)
            .background(CsColors.primaryGrayBackground)
            .border(1.dp, Color(0x1AFFFFFF), CsDimens.smallShape)
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val epBadge = if (item.season != null && item.episode != null) "S${item.season}:E${item.episode}"
                    else if (item.episode != null) "EP ${item.episode}"
                    else "EP"

                    TvBadge(text = epBadge, backgroundColor = CsColors.whiteAttr20)

                    Text(
                        text = item.episodeName?.takeIf { it.isNotBlank() } ?: item.title,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )

                    TvBadge(text = "COMPLETED", backgroundColor = CsColors.statusReadyGreen)
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = item.downloadedBytesText,
                        fontSize = 11.sp,
                        color = CsColors.grayTextColor,
                        fontWeight = FontWeight.Medium
                    )

                    Text(
                        text = "•  ${item.destinationPath}",
                        fontSize = 11.sp,
                        color = CsColors.grayTextColor.copy(alpha = 0.6f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Action Controls
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TvButton(
                    text = "Play",
                    onClick = { onPlayCompleted?.invoke(item) },
                    isPrimary = true,
                    icon = { TvIcons.Play(size = 14.dp, color = Color.White) }
                )

                TvButton(
                    text = "Open Folder",
                    onClick = { viewModel.openFolder(item.id) },
                    icon = { TvIcons.Folder(size = 14.dp, color = CsColors.textColor) }
                )

                TvButton(
                    text = "Remove",
                    onClick = { viewModel.removeFromHistory(item.id) },
                    icon = { TvIcons.Trash(size = 14.dp, color = CsColors.textColor) }
                )
            }
        }
    }
}

@Composable
private fun RescanDownloads(viewModel: DownloadsViewModel) {
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<List<RecoveredVideo>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun runScan(import: Boolean) {
        if (busy) return
        busy = true
        val confirmed = preview
        preview = emptyList()
        message = if (import) "Verifying files…" else "Scanning the configured download folder…"
        scope.launch {
            try {
                if (import) {
                    val count = withContext(Dispatchers.IO) { viewModel.importRescan(confirmed) }
                    message = if (count == 1) "Imported one local video. The original file is unchanged."
                        else "Imported $count local videos. Original files are unchanged."
                } else {
                    preview = withContext(Dispatchers.IO) { viewModel.previewRescan() }
                    message = if (preview.isEmpty()) "No new complete MP4 files found."
                        else if (preview.size == 1) "Add this video to Downloads? The file stays in place."
                        else "Add these ${preview.size} videos as local downloads? Files stay in place."
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                message = "Could not verify the folder or save the queue. Check folder access and rescan."
            } finally {
                busy = false
            }
        }
    }
    TvButton(text = "Rescan Downloads", onClick = { runScan(false) })
    message?.let { status ->
        AlertDialog(
            onDismissRequest = { if (!busy) message = null },
            title = { Text("Rescan Downloads") },
            text = {
                Column {
                    Text(status)
                    if (preview.isNotEmpty()) LazyColumn(Modifier.heightIn(max = 240.dp)) {
                        items(preview) { Text(it.relativePath, modifier = Modifier.padding(vertical = 6.dp)) }
                    }
                }
            },
            confirmButton = {
                if (!busy && preview.isNotEmpty())
                    TextButton(onClick = { runScan(true) }) { Text(if (preview.size == 1) "Import" else "Import all", color = CsColors.textColor) }
            },
            dismissButton = {
                if (!busy) TextButton(onClick = { message = null }) {
                    Text(if (preview.isEmpty()) "Close" else "Cancel", color = CsColors.textColor)
                }
            }
        )
    }
}
