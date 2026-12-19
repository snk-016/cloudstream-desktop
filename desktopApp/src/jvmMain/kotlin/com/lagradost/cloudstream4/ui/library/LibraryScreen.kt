// Copyright (C) 2020-2026 CloudStream Authors & Desktop Contributors
// Licensed under GNU General Public License v3.0 (GPL-3.0-or-later)

package com.lagradost.cloudstream4.ui.library

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream4.library.DesktopLibrarySorting
import com.lagradost.cloudstream4.library.DesktopWatchStatus
import com.lagradost.cloudstream4.ui.components.PosterCard
import com.lagradost.cloudstream4.ui.components.TvIcons
import com.lagradost.cloudstream4.ui.theme.CsColors
import com.lagradost.cloudstream4.ui.theme.CsDimens
import com.lagradost.cloudstream4.viewmodels.LibraryViewModel

/**
 * Authentic CloudStream Personal Media Library Screen.
 *
 * Displays user's bookmarked media categorized by:
 * All, Watching, Plan to Watch, Completed, and Dropped.
 */
@Composable
fun LibraryScreen(
    viewModel: LibraryViewModel,
    onSelectMedia: (SearchResponse) -> Unit,
    modifier: Modifier = Modifier
) {
    val state by viewModel.screenState.collectAsState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp, vertical = 24.dp)
    ) {
        // Screen Header: Title & Total Badge
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                TvIcons.Library(size = 28.dp, color = CsColors.colorPrimary, filled = true)
                Text(
                    text = "Library",
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Bold,
                    color = CsColors.textColor
                )
            }

            Text(
                text = "${state.totalCount} saved titles",
                fontSize = 14.sp,
                color = CsColors.grayTextColor
            )
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Watch Status Filter Tabs / Chips and Sorting Control
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Category Filter Chips
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LibraryFilterChip(
                    label = "All",
                    count = state.totalCount,
                    isSelected = state.selectedFilter == null,
                    onClick = { viewModel.setFilter(null) }
                )

                LibraryFilterChip(
                    label = DesktopWatchStatus.WATCHING.label,
                    count = state.watchingCount,
                    isSelected = state.selectedFilter == DesktopWatchStatus.WATCHING,
                    onClick = { viewModel.setFilter(DesktopWatchStatus.WATCHING) }
                )

                LibraryFilterChip(
                    label = DesktopWatchStatus.PLAN_TO_WATCH.label,
                    count = state.planToWatchCount,
                    isSelected = state.selectedFilter == DesktopWatchStatus.PLAN_TO_WATCH,
                    onClick = { viewModel.setFilter(DesktopWatchStatus.PLAN_TO_WATCH) }
                )

                LibraryFilterChip(
                    label = DesktopWatchStatus.COMPLETED.label,
                    count = state.completedCount,
                    isSelected = state.selectedFilter == DesktopWatchStatus.COMPLETED,
                    onClick = { viewModel.setFilter(DesktopWatchStatus.COMPLETED) }
                )

                LibraryFilterChip(
                    label = DesktopWatchStatus.DROPPED.label,
                    count = state.droppedCount,
                    isSelected = state.selectedFilter == DesktopWatchStatus.DROPPED,
                    onClick = { viewModel.setFilter(DesktopWatchStatus.DROPPED) }
                )
            }

            // Sorting Selector
            var showSortMenu by remember { mutableStateOf(false) }
            Box {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(CsColors.primaryGrayBackground)
                        .border(1.dp, CsColors.whiteAttr20, RoundedCornerShape(8.dp))
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable { showSortMenu = true }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TvIcons.Tune(size = 14.dp, color = CsColors.grayTextColor)
                    Text(
                        text = "Sort: ${state.selectedSorting.label}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color.White
                    )
                    TvIcons.ChevronDown(size = 12.dp, color = CsColors.grayTextColor)
                }

                DropdownMenu(
                    expanded = showSortMenu,
                    onDismissRequest = { showSortMenu = false },
                    modifier = Modifier
                        .background(CsColors.primaryGrayBackground)
                        .border(1.dp, CsColors.whiteOutline, RoundedCornerShape(6.dp))
                ) {
                    DesktopLibrarySorting.entries.forEach { sorting ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = sorting.label,
                                    color = if (state.selectedSorting == sorting) CsColors.colorPrimary else Color.White,
                                    fontWeight = if (state.selectedSorting == sorting) FontWeight.Bold else FontWeight.Normal,
                                    fontSize = 13.sp
                                )
                            },
                            trailingIcon = if (state.selectedSorting == sorting) {
                                { TvIcons.Check(size = 14.dp, color = CsColors.colorPrimary) }
                            } else null,
                            onClick = {
                                viewModel.setSorting(sorting)
                                showSortMenu = false
                            }
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        // Content Area: Grid or Empty State
        if (state.items.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(CsColors.primaryGrayBackground),
                        contentAlignment = Alignment.Center
                    ) {
                        TvIcons.Bookmark(size = 36.dp, color = CsColors.grayTextColor)
                    }

                    Text(
                        text = if (state.selectedFilter == null) "Your library is empty" else "No titles in ${state.selectedFilter?.label}",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = CsColors.textColor
                    )

                    Text(
                        text = "Add titles from the Details screen to keep track of what you're watching.",
                        fontSize = 14.sp,
                        color = CsColors.grayTextColor
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = CsDimens.posterWidth),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 36.dp),
                horizontalArrangement = Arrangement.spacedBy(CsDimens.cardSpacing),
                verticalArrangement = Arrangement.spacedBy(CsDimens.cardSpacing)
            ) {
                items(state.items, key = { it.id }) { item ->
                    PosterCard(
                        item = item.toSearchResponse(),
                        lastEpisodeKey = item.lastEpisodeKey,
                        progressFraction = item.getContinueWatchingProgress(),
                        onClick = { onSelectMedia(item.toSearchResponse()) },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryFilterChip(
    label: String,
    count: Int,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    val bgColor by animateColorAsState(
        targetValue = when {
            isSelected -> CsColors.colorPrimary
            isActive -> CsColors.whiteAttr20
            else -> CsColors.primaryGrayBackground
        },
        animationSpec = tween(120)
    )

    val textColor by animateColorAsState(
        targetValue = when {
            isSelected -> Color.White
            isActive -> Color.White
            else -> CsColors.grayTextColor
        },
        animationSpec = tween(120)
    )

    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bgColor)
            .then(
                if (isActive && !isSelected) {
                    Modifier.border(1.dp, CsColors.whiteOutline, RoundedCornerShape(8.dp))
                } else {
                    Modifier
                }
            )
            .focusable(interactionSource = interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = label,
                fontSize = 13.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                color = textColor
            )
            if (count > 0) {
                Text(
                    text = "($count)",
                    fontSize = 12.sp,
                    color = if (isSelected) Color.White.copy(alpha = 0.85f) else CsColors.grayTextColor
                )
            }
        }
    }
}
