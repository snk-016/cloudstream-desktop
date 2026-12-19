// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4.ui.player.windows

import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream4.player.*
import kotlin.test.*

class SourceRecoveryTest {
    @Test fun seekRequiresForwardPlaybackAfterTargetAndBuffering() {
        val c = PlaybackContinuity()
        fun sample(ms: Long, seeking: Boolean = false) =
            c.sample(PlaybackState.PLAYING, ms, ms * 1_000_000, seeking)
        assertEquals(PlaybackState.BUFFERING, sample(1000))
        assertEquals(PlaybackState.PLAYING, sample(1100))
        c.seek(30000)
        assertEquals(PlaybackState.BUFFERING, sample(1200))
        assertEquals(PlaybackState.BUFFERING, sample(30000, true))
        assertEquals(PlaybackState.BUFFERING, sample(30000))
        assertEquals(PlaybackState.PAUSED, c.sample(PlaybackState.PAUSED, 30000, 0, false))
        assertTrue(c.seeking)
        assertEquals(PlaybackState.BUFFERING, sample(30000))
        assertEquals(PlaybackState.PLAYING, sample(30100))
        assertFalse(c.seeking)
        assertEquals(PlaybackState.BUFFERING, c.sample(PlaybackState.PLAYING, 30100, 33_000_000_000L, false))
    }

    @Test fun deliveryExtendsStallWindowAndPauseDoesNotCommitSeekTarget() {
        val c = PlaybackContinuity()
        assertFalse(c.timedOut(60_000_000_000, 55_000_000_000, 59_000_000_000))
        assertTrue(c.timedOut(60_000_000_000, 55_000_000_000, 30_000_000_000))
        assertFalse(c.timedOut(60_000_000_000, 5_000_000_000, 0))
        val cycle = SourceRecovery(listOf(source("one"), source("two")), 0)
        val token = cycle.begin()
        cycle.observe(token, PlayerState(PlaybackState.PLAYING, 4500, 60000))
        c.seek(30000)
        cycle.pauseIntent(token, true)
        cycle.fail(token, false)
        cycle.select(requireNotNull(cycle.next()))
        cycle.pauseIntent(token, false)
        assertTrue(cycle.paused)
        assertEquals(4500L, cycle.position)
    }

    @Test fun nativePauseDuringPrerollIsStillLoading() {
        assertEquals(PlaybackState.BUFFERING, nativeMediaState(true, 90000, false, true))
        assertEquals(PlaybackState.BUFFERING, nativeMediaState(false, 90000, true, false))
        assertEquals(PlaybackState.PAUSED, nativeMediaState(false, 90000, false, true))
        assertEquals(PlaybackState.PLAYING, nativeMediaState(false, 90000, false, false))
    }

    @Test fun unknownIsNotAResolution() {
        assertEquals("Mirror 1080p", advertised("Mirror 1080p",400))
        assertEquals("Mirror 720p", advertised("Mirror 720p",720))
        assertEquals("Mirror · 480p", advertised("Mirror",480))
        assertEquals("Mirror · Unknown", advertised("Mirror",400))
    }

    private fun source(name: String, quality: Int = 720, episode: String = "1") =
        Source(MediaItem(name, mediaId = "show", episodeKey = episode), null, name, quality)

    @Test fun sameQualityFirstThenDescendingWithStableTies() {
        val cycle = SourceRecovery(listOf(source("a"), source("b",360), source("c",1080), source("d")),0)
        for (i in listOf(0,3,2,1)) {
            assertEquals(i, cycle.selected)
            cycle.fail(cycle.begin(),false)
            cycle.next()?.let { cycle.select(it) }
        }
        assertNull(cycle.next())
        assertEquals(listOf(0,1,2,3),cycle.failedIndices)
        cycle.retry()
        assertEquals(0,cycle.selected)
        assertTrue(cycle.failedIndices.isEmpty())
        cycle.begin()
    }

    @Test fun duplicatesAndUnrelatedEpisodesNeverBecomeFallbacks() {
        val cycle = SourceRecovery(listOf(source("a"),source("a"),source("b",episode="2"),
            source("c").copy(type=ExtractorLinkType.VIDEO)),0)
        cycle.fail(cycle.begin(),false)
        assertNull(cycle.next())
        assertEquals(listOf(0,1),cycle.failedIndices)
    }

    @Test fun bufferingAndStaleFailuresCannotOverwriteTheConfirmedPosition() {
        val cycle = SourceRecovery(listOf(source("a"),source("b")),0)
        val old = cycle.begin()
        cycle.observe(old,PlayerState(PlaybackState.PAUSED, 12456, 50000))
        cycle.observe(old,PlayerState(PlaybackState.BUFFERING, 0, 50000))
        assertTrue(cycle.failedIndices.isEmpty())
        cycle.fail(old,false)
        cycle.select(requireNotNull(cycle.next()))
        val current = cycle.begin()
        cycle.observe(old,PlayerState(PlaybackState.PLAYING, 100, 50000))
        cycle.fail(old,true)
        assertFalse(cycle.denied)
        assertTrue(cycle.paused)
        assertEquals(12456L,cycle.position)
        cycle.observe(current,PlayerState(PlaybackState.PLAYING, 13500, 50000))
        assertEquals(13500L,cycle.position)
    }

    @Test fun denialStopsAutomaticSelectionAndManualChoiceOverridesOrder() {
        val cycle = SourceRecovery(listOf(source("a"),source("b"),source("c")),0)
        cycle.fail(cycle.begin(),true)
        assertNull(cycle.next())
        cycle.select(2,manual=true)
        assertEquals(2,cycle.selected)
        cycle.fail(cycle.begin(),false)
        assertEquals(1,cycle.next())
    }

    @Test fun failedSwitchRestoresOnceThenTriesOnlyFreshAlternatives() {
        for (mode in listOf(PlaybackState.PAUSED, PlaybackState.PLAYING)) {
            val cycle = SourceRecovery(listOf(source("working"), source("bad",480),
                source("other",1080), source("working"), source("different",episode="2")), 0)
            val first = cycle.begin()
            assertTrue(cycle.observe(first, PlayerState(mode, 14533, 35000)))
            cycle.select(1,true)
            cycle.fail(cycle.begin(),false)
            assertEquals(0,cycle.next())
            cycle.select(0)
            val back = cycle.begin()
            assertFalse(cycle.observe(back,PlayerState(PlaybackState.BUFFERING,0,35000)))
            cycle.fail(back,false)
            assertEquals(listOf(0,1,3),cycle.failedIndices)
            assertEquals(2,cycle.next())
            assertEquals(14533L,cycle.position)
            assertEquals(mode == PlaybackState.PAUSED,cycle.paused)
            cycle.select(2)
            cycle.fail(cycle.begin(),false)
            assertNull(cycle.next())
            cycle.select(0,true)
            assertEquals(listOf(1,2),cycle.failedIndices)
            cycle.fail(cycle.begin(),false)
            assertNull(cycle.next())
            cycle.retry()
            assertTrue(cycle.failedIndices.isEmpty())
            assertFailsWith<IllegalArgumentException> { cycle.select(4,true) }
        }
    }

    @Test fun invalidOrStaleEvidenceNeverConfirmsPlayback() {
        val c = SourceRecovery(listOf(source("a"),source("b")),0)
        val first = c.begin()
        for (s in listOf(PlayerState(PlaybackState.PLAYING,0,4000),
            PlayerState(PlaybackState.PAUSED,5,0), PlayerState(PlaybackState.ENDED,4000,4000),
            PlayerState(PlaybackState.PAUSED,5000,4000))) assertFalse(c.observe(first,s))
        assertNull(c.lastWorking)
        c.select(1,true)
        assertFalse(c.observe(first,PlayerState(PlaybackState.PLAYING,500,4000)))
        val current = c.begin()
        assertTrue(c.observe(current,PlayerState(PlaybackState.PAUSED,2000,4000)))
        c.select(0,true)
        c.fail(c.begin(),true)
        assertNull(c.next())
        c.select(1,true)
        c.retry()
        c.fail(c.begin(),false)
        assertEquals(listOf(0,1),c.failedIndices)
        assertNull(c.next())
    }

    @Test fun interventionSupersedesAutomaticRestoreWithoutLosingPosition() {
        val c = SourceRecovery(listOf(source("a"),source("b"),source("c")),0)
        val state = PlayerState(PlaybackState.PAUSED,14533,35000)
        c.observe(c.begin(),state)
        repeat(5) {
            c.select(1,true)
            c.fail(c.begin(),false)
            assertEquals(0,c.next())
            c.select(0)
            val restored = c.begin()
            assertTrue(c.observe(restored,state))
            assertNull(c.next()?.takeIf { it == 0 })
        }
        c.select(2,true)
        val token = c.begin()
        assertFalse(c.observe(token,state.copy(currentPositionMs=0)))
        c.select(1,true)
        c.fail(token,true)
        assertFalse(c.denied)
        assertEquals(14533L,c.position)
    }
}
