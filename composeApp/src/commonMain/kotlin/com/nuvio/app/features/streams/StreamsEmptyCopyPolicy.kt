package com.nuvio.app.features.streams

import com.nuvio.app.features.home.HomeNoAddonsCard

/** Which (title, message) pair the streams empty state shows. The composable maps each key to string resources. */
internal enum class StreamsEmptyCopy {
    /** Full builds, no add-ons installed. */
    NoActiveAddons,

    /** Store builds without a playlist: point at IPTV setup. */
    AddIptvPlaylist,

    /** Store builds with a playlist that has no match. */
    NoPlaylistMatch,

    SourcesLoading,

    /** Full builds: "None of your installed addons returned streams". */
    NoStreamsFromAddons,

    /** Store builds: add-on streams are not a source here, so never blame installed add-ons (UX420). */
    NoStreamsStoreBuild,

    /** Full builds: "Playback isn't available with your current setup". */
    PlaybackUnavailableAddons,

    /** Store builds: say plainly that add-on streams aren't available in this version (UX420). */
    PlaybackUnavailableStoreBuild,

    LoadFailed,
    ProviderSourceUnavailable,

    /** A playlist failed to load its catalog: say so and offer Retry, on every build (support report 12-16). */
    PlaylistFailed,
}

/**
 * UX420: store builds never have add-on stream sources, yet the empty state said "none of your installed
 * addons returned streams", which synced-add-on users read as "my add-ons are broken". Pure decision, no Compose.
 */
internal object StreamsEmptyCopyPolicy {
    fun copy(
        reason: StreamsEmptyStateReason?,
        addonStreamSourcesEnabled: Boolean,
        noAddonsCard: HomeNoAddonsCard,
    ): StreamsEmptyCopy = when (reason) {
        StreamsEmptyStateReason.NoAddonsInstalled -> when (noAddonsCard) {
            HomeNoAddonsCard.NoActiveAddons -> StreamsEmptyCopy.NoActiveAddons
            HomeNoAddonsCard.AddIptvPlaylist -> StreamsEmptyCopy.AddIptvPlaylist
            HomeNoAddonsCard.None -> StreamsEmptyCopy.NoPlaylistMatch
        }
        StreamsEmptyStateReason.SourcesStillLoading -> StreamsEmptyCopy.SourcesLoading
        StreamsEmptyStateReason.PlaylistFailed -> StreamsEmptyCopy.PlaylistFailed
        StreamsEmptyStateReason.NoCompatibleAddons ->
            if (addonStreamSourcesEnabled) StreamsEmptyCopy.PlaybackUnavailableAddons
            else StreamsEmptyCopy.PlaybackUnavailableStoreBuild
        StreamsEmptyStateReason.StreamFetchFailed -> StreamsEmptyCopy.LoadFailed
        StreamsEmptyStateReason.ProviderSourceUnavailable -> StreamsEmptyCopy.ProviderSourceUnavailable
        StreamsEmptyStateReason.NoStreamsFound, null ->
            if (addonStreamSourcesEnabled) StreamsEmptyCopy.NoStreamsFromAddons
            else StreamsEmptyCopy.NoStreamsStoreBuild
    }
}
