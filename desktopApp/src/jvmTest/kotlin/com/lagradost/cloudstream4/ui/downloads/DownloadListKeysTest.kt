package com.lagradost.cloudstream4.ui.downloads

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.*

class DownloadListKeysTest {
    private val sameSeries="series_group:fixture:controlled series"
    @Test fun activeAndCompletedGroupsKeepIdentityButHaveDifferentListKeys() {
        assertNotEquals(downloadListKey(DownloadListSection.Active,sameSeries),downloadListKey(DownloadListSection.Completed,sameSeries))
        assertEquals(downloadListKey(DownloadListSection.Active,sameSeries),downloadListKey(DownloadListSection.Active,sameSeries))
    }
    @Test fun multipleSeriesAndStandaloneEntriesHaveUniqueKeys() {
        val ids=listOf(sameSeries,"series_group:fixture:other series","movie:standalone")
        val keys=DownloadListSection.entries.flatMap { section -> ids.map { downloadListKey(section,it) } }
        assertEquals(keys.size,keys.toSet().size)
    }
    @Test fun recompositionAcrossActiveCompletedCancelledAndReorderedFramesHasUniqueKeys() {
        val recomposer=Recomposer(EmptyCoroutineContext)
        val composition=Composition(object: AbstractApplier<Unit>(Unit) {
            override fun insertTopDown(index:Int,instance:Unit) {}
            override fun insertBottomUp(index:Int,instance:Unit) {}
            override fun move(from:Int,to:Int,count:Int) {}
            override fun remove(index:Int,count:Int) {}
            override fun onClear() {}
        },recomposer)
        val active=DownloadListSection.Active to sameSeries
        val completed=DownloadListSection.Completed to sameSeries
        val other=DownloadListSection.Active to "series_group:fixture:another series"
        // Cancelled entries remain in the active section; completed and active episodes can coexist.
        val frames=listOf(listOf(active,other),listOf(active,completed,other),listOf(other,completed,active),listOf(completed,other),listOf(active,completed,other))
        try {
            frames.forEach { frame ->
                composition.setContent {
                    val keys=frame.map { (section,id) -> downloadListKey(section,id) }
                    assertEquals(keys.size,keys.toSet().size,"A LazyColumn key must be unique across both sections")
                    keys.forEach { itemKey -> key(itemKey) { remember { Any() } } }
                }
            }
        } finally {composition.dispose();recomposer.cancel()}
    }
}
