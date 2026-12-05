package com.lagradost.cloudstream4.ui.home

import com.lagradost.cloudstream4.ui.providersettings.ProviderSettingsButton
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.lagradost.cloudstream4.images.providerImage
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream4.library.DesktopLibraryItem
import com.lagradost.cloudstream4.library.DesktopLibraryManager
import com.lagradost.cloudstream4.utils.CarouselNavigationHelper
import com.lagradost.cloudstream4.library.DesktopLibraryState
import com.lagradost.cloudstream4.library.DesktopWatchStatus
import com.lagradost.cloudstream4.ui.components.PosterCard
import com.lagradost.cloudstream4.ui.components.TvBadge
import com.lagradost.cloudstream4.ui.components.TvButton
import com.lagradost.cloudstream4.ui.components.TvChip
import com.lagradost.cloudstream4.ui.components.TvIcons
import com.lagradost.cloudstream4.ui.theme.CsColors
import com.lagradost.cloudstream4.ui.theme.CsDimens
import com.lagradost.cloudstream4.viewmodels.NoneApi
import com.lagradost.cloudstream4.viewmodels.RandomApi
import com.lagradost.cloudstream4.ui.theme.CsGradients
import com.lagradost.cloudstream4.viewmodels.HomeViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Authentic CloudStream TV Home Screen adapted cleanly for Windows Desktop.
 *
 * Refined in Phase 8.5.3.1:
 * - Removed mobile clock and toolbar elements (Quick Search, Random, Reload) to reclaim vertical layout space.
 * - Preserved compact Desktop provider selection dropdown.
 * - Added independent left/right carousel navigation arrow controls for every content row.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onSelectMedia: (SearchResponse) -> Unit,
    modifier: Modifier = Modifier,
    libraryManager: DesktopLibraryManager? = null,
    onQuickSearch: () -> Unit = {},
    onOpenExtensions: () -> Unit = {},
) {
    val state = viewModel.state
    val currentProviderName = state.currentApi?.name
    val homeCacheWindow = remember { LazyLayoutCacheWindow(aheadFraction = 0.5f, behindFraction = 0.5f) }
    val homeListState = rememberLazyListState(cacheWindow = homeCacheWindow)
    var showProviderDialog by remember { mutableStateOf(false) }

    // Observe user library state for authentic Continue Watching and Bookmarks
    val libraryState by (libraryManager?.libraryState ?: remember { MutableStateFlow(DesktopLibraryState()) })
        .collectAsState()

    val watchingItems = libraryState.items.filter { it.status == DesktopWatchStatus.WATCHING }
    val hasLibraryContent = watchingItems.isNotEmpty() || libraryState.items.isNotEmpty()

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CsColors.primaryBlackBackground)
    ) {
        // Clean Desktop Header: Minimal Provider Selector on Right (no mobile clock/toolbar clutter)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 28.dp, end = 28.dp, top = 14.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Compact Provider Selector Pill
            Box {
                val interactionSource = remember { MutableInteractionSource() }
                val isHovered by interactionSource.collectIsHoveredAsState()
                val isFocused by interactionSource.collectIsFocusedAsState()
                val isActive = isHovered || isFocused

                val pillText = when {
                    state.isNoneSelected -> "None"
                    state.isRandomSelected -> "Random (${state.currentApi?.name ?: "None"})"
                    else -> state.currentApi?.name ?: "No Provider Available"
                }

                Row(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(CsDimens.shape)
                        .background(if (isActive) CsColors.white else CsColors.whiteAttr20)
                        .then(
                            if (isActive) Modifier.border(1.5.dp, CsColors.whiteOutline, CsDimens.shape)
                            else Modifier
                        )
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = { showProviderDialog = true }
                        )
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TvIcons.Tune(
                        color = if (isActive) Color.Black else Color.White,
                        size = 14.dp
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = pillText,
                        color = if (isActive) Color.Black else CsColors.textColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "▼",
                        color = if (isActive) Color.Black else CsColors.grayTextColor,
                        fontSize = 8.sp
                    )
                }
            }
        }

        if (showProviderDialog) {
            TvProviderSelectionDialog(
                currentApi = state.currentApi,
                availableApis = state.availableApis,
                pinnedProviders = state.pinnedProviders,
                isNoneSelected = state.isNoneSelected,
                isRandomSelected = state.isRandomSelected,
                onSelectApi = { api ->
                    viewModel.selectApi(api)
                    showProviderDialog = false
                },
                onTogglePin = { providerName ->
                    viewModel.togglePinProvider(providerName)
                },
                onDismiss = { showProviderDialog = false }
            )
        }

        // Main Home Content Scroll Area
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (state.isLoading && state.homeSections.isEmpty() && !state.isNoneSelected) {
                // TV Shimmer Loading (home_loading_shimmer)
                TvHomeLoadingShimmer()
            } else if (state.errorMessage != null && state.homeSections.isEmpty() && !hasLibraryContent && !state.isNoneSelected) {
                // TV Connection Error (home_loading_error)
                TvHomeLoadingError(
                    error = state.errorMessage,
                    onReload = { viewModel.refreshApisAndLoad(forceReload = true) },
                    onOpenExtensions = onOpenExtensions
                )
            } else if (state.isNoneSelected && !hasLibraryContent) {
                // "None" provider selected, and no continue watching or bookmarks in library yet
                TvHomeNoneState(
                    onSelectProvider = { showProviderDialog = true },
                    onOpenExtensions = onOpenExtensions
                )
            } else if (state.homeSections.isEmpty() && !hasLibraryContent && !state.isNoneSelected) {
                // Empty state when no providers or feed are available
                TvHomeEmptyState(
                    providerName = currentProviderName,
                    onReload = { viewModel.refreshApisAndLoad(forceReload = true) },
                    onQuickSearch = onQuickSearch,
                    onOpenExtensions = onOpenExtensions,
                )
            } else {
                LazyColumn(
                    state = homeListState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 36.dp)
                ) {
                    // 1. TV Hero Banner Carousel (fragment_home_head_tv.xml) - only if NOT None
                    if (!state.isNoneSelected) {
                        val featuredCandidates = state.featuredItems.ifEmpty {
                            listOfNotNull(state.featuredItem)
                        }
                        if (featuredCandidates.isNotEmpty()) {
                            item(key = "tv_hero_carousel") {
                                TvHeroBannerCarousel(
                                    items = featuredCandidates,
                                    onDetailsClick = { item -> onSelectMedia(item) },
                                    modifier = Modifier.padding(horizontal = 28.dp, vertical = 6.dp)
                                )
                                Spacer(modifier = Modifier.height(18.dp))
                            }
                        }
                    }

                    // 2. Continue Watching Section (home_watch_holder) with carousel navigation
                    if (watchingItems.isNotEmpty()) {
                        item(key = "tv_continue_watching") {
                            TvHorizontalContentRow(
                                title = "Continue Watching",
                                countText = "${watchingItems.size} in progress",
                                items = watchingItems,
                                key = { it.id }
                            ) { libraryItem ->
                                val searchResponse = libraryItem.toSearchResponse()
                                val progressFraction = libraryItem.getContinueWatchingProgress()
                                PosterCard(
                                    item = searchResponse,
                                    onClick = { onSelectMedia(searchResponse) },
                                    cardWidth = CsDimens.posterWidth,
                                    progressFraction = progressFraction,
                                    centerOverlay = {
                                        // TV Play Underlay (search_item_download_play)
                                        Box(
                                            modifier = Modifier
                                                .size(42.dp)
                                                .clip(CircleShape)
                                                .background(Color(0x99000000))
                                                .border(1.5.dp, Color.White, CircleShape),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            TvIcons.Play(size = 18.dp, color = Color.White)
                                        }
                                    }
                                )
                            }
                        }
                    }

                    // 3. Bookmarked Categories with Chips (home_bookmarked_holder)
                    if (libraryState.items.isNotEmpty()) {
                        item(key = "tv_bookmarked_categories") {
                            TvBookmarkedCategoriesRow(
                                libraryItems = libraryState.items,
                                onSelectMedia = onSelectMedia
                            )
                        }
                    }

                    // 4. Dynamic Provider Content Rows (homepage_parent_tv.xml) with independent carousel navigation
                    if (!state.isNoneSelected) {
                        if (!state.isLoading && state.homeSections.isEmpty() && currentProviderName != null) {
                            item(key = "provider_feed_status") {
                                val error = state.errorMessage
                                if (error == null) {
                                    TvHomeEmptyState(
                                        providerName = currentProviderName,
                                        onReload = { viewModel.refreshApisAndLoad(forceReload = true) },
                                        onQuickSearch = onQuickSearch,
                                        onOpenExtensions = onOpenExtensions,
                                    )
                                } else {
                                    TvHomeLoadingError(
                                        error = error,
                                        onReload = { viewModel.refreshApisAndLoad(forceReload = true) },
                                        onOpenExtensions = onOpenExtensions,
                                    )
                                }
                            }
                        }
                        items(state.homeSections, key = { it.name }) { section ->
                            if (section.list.isNotEmpty()) {
                                TvHorizontalContentRow(
                                    title = section.name,
                                    countText = "${section.list.size} titles",
                                    items = section.list,
                                    key = { it.url }
                                ) { mediaItem ->
                                    PosterCard(
                                        item = mediaItem,
                                        onClick = { onSelectMedia(mediaItem) },
                                        cardWidth = CsDimens.posterWidth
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
 * Reusable authentic CloudStream TV Horizontal Content Row with independent carousel navigation arrows.
 * Encapsulates:
 * - Left-aligned row title and item count.
 * - Right-aligned independent compact carousel navigation buttons (Left/Right chevrons).
 * - Independent LazyListState per row instance.
 * - Smooth multi-poster group scrolling via animateScrollToItem.
 * - Boundary-aware visual states (dimmed and disabled at start/end of content).
 * - Full support for mouse wheel, touchpad horizontal gestures, and TV focus.
 */
@Composable
fun <T> TvHorizontalContentRow(
    title: String,
    items: List<T>,
    modifier: Modifier = Modifier,
    countText: String? = null,
    key: ((T) -> Any)? = null,
    itemContent: @Composable (T) -> Unit
) {
    if (items.isEmpty()) return

    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    // Boundary detection for navigation controls
    val canScrollBackward by remember {
        derivedStateOf { listState.canScrollBackward }
    }
    val canScrollForward by remember {
        derivedStateOf { listState.canScrollForward }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 24.dp)
    ) {
        // Row Header: Title on Left, Carousel Navigation on Right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left: Title + Count
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = title,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    color = CsColors.textColor,
                    letterSpacing = 0.3.sp
                )
                if (countText != null) {
                    Text(
                        text = countText,
                        fontSize = 12.sp,
                        color = CsColors.grayTextColor
                    )
                }
            }

            // Right: Carousel Left/Right Navigation Buttons
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Scroll Left Button (Advances exactly 3 items backward)
                TvCarouselNavButton(
                    icon = { color -> TvIcons.ChevronLeft(size = 18.dp, color = color) },
                    enabled = canScrollBackward,
                    tooltip = "Scroll Left",
                    onClick = {
                        coroutineScope.launch {
                            val targetIndex = CarouselNavigationHelper.calculateTargetIndex(
                                currentIndex = listState.firstVisibleItemIndex,
                                isForward = false,
                                totalItems = items.size
                            )
                            listState.animateScrollToItem(targetIndex)
                        }
                    }
                )

                // Scroll Right Button (Advances exactly 3 items forward)
                TvCarouselNavButton(
                    icon = { color -> TvIcons.ChevronRight(size = 18.dp, color = color) },
                    enabled = canScrollForward,
                    tooltip = "Scroll Right",
                    onClick = {
                        coroutineScope.launch {
                            val targetIndex = CarouselNavigationHelper.calculateTargetIndex(
                                currentIndex = listState.firstVisibleItemIndex,
                                isForward = true,
                                totalItems = items.size
                            )
                            listState.animateScrollToItem(targetIndex)
                        }
                    }
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Horizontal Carousel
        LazyRow(
            state = listState,
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(CsDimens.cardSpacing)
        ) {
            items(
                items = items,
                key = key
            ) { item ->
                itemContent(item)
            }
        }
    }
}

/**
 * Compact carousel navigation arrow button matching CloudStream TV styling.
 */
@Composable
internal fun TvCarouselNavButton(
    icon: @Composable (color: Color) -> Unit,
    enabled: Boolean,
    tooltip: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = (isHovered || isFocused) && enabled

    val bgColor = when {
        !enabled -> Color(0x10FFFFFF)
        isActive -> CsColors.white
        else -> CsColors.whiteAttr20
    }
    val iconColor = when {
        !enabled -> Color(0x38FFFFFF)
        isActive -> Color.Black
        else -> Color.White
    }

    Box(
        modifier = modifier
            .size(32.dp)
            .semantics { contentDescription = tooltip }
            .clip(CsDimens.smallShape)
            .background(bgColor)
            .then(
                if (isActive) Modifier.border(1.5.dp, CsColors.whiteOutline, CsDimens.smallShape)
                else Modifier
            )
            .then(
                if (enabled) Modifier.pointerHoverIcon(PointerIcon.Hand)
                else Modifier
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        icon(iconColor)
    }
}

/**
 * Authentic TV Hero Banner Carousel with multi-item rotation (fragment_home_head_tv.xml).
 */
@Composable
private fun TvHeroBannerCarousel(
    items: List<SearchResponse>,
    onDetailsClick: (SearchResponse) -> Unit,
    modifier: Modifier = Modifier,
) {
    var currentIndex by remember { mutableStateOf(0) }
    val safeIndex = currentIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))
    val currentItem = items[safeIndex]

    // Auto-advance hero carousel every 8 seconds
    LaunchedEffect(items.size) {
        while (isActive && items.size > 1) {
            delay(8000L)
            currentIndex = (currentIndex + 1) % items.size
        }
    }

    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(380.dp)
            .clip(CsDimens.shape)
            .background(CsColors.boxItemBackground)
            .then(
                if (isActive) Modifier.border(2.dp, CsColors.whiteOutline, CsDimens.shape)
                else Modifier.border(1.dp, Color(0x22FFFFFF), CsDimens.shape)
            )
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = { onDetailsClick(currentItem) }
            )
    ) {
        // Wide Backdrop Image
        val backdropUrl = currentItem.posterUrl
        if (!backdropUrl.isNullOrBlank()) {
            AsyncImage(
                model = providerImage(backdropUrl, currentItem.apiName, currentItem.posterHeaders),
                contentDescription = currentItem.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .align(Alignment.CenterEnd)
            )
        }

        // Horizontal Hero Gradient Overlay
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(CsGradients.heroGradient)
        )

        // Bottom Shadow Overlay (player_gradient_tv)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(CsGradients.heroBottomGradient)
        )

        // Featured Information & Action Buttons
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .fillMaxWidth(0.65f)
                .padding(horizontal = 32.dp, vertical = 26.dp),
            verticalArrangement = Arrangement.Bottom
        ) {
            // Badges Row
            Row(verticalAlignment = Alignment.CenterVertically) {
                TvBadge(
                    text = "FEATURED",
                    backgroundColor = CsColors.colorPrimary
                )
                Spacer(modifier = Modifier.width(8.dp))
                TvBadge(
                    text = currentItem.apiName,
                    backgroundColor = CsColors.whiteAttr20
                )
                currentItem.type?.let { type ->
                    Spacer(modifier = Modifier.width(8.dp))
                    TvBadge(
                        text = type.name,
                        backgroundColor = CsColors.typeColorBg
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Large Featured Title (home_preview_text)
            Text(
                text = currentItem.name,
                fontSize = 28.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 34.sp
            )

            // Rating & Metadata Row (home_preview_score)
            currentItem.score?.let { score ->
                Spacer(modifier = Modifier.height(8.dp))
                val scoreVal = (score.toDouble(10) * 10).toInt() / 10.0
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        modifier = Modifier
                            .clip(CsDimens.smallShape)
                            .background(CsColors.ratingAmber)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TvIcons.Star(size = 11.dp, color = Color.Black)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "$scoreVal",
                            color = Color.Black,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // TV Action Buttons Row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                TvButton(
                    text = "Watch Now",
                    isPrimary = true,
                    icon = { TvIcons.Play(size = 14.dp, color = Color.White) },
                    onClick = { onDetailsClick(currentItem) }
                )

                TvButton(
                    text = "Details",
                    icon = { TvIcons.Tune(size = 14.dp, color = Color.White) },
                    onClick = { onDetailsClick(currentItem) }
                )
            }
        }

        // Carousel Stepper Controls & Dots on Bottom-Right (fragment_home_head_tv.xml)
        if (items.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(24.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Previous button
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(CsColors.whiteAttr20)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable {
                            currentIndex = if (currentIndex > 0) currentIndex - 1 else items.lastIndex
                        },
                    contentAlignment = Alignment.Center
                ) {
                    TvIcons.ChevronLeft(size = 16.dp, color = Color.White)
                }

                // Dot indicators
                items.forEachIndexed { idx, _ ->
                    val isSelected = idx == safeIndex
                    Box(
                        modifier = Modifier
                            .size(if (isSelected) 8.dp else 6.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) CsColors.colorPrimary else CsColors.whiteAttr40)
                    )
                }

                // Next button
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(CsColors.whiteAttr20)
                        .pointerHoverIcon(PointerIcon.Hand)
                        .clickable {
                            currentIndex = (currentIndex + 1) % items.size
                        },
                    contentAlignment = Alignment.Center
                ) {
                    TvIcons.ChevronRight(size = 16.dp, color = Color.White)
                }
            }
        }
    }
}

/**
 * Authentic TV Bookmarked Category Section with Chips (home_bookmarked_holder).
 */
@Composable
private fun TvBookmarkedCategoriesRow(
    libraryItems: List<DesktopLibraryItem>,
    onSelectMedia: (SearchResponse) -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedStatus by remember { mutableStateOf(DesktopWatchStatus.WATCHING) }
    val filtered = libraryItems.filter { it.status == selectedStatus }

    Column(
        modifier = modifier.fillMaxWidth()
    ) {
        // Section Title
        Text(
            text = "Your Library",
            fontSize = 19.sp,
            fontWeight = FontWeight.Bold,
            color = CsColors.textColor,
            letterSpacing = 0.3.sp,
            modifier = Modifier.padding(horizontal = 28.dp, vertical = 4.dp)
        )

        Spacer(modifier = Modifier.height(6.dp))

        // Horizontal Category Chips (home_type_holder)
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 28.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(DesktopWatchStatus.entries) { status ->
                val count = libraryItems.count { it.status == status }
                TvChip(
                    text = status.label,
                    selected = status == selectedStatus,
                    count = count,
                    onClick = { selectedStatus = status }
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (filtered.isNotEmpty()) {
            TvHorizontalContentRow(
                title = selectedStatus.label,
                countText = "${filtered.size} items",
                items = filtered,
                key = { it.id }
            ) { item ->
                val response = item.toSearchResponse()
                PosterCard(
                    item = response,
                    onClick = { onSelectMedia(response) },
                    cardWidth = CsDimens.posterWidth
                )
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 28.dp, vertical = 16.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(
                    text = "No titles marked as '${selectedStatus.label}'.",
                    fontSize = 13.sp,
                    color = CsColors.grayTextColor
                )
            }
        }
    }
}

/**
 * Authentic TV Shimmer Loading (home_loading_shimmer).
 */
@Composable
private fun TvHomeLoadingShimmer() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(28.dp)
    ) {
        // Hero placeholder (380dp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(350.dp)
                .clip(CsDimens.shape)
                .background(CsColors.primaryGrayBackground)
        )

        Spacer(modifier = Modifier.height(28.dp))

        // 2 Loading Row Placeholders
        repeat(2) {
            Box(
                modifier = Modifier
                    .width(180.dp)
                    .height(20.dp)
                    .clip(CsDimens.smallShape)
                    .background(CsColors.whiteAttr20)
            )

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(CsDimens.cardSpacing),
                modifier = Modifier.fillMaxWidth()
            ) {
                repeat(5) {
                    Box(
                        modifier = Modifier
                            .width(CsDimens.posterWidth)
                            .aspectRatio(2f / 3f)
                            .clip(CsDimens.shape)
                            .background(CsColors.primaryGrayBackground)
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

/**
 * Authentic TV Connection Error (home_loading_error).
 */
@Composable
private fun TvHomeLoadingError(
    error: String?,
    onReload: () -> Unit,
    onOpenExtensions: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            Text(
                text = "Connection Error",
                fontSize = 20.sp,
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
            Spacer(modifier = Modifier.height(20.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton(
                    text = "Reload Provider",
                    isPrimary = true,
                    icon = { TvIcons.Refresh(size = 14.dp, color = Color.White) },
                    onClick = onReload
                )
                TvButton(
                    text = "Extensions",
                    icon = { TvIcons.Extensions(size = 14.dp, color = Color.White) },
                    onClick = onOpenExtensions
                )
            }
        }
    }
}

/**
 * Authentic TV Empty State when no providers or content exist.
 */
@Composable
private fun TvHomeEmptyState(
    providerName: String?,
    onReload: () -> Unit,
    onQuickSearch: () -> Unit,
    onOpenExtensions: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(32.dp)
        ) {
            TvIcons.CloudStreamLogo(size = 48.dp)
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = if (providerName == null) "No Content Available" else "$providerName returned no Home titles",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = CsColors.textColor
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (providerName == null) "Install extensions or add repositories to populate the CloudStream feed."
                    else "Try Search or choose another Home provider.",
                color = CsColors.grayTextColor,
                fontSize = 14.sp
            )
            Spacer(modifier = Modifier.height(20.dp))
            if (providerName == null) {
                TvButton(
                    text = "Browse Extensions",
                    isPrimary = true,
                    icon = { TvIcons.Extensions(size = 14.dp, color = Color.White) },
                    onClick = onOpenExtensions
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvButton(text = "Search", isPrimary = true, onClick = onQuickSearch)
                    TvButton(text = "Reload Provider", onClick = onReload)
                }
            }
        }
    }
}

/**
 * Centered state displayed when "None" is chosen as the Home provider
 * and the user has not yet added any Continue Watching or Bookmarked titles.
 */
@Composable
private fun TvHomeNoneState(
    onSelectProvider: () -> Unit,
    onOpenExtensions: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .width(460.dp)
                .clip(CsDimens.shape)
                .background(CsColors.boxItemBackground)
                .border(1.dp, CsColors.whiteAttr20, CsDimens.shape)
                .padding(28.dp)
        ) {
            TvIcons.Tune(
                size = 40.dp,
                color = CsColors.colorPrimary
            )
            Text(
                text = "Home Provider Feed Disabled",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Text(
                text = "The Home feed is set to 'None'. Continue Watching and Bookmarks will appear here when available, or select a provider below to restore dynamic content.",
                fontSize = 13.sp,
                color = CsColors.grayTextColor,
                lineHeight = 18.sp
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvButton(
                    text = "Select Provider",
                    isPrimary = true,
                    onClick = onSelectProvider
                )
                TvButton(
                    text = "Browse Extensions",
                    isPrimary = false,
                    onClick = onOpenExtensions
                )
            }
        }
    }
}

/**
 * Authentic TV modal dialog for selecting the Home provider.
 * Features:
 * - Dynamic provider discovery with live filtering
 * - Dedicated "None" (disable feed) and "Random" options
 * - Provider pinning with persistent favorites grouped at the top
 * - Rich metadata badges (language, content types) and active checkmarks
 */
@Composable
fun TvProviderSelectionDialog(
    currentApi: MainAPI?,
    availableApis: List<MainAPI>,
    pinnedProviders: Set<String>,
    isNoneSelected: Boolean,
    isRandomSelected: Boolean,
    onSelectApi: (MainAPI) -> Unit,
    onTogglePin: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }

    val filteredApis = remember(availableApis, searchQuery) {
        if (searchQuery.isBlank()) availableApis
        else availableApis.filter { it.name.contains(searchQuery.trim(), ignoreCase = true) }
    }

    val pinnedList = remember(filteredApis, pinnedProviders) {
        filteredApis.filter { it.name in pinnedProviders }
    }

    val unpinnedList = remember(filteredApis, pinnedProviders) {
        filteredApis.filter { it.name !in pinnedProviders }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CsColors.boxItemBackground,
        shape = CsDimens.shape,
        modifier = Modifier.width(540.dp),
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TvIcons.Tune(size = 20.dp, color = CsColors.colorPrimary)
                    Text(
                        text = "Select Home Provider",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(CsColors.whiteAttr20)
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = "${availableApis.size} available",
                            fontSize = 11.sp,
                            color = CsColors.grayTextColor,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(28.dp)
                ) {
                    TvIcons.Close(size = 18.dp, color = CsColors.grayTextColor)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Quick Action Cards: None & Random
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // "None" Option Card
                    SpecialOptionCard(
                        title = "None",
                        description = "Disable home feed",
                        isSelected = isNoneSelected,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectApi(NoneApi) }
                    )

                    // "Random" Option Card
                    SpecialOptionCard(
                        title = "Random",
                        description = if (isRandomSelected && currentApi != null) "Current: ${currentApi.name}" else "Shuffle on launch",
                        isSelected = isRandomSelected,
                        modifier = Modifier.weight(1f),
                        onClick = { onSelectApi(RandomApi) }
                    )
                }

                // Search Filter Input
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(38.dp)
                        .clip(CsDimens.smallShape)
                        .background(CsColors.primaryGrayBackground)
                        .border(1.dp, Color(0x33FFFFFF), CsDimens.smallShape)
                        .padding(horizontal = 10.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        TvIcons.Search(size = 16.dp, color = CsColors.grayTextColor)
                        Spacer(modifier = Modifier.width(8.dp))
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                            cursorBrush = SolidColor(Color.White),
                            decorationBox = { innerTextField ->
                                if (searchQuery.isEmpty()) {
                                    Text(
                                        text = "Filter providers by name...",
                                        color = CsColors.grayTextColor,
                                        fontSize = 13.sp
                                    )
                                }
                                innerTextField()
                            }
                        )
                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = { searchQuery = "" },
                                modifier = Modifier.size(20.dp)
                            ) {
                                TvIcons.Close(size = 14.dp, color = CsColors.grayTextColor)
                            }
                        }
                    }
                }

                // Providers List
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                ) {
                    if (filteredApis.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (availableApis.isEmpty()) "No installed providers with a home feed" else "No matching providers",
                                color = CsColors.grayTextColor,
                                fontSize = 13.sp
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (pinnedList.isNotEmpty()) {
                                item(key = "header_pinned") {
                                    Text(
                                        text = "PINNED PROVIDERS (${pinnedList.size})",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = CsColors.ratingAmber,
                                        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp)
                                    )
                                }
                                items(pinnedList, key = { "pinned_${it.name}" }) { api ->
                                    val isSelected = !isNoneSelected && !isRandomSelected && currentApi?.name == api.name
                                    ProviderRow(
                                        api = api,
                                        isSelected = isSelected,
                                        isPinned = true,
                                        onSelect = { onSelectApi(api) },
                                        onTogglePin = { onTogglePin(api.name) }
                                    )
                                }
                            }

                            if (unpinnedList.isNotEmpty()) {
                                item(key = "header_all") {
                                    Text(
                                        text = "ALL PROVIDERS (${unpinnedList.size})",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = CsColors.grayTextColor,
                                        modifier = Modifier.padding(top = if (pinnedList.isNotEmpty()) 8.dp else 4.dp, bottom = 2.dp)
                                    )
                                }
                                items(unpinnedList, key = { "all_${it.name}" }) { api ->
                                    val isSelected = !isNoneSelected && !isRandomSelected && currentApi?.name == api.name
                                    ProviderRow(
                                        api = api,
                                        isSelected = isSelected,
                                        isPinned = false,
                                        onSelect = { onSelectApi(api) },
                                        onTogglePin = { onTogglePin(api.name) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Tip: Pin providers to keep them at the top",
                    fontSize = 11.sp,
                    color = CsColors.grayTextColor
                )
                TvButton(
                    text = "Close",
                    isPrimary = false,
                    onClick = onDismiss
                )
            }
        }
    )
}

@Composable
private fun SpecialOptionCard(
    title: String,
    description: String,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    val bg = if (isSelected) CsColors.colorPrimary.copy(alpha = 0.2f)
             else if (isActive) CsColors.whiteAttr20
             else CsColors.primaryGrayBackground
    val border = if (isSelected) CsColors.colorPrimary
                 else if (isActive) CsColors.whiteOutline
                 else Color(0x22FFFFFF)

    Row(
        modifier = modifier
            .clip(CsDimens.smallShape)
            .background(bg)
            .border(1.dp, border, CsDimens.smallShape)
            .pointerHoverIcon(PointerIcon.Hand)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = if (isSelected) CsColors.colorPrimary else Color.White
            )
            Text(
                text = description,
                fontSize = 10.sp,
                color = CsColors.grayTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (isSelected) {
            TvIcons.Check(size = 16.dp, color = CsColors.colorPrimary)
        }
    }
}

@Composable
private fun ProviderRow(
    api: MainAPI,
    isSelected: Boolean,
    isPinned: Boolean,
    onSelect: () -> Unit,
    onTogglePin: () -> Unit
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    val bg = if (isSelected) CsColors.colorPrimary.copy(alpha = 0.15f)
             else if (isActive) CsColors.whiteAttr20
             else Color.Transparent
    val border = if (isSelected) CsColors.colorPrimary
                 else if (isActive) CsColors.whiteOutline
                 else Color.Transparent

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .clip(CsDimens.smallShape)
            .background(bg)
            .border(1.dp, border, CsDimens.smallShape)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Left main clickable area
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .pointerHoverIcon(PointerIcon.Hand)
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    onClick = onSelect
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = api.name,
                fontSize = 13.sp,
                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                color = if (isSelected) CsColors.colorPrimary else Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            // Language badge
            if (api.lang.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(CsColors.whiteAttr20)
                        .padding(horizontal = 5.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = api.lang.uppercase(),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }

            // Content type badges (e.g. Movie, Anime)
            api.supportedTypes.take(2).forEach { tvType ->
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0x1AFFFFFF))
                        .padding(horizontal = 4.dp, vertical = 1.dp)
                ) {
                    Text(
                        text = tvType.name,
                        fontSize = 9.sp,
                        color = CsColors.grayTextColor
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            if (isSelected) {
                TvIcons.Check(size = 16.dp, color = CsColors.colorPrimary)
                Spacer(modifier = Modifier.width(4.dp))
            }
        }

        ProviderSettingsButton(api.sourcePlugin, api.name, api.name)

        // Pin toggle button
        IconButton(
            onClick = onTogglePin,
            modifier = Modifier.size(32.dp)
        ) {
            TvIcons.Pin(
                size = 16.dp,
                color = if (isPinned) CsColors.ratingAmber else CsColors.grayTextColor
            )
        }
    }
}
