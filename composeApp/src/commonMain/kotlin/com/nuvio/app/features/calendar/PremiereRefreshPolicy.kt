package com.nuvio.app.features.calendar

/**
 * Fork (egress): whether Home asks the calendar to look up library premieres. The lookups exist only to fill the
 * "premieres in Continue Watching" row, so with that toggle off Home makes no request at all. Pure, unit-tested.
 */
internal object PremiereRefreshPolicy {
    /** Whether Home should watch the premiere targets at all. */
    fun shouldWatch(showPremieresInCw: Boolean): Boolean = showPremieresInCw

    /** The ids to refresh now; empty (no request) when the row is off or nothing is due. */
    fun idsToRefresh(showPremieresInCw: Boolean, dueIds: Set<String>): Set<String> =
        if (shouldWatch(showPremieresInCw)) dueIds else emptySet()

    /**
     * The premiere candidates the episode calendar tracks, and so fetches, beside the shows being followed: none while
     * the toggle is off, so opening upstream's calendar page never looks premieres up behind it.
     */
    fun <T> premieresToTrack(showPremieresInCw: Boolean, candidates: List<T>): List<T> =
        if (shouldWatch(showPremieresInCw)) candidates else emptyList()
}
