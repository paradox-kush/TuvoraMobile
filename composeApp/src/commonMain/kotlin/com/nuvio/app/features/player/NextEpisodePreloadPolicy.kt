package com.nuvio.app.features.player

import com.nuvio.app.core.contracts.OwnSourcePolicy

/**
 * Whether the next episode's sources may be fetched ahead of time. Never for an own source (an IPTV playlist):
 * resolving its episode registers the stream, and a Stalker panel mints a single-use, short-lived link that would be
 * stale or spent by the time the episode plays. Those resolve when the episode is actually played. Upstream
 * 1f94fa45a starts the preload earlier (before a post-credits skip), which widens the window this guards.
 */
internal object NextEpisodePreloadPolicy {
    fun mayPreload(nextVideoId: String?, parentMetaId: String?): Boolean =
        !nextVideoId.isNullOrBlank() &&
            !OwnSourcePolicy.isOwnContentId(nextVideoId) &&
            !OwnSourcePolicy.isOwnContentId(parentMetaId)
}
