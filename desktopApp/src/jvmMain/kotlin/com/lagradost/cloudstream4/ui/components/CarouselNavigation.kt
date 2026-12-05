package com.lagradost.cloudstream4.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.ui.home.TvCarouselNavButton
import com.lagradost.cloudstream4.utils.CarouselNavigationHelper
import kotlinx.coroutines.launch
import kotlin.math.abs

internal fun Modifier.horizontalProviderWheel(state: LazyListState): Modifier =
    pointerInput(state) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                if (event.type != PointerEventType.Scroll) continue
                val delta = event.changes.firstOrNull()?.scrollDelta ?: continue
                if (abs(delta.y) > abs(delta.x) &&
                    state.dispatchRawDelta(delta.y * 48.dp.toPx()) != 0f
                ) {
                    event.changes.forEach { it.consume() }
                }
            }
        }
    }

@Composable
internal fun NavigableCarousel(
    itemCount: Int,
    label: String,
    spacing: Dp,
    onSelect: (Int) -> Unit,
    itemContent: @Composable (Int, Modifier) -> Unit,
) {
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val requesters = remember(itemCount) { List(itemCount) { FocusRequester() } }
    val canGoLeft by remember { derivedStateOf { state.canScrollBackward } }
    val canGoRight by remember { derivedStateOf { state.canScrollForward } }
    val viewportWidth by remember { derivedStateOf { state.layoutInfo.viewportSize.width } }
    var focusedIndex by remember(itemCount) { mutableStateOf<Int?>(null) }
    LaunchedEffect(viewportWidth, itemCount) {
        val index = focusedIndex ?: return@LaunchedEffect
        if (viewportWidth <= 0) return@LaunchedEffect
        val layout = state.layoutInfo
        if (layout.visibleItemsInfo.none {
                it.index == index && it.offset >= layout.viewportStartOffset &&
                    it.offset + it.size <= layout.viewportEndOffset
            }
        ) {
            state.scrollToItem(index)
        }
    }

    fun scroll(forward: Boolean) {
        scope.launch {
            state.animateScrollToItem(
                CarouselNavigationHelper.calculateTargetIndex(state.firstVisibleItemIndex, forward, itemCount)
            )
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TvCarouselNavButton(
            icon = { TvIcons.ChevronLeft(size = 18.dp, color = it) },
            enabled = canGoLeft,
            tooltip = "Scroll $label left",
            onClick = { scroll(false) },
        )
        LazyRow(
            state = state,
            horizontalArrangement = Arrangement.spacedBy(spacing),
            modifier = Modifier.weight(1f).horizontalProviderWheel(state),
        ) {
            items(itemCount) { index ->
                val navigation = Modifier
                    .focusRequester(requesters[index])
                    .onFocusChanged {
                        if (it.isFocused) focusedIndex = index
                        else if (focusedIndex == index) focusedIndex = null
                    }
                    .onPreviewKeyEvent { event ->
                        when (event.key) {
                            Key.DirectionLeft, Key.DirectionRight -> {
                                if (event.type == KeyEventType.KeyDown) {
                                    val next = index + if (event.key == Key.DirectionLeft) -1 else 1
                                    if (next in requesters.indices) {
                                        scope.launch {
                                            if (state.layoutInfo.visibleItemsInfo.none { it.index == next }) {
                                                state.scrollToItem(next)
                                                withFrameNanos { }
                                            }
                                            runCatching { requesters[next].requestFocus() }
                                        }
                                    }
                                }
                                true
                            }
                            Key.Enter, Key.NumPadEnter -> {
                                if (event.type == KeyEventType.KeyUp) onSelect(index)
                                true
                            }
                            else -> false
                        }
                    }
                itemContent(index, navigation)
            }
        }
        TvCarouselNavButton(
            icon = { TvIcons.ChevronRight(size = 18.dp, color = it) },
            enabled = canGoRight,
            tooltip = "Scroll $label right",
            onClick = { scroll(true) },
        )
    }
}
