package com.nuvio.app.features.radar

import com.nuvio.app.features.iptv.CONTENT_TYPE_LIVE
import com.nuvio.app.features.iptv.XtreamAccount
import com.nuvio.app.features.iptv.XtreamChannel
import com.nuvio.app.features.iptv.allowsCategory
import com.nuvio.app.features.iptv.typeEnabled
import com.nuvio.app.features.iptv.identity.IptvIdentity
import com.nuvio.app.features.iptv.overlay.IptvHiddenItemsPolicy
import com.nuvio.app.features.iptv.overlay.OverlaySnapshot

/**
 * The active profile's visibility for Sports matching: what the viewer hid never reaches a result or a probe.
 *
 * Two costs, two stages. Category selection and hidden groups are a set lookup per channel, so they apply to the
 * whole lineup before scoring ([groupVisible]). A hidden single channel is known only by its identity HASH: on a
 * 4-core Android TV box hashing a 26k-channel lineup took 4.2 s, per playlist, per game open (the TV game screen's
 * 6 s lookup ran out before the name pass started). So a hidden channel is decided only for the few channels that
 * MATCHED ([hiddenChannels]), never for the whole lineup.
 */
internal object SportsChannelVisibilityPolicy {
    fun filter(
        account: XtreamAccount,
        channels: List<XtreamChannel>,
        categories: List<IptvHiddenItemsPolicy.NamedCategory>,
        overlay: OverlaySnapshot,
    ): List<XtreamChannel> {
        val hidden = hiddenChannels(overlay)
        return groupVisible(account, channels, categories, overlay)
            .filterNot { hidden?.invoke(account.id, it.name, it.epgChannelId) == true }
    }

    /** Selection and hidden groups only: cheap per channel, applied to the whole lineup before scoring. */
    fun groupVisible(
        account: XtreamAccount,
        channels: List<XtreamChannel>,
        categories: List<IptvHiddenItemsPolicy.NamedCategory>,
        overlay: OverlaySnapshot,
    ): List<XtreamChannel> {
        val keep = groupFilter(account, categories, overlay) ?: return emptyList()
        return channels.filter(keep)
    }

    /**
     * [groupVisible] as a per-channel test, for a lineup streamed from storage a page at a time (it is never one list).
     * Null = the playlist offers no live channels at all (off this device, live switched off, or nothing selected).
     */
    fun groupFilter(
        account: XtreamAccount,
        categories: List<IptvHiddenItemsPolicy.NamedCategory>,
        overlay: OverlaySnapshot,
    ): ((XtreamChannel) -> Boolean)? {
        if (!account.availableOnDevice || !account.typeEnabled(CONTENT_TYPE_LIVE)) return null
        val selection = account.categorySelections.live
        if (selection != null && selection.isEmpty()) return null
        val names = if (selection == null) emptyMap() else categories.associate { it.id to it.name }
        val hiddenGroups = IptvHiddenItemsPolicy.hiddenCategoryIds(account.id, CONTENT_TYPE_LIVE, categories, overlay.categories)
        return { ch ->
            (selection == null || account.allowsCategory(CONTENT_TYPE_LIVE, ch.categoryId, names[ch.categoryId])) &&
                (hiddenGroups.isEmpty() || ch.categoryId == null || ch.categoryId !in hiddenGroups)
        }
    }

    /**
     * Whether a channel (playlist id, name, guide id) is hidden by the viewer, or null when nothing is hidden. Ask it
     * only of matched channels: each answer hashes the channel's identity.
     */
    fun hiddenChannels(
        overlay: OverlaySnapshot,
        entityOf: (playlistId: String, name: String, epgChannelId: String?) -> String = IptvIdentity::entityId,
    ): ((String, String, String?) -> Boolean)? {
        if (overlay.channels.values.none { it.hidden }) return null
        return { playlistId, name, epgChannelId -> overlay.channels[entityOf(playlistId, name, epgChannelId)]?.hidden == true }
    }

    fun needsCategoryNames(account: XtreamAccount, overlay: OverlaySnapshot): Boolean =
        overlay.categories.values.any { it.hidden } || !account.categorySelections.live.isNullOrEmpty()
}
