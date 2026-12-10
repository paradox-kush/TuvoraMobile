package com.nuvio.app.features.iptv

import com.nuvio.app.features.iptv.content.IptvContentDb
import com.nuvio.app.features.iptv.match.IndexedItem
import com.nuvio.app.features.iptv.match.MatchKind
import com.nuvio.app.features.iptv.match.XtreamMatchIndex
import com.nuvio.app.features.iptv.match.XtreamTmdbResolver
import com.nuvio.app.features.iptv.stalker.StalkerClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** A playlist's live lineup is not stored on this device and could not be stored now: a failure, never "empty". */
internal class IptvLineupUnavailableException(message: String) : RuntimeException(message)

/**
 * A playlist's STORED live lineup, read page by page from SQLite — for whole-lineup work (EPG channel mapping, the
 * Sports matcher, a custom group's members, the hidden-items list, a channel's copies on other playlists) that used
 * to read the shared whole-lineup pool in XtreamSearchIndex (up to 40k channels held for the process lifetime, filled
 * by a full `liveChannels(acc)` fetch). Each caller keeps only the rows it needs; the lineup never exists in heap as
 * one list.
 *
 * Reads Xtream's live match index (streamed there by `liveIndexItemsInto`), M3U's ingest and Stalker's mirrored
 * lineup (both IptvContentDb). [forEach] never fetches: a background run (the EPG mirror) must never start a Stalker
 * handshake (it evicts the other device on a shared MAC) or a catalog download. Foreground callers use
 * [forEachOrThrow], which first stores the lineup the way a browse would. Divider rows are skipped, as
 * `liveChannels` does (B179).
 *
 * Mirrors NuvioTV's `core/iptv/IptvStoredLineup`.
 */
internal object IptvStoredLineup {

    /** Rows per page: small enough to be garbage at once, large enough that a 57k lineup is ~57 short reads. */
    internal const val PAGE_SIZE = 1_000

    /** How long a foreground caller waits for a cold Xtream live index build (search's keystroke budget). */
    private const val INDEX_WAIT_MS = 12_000L

    /**
     * Streams [acc]'s stored live channels to [sink]. Returns how many were delivered, or null when this device has
     * no stored lineup for the playlist yet (never indexed / never ingested / never mirrored) — "not known yet",
     * which a caller must not read as an empty lineup. Never fetches.
     */
    suspend fun forEach(acc: XtreamAccount, sink: (XtreamChannel) -> Unit): Int? {
        if (!isStored(acc)) return null
        return walk({ after, limit -> readPage(acc, after, limit) }, sink)
    }

    /**
     * Foreground: makes sure the lineup is stored (Xtream: the live index build, bounded; M3U: the ingest; Stalker:
     * the lineup mirror, exactly as a browse does), then streams it like [forEach]. Throws
     * [IptvLineupUnavailableException] when it still is not stored, so a screen shows Failed with Retry, never
     * "no channels".
     */
    suspend fun forEachOrThrow(acc: XtreamAccount, sink: (XtreamChannel) -> Unit): Int {
        ensureStored(acc)
        return forEach(acc, sink) ?: throw IptvLineupUnavailableException("Live lineup of a playlist is not available")
    }

    /**
     * Live channels of [acc] whose name contains [probe], at most [limit] rows, read from SQLite — live search's read
     * ([IptvLiveSearchSourcePolicy]). Null = no stored lineup to search yet. Never fetches; divider rows dropped.
     */
    suspend fun search(acc: XtreamAccount, probe: String, limit: Int): List<XtreamChannel>? {
        val builtAt = if (isXtreamApi(acc)) XtreamMatchIndex.builtAt(acc.id, MatchKind.LIVE) else null
        val rows = when (IptvLiveSearchSourcePolicy.decide(acc.sourceType, builtAt)) {
            IptvLiveSearchSourcePolicy.Source.XTREAM_INDEX ->
                XtreamMatchIndex.searchByName(acc.id, MatchKind.LIVE, probe, limit).map { it.toChannel(acc) }
            IptvLiveSearchSourcePolicy.Source.M3U_CONTENT_DB -> {
                IptvContentDb.ingestMeta(acc.id) ?: return null
                IptvContentDb.searchChannelRows(acc.id, probe, limit).map { with(M3UClient) { it.toChannel() } }
            }
            IptvLiveSearchSourcePolicy.Source.STALKER_CONTENT_DB -> {
                IptvContentDb.ingestMeta(acc.id) ?: return null
                IptvContentDb.searchChannelRows(acc.id, probe, limit).map { StalkerClient.storedChannel(acc, it) }
            }
            IptvLiveSearchSourcePolicy.Source.XTREAM_INDEX_PENDING -> return null
        }
        return ChannelSeparatorPolicy.withoutSeparators(rows, { it.name }, { it.epgChannelId }, { it.hasArchive })
    }

    /**
     * Foreground only: stores the lineup when this device has none (or it is due), the way the source's own browse
     * does. Never throws for an unreachable provider (only a cancellation propagates): [forEach] then answers null,
     * which [forEachOrThrow] turns into a failure.
     */
    suspend fun ensureStored(acc: XtreamAccount) {
        try {
            when {
                acc.sourceType.isM3u() -> M3UClient.ensureIngested(acc)
                acc.sourceType == SOURCE_TYPE_STALKER -> StalkerClient.ensureStoredLineup(acc)
                // A built index returns at once; a cold one is waited for within the keystroke budget.
                else -> withTimeoutOrNull(INDEX_WAIT_MS) { XtreamTmdbResolver.ensureIndexed(acc, MatchKind.LIVE) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Legit fallback: whether anything is stored is read next, and "nothing stored" is a failure there.
        }
    }

    /**
     * Walks a lineup page by page ([readPage] answers the rows after a sid, sid-ascending), skipping divider rows.
     * Pure over [readPage]: the unit under test for the paging. Returns how many channels reached [sink].
     */
    internal suspend fun walk(readPage: suspend (afterSid: Long, limit: Int) -> List<XtreamChannel>, sink: (XtreamChannel) -> Unit): Int {
        var after = Long.MIN_VALUE
        var delivered = 0
        while (true) {
            val page = readPage(after, PAGE_SIZE)
            for (ch in page) {
                if (!ChannelSeparatorPolicy.isSeparator(ch.name, ch.epgChannelId, ch.hasArchive)) {
                    sink(ch)
                    delivered++
                }
            }
            if (page.size < PAGE_SIZE) return delivered
            after = page.last().streamId.toLong()
        }
    }

    /** Whether this device holds a stored lineup for [acc] (a finished index build, ingest or mirror). */
    private suspend fun isStored(acc: XtreamAccount): Boolean = when {
        acc.sourceType.isM3u() || acc.sourceType == SOURCE_TYPE_STALKER -> IptvContentDb.ingestMeta(acc.id) != null
        else -> IptvSearchReadiness.isReady(XtreamMatchIndex.builtAt(acc.id, MatchKind.LIVE))
    }

    /** One keyset page of [acc]'s stored lineup, as the channels the app plays. */
    private suspend fun readPage(acc: XtreamAccount, after: Long, limit: Int): List<XtreamChannel> = when {
        acc.sourceType.isM3u() ->
            IptvContentDb.channelRowsAfter(acc.id, after, limit).map { row -> with(M3UClient) { row.toChannel() } }
        acc.sourceType == SOURCE_TYPE_STALKER ->
            IptvContentDb.channelRowsAfter(acc.id, after, limit).map { row -> StalkerClient.storedChannel(acc, row) }
        else -> XtreamMatchIndex.liveRowsAfter(acc.id, after, limit).map { row -> row.toChannel(acc) }
    }

    private fun isXtreamApi(acc: XtreamAccount): Boolean = !acc.sourceType.isM3u() && acc.sourceType != SOURCE_TYPE_STALKER

    /** A live index row as the channel the app plays: its URL is built on the playlist's active server. */
    private fun IndexedItem.toChannel(acc: XtreamAccount) = XtreamChannel(
        streamId = sid,
        name = name,
        logo = poster,
        epgChannelId = epgId,
        categoryId = categoryId,
        hasArchive = hasArchive,
        streamUrl = XtreamClient.liveStreamUrl(acc, sid),
    )
}
