package com.nuvio.app.features.radar

/**
 * What a Sports load ended as. Every load the Sports screens wait on ends Loaded, Empty or Failed, and a failure is
 * never drawn as "nothing here" (repo rule "every loading state has a deadline and a terminal outcome"). Failed is
 * re-asked by the user's Retry, never by a timer: the feed's own 15-minute full refresh stays as it was
 * ([RadarLiveRefreshPolicy] and the recurring-network rule).
 */
internal object RadarLoadPolicy {
    enum class Status { Idle, Loading, Loaded, Failed }

    /**
     * The Sports feed. [hasTargets]: something is followed or featured, so a fetch is expected. [hasContent]: fixtures
     * to draw are held (a failed refresh keeps them: offline shows the cache). [failed]: the last fetch failed.
     */
    fun feed(hasTargets: Boolean, hasContent: Boolean, loading: Boolean, failed: Boolean): Status = when {
        !hasTargets -> Status.Idle
        hasContent -> Status.Loaded
        loading -> Status.Loading
        failed -> Status.Failed
        else -> Status.Loaded
    }

    /** A league page opened to browse: [loaded] = its fixtures are held, [failed] = its last fetch failed. */
    fun league(loaded: Boolean, failed: Boolean): Status = when {
        loaded -> Status.Loaded
        failed -> Status.Failed
        else -> Status.Loading
    }

    sealed interface Search<out T> {
        data object Empty : Search<Nothing>
        data object Failed : Search<Nothing>
        data class Results<T>(val items: List<T>) : Search<T>
    }

    /** A league or team search; the client returns null on failure, so "nothing found" is only a good empty answer. */
    fun <T> search(result: List<T>?): Search<T> = when {
        result == null -> Search.Failed
        result.isEmpty() -> Search.Empty
        else -> Search.Results(result)
    }

    /** The top search asks two lanes at once: it fails only when neither answered. */
    fun searchFailed(leagues: List<*>?, teams: List<*>?): Boolean = leagues == null && teams == null

    /**
     * The channel lineup behind "Find channels": with no channel assembled and at least one playlist that failed to
     * load, "none of your channels list this match" would be a lie, so the lookup is a failure with Retry.
     */
    fun lineupFailed(candidateCount: Int, failedSources: Int): Boolean = candidateCount == 0 && failedSources > 0
}
