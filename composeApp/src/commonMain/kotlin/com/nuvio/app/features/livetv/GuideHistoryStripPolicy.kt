package com.nuvio.app.features.livetv

import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.LoadStatus

/**
 * UX275 / DR-18: what a guide row's programme strip says for a PAST window, decided without the screen.
 *
 * Until now a failed history read and a fetch still in flight both drew the row's "No EPG", the same words as a
 * channel that has no guide. A failure is never empty: the strip tells the three apart.
 *
 *  - [fetch]: the focused channel's history fetch ([com.nuvio.app.features.iptv.CatchUpEpgRepository.ensureHistory],
 *    a BoundedLoad on GUIDE_HISTORY). Null = this row never asked (only the focused channel does), [LoadStatus.Idle]
 *    = nothing needed fetching.
 *  - [read]: the stored-guide read for this (channel, window): null until it answered, [LoadStatus.Failed] when the
 *    store could not be read, [LoadStatus.Empty] / [LoadStatus.Loaded] otherwise.
 */
object GuideHistoryStripPolicy {
    enum class Strip {
        /** Programmes are on the row: draw them (a failed refresh never hides rows already stored). */
        PROGRAMMES,

        /** Not a past window, or the channel has no guide in the current window: the row's "No EPG". */
        NO_EPG,

        /** Still asking. The row says so only after [LOADING_AFTER_MS] (the screen applies the delay). */
        LOADING,

        /** The read or the fetch failed (or hit its deadline): "Couldn't load this channel's schedule" + Retry. */
        FAILED,

        /** The load succeeded and nothing is listed for this time. */
        EMPTY,
    }

    /** A row that is still loading stays quiet this long before it says "Loading this channel's schedule…". */
    const val LOADING_AFTER_MS = 2_000L

    fun strip(
        travelling: Boolean,
        hasProgrammes: Boolean,
        fetch: LoadStatus?,
        read: LoadStatus?,
        nowMs: Long,
    ): Strip {
        if (hasProgrammes) return Strip.PROGRAMMES
        if (!travelling) return Strip.NO_EPG
        val fetchNow = fetch?.let { BoundedLoad.effectiveAt(it, nowMs) }
        val readNow = read?.let { BoundedLoad.effectiveAt(it, nowMs) }
        return when {
            readNow is LoadStatus.Failed || fetchNow is LoadStatus.Failed -> Strip.FAILED
            fetchNow is LoadStatus.Loading || readNow == null || readNow is LoadStatus.Loading || readNow is LoadStatus.Idle -> Strip.LOADING
            else -> Strip.EMPTY
        }
    }

    /** The status of a stored-guide read, from what [readStoredGuide] answered: Failed is never Empty. */
    internal fun readStatus(read: StoredGuideRead): LoadStatus = when (read) {
        is StoredGuideRead.Ok -> if (read.programmes.isEmpty()) LoadStatus.Empty else LoadStatus.Loaded
        StoredGuideRead.Failed -> LoadStatus.Failed(timedOut = false)
    }

    /** Failed is asked again by the Retry chip or by moving the window, never by a timer. */
    fun retryable(strip: Strip): Boolean = strip == Strip.FAILED
}
