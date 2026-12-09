package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.watching.domain.isSeriesLikeWatchingContentType

/**
 * What "Remove from Continue Watching" does to stored state (B325).
 *
 * Removing an in-progress series used to delete only its progress rows; Next Up is rebuilt from
 * the watched-episode marks, so the same series reappeared as "Up Next" on the next rebuild (for
 * example after reopening the app). Removing a series card now also dismisses its Next Up, the
 * same content-level dismissal the Next Up card's own Remove writes. Playing or marking the series
 * again clears that dismissal, as before.
 */
internal data class ContinueWatchingRemovalPlan(
    val removeProgressForContentId: String?,
    val dismissNextUpKey: String?,
)

internal fun continueWatchingRemovalPlan(item: ContinueWatchingItem): ContinueWatchingRemovalPlan =
    continueWatchingRemovalPlan(
        parentMetaId = item.parentMetaId,
        parentMetaType = item.parentMetaType,
        isNextUp = item.isNextUp,
        seasonNumber = item.nextUpSeedSeasonNumber ?: item.seasonNumber,
        episodeNumber = item.nextUpSeedEpisodeNumber ?: item.episodeNumber,
    )

/** Same rule for hosts with their own card model (Apple TV's TvCwItem). */
internal fun continueWatchingRemovalPlan(
    parentMetaId: String,
    parentMetaType: String,
    isNextUp: Boolean,
    seasonNumber: Int?,
    episodeNumber: Int?,
): ContinueWatchingRemovalPlan {
    val dismissKey = nextUpDismissKey(parentMetaId, seasonNumber, episodeNumber).takeIf { it.isNotBlank() }
    if (isNextUp) {
        return ContinueWatchingRemovalPlan(removeProgressForContentId = null, dismissNextUpKey = dismissKey)
    }
    return ContinueWatchingRemovalPlan(
        removeProgressForContentId = parentMetaId,
        dismissNextUpKey = dismissKey.takeIf { parentMetaType.isSeriesLikeWatchingContentType() },
    )
}
