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
}
