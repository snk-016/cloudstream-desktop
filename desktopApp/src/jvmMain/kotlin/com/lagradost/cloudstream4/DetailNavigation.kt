// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4

import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.key
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream4.navigation.DesktopNavTab
import com.lagradost.cloudstream4.navigation.ScreenStack
import com.lagradost.cloudstream4.viewmodels.ResultViewModel

internal fun KeyEvent.handleDesktopBack(onBack: () -> Unit): Boolean {
    if (key != Key.Escape && !(key == Key.DirectionLeft && isAltPressed)) return false
    if (type == KeyEventType.KeyDown) onBack()
    return true
}

/** Each open title owns its season, provider results and lazy-list state until popped. */
internal class DetailNavigation(
    private val saved: SaveableStateHolder,
    private val createModel: (SearchResponse) -> ResultViewModel = { media ->
        ResultViewModel().apply { load(media) }
    },
) {
    private val stack = ScreenStack()
    private val titles = mutableListOf<ResultViewModel>()
    private val empty = ResultViewModel()
    val currentTab get() = stack.currentTab
    val currentMedia get() = stack.currentMedia
    val model get() = titles.lastOrNull() ?: empty
    private val entry get() = if (currentMedia == null) currentTab.name else "title-${stack.depth}"
    var dismissOverlay: (() -> Unit)? = null

    @Composable
    fun Content(content: @Composable () -> Unit) {
        saved.SaveableStateProvider(entry, content)
    }

    fun open(media: SearchResponse) {
        val next = createModel(media)
        titles.add(next)
        stack.pushMedia(media)
    }

    fun back(): Boolean {
        dismissOverlay?.let { it(); return true }
        val leaving = entry
        val media = currentMedia
        if (!stack.pop()) return false
        saved.removeState(leaving)
        if (media != null) {
            val child = titles.removeAt(titles.lastIndex)
            titles.lastOrNull()?.recordExtraction(media, child.state)
            child.dispose()
        }
        return true
    }

    fun switchTab(tab: DesktopNavTab) {
        while (currentMedia != null) {
            saved.removeState(entry)
            stack.pop(ignoreDebounce = true)
            titles.removeAt(titles.lastIndex).dispose()
        }
        stack.switchTab(tab)
    }

    fun dispose() {
        titles.forEach { it.dispose() }
        empty.dispose()
    }
}
