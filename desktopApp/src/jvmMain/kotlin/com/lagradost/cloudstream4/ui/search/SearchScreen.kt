package com.lagradost.cloudstream4.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import com.lagradost.cloudstream4.verification.VerificationPhase
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream4.ui.components.horizontalProviderWheel
import com.lagradost.cloudstream4.ui.components.PosterCard
import com.lagradost.cloudstream4.ui.components.TvButton
import com.lagradost.cloudstream4.ui.components.TvChip
import com.lagradost.cloudstream4.ui.components.TvConfirmationDialog
import com.lagradost.cloudstream4.ui.components.TvIcons
import com.lagradost.cloudstream4.ui.home.TvCarouselNavButton
import com.lagradost.cloudstream4.ui.theme.CsColors
import com.lagradost.cloudstream4.ui.theme.CsDimens
import com.lagradost.cloudstream4.viewmodels.SearchContentTypeFilter
import com.lagradost.cloudstream4.viewmodels.SearchViewModel
import com.lagradost.cloudstream4.utils.CarouselNavigationHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Authentic CloudStream Android TV Search Screen (matches fragment_search_tv.xml).
 * Enhanced in Phase 8.6.2 Batch 3 with comprehensive 2D keyboard navigation,
 * focus restoration, filter chip accessibility, and duplicate search suppression.
 */
@Composable
fun SearchScreen(
    viewModel: SearchViewModel,
    onSelectMedia: (SearchResponse) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = viewModel.state
    val focusManager = LocalFocusManager.current

    val searchInputFocusRequester = remember { FocusRequester() }
    val providerRowState = rememberLazyListState()
    val providerScope = rememberCoroutineScope()
    val providerFocusRequesters = remember(state.availableApis) {
        List(state.availableApis.size + 1) { FocusRequester() }
    }
    var focusedProviderIndex by remember(state.availableApis) { mutableStateOf<Int?>(null) }
    var providerFocusJob by remember { mutableStateOf<Job?>(null) }
    val selectedProviderIndex = state.availableApis.indexOfFirst { it === state.selectedApi } + 1

    fun focusProvider(index: Int) {
        providerFocusJob?.cancel()
        providerFocusJob = providerScope.launch {
            if (providerRowState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                providerRowState.scrollToItem(index)
                withFrameNanos { }
            }
            runCatching { providerFocusRequesters[index].requestFocus() }
        }
    }

    fun enterProviderRow() = focusProvider(selectedProviderIndex)
    val contentTypeChipFocusRequester = remember { FocusRequester() }
    val firstHistoryChipFocusRequester = remember { FocusRequester() }
    val firstResultFocusRequester = remember { FocusRequester() }
    val resultFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }

    var lastFocusedUrl by remember { mutableStateOf<String?>(null) }
    var showClearHistoryDialog by remember { mutableStateOf(false) }

    // Focus restoration and memory cleanup effect when returning from details or when results update
    LaunchedEffect(state.results) {
        val visibleUrls = state.results.map { it.url }.toSet()
        pruneObsoleteFocusRequesters(resultFocusRequesters, visibleUrls, lastFocusedUrl)

        val targetUrl = lastFocusedUrl
        if (targetUrl != null && state.results.any { it.url == targetUrl }) {
            try {
                resultFocusRequesters[targetUrl]?.requestFocus()
            } catch (_: Throwable) {
                // Safe fallback if requester is momentarily unattached
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CsColors.primaryBlackBackground)
            .padding(horizontal = 28.dp, vertical = 20.dp)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                    if (state.query.isNotEmpty()) {
                        viewModel.clear()
                        try {
                            searchInputFocusRequester.requestFocus()
                        } catch (_: Throwable) {}
                        true
                    } else {
                        focusManager.clearFocus()
                        true
                    }
                } else false
            }
    ) {
        // TV Search Box Container (matches search_background in fragment_search_tv.xml)
        val searchInteractionSource = remember { MutableInteractionSource() }
        val isSearchFocused by searchInteractionSource.collectIsFocusedAsState()
        val isSearchHovered by searchInteractionSource.collectIsHoveredAsState()
        val isSearchActive = isSearchFocused || isSearchHovered

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .clip(CsDimens.shape)
                .background(CsColors.primaryGrayBackground)
                .then(
                    if (isSearchFocused) Modifier.border(2.5.dp, CsColors.colorPrimary, CsDimens.shape)
                    else if (isSearchActive) Modifier.border(2.dp, CsColors.whiteOutline, CsDimens.shape)
                    else Modifier.border(1.dp, Color(0x22FFFFFF), CsDimens.shape)
                )
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Search Lens Icon
                TvIcons.Search(
                    color = if (isSearchFocused) CsColors.colorPrimary else if (isSearchActive) Color.White else CsColors.grayTextColor,
                    size = 20.dp
                )

                Spacer(modifier = Modifier.width(14.dp))

                // Text Input Area
                Box(modifier = Modifier.weight(1f)) {
                    if (state.query.isEmpty()) {
                        Text(
                            text = "Search movies, TV series, anime across providers...",
                            color = CsColors.grayTextColor,
                            fontSize = 14.sp
                        )
                    }

                    BasicTextField(
                        value = state.query,
                        onValueChange = { viewModel.onQueryChange(it) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(searchInputFocusRequester)
                            .onPreviewKeyEvent { event ->
                                if (event.type == KeyEventType.KeyDown) {
                                    when (event.key) {
                                        Key.DirectionDown -> {
                                            if (state.availableApis.isNotEmpty()) {
                                                try {
                                                    enterProviderRow()
                                                    true
                                                } catch (_: Throwable) { false }
                                            } else {
                                                try {
                                                    contentTypeChipFocusRequester.requestFocus()
                                                    true
                                                } catch (_: Throwable) { false }
                                            }
                                        }
                                        Key.Enter, Key.NumPadEnter -> {
                                            if (state.query.isNotBlank()) {
                                                viewModel.executeSearch(state.query)
                                                // Transfer focus down to first available target
                                                if (state.results.isNotEmpty()) {
                                                    try {
                                                        firstResultFocusRequester.requestFocus()
                                                    } catch (_: Throwable) {
                                                        try {
                                                            contentTypeChipFocusRequester.requestFocus()
                                                        } catch (_: Throwable) {}
                                                    }
                                                } else if (state.availableApis.isNotEmpty()) {
                                                    try {
                                                        enterProviderRow()
                                                    } catch (_: Throwable) {}
                                                } else {
                                                    try {
                                                        contentTypeChipFocusRequester.requestFocus()
                                                    } catch (_: Throwable) {}
                                                }
                                            }
                                            true
                                        }
                                        Key.Escape -> {
                                            if (state.query.isNotEmpty()) {
                                                viewModel.clear()
                                            } else {
                                                focusManager.clearFocus()
                                            }
                                            true
                                        }
                                        else -> false
                                    }
                                } else false
                            },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium
                        ),
                        cursorBrush = SolidColor(Color.White),
                        interactionSource = searchInteractionSource
                    )
                }

                // Clear Query Button ("✕")
                if (state.query.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(CsColors.whiteAttr20)
                            .pointerHoverIcon(PointerIcon.Hand)
                            .clickable {
                                viewModel.clear()
                                try {
                                    searchInputFocusRequester.requestFocus()
                                } catch (_: Throwable) {}
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "✕",
                            fontSize = 12.sp,
                            color = Color.White,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Horizontal Provider Filter Chips (matches tvtypes_chips_scroll)
        if (state.availableApis.isNotEmpty()) {
            val canScrollBack by remember { derivedStateOf { providerRowState.canScrollBackward } }
            val canScrollForward by remember { derivedStateOf { providerRowState.canScrollForward } }
            val viewportWidth by remember { derivedStateOf { providerRowState.layoutInfo.viewportSize.width } }
            LaunchedEffect(selectedProviderIndex, viewportWidth) {
                if (viewportWidth > 0 && focusedProviderIndex == null) {
                    val bounds = providerRowState.layoutInfo
                    val visible = bounds.visibleItemsInfo.any {
                        it.index == selectedProviderIndex && it.offset >= bounds.viewportStartOffset &&
                            it.offset + it.size <= bounds.viewportEndOffset
                    }
                    if (!visible) providerRowState.scrollToItem(selectedProviderIndex)
                }
            }

            fun scrollProviders(forward: Boolean) {
                providerScope.launch {
                    val target = CarouselNavigationHelper.calculateTargetIndex(
                        providerRowState.firstVisibleItemIndex, forward, providerFocusRequesters.size
                    )
                    providerRowState.animateScrollToItem(target)
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TvCarouselNavButton(
                    icon = { TvIcons.ChevronLeft(size = 18.dp, color = it) },
                    enabled = canScrollBack,
                    tooltip = "Scroll providers left",
                    onClick = { scrollProviders(false) }
                )
                LazyRow(
                    state = providerRowState,
                    modifier = Modifier
                        .weight(1f)
                        .horizontalProviderWheel(providerRowState),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(providerFocusRequesters.size) { index ->
                        val api = state.availableApis.getOrNull(index - 1)
                        TvChip(
                            text = api?.name ?: "All Providers",
                            count = if (index == 0) state.availableApis.size else null,
                            selected = if (api == null) state.selectedApi == null else state.selectedApi?.name == api.name,
                            focusRequester = providerFocusRequesters[index],
                            modifier = Modifier
                                .onFocusChanged {
                                    if (it.isFocused) focusedProviderIndex = index
                                    else if (focusedProviderIndex == index) focusedProviderIndex = null
                                }
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown) {
                                        when (event.key) {
                                            Key.DirectionLeft -> {
                                                if (index > 0) focusProvider(index - 1)
                                                true
                                            }
                                            Key.DirectionRight -> {
                                                if (index < providerFocusRequesters.lastIndex) focusProvider(index + 1)
                                                true
                                            }
                                            Key.DirectionUp -> runCatching { searchInputFocusRequester.requestFocus() }.getOrDefault(false)
                                            Key.DirectionDown -> runCatching { contentTypeChipFocusRequester.requestFocus() }.getOrDefault(false)
                                            Key.Enter, Key.NumPadEnter -> {
                                                viewModel.selectApi(api)
                                                true
                                            }
                                            else -> false
                                        }
                                    } else event.key == Key.Enter || event.key == Key.NumPadEnter
                                },
                            onClick = { viewModel.selectApi(api) }
                        )
                    }
                }
                TvCarouselNavButton(
                    icon = { TvIcons.ChevronRight(size = 18.dp, color = it) },
                    enabled = canScrollForward,
                    tooltip = "Scroll providers right",
                    onClick = { scrollProviders(true) }
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
        }

        // Horizontal Content Type Filter Chips (Movies, Series, Anime)
        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown) {
                        when (event.key) {
                            Key.DirectionUp -> {
                                if (state.availableApis.isNotEmpty()) {
                                    try {
                                        enterProviderRow()
                                        true
                                    } catch (_: Throwable) { false }
                                } else {
                                    try {
                                        searchInputFocusRequester.requestFocus()
                                        true
                                    } catch (_: Throwable) { false }
                                }
                            }
                            Key.DirectionDown -> {
                                if (state.query.isBlank()) {
                                    if (state.searchHistory.isNotEmpty()) {
                                        try {
                                            firstHistoryChipFocusRequester.requestFocus()
                                            true
                                        } catch (_: Throwable) { false }
                                    } else false
                                } else {
                                    if (state.results.isNotEmpty()) {
                                        try {
                                            val targetUrl = lastFocusedUrl
                                            if (targetUrl != null && state.results.any { it.url == targetUrl }) {
                                                resultFocusRequesters[targetUrl]?.requestFocus()
                                            } else {
                                                firstResultFocusRequester.requestFocus()
                                            }
                                            true
                                        } catch (_: Throwable) { false }
                                    } else false
                                }
                            }
                            else -> false
                        }
                    } else false
                },
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(SearchContentTypeFilter.entries) { index, filter ->
                val count = if (state.rawResults.isNotEmpty()) {
                    if (filter == SearchContentTypeFilter.ALL) {
                        state.rawResults.size
                    } else {
                        state.rawResults.count { filter.matches(it.type) }
                    }
                } else null

                TvChip(
                    text = filter.label,
                    count = count,
                    selected = state.selectedTypeFilter == filter,
                    focusRequester = if (index == 0) contentTypeChipFocusRequester else null,
                    onClick = { viewModel.selectTypeFilter(filter) }
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (System.getProperty("os.name").startsWith("Windows", ignoreCase = true) &&
            viewModel.sessionOrigin() != null && state.verification.none { it.explicit }) {
            TvButton(text = "Set up provider session", onClick = { viewModel.prepareSession() })
            Spacer(Modifier.height(12.dp))
        }

        if (state.verification.isNotEmpty()) {
            Column(modifier = Modifier.fillMaxWidth().background(CsColors.primaryGrayBackground).padding(16.dp)) {
                for (request in state.verification) {
                    var rememberSession by remember(request.api, request.origin, request.explicit) { mutableStateOf(false) }
                    val message = when (request.phase) {
                        VerificationPhase.REQUIRED -> if (request.explicit) "Provider session" else "Verification required"
                        VerificationPhase.VERIFYING -> "Waiting for user verification"
                        VerificationPhase.ACCEPTED -> "Service access validated"
                        VerificationPhase.DENIED -> "Service access remains denied"
                        VerificationPhase.CANCELLED -> "Verification cancelled"
                        VerificationPhase.TIMED_OUT -> "Verification timed out"
                        VerificationPhase.FAILED -> "Verification unavailable"
                    }
                    Text(message, color = CsColors.textColor, fontSize = 18.sp)
                    Text(request.origin, color = CsColors.grayTextColor, fontSize = 14.sp)
                    if (request.phase == VerificationPhase.VERIFYING) {
                        TvButton(text = "Cancel verification", onClick = { viewModel.cancelVerification() })
                    } else if (request.phase != VerificationPhase.ACCEPTED) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Row(
                                modifier = Modifier.toggleable(value = rememberSession, role = Role.Checkbox, onValueChange = { rememberSession = it }),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = rememberSession, onCheckedChange = null)
                                Text("Remember eligible session", color = CsColors.textColor)
                            }
                            Spacer(Modifier.width(16.dp))
                            TvButton(text = if (request.explicit) "Open WebView2" else "Verify", isPrimary = true, onClick = { viewModel.verify(request, rememberSession) })
                        }
                    }
                }
                state.verificationSummary?.let {
                    Text("Cookies available: ${it.validCookies}; " + if (it.persisted) "Encrypted persistence confirmed" else "Memory only",
                        color = CsColors.grayTextColor, fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        // Search Results State Area (matches search_autofit_results)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (state.isSearching && state.results.isEmpty()) {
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
                        Text(
                            text = "Searching across active providers...",
                            color = CsColors.grayTextColor,
                            fontSize = 14.sp
                        )
                    }
                }
            } else if (state.query.isBlank()) {
                Column(
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (state.searchHistory.isNotEmpty()) {
                        // Recent Searches Header
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TvIcons.Search(
                                    size = 16.dp,
                                    color = CsColors.grayTextColor
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "Recent Searches",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = CsColors.textColor
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "(${state.searchHistory.size})",
                                    fontSize = 12.sp,
                                    color = CsColors.grayTextColor
                                )
                            }

                            TvButton(
                                text = "Clear History",
                                onClick = { showClearHistoryDialog = true },
                                icon = { TvIcons.Trash(size = 14.dp, color = Color.White) }
                            )
                        }

                        // Recent Searches Chips Row with 2D keyboard navigation
                        LazyRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionUp) {
                                        try {
                                            contentTypeChipFocusRequester.requestFocus()
                                            true
                                        } catch (_: Throwable) { false }
                                    } else false
                                },
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            itemsIndexed(state.searchHistory) { index, item ->
                                SearchHistoryChip(
                                    query = item.query,
                                    focusRequester = if (index == 0) firstHistoryChipFocusRequester else null,
                                    onClick = {
                                        viewModel.selectHistoryQuery(item.query)
                                        try {
                                            firstResultFocusRequester.requestFocus()
                                        } catch (_: Throwable) {}
                                    },
                                    onDelete = { viewModel.removeHistoryItem(item.query) }
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(28.dp))
                    }

                    // Discover Content Placeholder
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            TvIcons.Search(
                                color = CsColors.whiteAttr40,
                                size = 56.dp
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "Discover CloudStream Content",
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Bold,
                                color = CsColors.textColor
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "Type any title above to query movies, series, and anime.",
                                color = CsColors.grayTextColor,
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            } else if (state.errorMessage != null && state.results.isEmpty()) {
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
                            text = "Search Encountered an Error",
                            fontSize = 17.sp,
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
            } else if (state.results.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "No Results Found",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = CsColors.textColor
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "No content matched '${state.query}' with current provider filters.",
                            color = CsColors.grayTextColor,
                            fontSize = 13.sp
                        )
                    }
                }
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Search Results Count Header (matches results_header_tv in fragment_search_tv.xml)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Results (${state.results.size})",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = CsColors.textColor
                        )
                        if (state.isSearching) {
                            Spacer(modifier = Modifier.width(10.dp))
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = CsColors.colorPrimary
                            )
                        }
                    }

                    // Multi-Column Responsive Poster Grid with 2D keyboard navigation
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = CsDimens.posterWidth),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentPadding = PaddingValues(bottom = 36.dp),
                        horizontalArrangement = Arrangement.spacedBy(CsDimens.cardSpacing),
                        verticalArrangement = Arrangement.spacedBy(CsDimens.cardSpacing)
                    ) {
                    itemsIndexed(state.results, key = { _, item -> item.url }) { index, item ->
                        val itemFocusRequester = remember(item.url) {
                            resultFocusRequesters.getOrPut(item.url) { FocusRequester() }
                        }
                        val actualFocusRequester = if (index == 0) firstResultFocusRequester else itemFocusRequester

                        PosterCard(
                            item = item,
                            onClick = {
                                lastFocusedUrl = item.url
                                onSelectMedia(item)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(actualFocusRequester)
                                .onFocusChanged { focusState ->
                                    if (focusState.isFocused) {
                                        lastFocusedUrl = item.url
                                    }
                                }
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown) {
                                        when (event.key) {
                                            Key.DirectionUp -> {
                                                // Near top row returns focus to filter chips
                                                if (index < 4) {
                                                    try {
                                                        contentTypeChipFocusRequester.requestFocus()
                                                        true
                                                    } catch (_: Throwable) { false }
                                                } else false
                                            }
                                            Key.Enter, Key.NumPadEnter, Key.Spacebar -> {
                                                lastFocusedUrl = item.url
                                                onSelectMedia(item)
                                                true
                                            }
                                            else -> false
                                        }
                                    } else false
                                }
                        )
                    }
                }
            }
        }
        }

        if (showClearHistoryDialog) {
            TvConfirmationDialog(
                title = "Clear Search History?",
                message = "Are you sure you want to clear your recent search history? This action cannot be undone.",
                confirmText = "Clear History",
                cancelText = "Cancel",
                isDestructive = true,
                onConfirm = {
                    viewModel.clearHistory()
                },
                onDismiss = {
                    showClearHistoryDialog = false
                }
            )
        }
    }
}

/**
 * Clickable Search History Chip with individual deletion button.
 * Enhanced with full keyboard focusability and Enter/Space activation.
 */
@Composable
private fun SearchHistoryChip(
    query: String,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isHovered by interactionSource.collectIsHoveredAsState()
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isActive = isHovered || isFocused

    Box(
        modifier = modifier
            .height(36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (isActive) CsColors.whiteAttr40 else CsColors.whiteAttr20)
            .then(
                if (isFocused) Modifier.border(2.5.dp, CsColors.colorPrimary, RoundedCornerShape(18.dp))
                else if (isActive) Modifier.border(1.5.dp, CsColors.whiteOutline, RoundedCornerShape(18.dp))
                else Modifier.border(1.dp, Color(0x22FFFFFF), RoundedCornerShape(18.dp))
            )
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .focusable(interactionSource = interactionSource)
            .pointerHoverIcon(PointerIcon.Hand)
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown) {
                    when (event.key) {
                        Key.Enter, Key.NumPadEnter, Key.Spacebar -> {
                            onClick()
                            true
                        }
                        else -> false
                    }
                } else false
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(start = 12.dp, end = 6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxHeight()
        ) {
            TvIcons.Search(
                size = 14.dp,
                color = if (isFocused) CsColors.colorPrimary else if (isActive) Color.White else CsColors.grayTextColor
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = query,
                fontSize = 13.sp,
                fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                color = if (isActive) Color.White else CsColors.textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(Color(0x22FFFFFF))
                    .pointerHoverIcon(PointerIcon.Hand)
                    .clickable { onDelete() },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "✕",
                    fontSize = 11.sp,
                    color = CsColors.grayTextColor,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

/**
 * Safely prunes obsolete [FocusRequester] references from [requesterMap].
 * Retains requesters for currently visible results ([currentUrls]) and [lastFocusedUrl].
 * Evicts obsolete entries to prevent unbounded memory growth across repeated searches.
 *
 * @return The number of pruned entries.
 */
internal fun pruneObsoleteFocusRequesters(
    requesterMap: MutableMap<String, FocusRequester>,
    currentUrls: Set<String>,
    lastFocusedUrl: String?
): Int {
    val obsoleteKeys = requesterMap.keys.filter { url ->
        url !in currentUrls && url != lastFocusedUrl
    }
    for (key in obsoleteKeys) {
        requesterMap.remove(key)
    }
    return obsoleteKeys.size
}
