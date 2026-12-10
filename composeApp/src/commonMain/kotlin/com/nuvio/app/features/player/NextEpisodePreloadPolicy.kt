package com.nuvio.app.features.player

import com.nuvio.app.core.contracts.OwnSourcePolicy

/**
 * Whether the next episode's sources may be fetched ahead of time. Never for an own source (an IPTV playlist):
 * resolving its episode registers the stream, and a Stalker panel mints a single-use, short-lived link that would be
 * stale or spent by the time the episode plays. Those resolve when the episode is actually played. Upstream
 * 1f94fa45a starts the preload earlier (before a post-credits skip), which widens the window this guards.
 *
 * Own source is checked on the next episode, the one playing now and the series parent; a catch-up replay or a
 * single-use link playing now never preloads either. Twin of NuvioTV's `NextEpisodePreloadPolicy` (same inputs).
 */
internal object NextEpisodePreloadPolicy {
    fun mayPreload(
        nextVideoId: String?,
        currentVideoId: String?,
        parentMetaId: String?,
        isCatchUp: Boolean,
        singleUseLink: Boolean,
    ): Boolean =
        !nextVideoId.isNullOrBlank() && !isCatchUp && !singleUseLink &&
            listOf(nextVideoId, currentVideoId, parentMetaId).none(OwnSourcePolicy::isOwnContentId)
}
