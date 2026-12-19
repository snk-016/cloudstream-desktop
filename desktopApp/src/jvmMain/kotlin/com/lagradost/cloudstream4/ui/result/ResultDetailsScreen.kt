// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.ui.result

import com.lagradost.cloudstream3.utils.ExtractorLinkType
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.runtime.DisposableEffect
import com.lagradost.cloudstream4.DetailNavigation
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import coil3.compose.AsyncImage
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.ActorRole
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream4.downloader.DesktopDownloadQueueItem
import com.lagradost.cloudstream4.downloader.DesktopDownloadQueueManager
import com.lagradost.cloudstream4.downloader.DownloadItemMetadata
import com.lagradost.cloudstream4.downloader.DownloadLinkMetadata
import com.lagradost.cloudstream4.downloader.DownloadQueueState
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.library.DesktopWatchStatus
import com.lagradost.cloudstream4.player.MediaItem
import com.lagradost.cloudstream4.player.SubtitleTrack
import com.lagradost.cloudstream4.ui.components.LinkDialogMode
import com.lagradost.cloudstream4.ui.components.LinkExtractionDialog
import com.lagradost.cloudstream4.ui.components.PosterCard
import com.lagradost.cloudstream4.ui.components.TvBadge
import com.lagradost.cloudstream4.ui.components.TvButton
import com.lagradost.cloudstream4.ui.components.TvChip
import com.lagradost.cloudstream4.ui.components.TvIcons
import com.lagradost.cloudstream4.ui.components.tvHoverFocusable
import com.lagradost.cloudstream4.ui.theme.CsColors
import com.lagradost.cloudstream4.ui.theme.CsDimens
import com.lagradost.cloudstream4.utils.EpisodeDurationFormatter
import com.lagradost.cloudstream4.ui.theme.CsGradients
import com.lagradost.cloudstream4.viewmodels.ProviderAvailabilityMatch
import com.lagradost.cloudstream4.viewmodels.ResultViewModel
import kotlinx.coroutines.launch
import java.io.File

@Composable
private fun DetailsLayout(
    modifier: Modifier,
    title: String,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CsColors.primaryBlackBackground)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TvButton(
                text = "Back",
                icon = { TvIcons.Back(size = 18.dp) },
                onClick = onBack
            )
            Spacer(modifier = Modifier.width(16.dp))
            Text(
                text = title,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = CsColors.textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            content()
        }
    }
}

/**
 * Authentic CloudStream Android TV Content Details Screen (matches fragment_result_tv.xml).
 * High-impact hero backdrop, two-pane meta layout, authentic TV action buttons,
 * and 16:9 episode cards matching result_episode_large.xml.
 */
@Composable
internal fun ResultDetailsScreen(
    viewModel: ResultViewModel,
    navigation: DetailNavigation,
    listState: LazyListState = rememberLazyListState(),
    queueManager: DesktopDownloadQueueManager? = null,
    libraryManager: DesktopLibraryManager? = null,
    internalPlayback: Boolean = false,
    onBack: () -> Unit,
    onLaunchPlayer: (MediaItem, ExtractorLinkType) -> Unit,
    onLaunchLocalFile: ((File, String, DownloadItemMetadata) -> Unit)? = null,
    onStatusMessage: ((String) -> Unit)? = null,
    onSelectMedia: ((SearchResponse) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    // Save with the title, outside disposable vertical LazyColumn items.
    val providerScroll = rememberLazyListState()
    val seasonScroll = rememberLazyListState()
    val recommendationScroll = rememberLazyListState()
    val state = viewModel.state
    val response = state.currentResponse
    val queueState = queueManager?.queueState?.collectAsState()?.value
    val libraryState by (libraryManager?.libraryState?.collectAsState() ?: remember { mutableStateOf(null) })
    val currentWatchStatus = response?.let { resp ->
        libraryState?.items?.find {
            it.id == DesktopLibraryManager.generateId(resp.apiName, resp.url)
        }?.status
    }

    var showExtractionDialog by remember { mutableStateOf(false) }
    var extractionMode by remember { mutableStateOf(LinkDialogMode.PLAY) }
    var targetEpisodeForDownload by remember { mutableStateOf<Episode?>(null) }
    var targetEpisodeForPlay by remember { mutableStateOf<Episode?>(null) }
    var currentItemTitle by remember { mutableStateOf("") }
    var showWatchStatusDialog by remember { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()

    DetailsLayout(modifier, response?.name.orEmpty(), onBack) {
        if (state.isLoading) {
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
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = "Loading media details...",
                        color = CsColors.grayTextColor,
                        fontSize = 14.sp
                    )
                }
            }
        } else if (state.errorMessage != null && response == null) {
            val error = state.errorMessage
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(32.dp)
                ) {
                    Text(
                        text = "Error Loading Details",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = CsColors.colorOngoing
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    if (error != null) {
                        Text(
                            text = error,
                            color = CsColors.grayTextColor,
                            fontSize = 13.sp
                        )
                    }

                }
            }
        } else if (response != null) {
            val isMovie = response is MovieLoadResponse || (response !is TvSeriesLoadResponse && response !is AnimeLoadResponse && state.allEpisodes.isEmpty())

            val currentMediaId = DesktopLibraryManager.generateId(response.apiName, response.url)
            val watchedEpisodesMap = libraryState?.items?.find { it.id == currentMediaId }?.watchedEpisodes ?: emptyMap()

            var order by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("Original") }
            var filter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("All") }
            var jump by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
            var missing by remember(filter, state.selectedSeason) { mutableStateOf(false) }
            val visibleEpisodes = remember(state.filteredEpisodes, watchedEpisodesMap, order, filter) {
                val rows = state.filteredEpisodes.filter { ep ->
                    filter == "All" || (filter == "Watched") == watchedEpisodesMap.containsKey(
                        DesktopLibraryManager.generateEpisodeKey(ep.season, ep.episode, ep.data))
                }
                when (order) {
                    "Ascending" -> rows.sortedBy { it.episode }
                    "Descending" -> rows.sortedByDescending { it.episode }
                    else -> rows
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 48.dp)
            ) {
                // Hero Backdrop & Two-Pane Meta Header (matches background_poster_holder)
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 440.dp)
                    ) {
                        // Wide Backdrop
                        val backdropUrl = response.backgroundPosterUrl ?: response.posterUrl
                        if (!backdropUrl.isNullOrBlank()) {
                            AsyncImage(
                                model = backdropUrl,
                                contentDescription = response.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.matchParentSize()
                            )
                        }

                        // Gradient fading into primaryBlackBackground
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(CsGradients.backgroundShadow).background(Color.Black.copy(alpha = 0.26f))
                        )

                        // Two-Pane Content Layout
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 28.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            // Left Pane: Poster Card
                            Box(
                                modifier = Modifier
                                    .width(140.dp)
                                    .aspectRatio(2f / 3f)
                                    .clip(CsDimens.shape)
                                    .background(CsColors.boxItemBackground)
                                    .border(1.dp, Color(0x33FFFFFF), CsDimens.shape)
                            ) {
                                if (!response.posterUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = response.posterUrl,
                                        contentDescription = response.name,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(26.dp))

                            // Right Pane: Metadata & Actions
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                // Badges & Metadata
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    TvBadge(
                                        text = response.type.name,
                                        backgroundColor = CsColors.colorPrimary
                                    )
                                    TvBadge(
                                        text = response.apiName,
                                        backgroundColor = CsColors.whiteAttr20
                                    )

                                    response.contentRating?.takeIf { it.isNotBlank() }?.let { rating ->
                                        TvBadge(
                                            text = rating,
                                            backgroundColor = CsColors.whiteAttr20
                                        )
                                    }

                                    if (response.comingSoon) {
                                        TvBadge(
                                            text = "COMING SOON",
                                            backgroundColor = CsColors.statusAndroidAmber
                                        )
                                    }

                                    response.year?.let { y ->
                                        Text(
                                            text = "$y",
                                            fontSize = 13.sp,
                                            color = CsColors.grayTextColor,
                                            fontWeight = FontWeight.Medium
                                        )
                                    }

                                    response.duration?.takeIf { it > 0 }?.let { dur ->
                                        Text(
                                            text = "• ${formatDuration(dur)}",
                                            fontSize = 13.sp,
                                            color = CsColors.grayTextColor
                                        )
                                    }

                                    response.score?.let { s ->
                                        val scoreVal = ((s.toDouble(10) * 10).toInt() / 10.0)
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = "• ",
                                                color = CsColors.grayTextColor,
                                                fontSize = 13.sp
                                            )
                                            TvIcons.Star(size = 14.dp)
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                text = "$scoreVal",
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White
                                            )
                                        }
                                    }
                                }

                                // Large Title
                                Text(
                                    text = response.name,
                                    fontSize = 28.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    lineHeight = 34.sp
                                )

                                // Full List of Media Tags / Genres
                                response.tags?.takeIf { it.isNotEmpty() }?.let { tags ->
                                    LazyRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        modifier = Modifier.fillMaxWidth().padding(top = 2.dp)
                                    ) {
                                        items(tags) { tag ->
                                            TvBadge(
                                                text = tag,
                                                backgroundColor = CsColors.whiteAttr20,
                                                textColor = CsColors.textColor
                                            )
                                        }
                                    }
                                }

                                Spacer(modifier = Modifier.height(4.dp))

                                // Media Action Buttons Row (Play, Download, and Library Watch Status)
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    if (state.isTmdbItem) {
                                        // TMDB Metadata Item: Primary action directs to authentic streamable provider
                                        val topMatch = state.availableProviders.firstOrNull()
                                        if (topMatch != null) {
                                            TvButton(
                                                text = "View title match",
                                                isPrimary = true,
                                                onClick = {
                                                    onSelectMedia?.invoke(topMatch.searchResponse)
                                                }
                                            )
                                        } else if (state.isSearchingProviders) {
                                            TvButton(
                                                text = "Searching Providers...",
                                                isPrimary = false,
                                                enabled = false,
                                                onClick = {}
                                            )
                                        } else {
                                            TvButton(
                                                text = "No title matches",
                                                isPrimary = false,
                                                enabled = false,
                                                onClick = {}
                                            )
                                        }
                                    } else if (isMovie) {
                                        val movieDuplicateKey = "${response.apiName.trim().lowercase()}:${response.name.trim().lowercase()}:s0e0"
                                        val movieQueueItem = queueState?.items?.find { it.metadata.duplicateKey == movieDuplicateKey }

                                        if (movieQueueItem != null && movieQueueItem.state == DownloadQueueState.COMPLETED) {
                                            // Offline playback: launches local file with zero network delay
                                            TvButton(
                                                text = "▶ Play Local File",
                                                isPrimary = true,
                                                onClick = {
                                                    val localFile = movieQueueItem.destinationFile
                                                    if (localFile.exists() && onLaunchLocalFile != null) {
                                                        onLaunchLocalFile(localFile, response.name, movieQueueItem.metadata)
                                                    } else {
                                                        onStatusMessage?.invoke("Completed file missing on disk")
                                                    }
                                                }
                                            )
                                            TvBadge(
                                                text = "DOWNLOADED",
                                                backgroundColor = CsColors.statusReadyGreen
                                            )
                                        } else {
                                            TvButton(
                                                text = "▶ Play Movie",
                                                isPrimary = true,
                                                onClick = {
                                                    extractionMode = LinkDialogMode.PLAY
                                                    targetEpisodeForDownload = null
                                                    targetEpisodeForPlay = null
                                                    currentItemTitle = response.name
                                                    showExtractionDialog = true
                                                    viewModel.extractLinks(episode = null)
                                                }
                                            )

                                            if (movieQueueItem != null && movieQueueItem.state == DownloadQueueState.DOWNLOADING) {
                                                TvBadge(
                                                    text = "DOWNLOADING ${movieQueueItem.progressPercentage.toInt()}%",
                                                    backgroundColor = CsColors.colorPrimary
                                                )
                                            } else if (movieQueueItem != null && movieQueueItem.state == DownloadQueueState.PAUSED) {
                                                TvBadge(
                                                    text = "DOWNLOAD PAUSED",
                                                    backgroundColor = CsColors.statusAndroidAmber
                                                )
                                            } else {
                                                TvButton(
                                                    text = "Download",
                                                    isPrimary = false,
                                                    icon = { TvIcons.Download(size = 16.dp, color = CsColors.textColor) },
                                                    onClick = {
                                                        extractionMode = LinkDialogMode.DOWNLOAD
                                                        targetEpisodeForDownload = null
                                                        currentItemTitle = response.name
                                                        showExtractionDialog = true
                                                        viewModel.extractLinks(episode = null)
                                                    }
                                                )
                                            }
                                        }
                                    }

                                    // Personal Library Watch Status Button (Available for all media types)
                                    if (libraryManager != null) {
                                        TvButton(
                                            text = currentWatchStatus?.label ?: "+ Add to Library",
                                            isPrimary = currentWatchStatus != null,
                                            icon = {
                                                TvIcons.Bookmark(
                                                    size = 16.dp,
                                                    color = if (currentWatchStatus != null) Color.White else CsColors.textColor,
                                                    filled = currentWatchStatus != null
                                                )
                                            },
                                            onClick = {
                                                println("[ResultDetails] '+ Add to Library' onClick invoked!")
                                                showWatchStatusDialog = true
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // TMDB Provider Availability Section (Provider title matches)
                if (state.isTmdbItem) {
                    item(key = "available_on_providers") {
                        TvProviderAvailabilitySection(
                            isSearching = state.isSearchingProviders,
                            failed = state.providerSearchError != null,
                            providers = state.availableProviders,
                            listState = providerScroll,
                            targetTitle = response.name,
                            onSelectProvider = { match ->
                                onSelectMedia?.invoke(match.searchResponse)
                            }
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                }

                // Plot Synopsis (matches result_description)
                response.plot?.let { plot ->
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 28.dp, vertical = 18.dp)
                        ) {
                            Text(
                                text = "Synopsis",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = CsColors.textColor
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = plot,
                                fontSize = 14.sp,
                                color = CsColors.grayTextColor,
                                lineHeight = 22.sp
                            )
                        }
                    }
                }

                // Cast & Crew Section (matches authentic CloudStream actor display)
                val actors = response.actors
                if (!actors.isNullOrEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 28.dp, vertical = 12.dp)
                        ) {
                            Text(
                                text = "Cast & Crew",
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = CsColors.textColor
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                items(actors) { actorData ->
                                    ActorCard(actorData = actorData)
                                }
                            }
                        }
                    }
                }

                // Seasons & Episodes Section (matches episode_holder_tv + result_episode_large.xml)
                if (!isMovie) {
                    if (state.allEpisodes.isNotEmpty()) {
                        item {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 28.dp, vertical = 10.dp)
                            ) {
                                val currentSeasonItem = state.availableSeasonItems.firstOrNull { it.season == state.selectedSeason }
                                val totalEps = state.allEpisodes.size
                                val headerText = if (state.availableSeasonItems.size > 1 && currentSeasonItem != null) {
                                    "Episodes (${state.filteredEpisodes.size} in ${currentSeasonItem.name}, $totalEps total)"
                                } else {
                                    "Episodes ($totalEps total)"
                                }
                                Text(
                                    text = headerText,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = CsColors.textColor
                                )
                                Spacer(modifier = Modifier.height(12.dp))

                                // Dub/Sub Audio selector chips (when anime has multiple audio tracks)
                                if (state.availableDubStatus.size > 1) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(bottom = 12.dp)
                                    ) {
                                        Text(
                                            text = "Audio:",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = CsColors.grayTextColor
                                        )
                                        state.availableDubStatus.forEach { dubStatus ->
                                            val isSelected = state.selectedDubStatus == dubStatus
                                            val dubLabel = when (dubStatus) {
                                                DubStatus.Dubbed -> "Dubbed"
                                                DubStatus.Subbed -> "Subbed"
                                                DubStatus.None -> "Original"
                                            }
                                            TvChip(
                                                text = dubLabel,
                                                selected = isSelected,
                                                onClick = { viewModel.selectDubStatus(dubStatus) }
                                            )
                                        }
                                    }
                                }

                                // Season selector chips with genuine custom names and episode counts
                                if (state.availableSeasonItems.size > 1) {
                                    DetailCarousel(seasonScroll, state.availableSeasonItems, 8.dp, header = {
                                        Text("Seasons", color = CsColors.textColor, fontWeight = FontWeight.Bold)
                                    }, activate = { viewModel.selectSeason(it.season) }) { item, modifier, select ->
                                        val count = item.episodeCount
                                        TvChip(
                                            text = if (count > 0) "${item.name} ($count ${if (count == 1) "ep" else "eps"})" else item.name,
                                            modifier = modifier,
                                            selected = state.selectedSeason == item.season,
                                            onClick = select
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(16.dp))
                                }
                            }
                        }

                        // Episodes List using authentic result_episode_large.xml styling
                        item(key = "episode-tools") {
                            Column(Modifier.fillMaxWidth().padding(horizontal = 28.dp, vertical = 8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    TvButton(text = order, isPrimary = false, onClick = {
                                        order = if (order == "Ascending") "Descending" else "Ascending"
                                    })
                                    listOf("All", "Watched", "Unwatched").forEach { value ->
                                        TvButton(text = value, isPrimary = value == filter, onClick = { filter = value })
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    androidx.compose.material3.OutlinedTextField(
                                        value = jump, onValueChange = { jump = it.filter(Char::isDigit).take(7); missing = false },
                                        singleLine = true, label = { Text("Episode number", color = Color.White) },
                                        textStyle = androidx.compose.ui.text.TextStyle(color = Color.White),
                                        modifier = Modifier.width(172.dp)
                                    )
                                    TvButton(text = "Jump", isPrimary = true, onClick = {
                                        val number = jump.toIntOrNull()
                                        val offset = visibleEpisodes.indexOfFirst { number != null && it.episode == number }
                                        missing = offset < 0
                                        val anchor = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "episode-tools" }
                                        if (!missing && anchor != null) coroutineScope.launch {
                                            listState.scrollToItem(anchor.index + 1 + offset)
                                        }
                                    })
                                    Text(if (missing) "No match in this list" else "${visibleEpisodes.size} shown", color = Color.White)
                                }
                            }
                        }
                        items(visibleEpisodes) { episode ->
                            val epDuplicateKey = "${response.apiName.trim().lowercase()}:${response.name.trim().lowercase()}:s${episode.season ?: 0}e${episode.episode ?: 0}"
                            val epQueueItem = queueState?.items?.find { it.metadata.duplicateKey == epDuplicateKey }
                            val epKey = DesktopLibraryManager.generateEpisodeKey(episode.season, episode.episode, episode.data)
                            val isWatched = watchedEpisodesMap.containsKey(epKey)

                            TvEpisodeCard(
                                episode = episode,
                                seriesName = response.name,
                                queueItem = epQueueItem,
                                isWatched = isWatched,
                                dubStatus = state.selectedDubStatus,
                                onPlayClick = {
                                    if (!internalPlayback && libraryManager != null && currentWatchStatus == null) {
                                        coroutineScope.launch {
                                            libraryManager.setStatus(response, DesktopWatchStatus.WATCHING)
                                        }
                                    }
                                    if (state.isTmdbItem) {
                                        val topMatch = state.availableProviders.firstOrNull()
                                        if (topMatch != null) {
                                            onStatusMessage?.invoke("Opening a possible title match on ${topMatch.providerName}…")
                                            onSelectMedia?.invoke(topMatch.searchResponse)
                                        } else {
                                            onStatusMessage?.invoke("No title match yet. Try searching a provider directly.")
                                        }
                                    } else {
                                        val isCompleted = epQueueItem?.state == DownloadQueueState.COMPLETED && epQueueItem.destinationFile.exists()
                                        if (isCompleted && onLaunchLocalFile != null) {
                                            // Offline playback with zero network delay
                                            val epLabel = "${response.name} - S${episode.season ?: 1}E${episode.episode ?: 1}"
                                            onLaunchLocalFile(epQueueItem.destinationFile, epLabel,
                                                epQueueItem.metadata.copy(parentUrl = response.url, playbackEpisodeKey = epKey))
                                        } else {
                                            val epTitle = "${response.name} - S${episode.season ?: 1}E${episode.episode ?: 1} ${episode.name ?: ""}"
                                            currentItemTitle = epTitle
                                            extractionMode = LinkDialogMode.PLAY
                                            targetEpisodeForDownload = null
                                            targetEpisodeForPlay = episode
                                            showExtractionDialog = true
                                            viewModel.extractLinks(episode = episode)
                                        }
                                    }
                                },
                                onDownloadClick = {
                                    val epTitle = "${response.name} - S${episode.season ?: 1}E${episode.episode ?: 1} ${episode.name ?: ""}"
                                    currentItemTitle = epTitle
                                    extractionMode = LinkDialogMode.DOWNLOAD
                                    targetEpisodeForDownload = episode
                                    showExtractionDialog = true
                                    viewModel.extractLinks(episode = episode)
                                },
                                onToggleWatched = if (libraryManager != null) {
                                    {
                                        coroutineScope.launch {
                                            val nowWatched = libraryManager.toggleEpisodeWatched(
                                                loadResponse = response,
                                                season = episode.season,
                                                episode = episode.episode,
                                                data = episode.data
                                            )
                                            val epNum = episode.episode ?: 1
                                            val statusMsg = if (nowWatched) "Marked Episode $epNum as Watched" else "Marked Episode $epNum as Unwatched"
                                            onStatusMessage?.invoke(statusMsg)
                                        }
                                    }
                                } else null,
                                modifier = Modifier.padding(horizontal = 28.dp, vertical = 5.dp)
                            )
                        }
                    } else {
                        // Empty / Unavailable episodes state
                        item {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 28.dp, vertical = 14.dp)
                                    .clip(CsDimens.shape)
                                    .background(CsColors.boxItemBackground)
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = "No Episodes Available",
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = CsColors.textColor
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = "This provider did not return any streamable episodes for this title.",
                                        fontSize = 13.sp,
                                        color = CsColors.grayTextColor
                                    )
                                }
                            }
                        }
                    }
                }

                // Recommendations Section ("More Like This")
                val recs = response.recommendations
                if (!recs.isNullOrEmpty()) {
                    item {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 28.dp, vertical = 14.dp)
                        ) {
                            DetailCarousel(recommendationScroll, recs, 14.dp, header = {
                                Text("More Like This", fontSize = 18.sp, fontWeight = FontWeight.Bold,
                                    color = CsColors.textColor)
                            }, activate = { onSelectMedia?.invoke(it) }) { item, modifier, open ->
                                PosterCard(item = item, modifier = modifier, onClick = open)
                            }
                        }
                    }
                }
            }
        }

        if (showWatchStatusDialog || showExtractionDialog) {
            DisposableEffect(navigation, showWatchStatusDialog, showExtractionDialog) {
                navigation.dismissOverlay = {
                    if (showExtractionDialog) {
                        showExtractionDialog = false
                        viewModel.cancelLinkExtraction()
                    } else showWatchStatusDialog = false
                }
                onDispose { navigation.dismissOverlay = null }
            }
        }

        // Link Extraction & Selection Dialog (Play & Download modes)
        if (showExtractionDialog) {
            LinkExtractionDialog(
                title = currentItemTitle,
                mode = extractionMode,
                isExtracting = state.isExtractingLinks,
                links = state.extractedLinks,
                subtitles = state.extractedSubs,
                errorMessage = state.linkExtractionError,
                onSelectLink = { selectedLink ->
                    showExtractionDialog = false
                    if (extractionMode == LinkDialogMode.PLAY) {
                        val subTracks = state.extractedSubs.map { sub ->
                            SubtitleTrack(
                                id = sub.url,
                                name = sub.lang,
                                language = sub.lang,
                                uri = sub.url,
                                isExternal = true,
                                headers = sub.headers.orEmpty()
                            )
                        }
                        val effectiveHeaders = selectedLink.headers.toMutableMap()
                        if (selectedLink.referer.isNotBlank() && !effectiveHeaders.containsKey("Referer") && !effectiveHeaders.containsKey("referer")) {
                            effectiveHeaders["Referer"] = selectedLink.referer
                        }
                        val mediaItem = MediaItem(
                            url = selectedLink.url,
                            title = currentItemTitle,
                            headers = effectiveHeaders,
                            subtitles = subTracks,
                            mediaId = response?.let { DesktopLibraryManager.generateId(it.apiName, it.url) },
                            episodeKey = targetEpisodeForPlay?.let { DesktopLibraryManager.generateEpisodeKey(it.season, it.episode, it.data) },
                            apiName = response?.apiName,
                            posterUrl = response?.posterUrl,
                            libraryItem = response?.let {
                                com.lagradost.cloudstream4.library.DesktopLibraryItem(
                                    DesktopLibraryManager.generateId(it.apiName, it.url),
                                    it.name, it.url, it.apiName, it.type, it.posterUrl, it.year, it.plot
                                )
                            }
                        )
                        onLaunchPlayer(mediaItem, selectedLink.type)
                    } else {
                        // DOWNLOAD ACTION: Enqueue selected link into DesktopDownloadQueueManager
                        if (response != null && queueManager != null) {
                            val ep = targetEpisodeForDownload
                            val (metadata, displayTitle) = if (ep != null) {
                                DownloadItemMetadata(
                                    id = "${response.apiName}:${response.name}:s${ep.season ?: 1}e${ep.episode ?: 1}",
                                    title = response.name,
                                    episodeName = ep.name,
                                    season = ep.season,
                                    episode = ep.episode,
                                    posterUrl = ep.posterUrl ?: response.posterUrl,
                                    tvType = response.type,
                                    apiName = response.apiName,
                                    parentUrl = response.url,
                                    playbackEpisodeKey = DesktopLibraryManager.generateEpisodeKey(ep.season, ep.episode, ep.data),
                                    url = ep.data
                                ) to "${response.name} - S${ep.season ?: 1}E${ep.episode ?: 1}"
                            } else {
                                DownloadItemMetadata(
                                    id = "${response.apiName}:${response.name}:movie",
                                    title = response.name,
                                    posterUrl = response.posterUrl,
                                    tvType = response.type,
                                    apiName = response.apiName,
                                    url = response.url
                                ) to response.name
                            }

                            // Chosen link is primary; remaining extracted links act as fallback mirrors
                            val primaryLink = DownloadLinkMetadata.fromExtractorLink(selectedLink)
                            val fallbackMirrors = state.extractedLinks
                                .filterNot { it.url == selectedLink.url }
                                .map { DownloadLinkMetadata.fromExtractorLink(it) }
                            val links = listOf(primaryLink) + fallbackMirrors

                            val enqueued = queueManager.enqueue(metadata = metadata, links = links)
                            if (enqueued != null) {
                                val qualityName = selectedLink.name.ifBlank { Qualities.getStringByInt(selectedLink.quality) }
                                onStatusMessage?.invoke("Enqueued '$displayTitle' for download ($qualityName)")
                            } else {
                                onStatusMessage?.invoke("Already in download queue: '$displayTitle'")
                            }
                        }
                    }
                },
                onDismiss = {
                    showExtractionDialog = false
                    viewModel.cancelLinkExtraction()
                }
            )
        }

        // Library Watch Status Selection Modal Overlay (Authentic in-window modal)
        if (showWatchStatusDialog && libraryManager != null && response != null) {
            androidx.compose.runtime.SideEffect {
                println("[WatchStatusModal] Modal overlay is now OPEN")
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.75f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { showWatchStatusDialog = false }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .width(420.dp)
                        .clip(CsDimens.shape)
                        .background(CsColors.primaryGrayBackground)
                        .border(1.dp, CsColors.whiteAttr20, CsDimens.shape)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {} // prevent clicks inside card from dismissing modal
                        )
                        .padding(24.dp)
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        // Header
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                TvIcons.Bookmark(size = 20.dp, color = CsColors.colorPrimary, filled = true)
                                Text(
                                    text = "Library Status",
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable { showWatchStatusDialog = false },
                                contentAlignment = Alignment.Center
                            ) {
                                TvIcons.Close(size = 18.dp, color = CsColors.grayTextColor)
                            }
                        }

                        // Status Options
                        DesktopWatchStatus.entries.forEach { status ->
                            val isCurrent = currentWatchStatus == status
                            val interactionSource = remember(status) { MutableInteractionSource() }
                            val isHovered by interactionSource.collectIsHoveredAsState()
                            val isFocused by interactionSource.collectIsFocusedAsState()
                            val isActive = isHovered || isFocused

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(
                                        when {
                                            isCurrent -> CsColors.colorPrimary
                                            isActive -> CsColors.whiteAttr20
                                            else -> CsColors.boxItemBackground
                                        }
                                    )
                                    .focusable(interactionSource = interactionSource)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(
                                        interactionSource = interactionSource,
                                        indication = null,
                                        onClick = {
                                            println("[WatchStatusModal] Option '${status.label}' clicked!")
                                            coroutineScope.launch {
                                                libraryManager.setStatus(response, status)
                                                onStatusMessage?.invoke("Added '${response.name}' to ${status.label}")
                                                showWatchStatusDialog = false
                                            }
                                        }
                                    )
                                    .padding(horizontal = 14.dp, vertical = 12.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = status.label,
                                        fontSize = 14.sp,
                                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                        color = Color.White
                                    )
                                    if (isCurrent) {
                                        TvIcons.Check(size = 16.dp, color = Color.White)
                                    }
                                }
                            }
                        }

                        // Remove Option
                        if (currentWatchStatus != null) {
                            val interactionSource = remember { MutableInteractionSource() }
                            val isHovered by interactionSource.collectIsHoveredAsState()
                            val isFocused by interactionSource.collectIsFocusedAsState()
                            val isActive = isHovered || isFocused

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isActive) Color(0x44EF4444) else Color(0x22EF4444))
                                    .focusable(interactionSource = interactionSource)
                                    .pointerHoverIcon(PointerIcon.Hand)
                                    .clickable(
                                        interactionSource = interactionSource,
                                        indication = null,
                                        onClick = {
                                            coroutineScope.launch {
                                                libraryManager.remove(response.apiName, response.url)
                                                onStatusMessage?.invoke("Removed '${response.name}' from Library")
                                                showWatchStatusDialog = false
                                            }
                                        }
                                    )
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    TvIcons.Trash(size = 16.dp, color = Color(0xFFEF4444))
                                    Text(
                                        text = "Remove from Library",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = Color(0xFFEF4444)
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

/**
 * Authentic CloudStream Android TV Episode Card (matches result_episode_large.xml).
 * 16:9 thumbnail with play icon, bold title ("1. Winter Is Coming"),
 * runtime and air date metadata, description, queue state badge, download action, and hover/focus white outline.
 */
@Composable
private fun TvEpisodeCard(
    episode: Episode,
    seriesName: String,
    queueItem: DesktopDownloadQueueItem? = null,
    isWatched: Boolean = false,
    dubStatus: DubStatus? = null,
    onToggleWatched: (() -> Unit)? = null,
    onPlayClick: () -> Unit,
    onDownloadClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
                when {
                    isFocused -> Modifier.border(2.5.dp, CsColors.colorPrimary, CsDimens.shape)
                    isHovered -> Modifier.border(2.dp, CsColors.whiteOutline, CsDimens.shape)
                    else -> Modifier.border(1.dp, Color(0x1AFFFFFF), CsDimens.shape)
                }
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .focusable(interactionSource = interactionSource)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) {
                    when (event.key) {
                        Key.Enter, Key.NumPadEnter, Key.Spacebar -> {
                            onPlayClick()
                            true
                        }
                        else -> false
                    }
                } else false
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onPlayClick
            )
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 16:9 Thumbnail Card
            Box(
                modifier = Modifier
                    .width(134.dp)
                    .height(76.dp)
                    .clip(CsDimens.smallShape)
                    .background(Color(0xFF20222A))
                    .border(1.dp, Color(0x33FFFFFF), CsDimens.smallShape),
                contentAlignment = Alignment.Center
            ) {
                if (!episode.posterUrl.isNullOrBlank()) {
                    AsyncImage(
                        model = episode.posterUrl,
                        contentDescription = episode.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // Play / Watched Icon Overlay
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(17.dp))
                        .background(
                            when {
                                isActive -> CsColors.white
                                isWatched -> CsColors.statusReadyGreen
                                else -> Color(0x88000000)
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isWatched && !isActive) {
                        TvIcons.Check(
                            color = Color.White,
                            size = 16.dp
                        )
                    } else {
                        TvIcons.Play(
                            color = if (isActive) Color.Black else Color.White,
                            size = 14.dp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(18.dp))

            // Episode Text Details
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center
            ) {
                // Episode Number & Name
                val identifier = listOfNotNull(episode.season?.let { "S$it" }, episode.episode?.let { "E$it" }).joinToString("")
                val epTitle = listOfNotNull(identifier.ifBlank { null }, episode.name).joinToString(" · ").ifBlank { "Episode" }
                Text(
                    text = epTitle,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (isActive) Color.White else CsColors.textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(3.dp))

                // Episode Metadata (Score / Runtime / Watched Badge / Dub-Sub / Air Date)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (isWatched) {
                        TvBadge(
                            text = "WATCHED",
                            backgroundColor = CsColors.statusReadyGreen
                        )
                    }

                    // Genuine Dub / Sub Badge
                    val isDubbed = dubStatus == DubStatus.Dubbed ||
                            (episode.name?.contains("(Dub)", ignoreCase = true) == true) ||
                            (episode.name?.contains("[Dub]", ignoreCase = true) == true)
                    val isSubbed = dubStatus == DubStatus.Subbed ||
                            (episode.name?.contains("(Sub)", ignoreCase = true) == true) ||
                            (episode.name?.contains("[Sub]", ignoreCase = true) == true)

                    if (isDubbed) {
                        TvBadge(
                            text = "DUB",
                            backgroundColor = CsColors.statusAndroidAmber
                        )
                    } else if (isSubbed) {
                        TvBadge(
                            text = "SUB",
                            backgroundColor = CsColors.colorPrimary
                        )
                    }

                    episode.score?.let { s ->
                        val scoreVal = ((s.toDouble(10) * 10).toInt() / 10.0)
                        Text(
                            text = "★ $scoreVal",
                            fontSize = 12.sp,
                            color = CsColors.ratingAmber,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    EpisodeDurationFormatter.formatDurationMinutes(episode.runTime)?.let { formattedDuration ->
                        Text(
                            text = "• $formattedDuration",
                            fontSize = 12.sp,
                            color = CsColors.grayTextColor
                        )
                    }

                    episode.date?.let { epochMs ->
                        if (epochMs > 0) {
                            val formattedDate = runCatching {
                                java.text.SimpleDateFormat("MMM d, yyyy", java.util.Locale.US).format(java.util.Date(epochMs))
                            }.getOrNull()
                            if (!formattedDate.isNullOrBlank()) {
                                Text(
                                    text = "• $formattedDate",
                                    fontSize = 12.sp,
                                    color = CsColors.grayTextColor
                                )
                            }
                        }
                    }
                }

                // Episode Synopsis / Description
                episode.description?.let { desc ->
                    if (desc.isNotBlank()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = desc,
                            fontSize = 12.sp,
                            color = CsColors.grayTextColor,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 17.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(16.dp))

            // Episode Queue Status, Watched Toggle, and Download Action
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (onToggleWatched != null) {
                    TvButton(
                        text = if (isWatched) "Watched" else "Mark Watched",
                        onClick = onToggleWatched,
                        icon = {
                            TvIcons.Check(
                                size = 14.dp,
                                color = if (isWatched) Color.White else CsColors.textColor
                            )
                        },
                        isPrimary = isWatched
                    )
                }

                if (queueItem != null) {
                    when (queueItem.state) {
                        DownloadQueueState.COMPLETED -> {
                            TvBadge(
                                text = "COMPLETED",
                                backgroundColor = CsColors.statusReadyGreen
                            )
                        }
                        DownloadQueueState.DOWNLOADING -> {
                            TvBadge(
                                text = "DOWNLOADING ${queueItem.progressPercentage.toInt()}%",
                                backgroundColor = CsColors.colorPrimary
                            )
                        }
                        DownloadQueueState.PAUSED -> {
                            TvBadge(
                                text = "PAUSED",
                                backgroundColor = CsColors.statusAndroidAmber
                            )
                        }
                        DownloadQueueState.PENDING -> {
                            TvBadge(
                                text = "QUEUED",
                                backgroundColor = CsColors.whiteAttr40
                            )
                        }
                        DownloadQueueState.FAILED -> {
                            TvBadge(
                                text = "FAILED",
                                backgroundColor = CsColors.statusIncompatibleRed
                            )
                            TvButton(
                                text = "Retry",
                                onClick = onDownloadClick,
                                icon = { TvIcons.Refresh(size = 14.dp, color = Color.White) },
                                isPrimary = true
                            )
                        }
                        DownloadQueueState.CANCELLED -> {
                            TvButton(
                                text = "Download",
                                onClick = onDownloadClick,
                                icon = { TvIcons.Download(size = 14.dp, color = CsColors.textColor) }
                            )
                        }
                    }
                } else {
                    TvButton(
                        text = "Download",
                        onClick = onDownloadClick,
                        icon = { TvIcons.Download(size = 14.dp, color = CsColors.textColor) }
                    )
                }
            }
        }
    }
}

/**
 * Formats a duration in minutes into standard human-readable format (e.g. "2h 15m", "45m").
 */
private fun formatDuration(minutes: Int): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h > 0 && m > 0 -> "${h}h ${m}m"
        h > 0 -> "${h}h"
        else -> "${m}m"
    }
}

/**
 * Authentic CloudStream Actor / Cast Card (matches CastItemBinding / result_cast_items).
 * Shows rounded profile avatar (with fallback to Person icon), actor name, and role/character.
 */
@Composable
fun ActorCard(
    actorData: ActorData,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    val roleName = actorData.roleString ?: when (actorData.role) {
        ActorRole.Main -> "Main"
        ActorRole.Supporting -> "Supporting"
        ActorRole.Background -> "Background"
        null -> null
    }

    Column(
        modifier = modifier
            .width(96.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (isActive) CsColors.whiteAttr20 else Color.Transparent)
            .tvHoverFocusable(shape = RoundedCornerShape(12.dp), interactionSource = interactionSource)
            .padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(72.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(CsColors.boxItemBackground)
                .border(
                    width = if (isActive) 2.dp else 1.dp,
                    color = if (isActive) CsColors.whiteOutline else CsColors.whiteAttr20,
                    shape = RoundedCornerShape(14.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            val img = actorData.actor.image
            if (!img.isNullOrBlank()) {
                AsyncImage(
                    model = img,
                    contentDescription = actorData.actor.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                TvIcons.Person(
                    size = 32.dp,
                    color = CsColors.grayTextColor
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = actorData.actor.name,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (isActive) Color.White else CsColors.textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )

        if (!roleName.isNullOrBlank()) {
            Text(
                text = roleName,
                fontSize = 11.sp,
                color = CsColors.grayTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }

        val voiceActor = actorData.voiceActor
        if (voiceActor != null) {
            Text(
                text = "Voice: ${voiceActor.name}",
                fontSize = 10.sp,
                color = CsColors.colorAccent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
    }
}

/**
 * Authentic CloudStream TV Available Providers Section.
 * Discovered streamable providers for TMDB movie/series items.
 */
@Composable
fun TvProviderAvailabilitySection(
    listState: LazyListState,
    isSearching: Boolean,
    failed: Boolean,
    providers: List<ProviderAvailabilityMatch>,
    targetTitle: String,
    onSelectProvider: (ProviderAvailabilityMatch) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 8.dp)
    ) {
        val header: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
            TvIcons.Extensions(size = 20.dp, color = CsColors.colorPrimary)
            Text(
                text = "Provider title matches",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = CsColors.textColor
            )
            if (!isSearching && providers.isNotEmpty()) {
                TvBadge(
                    text = "${providers.size} CANDIDATES",
                    backgroundColor = CsColors.statusReadyGreen
                )
            }
        }

        if (isSearching || providers.isEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp), content = header)
            Spacer(modifier = Modifier.height(12.dp))
        }
        if (isSearching) {
            // Searching state
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CsDimens.shape)
                    .background(CsColors.boxItemBackground)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.5.dp,
                    color = CsColors.colorPrimary
                )
                Text(
                    text = "Searching installed providers for '$targetTitle'...",
                    fontSize = 13.sp,
                    color = CsColors.grayTextColor
                )
            }
        } else if (providers.isNotEmpty()) {
            DetailCarousel(listState, providers, 12.dp, header, onSelectProvider) { match, modifier, open ->
                TvProviderCard(match, open, modifier)
            }
        } else {
            // Empty state (no matches on installed providers)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(CsDimens.shape)
                    .background(CsColors.boxItemBackground)
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                TvBadge(
                    text = if (failed) "Failed" else "No match",
                    backgroundColor = CsColors.statusAndroidAmber
                )
                Column {
                    Text(
                        text = if (failed) "Provider search failed" else "No matching title found",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CsColors.textColor
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "Try searching an installed provider directly.",
                        fontSize = 12.sp,
                        color = CsColors.grayTextColor
                    )
                }
            }
        }
    }
}

/**
 * Interactive provider card matching CloudStream TV visual styling.
 */
@Composable
fun TvProviderCard(
    match: ProviderAvailabilityMatch,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHighlighted = isHovered || isFocused

    val scale by animateFloatAsState(
        targetValue = if (isHighlighted) 1.03f else 1.0f,
        animationSpec = tween(durationMillis = 150)
    )

    Box(
        modifier = modifier
            .scale(scale)
            .width(300.dp)
            .heightIn(min = 144.dp)
            .clip(CsDimens.shape)
            .background(
                if (isHighlighted) CsColors.primaryGrayBackground else CsColors.boxItemBackground
            )
            .border(
                width = if (isHighlighted) 1.5.dp else 1.dp,
                color = if (isHighlighted) CsColors.colorPrimary else CsColors.iconGrayBackground,
                shape = CsDimens.shape
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(14.dp)
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = match.providerName,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    color = CsColors.textColor
                )
                TvBadge(
                    text = match.status,
                    backgroundColor = CsColors.colorPrimary
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = match.seasonLabel?.let { "$it · ${match.matchedTitle}" } ?: match.matchedTitle,
                fontSize = 13.sp,
                color = CsColors.grayTextColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (match.year != null) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = "Year: ${match.year}",
                    fontSize = 11.sp,
                    color = CsColors.grayTextColor
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TvIcons.Play(size = 14.dp, color = CsColors.colorPrimary)
                Text(
                    text = "Open ${match.providerName}",
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CsColors.colorPrimary
                )
            }
        }
    }
}



