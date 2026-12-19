package com.lagradost.cloudstream4.ui.result

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lagradost.cloudstream4.ui.components.TvIcons
import com.lagradost.cloudstream4.ui.home.TvCarouselNavButton
import com.lagradost.cloudstream4.utils.CarouselNavigationHelper
import kotlinx.coroutines.launch

/** Each title's SaveableStateProvider retains the lazy position across Back. */
@Composable
internal fun <T> DetailCarousel(
    list: LazyListState,
    entries: List<T>,
    gap: Dp,
    header: @Composable RowScope.() -> Unit,
    activate: (T) -> Unit,
    card: @Composable (T, Modifier, () -> Unit) -> Unit
) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val requests = remember(entries.size) { List(entries.size) { FocusRequester() } }
    var focused by remember { mutableIntStateOf(-1) }

    fun move(forward: Boolean, step: Int = CarouselNavigationHelper.CAROUSEL_STEP_ITEMS) {
        if (focused >= 0) focus.clearFocus()
        val target = CarouselNavigationHelper.calculateTargetIndex(
            list.firstVisibleItemIndex, forward, entries.size, step)
        scope.launch { list.animateScrollToItem(target) }
    }

    // Use measured bounds for variable-width season chips and partially exposed edge cards.
    suspend fun reveal(index: Int) {
        val layout = list.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.index == index }
        val right = layout.viewportEndOffset - layout.afterContentPadding
        when {
            item == null -> list.scrollToItem(index)
            item.offset < 0 -> list.scrollBy(item.offset.toFloat())
            item.offset + item.size > right -> list.scrollBy((item.offset + item.size - right).toFloat())
        }
    }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        header()
        Spacer(Modifier.weight(1f))
        if (list.canScrollBackward || list.canScrollForward) {
            TvCarouselNavButton({ TvIcons.ChevronLeft(size = 18.dp, color = it) },
                list.canScrollBackward, "Scroll left", { move(false) })
            TvCarouselNavButton({ TvIcons.ChevronRight(size = 18.dp, color = it) },
                list.canScrollForward, "Scroll right", { move(true) })
        }
    }
    Spacer(Modifier.height(8.dp))
    LazyRow(
        state = list,
        horizontalArrangement = Arrangement.spacedBy(gap),
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 5.dp),
        modifier = Modifier.fillMaxWidth().pointerInput(entries.size) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type != PointerEventType.Scroll) continue
                    val delta = event.changes.first().scrollDelta
                    val amount = if (delta.x != 0f) delta.x else delta.y
                    if (amount == 0f) continue
                    event.changes.forEach { it.consume() }
                    move(amount > 0, 1)
                }
            }
        }
    ) {
        items(entries.size) { index ->
            val entry = entries[index]
            val modifier = Modifier.focusRequester(requests[index])
                .onFocusChanged {
                    if (it.hasFocus) {
                        focused = index
                        scope.launch { reveal(index) }
                    } else if (focused == index) focused = -1
                }
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown || event.isAltPressed || event.isCtrlPressed)
                        return@onPreviewKeyEvent false
                    val next = when (event.key) {
                        Key.DirectionLeft -> index - 1
                        Key.DirectionRight -> index + 1
                        Key.Tab -> if (event.isShiftPressed) index - 1 else index + 1
                        Key.Enter, Key.NumPadEnter -> {
                            activate(entry)
                            return@onPreviewKeyEvent true
                        }
                        else -> return@onPreviewKeyEvent false
                    }
                    if (next !in entries.indices) return@onPreviewKeyEvent event.key != Key.Tab
                    scope.launch {
                        reveal(next)
                        if (list.layoutInfo.visibleItemsInfo.any { it.index == next }) requests[next].requestFocus()
                    }
                    true
                }
            card(entry, modifier) { activate(entry) }
        }
    }
}
