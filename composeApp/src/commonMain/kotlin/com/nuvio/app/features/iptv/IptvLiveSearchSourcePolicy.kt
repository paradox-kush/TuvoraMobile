package com.nuvio.app.features.iptv

import com.nuvio.app.features.iptv.match.IptvSourceCategoryPolicy

/**
 * Where live-channel search reads a playlist's channels from. Pure.
 *
 * Search used to hold every playlist's WHOLE live lineup in one shared process-lifetime pool (up to 40k channels,
 * ~12 MB, also fed by the EPG mapping, the Sports matcher, the docked guide and the hidden-items list) and scan it
 * per keystroke. Lineups run p50 17k / p90 57k channels. Every lineup is already on disk, so search asks SQLite for
 * the few rows that match and never builds the list:
 *
 * - M3U (url or file) and Stalker: their lineup lives in IptvContentDb.
 * - Xtream: its lineup lives in the match index (kind LIVE), streamed there by `liveIndexItemsInto`. While that
 *   index has never been built the playlist has no live hits yet: the build is kicked and the channels fill in on a
 *   later search, exactly as Xtream movies and series already do (the hub search says "not available yet").
 *
 * Mirrors NuvioTV's `core/iptv/IptvLiveSearchSourcePolicy`.
 */
internal object IptvLiveSearchSourcePolicy {

    enum class Source {
        /** M3U: the ingested catalog in IptvContentDb. */
        M3U_CONTENT_DB,
        /** Stalker: the mirrored lineup in IptvContentDb (ensured fresh first, never fetched whole into RAM). */
        STALKER_CONTENT_DB,
        /** Xtream: the live match index. */
        XTREAM_INDEX,
        /** Xtream whose live index does not exist yet: no hits this time, the build is running. */
        XTREAM_INDEX_PENDING,
    }

    fun decide(sourceType: String, xtreamLiveIndexBuiltAt: Long?): Source = when {
        sourceType.isM3u() -> Source.M3U_CONTENT_DB
        sourceType == SOURCE_TYPE_STALKER -> Source.STALKER_CONTENT_DB
        IptvSearchReadiness.isReady(xtreamLiveIndexBuiltAt) -> Source.XTREAM_INDEX
        else -> Source.XTREAM_INDEX_PENDING
    }

    /**
     * The one word the database narrows on: the query's longest normalized word (every word must then match, any
     * order, through [IptvChannelSearchPolicy.search]). Falls back to the trimmed query when it has no letters or
     * digits.
     */
    fun probe(query: String): String =
        IptvChannelSearchPolicy.normalize(query).split(' ').filter { it.isNotEmpty() }.maxByOrNull { it.length }
            ?: query.trim()

    /**
     * Rows one playlist's probe reads: never fewer than [IptvSourceCategoryPolicy.FILTERED_SCAN_LIMIT], because the
     * probe matches on one word and the other words, the hidden items and the category settings are applied after
     * the read. [categoryScan] is the playlist's category-aware window for the shown cap.
     */
    fun scanLimit(categoryScan: Int): Int = maxOf(categoryScan, IptvSourceCategoryPolicy.FILTERED_SCAN_LIMIT)
}
