package com.tuvora.tvos.screens

import com.nuvio.app.features.iptv.XtreamItemRegistry
import com.nuvio.app.features.iptv.overlay.ChannelOrderPolicy
import com.nuvio.app.features.iptv.overlay.ChannelQuickFilter
import com.nuvio.app.features.iptv.overlay.ChannelSortMode
import com.nuvio.app.features.iptv.overlay.IptvOverlayRepository
import com.nuvio.app.features.livetv.LiveGuideChannel
import com.nuvio.app.features.livetv.LiveGuideCustomMoves
import com.nuvio.app.features.livetv.LiveTvData

/** One choice in the Apple TV "Sort & filter" dialog: its wire id, label and whether it is the current one. */
data class TvListOption(val id: String, val label: String, val selected: Boolean)

/**
 * F32 + F3 for Apple TV: the guide's sort modes and quick filters, over the same shared policy
 * ([ChannelOrderPolicy]) and the same synced overlay row the phone, desktop and Android TV use. The
 * sort itself is applied where the lineup and the hub's categories are built (LiveTvData.guideChannels,
 * XtreamHubRepository), so Swift only draws the choices and filters the rows it lists.
 */
object TvLiveListOptions {

    private fun prefs() = IptvOverlayRepository.also { it.ensureLoaded() }.uiState.value.listPrefs

    fun channelSortOptions(): List<TvListOption> = sortOptions(prefs().channelSort)

    fun categorySortOptions(): List<TvListOption> = sortOptions(prefs().categorySort)

    /** The quick filters this playlist can offer: Has guide only with a stored guide, Catch-up only with an archive channel. */
    fun filterOptions(lineup: List<LiveGuideChannel>, guideCovered: Set<String>?): List<TvListOption> {
        val on = prefs().filters
        return ChannelOrderPolicy.offeredFilters(guideKnown = guideCovered != null, anyCatchUp = lineup.any { it.hasArchive })
            .map { TvListOption(it.wire, filterLabel(it), it in on) }
    }

    fun setChannelSort(id: String) {
        ChannelSortMode.fromWire(id)?.let(IptvOverlayRepository::setChannelSort)
    }

    fun setCategorySort(id: String) {
        ChannelSortMode.fromWire(id)?.let(IptvOverlayRepository::setCategorySort)
    }

    fun toggleFilter(id: String) {
        ChannelQuickFilter.fromWire(id)?.let(IptvOverlayRepository::toggleQuickFilter)
    }

    fun clearFilters() = IptvOverlayRepository.clearQuickFilters()

    /** "Sort & filter · A–Z": the category-column row's title, naming the channel sort. */
    fun summary(): String = "Sort & filter · ${sortLabel(prefs().channelSort)}"

    /** The active filters' tags ("Favourites", "Has guide"), shown above the list while any is on. */
    fun activeFilterLabels(guideCovered: Set<String>?): List<String> =
        ChannelOrderPolicy.activeFilters(prefs().filters, guideKnown = guideCovered != null).map(::filterLabel)

    /** The stored-guide coverage of [accountId]'s playlist; null = no stored guide (Has guide is then not offered). */
    suspend fun guideCovered(accountId: String): Set<String>? =
        LiveTvData.guideCoveredContentIds(XtreamItemRegistry.liveId(accountId, 0))

    /** The rows the active quick filters keep, against the favourites the guide already tracks. */
    fun filter(rows: List<LiveGuideChannel>, favourites: Set<String>, guideCovered: Set<String>?): List<LiveGuideChannel> {
        val active = ChannelOrderPolicy.activeFilters(prefs().filters, guideKnown = guideCovered != null).toSet()
        return ChannelOrderPolicy.filter(
            rows, active,
            isFavourite = { it.contentId in favourites },
            hasGuide = { guideCovered?.contains(it.contentId) == true },
            hasCatchUp = { it.hasArchive },
            guideKnown = guideCovered != null,
        )
    }

    /** True when [shown] would show rows but the filters left none: draw "No channels match" with Clear filters. */
    fun emptyBecauseFiltered(shown: List<LiveGuideChannel>, filtered: List<LiveGuideChannel>, guideCovered: Set<String>?): Boolean =
        ChannelOrderPolicy.emptyBecauseFiltered(
            shown.size, filtered.size, ChannelOrderPolicy.activeFilters(prefs().filters, guideKnown = guideCovered != null),
        )

    /** F32: with the Custom sort, an unpinned channel can move one step within its category. */
    fun canMoveCustom(lineup: List<LiveGuideChannel>, channel: LiveGuideChannel, delta: Int): Boolean =
        LiveGuideCustomMoves.move(lineup, overlay(), prefs().channelSort, channel, delta) != null

    fun moveCustom(lineup: List<LiveGuideChannel>, channel: LiveGuideChannel, delta: Int) {
        LiveGuideCustomMoves.move(lineup, overlay(), prefs().channelSort, channel, delta)?.invoke()
    }

    private fun overlay() = IptvOverlayRepository.uiState.value.channels

    private fun sortOptions(current: ChannelSortMode) =
        ChannelSortMode.entries.map { TvListOption(it.wire, sortLabel(it), it == current) }

    // Apple TV labels are English, like the rest of its SwiftUI guide (TvIptvSettingsPolicy).
    internal fun sortLabel(mode: ChannelSortMode): String = when (mode) {
        ChannelSortMode.PLAYLIST -> "Playlist order"
        ChannelSortMode.ALPHABETICAL -> "A–Z"
        ChannelSortMode.CUSTOM -> "Custom"
    }

    internal fun filterLabel(filter: ChannelQuickFilter): String = when (filter) {
        ChannelQuickFilter.FAVOURITES -> "Favorites" // US spelling, like the rest of the Apple TV guide
        ChannelQuickFilter.HAS_GUIDE -> "Has guide"
        ChannelQuickFilter.CATCH_UP -> "Catch-up"
    }
}
