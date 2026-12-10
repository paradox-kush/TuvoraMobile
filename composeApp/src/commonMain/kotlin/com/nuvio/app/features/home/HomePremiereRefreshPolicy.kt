package com.nuvio.app.features.home

/**
 * Which library series Home asks the calendar to re-fetch for premieres. The premiere check fetches
 * metadata for up to 50 library series, and its only consumer is the Continue Watching premiere cards:
 * with "Show premieres" off nothing would ever show them, so nothing is fetched (no request at all).
 */
internal object HomePremiereRefreshPolicy {
    fun idsToRefresh(showPremieresInCw: Boolean, dueIds: Set<String>): Set<String> =
        if (showPremieresInCw) dueIds else emptySet()
}
