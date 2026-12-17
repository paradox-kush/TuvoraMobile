package com.nuvio.app.features.streams

/** An add-on that answered this request without a single playable link (F38). */
internal data class NoLinkSource(
    val name: String,
    /** What the add-on itself said in its placeholder entry ("No links available"), if it sent one. */
    val note: String?,
)

/**
 * F38: add-ons that answer with no playable links (StreamFusion "No links available", Wastream) are not
 * listed as if they had streams, and auto-play never starts on one. Pure decisions, tested without the
 * network; the same rules live in NuvioTV's `NoLinkSourcePolicy`.
 *
 * Three outcomes of one add-on request, kept apart:
 * - **Streams**: at least one entry carries something to play.
 * - **No links**: the add-on answered, with `streams: []` or only placeholder entries. Hidden from the list,
 *   but counted and named ("2 add-ons had no links"), never silently dropped.
 * - **Failed**: the request itself failed. A failure is never shown as "no links" (bounded-load rule); it
 *   keeps its own note and Retry.
 *
 * A placeholder is detected by structure only — an entry with no `url`, `infoHash`, `externalUrl`, `ytId`,
 * `nzbUrl` or `clientResolve` cannot be played whatever its title says. Title text is never read: "No links" in
 * one language is a release name in another.
 */
internal object NoLinkSourcePolicy {
    /** Longest add-on note kept for display; add-ons sometimes put a whole paragraph in `title`. */
    const val MAX_NOTE_LENGTH = 140

    /** True when a stream entry offers nothing to play, open, resolve or look up. */
    fun isPlaceholder(
        url: String?,
        infoHash: String?,
        externalUrl: String?,
        ytId: String?,
        hasClientResolve: Boolean,
        nzbUrl: String? = null,
    ): Boolean =
        url.isNullOrBlank() &&
            infoHash.isNullOrBlank() &&
            externalUrl.isNullOrBlank() &&
            ytId.isNullOrBlank() &&
            nzbUrl.isNullOrBlank() &&
            !hasClientResolve

    /** The text to show for a placeholder entry: its title, else description, else name; one line, capped. */
    fun noteOf(name: String?, title: String?, description: String?): String? =
        listOf(title, description, name)
            .firstNotNullOfOrNull { text ->
                text?.lineSequence()
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.joinToString(" ")
                    ?.takeIf { it.isNotEmpty() }
            }
            ?.let { if (it.length > MAX_NOTE_LENGTH) it.take(MAX_NOTE_LENGTH - 1).trimEnd() + "…" else it }

    /** A lane that finished, did not fail, is not a still-loading IPTV catalog, and has nothing to play. */
    fun isNoLinkLane(group: AddonStreamGroup): Boolean =
        !group.isLoading &&
            !group.iptvPending &&
            group.error.isNullOrBlank() &&
            group.streams.isEmpty()

    /** The add-ons that answered with no links, in list order, each named once. */
    fun noLinkSources(groups: List<AddonStreamGroup>): List<NoLinkSource> =
        groups
            .filter(::isNoLinkLane)
            .distinctBy { it.addonId }
            .map { NoLinkSource(name = it.addonName, note = it.noLinkNote) }

    /** The lanes the list shows: everything except finished no-link lanes (they go into the summary). */
    fun visibleGroups(groups: List<AddonStreamGroup>): List<AddonStreamGroup> =
        groups.filterNot(::isNoLinkLane)

    /**
     * Whether the empty list offers Retry. Retry is the user's own event (never a loop): offered when the
     * add-ons answered with nothing or failed — a provider's "no links" is often temporary (debrid cache,
     * indexer outage) — and not when there is nothing to ask again (no add-ons, still loading).
     */
    fun offersRetry(reason: StreamsEmptyStateReason?): Boolean = when (reason) {
        StreamsEmptyStateReason.NoStreamsFound,
        StreamsEmptyStateReason.StreamFetchFailed,
        StreamsEmptyStateReason.ProviderSourceUnavailable,
        StreamsEmptyStateReason.PlaylistFailed,
        null -> true
        StreamsEmptyStateReason.NoAddonsInstalled,
        StreamsEmptyStateReason.NoCompatibleAddons,
        StreamsEmptyStateReason.SourcesStillLoading -> false
    }
}
