package com.tuvora.tvos.screens

import com.nuvio.app.features.iptv.BoundedLoad
import com.nuvio.app.features.iptv.IptvImportProgress
import com.nuvio.app.features.iptv.LoadSurface
import com.nuvio.app.features.iptv.XtreamItemRegistry
import com.nuvio.app.features.iptv.XtreamLiveRecent
import com.nuvio.app.features.iptv.XtreamLiveRecents
import com.nuvio.app.features.iptv.XtreamProgram
import com.nuvio.app.features.livetv.LiveGuideChannel
import com.nuvio.app.features.livetv.LiveTvData
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import com.nuvio.app.features.library.toLibraryItem

/**
 * The live guide's data, per playlist: every channel (with category, pin and catch-up flags and the
 * personalization overlay applied, via LiveTvData.guideChannels) and each row's schedule, fetched only
 * for rows on screen — one request per composed row, as on the other clients.
 */
object TvLiveGuide {
    /**
     * The guide's channels, or null when the load failed or stalled (BoundedLoad: the guide shows its error
     * and Retry instead of shimmering forever). For M3U/Stalker this can be the playlist import itself: its
     * progress keeps the deadline open, and it keeps running if the deadline still passes.
     */
    suspend fun channels(accountId: String): List<LiveGuideChannel>? =
        BoundedLoad.run(
            surface = LoadSurface.HUB_CATEGORIES,
            progress = IptvImportProgress.of(accountId),
            cancelOnTimeout = false,
            report = mapOf("row" to "tvos_guide_channels"),
        ) {
            // guideChannels is keyed by a channel id only to find its playlist; any live id of it works.
            LiveTvData.guideChannels(XtreamItemRegistry.liveId(accountId, 0))
        }.valueOrNull()

    suspend fun programmes(contentId: String): List<XtreamProgram> = LiveTvData.programmes(contentId, limit = 8)

    fun customGroups(accountId: String, lineup: List<LiveGuideChannel>): List<TvGuideGroup> {
        com.nuvio.app.features.iptv.overlay.IptvOverlayRepository.ensureLoaded()
        return TvGuideGroups.rows(accountId, lineup, com.nuvio.app.features.iptv.overlay.IptvOverlayRepository.uiState.value)
    }

    val recents: StateFlow<List<XtreamLiveRecent>>
        get() {
            XtreamLiveRecents.ensureLoaded()
            return XtreamLiveRecents.recents
        }

    /** NuvioTV's live Favorites are channels saved in the Library (XtreamLiveGuideViewModel.favoriteLiveIds). */
    val libraryChanges get() = com.nuvio.app.features.library.LibraryRepository.uiState

    fun isFavorite(contentId: String): Boolean = com.nuvio.app.features.library.LibraryRepository.isLocalSaved(contentId, "tv")

    /**
     * The favourites among [channels], from one read of the library (as the phone's favouriteLiveIds). [isFavorite]
     * per channel re-checked every tracking service each time: 0.6 s for 50,000 channels on a Mac (TUVORA-TVOS-8).
     */
    fun favoriteIds(channels: List<LiveGuideChannel>): List<String> {
        com.nuvio.app.features.library.LibraryRepository.ensureLoaded()
        return favoriteIds(channels, com.nuvio.app.features.library.LibraryRepository.localItems.value)
    }

    internal fun favoriteIds(channels: List<LiveGuideChannel>, saved: List<com.nuvio.app.features.library.LibraryItem>): List<String> {
        val ids = saved.filter { it.type == "tv" }.mapTo(HashSet()) { it.id }
        return if (ids.isEmpty()) emptyList() else channels.map { it.contentId }.filter { it in ids }
    }

    suspend fun toggleFavorite(channel: LiveGuideChannel) {
        val preview = com.nuvio.app.features.home.MetaPreview(
            id = channel.contentId, type = "tv", name = channel.name, poster = channel.logo, logo = channel.logo,
            posterShape = com.nuvio.app.features.home.PosterShape.Landscape,
        )
        com.nuvio.app.features.library.LibraryRepository.toggleLocalSaved(
            preview.toLibraryItem(savedAtEpochMs = nowMs()),
        )
    }

    /** Capture the original local membership before either a provider-row or favourites-row toggle. */
    fun captureFavoriteUndo(contentId: String): com.nuvio.app.features.library.LibrarySavedUndo =
        com.nuvio.app.features.library.LibraryRepository.captureLocalSavedUndo(contentId, "tv")

    /** P5: a favourite's order stamp (its place in the favourites rows); 0 when it is not saved. */
    fun favoriteSavedAt(contentId: String): Long =
        com.nuvio.app.features.library.LibraryRepository.localItems.value
            .firstOrNull { it.id == contentId }?.savedAtEpochMs ?: 0L

    /**
     * P5: after Undo saved a removed favourite again ([toggleFavorite]), put it back AT ITS OLD PLACE
     * ([savedAtEpochMs], see TvFavouriteRows.PendingRemoval) instead of at the top, where a fresh save
     * lands. Call on the main thread, like [moveFavorite]: run from a background coroutine, the library
     * write (TieredUserDefaults posts its change notification to the main queue and waits) deadlocked
     * against the main thread reading the library.
     */
    fun restoreFavoriteOrder(contentId: String, savedAtEpochMs: Long) {
        if (savedAtEpochMs > 0) {
            com.nuvio.app.features.library.LibraryRepository.setSavedAt(mapOf(contentId to savedAtEpochMs))
        }
    }

    /**
     * F03: the live favourites, in the synced favourites order — of one playlist ([accountId]), or of
     * every playlist on this profile (null: the All favorites row). Built from the library entries, so a
     * favourite made on another device is listed too; playback resolves it by content id.
     */
    fun favoriteChannels(accountId: String?): List<LiveGuideChannel> {
        val accounts = com.nuvio.app.features.iptv.XtreamRepository.uiState.value.accounts.map { it.id }
        return com.nuvio.app.features.iptv.LiveFavouritesRows
            .allPlaylists(com.nuvio.app.features.library.LibraryRepository.localItems.value, accounts)
            .filter { accountId == null || it.id.startsWith(XtreamItemRegistry.accountPrefix(accountId)) }
            .map { LiveGuideChannel(contentId = it.id, name = it.name, logo = it.logo ?: it.poster, streamId = 0, categoryId = null) }
    }

    /** F03: true when [contentId] can move one step ([delta]) within the favourites row [rowIds]. */
    fun canMoveFavorite(rowIds: List<String>, contentId: String, delta: Int): Boolean =
        com.nuvio.app.features.iptv.LiveFavouritesRows
            .nudge(com.nuvio.app.features.library.LibraryRepository.localItems.value, rowIds, contentId, delta).isNotEmpty()

    /** F03: move a favourite one step within its row — rewrites the synced favourites order. */
    fun moveFavorite(rowIds: List<String>, contentId: String, delta: Int) {
        val changes = com.nuvio.app.features.iptv.LiveFavouritesRows
            .nudge(com.nuvio.app.features.library.LibraryRepository.localItems.value, rowIds, contentId, delta)
        com.nuvio.app.features.library.LibraryRepository.setSavedAt(changes)
    }

    /** F03: true when a pinned [channel] can move one step among the pinned ones of [shown]. */
    fun canMovePinned(shown: List<LiveGuideChannel>, channel: LiveGuideChannel, delta: Int): Boolean =
        com.nuvio.app.features.livetv.LiveGuidePinnedMoves.move(shown, overlay(), channel, delta) != null

    /** F03: move a pinned channel one step among the pinned ones (synced overlay positions). */
    fun movePinned(shown: List<LiveGuideChannel>, channel: LiveGuideChannel, delta: Int) {
        com.nuvio.app.features.livetv.LiveGuidePinnedMoves.move(shown, overlay(), channel, delta)?.invoke()
    }

    fun accountPrefix(accountId: String): String = XtreamItemRegistry.accountPrefix(accountId)

    private fun overlay() = com.nuvio.app.features.iptv.overlay.IptvOverlayRepository.uiState.value.channels

    fun nowMs(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

    /**
     * F61: contentId -> quality badge text (`FHD 50`), learned when each channel last played on this Apple TV
     * (TvPlayerSession) or rechecked. Emits again whenever a badge is learned.
     */
    val qualityLabels: kotlinx.coroutines.flow.Flow<Map<String, String>>
        get() = com.nuvio.app.features.livetv.StreamQualityBadges.badges.map { badges -> badges.mapValues { it.value.label } }

    fun qualityLabel(contentId: String): String? = com.nuvio.app.features.livetv.StreamQualityBadges.qualityOf(contentId)?.label

    /**
     * F61: the user's "Recheck quality" (hold OK on a channel); returns the sentence to show. Never throws. Stalker,
     * Xtream and non-HLS channels are not contacted (StreamQualityProbePolicy): the badge updates on the next play.
     */
    suspend fun recheckQuality(contentId: String, channelName: String, playingContentId: String?): String =
        TvStreamQualityText.recheckMessage(
            com.nuvio.app.features.livetv.StreamQualityBadges.recheck(contentId, playingContentId),
            channelName,
        )
}
