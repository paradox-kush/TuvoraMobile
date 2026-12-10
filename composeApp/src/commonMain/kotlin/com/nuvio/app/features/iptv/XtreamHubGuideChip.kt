package com.nuvio.app.features.iptv

/**
 * The hub's Guide chip (DR-39). It is a navigation action, not an [XtreamHubSection]: the hub has no guide of its
 * own, the Live TV screen does, and that screen opens on a channel. Pure, so the decision tests without Compose.
 */
object XtreamHubGuideChip {
    /** Shown whenever there is a playlist to open a guide for. */
    fun visible(playlistCount: Int): Boolean = playlistCount > 0

    /**
     * The channel the guide opens on for [accountId]: the playlist's most recently watched live channel, else
     * the first live channel the hub holds. Null = none known yet, so the chip switches to the Live TV
     * section to load channels instead of opening nothing.
     */
    fun channelToOpen(accountId: String, recentContentIds: List<String>, liveContentIds: List<String>): String? {
        fun ours(id: String) = XtreamItemRegistry.parseId(id)?.accountId == accountId && XtreamItemRegistry.isLiveId(id)
        return recentContentIds.firstOrNull(::ours) ?: liveContentIds.firstOrNull(::ours)
    }
}
