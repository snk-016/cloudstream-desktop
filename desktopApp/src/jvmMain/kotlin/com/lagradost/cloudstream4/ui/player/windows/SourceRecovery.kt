// SPDX-License-Identifier: GPL-3.0-only
package com.lagradost.cloudstream4.ui.player.windows

import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream4.player.PlaybackState
import com.lagradost.cloudstream4.player.PlayerState

/** One episode. Explicit choices start a new attempt budget, never an automatic loop. */
internal class SourceRecovery(val candidates: List<Source>, initial: Int) {
    private val identity = candidates[initial].item
    private var preferred = initial
    private val tried = mutableSetOf<String>()
    private val failures = mutableSetOf<String>()
    private val refusals = mutableSetOf<String>()
    private fun url(index: Int) = candidates[index].item.url
    val failedIndices get() = candidates.indices.filter { url(it) in failures }
    var lastWorking: Int? = null
        private set
    var selected = initial
        private set
    var position = identity.startPositionMs
        private set
    var paused = false
        private set
    var generation = 0L
        private set
    var denied = false
        private set
    private var active = false

    fun sameItem(index: Int): Boolean {
        val item = candidates.getOrNull(index)?.item ?: return false
        return item.episodeKey == identity.episodeKey && item.mediaId == identity.mediaId
    }

    fun begin(): Long {
        check(tried.add(url(selected)))
        active = true
        return ++generation
    }

    /** Caller has passed native playback-restart and verified a decoded track. */
    fun observe(token: Long, state: PlayerState): Boolean {
        if (!active || token != generation || state.durationMs <= 0 ||
            state.currentPositionMs !in 0..state.durationMs) return false
        when (state.playbackState) {
            PlaybackState.PLAYING -> if (state.currentPositionMs == 0L) return false
            PlaybackState.PAUSED -> if (lastWorking != selected && position > 0 &&
                kotlin.math.abs(state.currentPositionMs - position) > 1000) return false
            else -> return false
        }
        lastWorking = selected
        position = state.currentPositionMs
        paused = state.playbackState == PlaybackState.PAUSED
        return true
    }

    fun pauseIntent(token: Long, value: Boolean) {
        if (active && token == generation) paused = value
    }

    fun fail(token: Long, accessDenied: Boolean) {
        if (!active || token != generation) return
        active = false
        failures.add(url(selected))
        denied = accessDenied
        if (accessDenied) refusals.add(url(selected))
        generation++
    }

    private fun eligible(i: Int): Boolean {
        if (!sameItem(i) || url(i) in tried || url(i) in failures) return false
        return when (candidates[i].type) {
            null -> candidates[preferred].type == null
            ExtractorLinkType.M3U8, ExtractorLinkType.DASH, ExtractorLinkType.VIDEO -> candidates[preferred].type != null
            else -> false
        }
    }

    fun next(): Int? {
        if (denied) return null
        lastWorking?.takeIf(::eligible)?.let { return it }
        val quality = candidates[preferred].quality
        return candidates.indices.filter(::eligible).sortedWith(
            compareByDescending<Int> { quality > 0 && candidates[it].quality == quality }
                .thenByDescending { candidates[it].quality }
        ).firstOrNull()
    }

    fun select(index: Int, manual: Boolean = false) {
        require(sameItem(index))
        if (manual) {
            preferred = index
            denied = false
            tried.clear()
            failures.remove(url(index))
            refusals.remove(url(index))
        } else check(!denied && eligible(index))
        active = false
        selected = index
    }

    fun retry() {
        // Only an explicit request for a refused URL may try it again.
        failures.retainAll(refusals)
        select(preferred, manual = true)
    }
}

/** Media time can jump to a requested position before the decoder has any data there. */
internal class PlaybackContinuity {
    private var previous = -1L
    private var lastAdvance = 0L
    private var target: Long? = null
    var seeking = false
        private set
    var advanced = false
        private set

    fun seek(position: Long) {
        target = position
        seeking = true
        previous = -1
        advanced = false
    }

    fun sample(raw: PlaybackState, position: Long, now: Long, nativeSeeking: Boolean): PlaybackState {
        if (raw == PlaybackState.ERROR || raw == PlaybackState.ENDED) return raw
        if (target != null && kotlin.math.abs(position - target!!) <= 400) target = null
        if (raw != PlaybackState.PLAYING || nativeSeeking || target != null) {
            previous = -1
            advanced = false
            return if (raw == PlaybackState.PAUSED) raw else PlaybackState.BUFFERING
        }
        if (previous >= 0 && position > previous && position - previous <= 2000) {
            advanced = true
            seeking = false
            lastAdvance = now
        } else if (position != previous || now - lastAdvance >= 1_500_000_000L) {
            advanced = false
        }
        previous = position
        return if (advanced) PlaybackState.PLAYING else PlaybackState.BUFFERING
    }

    fun timedOut(now: Long, stall: Long, lastDelivery: Long): Boolean =
        stall >= 30_000_000_000L && now - lastDelivery >= 30_000_000_000L
}
