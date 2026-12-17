package com.nuvio.app.features.library

/**
 * Fork (sync 21): upstream now groups the local library by watch status (Watching, Plan to Watch, ...).
 * IPTV live favourites are saved in the same local library as type "tv", but a channel has no watch
 * status, so filing it under "Plan to Watch" would be wrong. Channels keep the TV section they had
 * before the sync, after the status sections; every other item follows upstream.
 */
internal object LibraryChannelSections {
    const val CHANNEL_TYPE: String = "tv"
    private const val CHANNEL_SECTION_FALLBACK_TITLE = "TV"

    fun sections(items: List<LibraryItem>): List<LibrarySection> {
        val (channels, titles) = items.partition { it.type == CHANNEL_TYPE }
        val channelSection = channels.takeIf { it.isNotEmpty() }?.let {
            LibrarySection(
                type = CHANNEL_TYPE,
                displayTitle = CHANNEL_SECTION_FALLBACK_TITLE,
                items = it.sortedByDescending(LibraryItem::savedAtEpochMs),
            )
        }
        return localLibraryStatusSections(titles) + listOfNotNull(channelSection)
    }
}
