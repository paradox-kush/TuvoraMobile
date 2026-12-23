package com.nuvio.app.features.iptv.stalker

import com.nuvio.app.features.iptv.IptvClient
import com.nuvio.app.features.iptv.PlaylistServerFailover
import com.nuvio.app.features.iptv.XtreamAccount
import com.nuvio.app.features.iptv.XtreamAccountInfo
import com.nuvio.app.features.iptv.IptvCatalogFreshness
import com.nuvio.app.features.iptv.XtreamCategory
import com.nuvio.app.features.iptv.XtreamChannel
import com.nuvio.app.features.iptv.XtreamEpisode
import com.nuvio.app.features.iptv.XtreamMovie
import com.nuvio.app.features.iptv.XtreamProgram
import com.nuvio.app.features.iptv.XtreamSeriesDetail
import com.nuvio.app.features.iptv.XtreamSeriesItem
import com.nuvio.app.features.iptv.XtreamVodDetail
import com.nuvio.app.features.iptv.content.EpgProgrammeRow
import com.nuvio.app.features.iptv.content.IptvContentDb
import com.nuvio.app.features.iptv.content.IptvContentKind
import com.nuvio.app.features.iptv.content.IptvEpisodeRow
import com.nuvio.app.features.iptv.content.IptvSeriesRow
import com.nuvio.app.features.iptv.content.IptvStreamRow
import com.nuvio.app.features.trakt.TraktPlatformClock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The [IptvClient] for a Stalker portal (MAG/Ministra), mirroring NuvioTV's StalkerClient: it browses
 * via the stateful [StalkerSession] and maps the raw `{"js": …}` responses to the SAME domain models
 * Xtream/M3U emit, so the whole hybrid lane (registry ids, native detail, direct-stream playback) is
 * identical downstream.
 *
 * PLAYBACK: create_link carries a single-use / time-limited play_token, so it is NEVER cached. The
 * sync stream-URL methods return "" (a placeholder, like M3U) and the real URL is resolved FRESH at
 * play time via [resolveLiveUrl] / [resolveMovieUrl] / [resolveEpisodeUrl] (wired into the registry's
 * async live seam and MetaDetailsRepository's VOD/episode ensure-seam).
 */
object StalkerClient : IptvClient {
    private val playbackLog = co.touchlab.kermit.Logger.withTag("StalkerPlayback")

    /**
     * One playlist's sessions: one per PORTAL it has been reached on (main / a backup — Step 0.3), all
     * under one [fingerprint] of the playlist's config. A failover walk visits portals in turn; a
     * shared per-playlist slot would swap (and re-handshake) the session on every visit, rotating the
     * MAC token and defeating the per-session single-flight re-auth.
     */
    private class Entry(val fingerprint: String, val byPortal: MutableMap<String, StalkerSession> = mutableMapOf())

    private val sessions = mutableMapOf<String, Entry>()
    private val sessionsMutex = Mutex()

    // Browse-time rows keyed accountId:type:id — see [row]. This is what keeps play/detail from
    // re-paging the whole catalog (the request storm that got a live portal to block us).
    private val rowCache = mutableMapOf<String, JsonObject>()

    /** A row's use_http_tmp_link/use_load_balancing verdicts (null = key absent on the row). */
    private data class LinkFlags(val useHttpTmpLink: Boolean?, val useLoadBalancing: Boolean?)

    // Static-vs-mint evidence per row, keyed like [rowCache] — small enough to keep for the whole
    // lineup (the raw 13MB rows are NOT retained; get_all_channels items never enter rowCache).
    private val linkFlags = mutableMapOf<String, LinkFlags>()

    // The live lineup lives in IptvContentDb (P6): one get_all_channels per configured refresh interval,
    // replaced wholesale via replaceLiveLineup, every browse a local indexed read. That kills the
    // 13MB re-download every cold start AND makes a favorited channel playable offline — the cmd
    // (create_link's stable input) is persisted per row; only the single-use play URL never is.
    private val liveMutex = Mutex()

    // Bulk EPG lands in IptvContentDb.epg_programmes (streamed, chunk-inserted — see
    // [ensureBulkEpg]); nothing guide-sized is retained in memory anymore. This set only marks
    // portals whose get_epg_info genuinely has no data, so they use the per-channel fallback.
    private val epgUnsupported = mutableSetOf<String>()
    private val epgMutex = Mutex()
    private val epgJson = Json { ignoreUnknownKeys = true; isLenient = true }

    // Season rows per series (one movie_id=<id> request), keyed accountId:seriesId — see [seasonsOf].
    private val seasonCache = mutableMapOf<String, List<StalkerSeason>>()
    private val seasonMutex = Mutex()

    // B02: the series dialect each portal answered with this session (StalkerSeriesDialect), and the
    // genuine-Ministra series tree: seasons keyed accountId:seriesId, episodes accountId:seasonId.
    // [seriesDialects] and [seriesAbsentIds] are guarded by [verdictLock] — ONE non-suspending lock, because
    // they are also cleared from sessionFor (under sessionsMutex) and from tests; plain collections on
    // Kotlin/Native must never be mutated under two different mutexes. The season/episode maps below stay
    // under [ministraMutex].
    private val verdictLock = SynchronizedObject()
    private val seriesDialects = mutableMapOf<String, StalkerSeriesDialect.Dialect>()
    private val ministraSeasons = mutableMapOf<String, List<StalkerSeriesDialect.Node>>()
    private val ministraEpisodes = mutableMapOf<String, List<MinistraEpisode>>()
    private val ministraMutex = Mutex()
    // UX147/UX164: playlists whose series probe ended with positive evidence of "no series section".
    private val seriesAbsentIds = mutableSetOf<String>()
    // B294: the portal's page size per "accountId:type", learned from a window's page-1 reply (guarded by [verdictLock]).
    private val rowPageSizes = mutableMapOf<String, Int>()

    /** Test seam: lets a test drive the whole client against a fake portal (StalkerRequestCountTest). */
    internal var sessionFactory: (XtreamAccount) -> StalkerSession = { StalkerSession(it) }

    /** Test seam: simulates a process death — in-memory caches gone, the SQLite store intact. */
    internal fun clearMemoryCachesForTest() {
        rowCache.clear()
        linkFlags.clear()
        seasonCache.clear()
        synchronized(verdictLock) { seriesDialects.clear(); seriesAbsentIds.clear(); rowPageSizes.clear() }
        ministraSeasons.clear()
        ministraEpisodes.clear()
    }

    /**
     * The session for playlist [acc] on portal [on] (the playlist itself, or a copy re-pointed at one of
     * its backup portals by [PlaylistServerFailover]).
     */
    private suspend fun sessionFor(acc: XtreamAccount, on: XtreamAccount = acc): StalkerSession = sessionsMutex.withLock {
        // Fingerprint mirrors NuvioTV's StalkerSessionManager: serial/device-id/login edits don't
        // change acc.id (it's portal+MAC), so a cached session must be dropped when they change or
        // the edit silently keeps the OLD device identity. It is the PLAYLIST's (main portal +
        // backups), so a failover walk between its portals never counts as a config change.
        val fp = fingerprint(acc)
        val existing = sessions[acc.id]
        val entry = if (existing != null && existing.fingerprint == fp) existing else {
            // Config changed (or first use) — the cached rows/cmds belong to the OLD portal identity,
            // and the replaced sessions' watchdogs must not keep pinging it.
            existing?.byPortal?.values?.forEach { it.shutdown() }
            rowCache.keys.removeAll { it.startsWith("${acc.id}:") }
            linkFlags.keys.removeAll { it.startsWith("${acc.id}:") }
            epgUnsupported.remove(acc.id)
            seasonCache.keys.removeAll { it.startsWith("${acc.id}:") }
            synchronized(verdictLock) { seriesDialects.remove(acc.id); seriesAbsentIds.remove(acc.id); rowPageSizes.keys.removeAll { it.startsWith("${acc.id}:") } }
            ministraSeasons.keys.removeAll { it.startsWith("${acc.id}:") }
            ministraEpisodes.keys.removeAll { it.startsWith("${acc.id}:") }
            Entry(fp).also { sessions[acc.id] = it }
        }
        entry.byPortal.getOrPut(on.baseUrl) { sessionFactory(on) }
    }

    /**
     * One fail-over-able portal call (Step 0.3): handshake / get_profile / browse, walked across the
     * playlist's portal URLs by [PlaylistServerFailover]. Each portal keeps its own session
     * ([sessionFor]), so walking between them never throws an authenticated session away or
     * re-handshakes it. create_link NEVER comes through here: it is a playback request and goes to the
     * active portal only ([playbackSession]).
     */
    private suspend fun browse(acc: XtreamAccount, params: Map<String, String>): JsonElement =
        PlaylistServerFailover.run(acc, probe = { a -> sessionFor(acc, a).probe() }) { a -> sessionFor(acc, a).request(params) }

    /** The session on the playlist's ACTIVE portal — for create_link, which never fails over. */
    private suspend fun playbackSession(acc: XtreamAccount): StalkerSession =
        sessionFor(acc, PlaylistServerFailover.activeAccount(acc))

    // dnsProvider is in here because the session's HTTP seams close over it: without it an edited
    // DNS choice wouldn't reach the portal until the process restarted.
    private fun fingerprint(a: XtreamAccount): String =
        listOf(a.baseUrl, a.macAddress, a.serialNumber, a.deviceId, a.sendDeviceId.toString(),
            a.deviceId2, a.deviceIdMode, a.signature, a.stbModel, a.hwVersion,
            a.stalkerUsername, a.stalkerPassword, a.dnsProvider, a.backupUrls.joinToString(",")).joinToString("|")

    /** Verify = a successful get_genres proves the full handshake + get_profile + authorised-browse chain. */
    override suspend fun verify(acc: XtreamAccount): Result<Unit> = runCatching {
        browse(acc, mapOf("type" to "itv", "action" to "get_genres"))
        Unit
    }

    /** Account status for the settings row. Stalker returns expiry as free text in `phone`. */
    override suspend fun accountInfo(acc: XtreamAccount): Result<XtreamAccountInfo?> = runCatching {
        val js = browse(acc, mapOf("type" to "account_info", "action" to "get_main_info"))
        // `phone` is free text like "February 20, 2027" — surface it verbatim (matches NuvioTV).
        val expiry = (js as? JsonObject)?.str("phone")?.takeIf { it.isNotBlank() }
        XtreamAccountInfo(
            status = if (expiry != null) "Active" else null,
            isTrial = false,
            expiresAtEpochSec = null,
            maxConnections = null,
            activeConnections = null,
            expiresText = expiry,
        )
    }

    override suspend fun liveCategories(acc: XtreamAccount): Result<List<XtreamCategory>> = runCatching {
        if (ensureLineup(acc)) {
            return@runCatching IptvContentDb.categoriesFor(acc.id, IptvContentKind.LIVE).map { XtreamCategory(it.id, it.name) }
        }
        // Mirror unavailable (portal down mid-refresh with no stored lineup): live portal call.
        categories(acc, "itv", "get_genres").getOrThrow()
    }

    override suspend fun vodCategories(acc: XtreamAccount): Result<List<XtreamCategory>> =
        categories(acc, "vod", "get_categories")

    /**
     * Series categories, and the moment the portal's series dialect is learned (B02): XC-family
     * portals answer `type=series`; genuine Ministra has no such module, so its series live in the
     * `vod` categories (rows flagged `is_series`). One extra `vod` call, once per session, and only
     * on a portal whose `type=series` didn't answer.
     */
    override suspend fun seriesCategories(acc: XtreamAccount): Result<List<XtreamCategory>> {
        if (knownDialect(acc) == StalkerSeriesDialect.Dialect.MINISTRA) return categories(acc, "vod", "get_categories")
        // A capability probe, not a load: a Ministra portal has no `type=series` module and may answer anything,
        // so a non-array reply stays "no categories" here and still earns the vod fallback below.
        val xc = categories(acc, "series", "get_categories", lenient = true)
        if (xc.getOrNull()?.isNotEmpty() == true) {
            rememberDialect(acc, StalkerSeriesDialect.Dialect.XC)
            setSeriesAbsent(acc, false)
            return xc
        }
        val failure = xc.exceptionOrNull()
        if (failure is kotlinx.coroutines.CancellationException) throw failure
        val emptySection = (failure as? StalkerSessionUnavailableException)?.emptySection == true
        // An unavailable series module is capability evidence; a network/auth failure is not.
        if (!StalkerSeriesDialect.allowsVodFallback(failure != null, emptySection)) return xc
        val vod = categories(acc, "vod", "get_categories")
        val ministra = StalkerSeriesDialect.decide(false, vod.getOrNull()?.isNotEmpty() == true) ==
            StalkerSeriesDialect.Dialect.MINISTRA
        // UX147: "no series" is only claimed on positive evidence (see StalkerCapabilities); a failed vod
        // probe proves nothing, and unknown keeps the Series tab.
        setSeriesAbsent(
            acc,
            vod.isSuccess && StalkerCapabilities.seriesAbsent(
                modulesSeriesDisabled = runCatchingCancellable { sessionFor(acc).seriesModuleDisabled }.getOrNull(),
                xcEmptySection = emptySection,
                xcAnsweredEmpty = failure == null,
                xcFailedOtherwise = false,
                vodFallbackHasSeries = ministra,
            ),
        )
        return if (ministra) {
            rememberDialect(acc, StalkerSeriesDialect.Dialect.MINISTRA)
            vod
        } else {
            xc
        }
    }

    /** True once this session's series probe positively found the portal has no series section (UX147). */
    fun seriesAbsent(acc: XtreamAccount): Boolean = synchronized(verdictLock) { acc.id in seriesAbsentIds }

    /** F9: a refreshed playlist re-asks — forget the verdict so the Series tab is judged again. */
    fun forgetSeriesVerdict(accountId: String) = synchronized(verdictLock) { seriesAbsentIds -= accountId; Unit }

    private fun setSeriesAbsent(acc: XtreamAccount, absent: Boolean) = synchronized(verdictLock) {
        if (absent) seriesAbsentIds += acc.id else seriesAbsentIds -= acc.id
        Unit
    }

    private suspend fun knownDialect(acc: XtreamAccount): StalkerSeriesDialect.Dialect? =
        synchronized(verdictLock) { seriesDialects[acc.id] }

    private suspend fun rememberDialect(acc: XtreamAccount, dialect: StalkerSeriesDialect.Dialect) =
        synchronized(verdictLock) { seriesDialects[acc.id] = dialect }

    /** The portal's series dialect, learned once per session through [seriesCategories]. */
    private suspend fun seriesDialect(acc: XtreamAccount): StalkerSeriesDialect.Dialect =
        knownDialect(acc) ?: run {
            seriesCategories(acc)
            knownDialect(acc) ?: StalkerSeriesDialect.Dialect.XC
        }

    override suspend fun liveChannels(acc: XtreamAccount, categoryId: String?): Result<List<XtreamChannel>> = runCatching {
        if (!ensureLineup(acc)) return@runCatching emptyOrUnavailable(acc)
        // B179: divider rows stay stored (saved ids resolve) but are not listed.
        com.nuvio.app.features.iptv.ChannelSeparatorPolicy.withoutSeparators(
            IptvContentDb.channelsFor(acc.id, categoryId).map { it.toChannel(acc) }, { it.name }, { it.epgChannelId }, { it.hasArchive },
        )
    }

    /** Windowed lineup read for the hub (item 5). Ensures the mirror, then a paged indexed read. */
    suspend fun liveChannelsPage(acc: XtreamAccount, categoryId: String?, offset: Int, limit: Int): List<XtreamChannel> {
        if (!ensureLineup(acc)) return emptyOrUnavailable(acc)
        return IptvContentDb.pageChannels(acc.id, categoryId, offset, limit).map { it.toChannel(acc) }
    }

    /**
     * Foreground only: makes sure a usable lineup is stored (mirroring it when missing or due, exactly as a browse
     * does) for whole-lineup readers that then stream it from SQLite ([com.nuvio.app.features.iptv.IptvStoredLineup]).
     * False = the portal's lineup is unavailable.
     */
    internal suspend fun ensureStoredLineup(acc: XtreamAccount): Boolean = ensureLineup(acc)

    /** One stored lineup row as the channel the app plays (logo absolutized; the link is minted at play time). */
    internal fun storedChannel(acc: XtreamAccount, row: com.nuvio.app.features.iptv.content.IptvStreamRow): XtreamChannel =
        row.toChannel(acc)

    /**
     * No usable lineup: a stored lineup with zero channels really is empty, but NO stored lineup means the
     * fetch failed — that must surface as a failure (the IPTV page's Retry), never as "this category is empty"
     * (CLAUDE.md: a failure is never "empty").
     */
    private suspend fun emptyOrUnavailable(acc: XtreamAccount): List<XtreamChannel> {
        if (IptvContentDb.ingestMeta(acc.id) != null) return emptyList()
        throw IllegalStateException("Stalker lineup unavailable")
    }

    private fun com.nuvio.app.features.iptv.content.IptvStreamRow.toChannel(acc: XtreamAccount) = XtreamChannel(
        streamId = sid,
        name = name,
        logo = logo?.takeIf { it.isNotBlank() }?.let { absolutize(acc, it) },
        epgChannelId = tvgId,
        categoryId = categoryId,
        hasArchive = hasArchive,
        catchUpDays = archiveDays,
        streamUrl = ""   // create_link resolves the real single-use URL at play time
    )

    /**
     * Ensures a fresh live lineup on the configured interval for [acc] is stored in [IptvContentDb],
     * mirroring it when stale: genres + the WHOLE lineup in ONE `get_all_channels` (what every real
     * MAG client uses — stalkerhek / magplex / stalker-to-m3u; TiviMate's playlist add does exactly
     * this, measured in research/iptv-catalog-loading.md). Portals without get_all_channels fall
     * back to the bounded paged fetch, persisted the same way.
     *
     * The lineup used to live in an in-memory map — 13 MB re-downloaded every cold start, and a
     * favorited channel unplayable from Library until the hub happened to be browsed. Now every
     * browse is an indexed read, and the refresh only ever runs from a FOREGROUND browse — never a
     * background worker, because a Stalker handshake evicts the other device on a shared MAC.
     * Returns true when a usable lineup is stored.
     *
     * A stored lineup that is merely due is SERVED, and refreshed in the background ([StalkerLineupPolicy]):
     * the refresh is started by this foreground browse but not awaited, so a slow line never turns a
     * complete stored lineup into an error, and leaving the page no longer cancels the refresh.
     */
    private suspend fun ensureLineup(acc: XtreamAccount, force: Boolean = false): Boolean {
        val meta = IptvContentDb.ingestMeta(acc.id)
        return when (StalkerLineupPolicy.decide(meta?.builtAtMs, meta?.liveCount, acc.autoRefreshHours, clock(), force)) {
            StalkerLineupPolicy.Action.SERVE_STORED -> (meta?.liveCount ?: 0) > 0
            StalkerLineupPolicy.Action.SERVE_STORED_AND_REFRESH -> { refreshLineupInBackground(acc); true }
            StalkerLineupPolicy.Action.FETCH -> refreshLineup(acc, force) != LineupFetch.NONE
        }
    }

    /** Test seam: the clock lineup freshness is judged by. Production: the platform wall clock. */
    internal var clock: () -> Long = { TraktPlatformClock.nowEpochMs() }

    /** At most one background lineup refresh per account (guarded by [refreshLock]). */
    private val backgroundRefreshes = mutableMapOf<String, kotlinx.coroutines.Job>()
    private val refreshLock = SynchronizedObject()

    /** Test seam: the background refresh in flight for [accountId], if any. */
    internal fun backgroundRefreshFor(accountId: String): kotlinx.coroutines.Job? = synchronized(refreshLock) { backgroundRefreshes[accountId] }

    private fun refreshLineupInBackground(acc: XtreamAccount) = synchronized(refreshLock) {
        if (backgroundRefreshes[acc.id]?.isActive == true) return@synchronized
        // warmScope outlives the page: leaving Live TV no longer throws away a half-done download.
        backgroundRefreshes[acc.id] = warmScope.launch { runCatchingCancellable { refreshLineup(acc, force = false) } }
    }

    /**
     * "Refresh now" on a Stalker playlist: re-reads the channel list whatever its age, because a link is minted from the
     * channel's stored cmd and a provider that renumbers its channels answers 404 to every old one. True only when a list
     * stored during this call is in place; false (or a throw) = nothing landed, and the stored list stays. The viewer
     * asked, so the panel's back-off is cleared first, as every other Retry does.
     */
    suspend fun refreshLineupNow(acc: XtreamAccount): Boolean {
        com.nuvio.app.features.iptv.IptvPanelGuard.resetForAccount(acc)
        return refreshLineup(acc, force = true) == LineupFetch.FRESH
    }

    /** What one [refreshLineup] left stored: a fresh list, the previous one (nothing usable arrived), or none. */
    private enum class LineupFetch { FRESH, KEPT, NONE }

    /** Whether the last lineup fetch of each playlist in this process landed; guarded by [refreshLock]. For failure reports. */
    private val lineupFetchLanded = mutableMapOf<String, Boolean>()

    /** How old the list [acc]'s links are minted from is, and how its last fetch ended ([StalkerFailureFactsPolicy]). */
    suspend fun lineupFacts(acc: XtreamAccount): Map<String, String> = StalkerFailureFactsPolicy.lineupFacts(
        // A report's detail must never fail the tune it describes: an unreadable store is "unknown".
        builtAtMs = try { IptvContentDb.ingestMeta(acc.id)?.builtAtMs } catch (c: kotlinx.coroutines.CancellationException) { throw c } catch (_: Exception) { null },
        nowMs = clock(),
        lastFetchLanded = synchronized(refreshLock) { lineupFetchLanded[acc.id] },
    )

    /** Fetches and stores the lineup (single-flight per client: one refresh at a time, joiners re-check). */
    private suspend fun refreshLineup(acc: XtreamAccount, force: Boolean): LineupFetch {
        var landed = false
        var asked = false
        try {
            return fetchLineup(acc, force, onAsk = { asked = true }).also { landed = it == LineupFetch.FRESH }
        } finally {
            // A caller that left mid-download is not a verdict on the portal, but it is still "did not land".
            if (asked) synchronized(refreshLock) { lineupFetchLanded[acc.id] = landed }
        }
    }

    private suspend fun fetchLineup(acc: XtreamAccount, force: Boolean, onAsk: () -> Unit): LineupFetch {
        val askedAt = if (force) IptvContentDb.ingestMeta(acc.id)?.builtAtMs else null
        return liveMutex.withLock {
            // A press that waited behind a running download takes that list: it is as fresh as a second one would be.
            if (force) IptvContentDb.ingestMeta(acc.id)?.takeIf { it.builtAtMs != askedAt && it.liveCount > 0 }?.let { return@withLock LineupFetch.FRESH }
            // The clock is read AFTER the wait: a caller queued behind a refresh used to compare that refresh's
            // fresh built_at with the time it STARTED waiting, saw a stamp "from the future" (age < 0 = stale)
            // and downloaded the whole lineup again - three times on one Live TV open (2026-12-02).
            IptvContentDb.ingestMeta(acc.id)?.takeIf { !force && !IptvCatalogFreshness.stale(it.builtAtMs, acc.autoRefreshHours, clock(), fallbackHours = StalkerLineupPolicy.FALLBACK_REFRESH_HOURS) }
                ?.let { return@withLock if (it.liveCount > 0) LineupFetch.FRESH else LineupFetch.NONE }   // raced: another caller mirrored
            onAsk()
            val cats = runCatching { categories(acc, "itv", "get_genres").getOrThrow() }.getOrNull()
            // B76: the whole lineup in ONE get_all_channels, STREAMED (see StalkerJsArrayStreamParser
            // for why a 13 MB body must not go through the whole-request text client).
            val streamed = runCatching { streamAllChannels(acc) }.getOrNull().orEmpty()
            val mapped = streamed.ifEmpty {
                // A portal without get_all_channels: bounded paged fetch (rowCache keeps the raw rows).
                // Each page is import progress: it keeps the IPTV page's stall deadline open (BoundedLoad).
                orderedList(acc, "itv", null, onPage = {
                    com.nuvio.app.features.iptv.IptvImportProgress.tick(acc.id)
                }).mapNotNull { liveRowOf(it) }
            }
            // The raw rows are dropped after mapping, so the static-vs-mint flags were picked off
            // per row; recorded here, on this coroutine, not on the transport's reader thread.
            mapped.forEach { (row, flags) -> rememberLinkFlags(acc.id, "itv", row.sid, flags) }
            val rows = mapped.map { it.first }
            // Nothing usable fetched: keep whatever lineup is already stored (stale beats empty),
            // and don't stamp freshness — the next browse retries.
            if (rows.isEmpty()) {
                return@withLock if ((IptvContentDb.ingestMeta(acc.id)?.liveCount ?: 0) > 0) LineupFetch.KEPT else LineupFetch.NONE
            }
            // The categories did not answer but the channels did: keep the stored ones, never a playlist with none.
            val categories = cats?.map { it.id to it.name }
                ?: IptvContentDb.categoriesFor(acc.id, IptvContentKind.LIVE).map { it.id to it.name }
            IptvContentDb.replaceLiveLineup(acc.id, rows, categories)
            com.nuvio.app.features.iptv.IptvImportProgress.finished(acc.id)
            LineupFetch.FRESH
        }
    }

    /** One get_all_channels row as a stored lineup row + its link flags; null for a row without an id. */
    private fun liveRowOf(item: JsonObject): Pair<com.nuvio.app.features.iptv.content.IptvStreamRow, LinkFlags>? {
        val id = item.int("id")?.takeIf { it > 0 } ?: return null
        return com.nuvio.app.features.iptv.content.IptvStreamRow(
            sid = id,
            name = item.str("name").orEmpty(),
            logo = item.str("logo")?.takeIf { it.isNotBlank() },
            tvgId = item.str("xmltv_id")?.takeIf { it.isNotBlank() },
            categoryId = item.str("tv_genre_id") ?: item.str("genre_id"),
            url = "",
            ext = null,
            cmd = item.str("cmd"),
            hasArchive = (item.int("tv_archive") ?: 0) > 0,
            archiveDays = StalkerArchiveDepth.days(item.int("tv_archive"), item.int("tv_archive_duration")),
            // Stored as plain booleans (false = flag absent OR panel said false — the
            // column cannot tell them apart), so reads treat only TRUE as evidence.
            useHttpTmpLink = item.flag("use_http_tmp_link") ?: false,
            useLoadBalancing = item.flag("use_load_balancing") ?: false,
        ) to LinkFlags(item.flag("use_http_tmp_link"), item.flag("use_load_balancing"))
    }

    /**
     * `get_all_channels` through the session's STREAMING request (same auth + single re-auth retry
     * as [StalkerSession.request]), split row by row. Fails over (Step 0.3) only until the first
     * chunk arrived, exactly like the bulk EPG. Empty = the portal offers no such call.
     */
    private suspend fun streamAllChannels(acc: XtreamAccount): List<Pair<com.nuvio.app.features.iptv.content.IptvStreamRow, LinkFlags>> {
        fun newParser() = StalkerJsArrayStreamParser(epgJson) { liveRowOf(it) }
        var parser = newParser()
        var delivered = false
        PlaylistServerFailover.run(acc, canRetry = { !delivered }, probe = { a -> sessionFor(acc, a).probe() }) { a ->
            parser = newParser()
            sessionFor(acc, a).requestStream(
                params = mapOf("type" to "itv", "action" to "get_all_channels"),
                onRestart = { parser = newParser() },
                onChunk = {
                    delivered = true
                    parser.accept(it)
                    // Each streamed chunk is import progress (keeps the IPTV page's stall deadline open).
                    com.nuvio.app.features.iptv.IptvImportProgress.tick(acc.id)
                },
            )
        }
        return parser.finish()
    }

    override suspend fun vodMovies(acc: XtreamAccount, categoryId: String?): Result<List<XtreamMovie>> = runCatching {
        // Genuine Ministra lists its series among the vod rows (is_series): those are Series, never Movies.
        val items = orderedList(acc, "vod", categoryId, maxItems = CATEGORY_ITEMS).filterNot(StalkerSeriesDialect::isSeriesRow)
        writeThroughVod(acc, items)
        items.map { movieOf(acc, it) }.filter { it.streamId > 0 }
    }

    override suspend fun series(acc: XtreamAccount, categoryId: String?): Result<List<XtreamSeriesItem>> = runCatching {
        val items = seriesRows(acc, categoryId, search = null, maxItems = CATEGORY_ITEMS)
        writeThroughSeries(acc, items)
        items.map { seriesOf(acc, it) }.filter { it.seriesId > 0 }
    }

    /**
     * B294: ONE page of a hub Movies row - a single `get_ordered_list` request. The row used to read up to
     * [CATEGORY_ITEMS] rows (five sequential pages) before showing anything, which behind the session's two
     * request slots outlasted the row's deadline. [offset] is a RAW row offset; the next window starts at
     * `offset + consumed`. A failed request THROWS - never an empty window.
     */
    internal suspend fun vodMoviesWindow(acc: XtreamAccount, categoryId: String?, offset: Int): StalkerRowWindow<XtreamMovie> =
        shownWindow(acc, "vod", categoryId, offset) { rows ->
            // Genuine Ministra lists its series among the vod rows (is_series): those are Series, never Movies.
            rows.filterNot(StalkerSeriesDialect::isSeriesRow)
        }.let { (shown, hasMore, consumed) ->
            writeThroughVod(acc, shown)
            StalkerRowWindow(shown.map { movieOf(acc, it) }.filter { it.streamId > 0 }, hasMore, consumed)
        }

    /**
     * Test seam: how long the series module gets before the vod variant is tried. Production:
     * [StalkerSeriesRowPolicy.SOURCE_BUDGET_MS].
     */
    internal var sourceBudgetMs: Long = StalkerSeriesRowPolicy.SOURCE_BUDGET_MS

    /**
     * B294: the Series counterpart of [vodMoviesWindow] - one `get_ordered_list` page. The portal's dialect
     * picks the source, but the FIRST window of a row tries the documented variants in order
     * ([StalkerSeriesRowPolicy]): a portal that lists `type=series` categories yet fails or hangs on
     * `type=series` rows is asked again under `type=vod` (`is_series`). The first variant that shows series
     * wins; if none does and any failed or hung, the row FAILS (Retry) - never reads as empty.
     */
    internal suspend fun seriesWindow(acc: XtreamAccount, categoryId: String?, offset: Int): StalkerRowWindow<XtreamSeriesItem> {
        val dialect = seriesDialect(acc)
        val sources = StalkerSeriesRowPolicy.sources(dialect)
        var failure: Throwable? = null
        var empty: ShownWindow? = null
        for ((index, source) in sources.withIndex()) {
            val hasNext = index < sources.lastIndex
            val read: suspend () -> ShownWindow = {
                shownWindow(acc, source.type, categoryId, offset) { rows ->
                    if (source == StalkerSeriesRowPolicy.Source.VOD_FLAGGED) rows.filter(StalkerSeriesDialect::isSeriesRow) else rows
                }
            }
            val attempt = runCatchingCancellable {
                if (hasNext && offset <= 0) kotlinx.coroutines.withTimeoutOrNull(sourceBudgetMs) { read() } else read()
            }
            val window = attempt.getOrNull()
            val outcome = when {
                attempt.isFailure -> StalkerSeriesRowPolicy.Outcome.FAILED
                window == null -> StalkerSeriesRowPolicy.Outcome.TIMED_OUT
                window.shown.isNotEmpty() -> StalkerSeriesRowPolicy.Outcome.SHOWED_SERIES
                else -> StalkerSeriesRowPolicy.Outcome.EMPTY
            }
            if (outcome == StalkerSeriesRowPolicy.Outcome.SHOWED_SERIES && window != null) {
                // The vod rows answered where the series module did not: this portal's series live under vod.
                if (index > 0 && source == StalkerSeriesRowPolicy.Source.VOD_FLAGGED) rememberDialect(acc, StalkerSeriesDialect.Dialect.MINISTRA)
                writeThroughSeries(acc, window.shown)
                return StalkerRowWindow(window.shown.map { seriesOf(acc, it) }.filter { it.seriesId > 0 }, window.hasMore, window.consumed)
            }
            if (outcome == StalkerSeriesRowPolicy.Outcome.EMPTY) empty = empty ?: window
            if (outcome == StalkerSeriesRowPolicy.Outcome.FAILED) failure = failure ?: attempt.exceptionOrNull()
            if (outcome == StalkerSeriesRowPolicy.Outcome.TIMED_OUT) {
                failure = failure ?: StalkerSessionUnavailableException("${acc.name} did not answer the ${source.type} series page in time")
            }
            if (!hasNext || !StalkerSeriesRowPolicy.tryNextSource(outcome, offset)) break
        }
        failure?.let { throw it }
        val window = empty ?: ShownWindow(emptyList(), false, 0)
        return StalkerRowWindow(emptyList(), window.hasMore, window.consumed)
    }

    private data class ShownWindow(val shown: List<JsonObject>, val hasMore: Boolean, val consumed: Int)

    /**
     * One portal page per window - except when [keep] filters the whole page away (a Ministra portal shares
     * `vod` rows between Movies and Series) while the category goes on: then read on, up to
     * [StalkerSeriesRowPolicy.MAX_EMPTY_WINDOW_PAGES] more pages (and no longer than its time budget), so a row never comes back empty (loadMore fires only from a
     * non-empty row). `consumed` sums the RAW rows of every page read. A failed page throws.
     */
    private suspend fun shownWindow(
        acc: XtreamAccount, type: String, categoryId: String?, offset: Int,
        keep: (List<JsonObject>) -> List<JsonObject>,
    ): ShownWindow {
        var consumed = 0
        var extraPages = 0
        val startedAt = TraktPlatformClock.nowEpochMs()
        while (true) {
            val page = orderedWindow(acc, type, categoryId, offset + consumed)
            consumed += page.rows.size
            val shown = keep(page.rows)
            if (shown.isNotEmpty() || !page.hasMore || page.rows.isEmpty() ||
                !StalkerSeriesRowPolicy.mayReadOnForSeries(extraPages, TraktPlatformClock.nowEpochMs() - startedAt)
            ) {
                return ShownWindow(shown, page.hasMore, consumed)
            }
            extraPages++
        }
    }

    private class OrderedWindow(val rows: List<JsonObject>, val hasMore: Boolean)

    private suspend fun orderedWindow(acc: XtreamAccount, type: String, categoryId: String?, offset: Int): OrderedWindow {
        val sizeKey = "${acc.id}:$type"
        val knownSize = synchronized(verdictLock) { rowPageSizes[sizeKey] } ?: StalkerRowPaging.DEFAULT_PAGE_SIZE
        val page = StalkerRowPaging.pageFor(offset, knownSize)
        val obj = browse(acc, StalkerListParams.forPage(type, categoryId, null, page)) as? JsonObject
            ?: throw IllegalStateException("Stalker get_ordered_list ($type, page $page) did not answer with an object")
        val data = obj["data"] as? JsonArray
            ?: throw IllegalStateException("Stalker get_ordered_list ($type, page $page) carried no data array")
        val rows = data.mapNotNull { it as? JsonObject }
        // Every row carries its `cmd` - keep them so play/detail never re-pages to find one.
        cacheRows(acc.id, type, rows)
        val maxPageItems = obj.int("max_page_items")
        val size = if (page == 1) StalkerRowPaging.pageSizeOf(maxPageItems, rows.size).also { learned ->
            synchronized(verdictLock) { rowPageSizes[sizeKey] = learned }
        } else knownSize
        return OrderedWindow(rows, StalkerRowPaging.hasMore(page, size, rows.size, obj.int("total_items")))
    }

    /**
     * Write-through cache (P6): every VOD/series page browsed is upserted into [IptvContentDb] with
     * its `cmd`, so anything the user has EVER seen on this device stays playable after a cold
     * start (Library / Continue Watching) without re-finding it on the portal. Deliberately
     * best-effort and NEVER a reason for extra requests — a full Stalker VOD mirror is impossible
     * (14 rows/page, thousands of pages; measured in research/iptv-catalog-loading.md).
     */
    private suspend fun writeThroughVod(acc: XtreamAccount, items: List<JsonObject>) {
        if (items.isEmpty()) return
        val rows = items.mapNotNull { item ->
            val id = item.int("id")?.takeIf { it > 0 } ?: return@mapNotNull null
            IptvStreamRow(
                sid = id,
                name = item.str("name").orEmpty(),
                logo = (item.str("screenshot_uri") ?: item.str("cover"))?.takeIf { it.isNotBlank() },
                tvgId = null,
                categoryId = item.str("category_id"),
                url = "",
                ext = null,
                cmd = item.str("cmd"),
            )
        }
        runCatching { IptvContentDb.insertChunk(acc.id, channels = emptyList(), vod = rows, series = emptyList(), episodes = emptyList(), categories = emptyList()) }
    }

    private suspend fun writeThroughSeries(acc: XtreamAccount, items: List<JsonObject>) {
        if (items.isEmpty()) return
        val rows = items.mapNotNull { item ->
            val id = item.int("id")?.takeIf { it > 0 } ?: return@mapNotNull null
            IptvSeriesRow(
                sid = id,
                name = item.str("name").orEmpty(),
                logo = (item.str("screenshot_uri") ?: item.str("cover"))?.takeIf { it.isNotBlank() },
                categoryId = item.str("category_id"),
            )
        }
        runCatching { IptvContentDb.insertChunk(acc.id, channels = emptyList(), vod = emptyList(), series = rows, episodes = emptyList(), categories = emptyList()) }
    }

    /**
     * Portal-side VOD/series search via get_ordered_list's `search` param (what the MAG UI's own
     * search uses) — Stalker content never enters the TMDB match index (those player_api builds
     * just fail into backoff), so the search screen queries the portal directly. Never throws.
     * Legit fallback: global search and source matching are best effort; the IPTV hub's search uses [searchMoviesOrThrow].
     */
    suspend fun searchMovies(acc: XtreamAccount, query: String): List<XtreamMovie> =
        runCatching { searchMoviesOrThrow(acc, query) }.getOrDefault(emptyList())

    /** F48: the same search, but a failed request throws — the IPTV hub's search ends Failed + Retry instead of "no matches". */
    suspend fun searchMoviesOrThrow(acc: XtreamAccount, query: String): List<XtreamMovie> = run {
        val items = orderedList(acc, "vod", null, search = query, maxItems = SEARCH_UI_ITEMS, failFast = true)
            .filterNot(StalkerSeriesDialect::isSeriesRow)   // B02: a Ministra series is not a movie source
        writeThroughVod(acc, items)   // a searched-then-favorited movie must survive a cold start too
        items.map { movieOf(acc, it) }.filter { it.streamId > 0 }
    }

    /** Legit fallback, as [searchMovies]; the IPTV hub's search uses [searchSeriesOrThrow]. */
    suspend fun searchSeries(acc: XtreamAccount, query: String): List<XtreamSeriesItem> =
        runCatching { searchSeriesOrThrow(acc, query) }.getOrDefault(emptyList())

    /** F48: the same search, but a failed request throws — the IPTV hub's search ends Failed + Retry instead of "no matches". */
    suspend fun searchSeriesOrThrow(acc: XtreamAccount, query: String): List<XtreamSeriesItem> = run {
        // B294: the variants in order, like the hub row. A Ministra series search shares the `vod` result list with
        // Movies, so it reads a few more pages (until enough series) instead of the 28 rows that were all movies.
        val sources = StalkerSeriesRowPolicy.sources(seriesDialect(acc))
        var failure: Throwable? = null
        var items: List<JsonObject> = emptyList()
        for ((index, source) in sources.withIndex()) {
            val attempt = runCatchingCancellable { searchSource(acc, source, query) }
            val found = attempt.getOrNull().orEmpty()
            if (found.isNotEmpty()) { items = found; break }
            attempt.exceptionOrNull()?.let { failure = failure ?: it }
            if (!StalkerSeriesRowPolicy.searchTryNextOnEmpty(index, sources.size)) break
        }
        if (items.isEmpty()) {
            // A portal failure ends Failed + Retry; only a portal that ANSWERED with nothing falls back to what this
            // device has already browsed from it (the write-through store), so a broken `search` param still finds those.
            failure?.let { throw it }
            return@run storedSeriesMatches(acc, query)
        }
        writeThroughSeries(acc, items)
        items.map { seriesOf(acc, it) }.filter { it.seriesId > 0 }
    }

    /** One variant of the series search: `series` module rows as they come, or the series among the shared `vod` hits. */
    private suspend fun searchSource(acc: XtreamAccount, source: StalkerSeriesRowPolicy.Source, query: String): List<JsonObject> {
        val vod = source == StalkerSeriesRowPolicy.Source.VOD_FLAGGED
        val rows = orderedList(
            acc, source.type, null, search = query,
            maxItems = StalkerSeriesRowPolicy.searchPages(source) * StalkerRowPaging.DEFAULT_PAGE_SIZE,
            failFast = true,
            enough = if (vod) ({ read: List<JsonObject> -> StalkerSeriesRowPolicy.searchHasEnough(read.count(StalkerSeriesDialect::isSeriesRow)) }) else null,
        )
        return if (vod) rows.filter(StalkerSeriesDialect::isSeriesRow) else rows
    }

    /** Series this device already browsed from the portal that match [query] (a local read; a miss is simply no match). */
    private suspend fun storedSeriesMatches(acc: XtreamAccount, query: String): List<XtreamSeriesItem> =
        runCatchingCancellable { IptvContentDb.searchByName(acc.id, IptvContentKind.SERIES, query, SEARCH_UI_ITEMS) }
            .getOrNull().orEmpty()
            .map { row ->
                XtreamSeriesItem(
                    seriesId = row.sid, name = row.name, poster = row.logo?.let { absolutize(acc, it) },
                    categoryId = row.categoryId, plot = null, rating = null, tmdb = null, year = null,
                )
            }.filter { it.seriesId > 0 }

    private fun movieOf(acc: XtreamAccount, item: JsonObject) = XtreamMovie(
        streamId = item.int("id") ?: 0,
        name = item.str("name").orEmpty(),
        poster = (item.str("screenshot_uri") ?: item.str("cover"))?.takeIf { it.isNotBlank() }?.let { absolutize(acc, it) },
        categoryId = item.str("category_id"),
        rating = item.str("rating_imdb") ?: item.str("rating"),
        streamUrl = "",
        tmdb = null,
        containerExtension = null
    )

    private fun seriesOf(acc: XtreamAccount, item: JsonObject) = XtreamSeriesItem(
        seriesId = item.int("id") ?: 0,
        name = item.str("name").orEmpty(),
        poster = (item.str("screenshot_uri") ?: item.str("cover"))?.takeIf { it.isNotBlank() }?.let { absolutize(acc, it) },
        categoryId = item.str("category_id"),
        plot = item.str("description"),
        rating = item.str("rating_imdb") ?: item.str("rating"),
        tmdb = null,
        year = item.str("year")?.trim()?.take(4)?.toIntOrNull()
    )

    override suspend fun vodInfo(acc: XtreamAccount, vodId: Int): Result<XtreamVodDetail?> = runCatching {
        // Rich detail from this session's browse row when we have it; else the write-through store
        // gives a name-only detail (like M3U's vodInfo) WITHOUT the bounded portal scan — TMDB
        // enrichment upstream fills the rest.
        val cached = rowCache[rowKey(acc.id, "vod", vodId)]
        if (cached == null) {
            IptvContentDb.vodRow(acc.id, vodId)?.let { db ->
                return@runCatching XtreamVodDetail(
                    name = db.name,
                    plot = null,
                    genres = emptyList(),
                    rating = null,
                    releaseDate = null,
                    tmdbId = null,
                    containerExtension = null
                )
            }
        }
        val row = cached ?: row(acc, "vod", vodId) ?: return@runCatching null
        XtreamVodDetail(
            name = row.str("name"),
            plot = row.str("description"),
            genres = emptyList(),
            rating = row.str("rating_imdb") ?: row.str("rating"),
            releaseDate = row.str("year"),
            tmdbId = null,
            containerExtension = null
        )
    }

    /**
     * Series detail incl. episode list. Portals have no get_series_info; a series is a two-level tree:
     * the top-level row is just a container (its own `series` array is EMPTY), and the real episodes
     * hang off SEASON rows fetched with `movie_id=<seriesId>`.
     *
     * We used to read the episode list off the top-level row, which is always empty — so every Stalker
     * series showed zero episodes. Seasons ARE modelled (verified on a real portal: Breaking Bad
     * returns Season 2..5 rows, each carrying its own episode numbers + cmd).
     */
    override suspend fun seriesInfo(acc: XtreamAccount, seriesId: Int): Result<XtreamSeriesDetail?> = runCatching {
        // Cold start (Library detail, portal not yet browsed this session): serve the write-through
        // rows — name/poster + the stored episode list — without the portal scan. Falls through to
        // the live path when nothing (or no episodes) is stored yet.
        if (rowCache[rowKey(acc.id, "series", seriesId)] == null) {
            IptvContentDb.seriesRow(acc.id, seriesId)?.let { db ->
                val eps = IptvContentDb.episodesFor(acc.id, seriesId).map { ep ->
                    XtreamEpisode(
                        episodeId = ep.episodeId,
                        season = ep.season,
                        episodeNum = ep.episode,
                        title = ep.name,
                        plot = null,
                        still = null,
                        containerExtension = null
                    )
                }
                if (eps.isNotEmpty()) {
                    return@runCatching XtreamSeriesDetail(
                        name = db.name,
                        poster = db.logo?.takeIf { it.isNotBlank() }?.let { absolutize(acc, it) },
                        tmdbId = null,
                        plot = null,
                        genres = emptyList(),
                        rating = null,
                        releaseDate = null,
                        episodes = eps
                    )
                }
            }
        }
        // B02: genuine Ministra keeps series under type=vod (after the store, so an XC cold start stays free).
        if (seriesDialect(acc) == StalkerSeriesDialect.Dialect.MINISTRA) return@runCatching ministraSeriesInfo(acc, seriesId)
        val row = row(acc, "series", seriesId) ?: return@runCatching null
        val episodes = seasonsOf(acc, seriesId).flatMap { season ->
            season.episodeNums.map { n ->
                XtreamEpisode(
                    // Encodes seriesId + season + episode so the play seam can rebuild the create_link
                    // cmd. Uses '_' (all ints) — NOT ':', the registry content-id delimiter parseId
                    // splits on. Old 2-part ids (no season) still parse; see MetaDetailsRepository.
                    episodeId = "${seriesId}_${season.number}_$n",
                    season = season.number,
                    episodeNum = n,
                    title = "Episode $n",
                    plot = null,
                    still = null,
                    containerExtension = null
                )
            }
        }
        XtreamSeriesDetail(
            name = row.str("name"),
            poster = (row.str("screenshot_uri") ?: row.str("cover"))?.takeIf { it.isNotBlank() }?.let { absolutize(acc, it) },
            tmdbId = null,
            plot = row.str("description"),
            genres = emptyList(),
            rating = row.str("rating_imdb") ?: row.str("rating"),
            releaseDate = row.str("year"),
            episodes = episodes
        )
    }

    /**
     * The warm scope. A lineup + bulk-EPG pull must OUTLIVE the screen that triggered it, so it never
     * rides a ViewModel/tile-queue job: scrolling cancels those, and before this the bulk
     * `get_epg_info` only ever finished once the user stopped moving (the "Stalker EPG only shows
     * after OK" symptom, ported from NuvioTV 2026-08-20).
     */
    // Dispatchers.Default (not IO): IO is JVM-only — internal on Kotlin/Native (iOS). The warm mostly
    // awaits network anyway, which the platform HTTP clients run on their own threads.
    private val warmScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Pull this account's lineup + the ONE bulk `get_epg_info` into the local store up front, so the
     * guide serves now/next from the store as the user scrolls. Fire-and-forget on [warmScope]; both
     * steps single-flight + TTL-gate internally ([ensureLineup]/[ensureBulkEpg]), so calling it on
     * every account visit is cheap.
     */
    override fun warm(acc: XtreamAccount) {
        warmScope.launch {
            runCatching { ensureLineup(acc) }
            runCatching { ensureBulkEpg(acc) }
        }
    }

    /**
     * Now/next for one channel — served from the ONE bulk [epgSnapshot] fetch, not a request per
     * channel. The hub calls this from a LaunchedEffect per tile, so the old per-channel
     * `get_short_epg` meant a request for every tile scrolled into view (measured: 132 in one
     * browse, the biggest single load left after get_all_channels).
     */
    override suspend fun shortEpg(acc: XtreamAccount, streamId: Int, limit: Int): Result<List<XtreamProgram>> = runCatching {
        if (ensureBulkEpg(acc)) {
            val now = TraktPlatformClock.nowEpochMs()
            return@runCatching IptvContentDb.epgAround(acc.id, streamId.toString(), now, limit).map {
                XtreamProgram(
                    title = it.title,
                    description = it.desc.orEmpty(),
                    startMs = it.startMs,
                    endMs = it.endMs,
                    nowPlaying = now in it.startMs until it.endMs,
                )
            }
        }
        // Transient bulk failure (network/cooldown): return empty rather than fanning out a
        // per-channel request per visible tile — the next ensure retries. Only a portal that
        // GENUINELY lacks get_epg_info takes the per-channel path.
        if (acc.id !in epgUnsupported) return@runCatching emptyList()
        val js = browse(
            acc,
            mapOf("type" to "itv", "action" to "get_short_epg", "ch_id" to streamId.toString(), "size" to limit.toString()),
        )
        val list = (js as? JsonArray) ?: ((js as? JsonObject)?.get("data") as? JsonArray) ?: return@runCatching emptyList()
        val rows = list.mapNotNull { it as? JsonObject }
        rows.map { programOf(it, firstIsNow = it === rows.firstOrNull()) }
    }

    /**
     * Awaits the bulk guide on disk (single-flight, TTL-gated) - what the guide's window read waits on, because
     * a Stalker portal's aired programmes and their archive ids exist only in that one fetch.
     */
    suspend fun ensureGuide(acc: XtreamAccount) { ensureBulkEpg(acc) }

    /**
     * Ensures a fresh (≤[EPG_TTL_MS]) bulk guide for [acc] is stored in [IptvContentDb], fetching
     * `get_epg_info&period=3` when stale. The response is STREAMED through
     * [StalkerEpgStreamParser] and chunk-inserted — it used to be read into one String plus a full
     * JsonElement tree plus a retained byChannel map, which is the 174.5 MB failure mode a real
     * client trace demonstrated (research/iptv-catalog-loading.md §3). Peak memory is now one
     * insert chunk regardless of guide size, and the rows double as [IptvContentDb.epgSearch]
     * input, so the sports matcher can finally see a Stalker portal's own guide.
     *
     * Returns true when the DB holds programmes for this playlist. Marks [epgUnsupported] ONLY
     * when a healthy body genuinely carries no `data` object — a transport failure stays
     * retryable (the old code marked unsupported on any failure, so one network blip put the hub
     * on the per-channel fan-out path for the whole session).
     */
    private suspend fun ensureBulkEpg(acc: XtreamAccount): Boolean {
        if (acc.id in epgUnsupported) return false
        val now = TraktPlatformClock.nowEpochMs()
        IptvContentDb.epgMeta(acc.id)?.takeIf { now - it.builtAtMs < EPG_TTL_MS }
            ?.let { return it.programmeCount > 0 }
        return epgMutex.withLock {
            IptvContentDb.epgMeta(acc.id)?.takeIf { now - it.builtAtMs < EPG_TTL_MS }
                ?.let { return@withLock it.programmeCount > 0 }   // raced: another caller ingested
            val ingest = EpgIngest(acc.id, epgJson)
            val streamed = runCatching {
                ingest.begin()
                // Fails over (Step 0.3) only until the first chunk reached the ingest.
                var delivered = false
                PlaylistServerFailover.run(acc, canRetry = { !delivered }, probe = { a -> sessionFor(acc, a).probe() }) { a ->
                    sessionFor(acc, a).requestStream(
                        params = mapOf("type" to "itv", "action" to "get_epg_info", "period" to EPG_PERIOD_HOURS),
                        onRestart = { ingest.restart() },
                        onChunk = {
                            delivered = true
                            ingest.feed(it)
                        },
                    )
                }
            }
            if (streamed.isFailure) return@withLock false   // retryable — meta stays absent/stale
            if (!ingest.sawData) {
                epgUnsupported += acc.id                    // healthy body, genuinely no guide
                // A completed fetch with no data must not blank a good guide — keep the prior.
                IptvContentDb.finishEpg(acc.id, 0, keepPriorIfEmpty = true)
                return@withLock false
            }
            val count = ingest.finish()
            count > 0
        }
    }

    /**
     * One bulk-EPG ingest attempt: buffers parsed programme rows and flushes every [EPG_FLUSH]
     * via [kotlinx.coroutines.runBlocking] on the transport's IO thread (the established
     * M3U-ingest idiom — never the main thread). [restart] wipes and re-arms for the session's
     * single re-auth retry.
     */
    private class EpgIngest(private val playlistId: String, private val json: Json) {
        private val buffer = ArrayList<EpgProgrammeRow>(EPG_FLUSH)
        private var parser = newParser()
        private var count = 0

        val sawData: Boolean get() = parser.sawData

        private fun newParser() = StalkerEpgStreamParser(json) { chId, prog ->
            buffer.add(
                EpgProgrammeRow(
                    channelId = chId.toString(),
                    startMs = prog.startMs,
                    endMs = prog.endMs,
                    title = prog.title,
                    desc = prog.description.takeIf { it.isNotBlank() },
                    programmeId = prog.programmeId,
                    hasArchive = prog.hasArchive == true,
                )
            )
            count++
            if (buffer.size >= EPG_FLUSH) flushBlocking()
        }

        fun begin() = runBlocking { IptvContentDb.beginEpg(playlistId) }

        fun restart() {
            buffer.clear()
            count = 0
            parser = newParser()
            begin()
        }

        fun feed(chunk: String) = parser.feed(chunk)

        private fun flushBlocking() = runBlocking {
            IptvContentDb.insertEpgChunk(playlistId, buffer)
            buffer.clear()
        }

        /** Flushes the tail and writes the meta row LAST (crash-safe, like every other ingest). */
        fun finish(): Int {
            if (buffer.isNotEmpty()) flushBlocking()
            // A completed fetch that parsed to nothing must not blank a good guide — keep the prior.
            runBlocking { IptvContentDb.finishEpg(playlistId, count, keepPriorIfEmpty = true) }
            return count
        }
    }

    /** [nowMs] > 0 decides nowPlaying against the clock; else the portal's first-entry hint is used. */
    private fun programOf(p: JsonObject, nowMs: Long = 0L, firstIsNow: Boolean = false): XtreamProgram {
        val startMs = (p.long("start_timestamp") ?: 0L) * 1000
        val endMs = (p.long("stop_timestamp") ?: 0L) * 1000
        return XtreamProgram(
            title = p.str("name").orEmpty(),
            description = p.str("descr").orEmpty(),
            startMs = startMs,
            endMs = endMs,
            nowPlaying = if (nowMs > 0) nowMs in startMs until endMs
            else (p.int("mark_memo") ?: 0) == 0 && firstIsNow
        )
    }

    // Sync stream URLs are placeholders (like M3U) — Stalker MUST create_link fresh at play time.
    override fun movieStreamUrl(acc: XtreamAccount, streamId: Int, ext: String): String = ""
    override fun liveStreamUrl(acc: XtreamAccount, streamId: Int): String = ""
    override fun episodeStreamUrl(acc: XtreamAccount, episodeId: String, ext: String): String = ""

    // --- Fresh play-time resolution (create_link) -----------------------------

    // B259: the portal identity each playlist's latest play link was resolved under (cookie, MAG UA pair, token),
    // keyed by playlist id. Read without suspending by the stream-item builders, so it is a snapshot map under a
    // plain lock (Kotlin/Native: one lock per collection). Never logged: it holds the mac cookie and the token.
    private val streamIdentityLock = SynchronizedObject()
    private val streamIdentities = mutableMapOf<String, StalkerStreamIdentity>()

    private suspend fun rememberStreamIdentity(acc: XtreamAccount) {
        val identity = playbackSession(acc).streamIdentity()
        synchronized(streamIdentityLock) { streamIdentities[acc.id] = identity }
    }

    /**
     * The request headers to open [streamUrl] (as resolved, before any DNS host rewrite) of playlist [acc] with
     * ([StalkerStreamHeaderPolicy]), split: [StalkerStreamHeaders.public] for every engine, and the portal secrets in
     * [StalkerStreamHeaders.originBound], for the hop-scoping Media3 lane ONLY. The playlist's User-Agent wins. Null
     * when no link of this playlist was resolved in this process (callers keep the UA-only headers then).
     * Only a live tune calls this, with its own [profile] ([StalkerStreamFallback.profile]: NEUTRAL unless the playlist
     * learned IDENTITY); VOD, series, catch-up and recordings send no Stalker header set (as before 1.20.3).
     */
    fun streamHeadersFor(
        acc: XtreamAccount,
        streamUrl: String,
        profile: StalkerStreamProfile = StalkerStreamProfile.IDENTITY,
    ): StalkerStreamHeaders? {
        val identity = synchronized(streamIdentityLock) { streamIdentities[acc.id] } ?: return null
        return StalkerStreamHeaderPolicy.headersFor(
            identity, streamUrl, com.nuvio.app.features.iptv.StreamUserAgentPolicy.resolve(acc), profile,
        )
    }

    /**
     * [forceMint] is the one-shot 401/403/410 refresh ladder's entry: it bypasses the static
     * verdict so a static play that died still gets exactly one fresh create_link.
     */
    suspend fun resolveLiveUrl(acc: XtreamAccount, streamId: Int, forceMint: Boolean = false): String? =
        mintLiveUrl(acc, streamId, forceMint)?.also { rememberStreamIdentity(acc) }

    private suspend fun mintLiveUrl(acc: XtreamAccount, streamId: Int, forceMint: Boolean): String? {
        val cmd = liveCmd(acc, streamId) ?: return null
        staticUrlOrNull(acc, "itv", streamId, cmd, forceMint)?.let { noteLiveLinkKind(acc, true); return it }
        noteLiveLinkKind(acc, false)
        // An XC-style panel can mint `play/live.php?..&stream=&..`: the stream id comes from the channel's cmd.
        return createLink(acc, "itv", cmd)?.let { StalkerLiveLinkRepair.repair(it, cmd) }
    }

    // B275: whether the playlist's latest live resolve used the channel's static cmd (no create_link), for the failure
    // report's `stalker_link` category. One bool per playlist, in memory; read right after the resolve.
    private val liveLinkKindLock = SynchronizedObject()
    private val liveLinkStatic = mutableMapOf<String, Boolean>()

    private fun noteLiveLinkKind(acc: XtreamAccount, static: Boolean) {
        synchronized(liveLinkKindLock) { liveLinkStatic[acc.id] = static }
    }

    /** True when the latest live resolve for [acc] returned the static cmd URL rather than a create_link. */
    fun lastLiveLinkWasStatic(acc: XtreamAccount): Boolean =
        synchronized(liveLinkKindLock) { liveLinkStatic[acc.id] } == true

    /** The portal base the stream identity was taken under, for an in-memory host comparison only; never log it. */
    fun streamPortalBase(acc: XtreamAccount): String? =
        synchronized(streamIdentityLock) { streamIdentities[acc.id] }?.portalBaseUrl

    /** [nameHint] lets a cold-start play (Library/Continue Watching) find the row via the portal's own
     *  search instead of scanning a 63k-item catalog — pass the registered title when you have it. */
    suspend fun resolveMovieUrl(acc: XtreamAccount, streamId: Int, nameHint: String? = null, forceMint: Boolean = false): String? =
        (resolveMovieLink(acc, streamId, nameHint, forceMint) as? StalkerLinkResult.Link)?.url

    /** Typed twin of [resolveMovieUrl]: the link, or why there is none (never a silent null). */
    suspend fun resolveMovieLink(acc: XtreamAccount, streamId: Int, nameHint: String? = null, forceMint: Boolean = false): StalkerLinkResult =
        mintMovieLink(acc, streamId, nameHint, forceMint).also { if (it is StalkerLinkResult.Link) rememberStreamIdentity(acc) }

    /**
     * B02: the create_link cmd comes from [StalkerVodCommandPolicy] (ids for proven Ministra custom rows; an unproven
     * raw cmd is sent unchanged). A direct cmd that the
     * portal refuses falls back to the movie's file rows, then the id cmd, once, unless the refusal is a session cap or access denial
     * (a second ask cannot change those).
     */
    private suspend fun mintMovieLink(acc: XtreamAccount, streamId: Int, nameHint: String?, forceMint: Boolean): StalkerLinkResult {
        val facts = vodRowFacts(acc, streamId, nameHint)
            ?: return mintFromMovieFiles(acc, streamId, fallback = null, previous = null)
        facts.cmd?.takeIf { it.isNotBlank() }?.let { cmd ->
            staticUrlOrNull(acc, "vod", streamId, cmd, forceMint)?.let { return StalkerLinkResult.Link(it) }
        }
        return when (val plan = StalkerVodCommandPolicy.plan(facts)) {
            is StalkerVodCommandPolicy.Plan.Direct -> {
                val first = createLinkResult(acc, "vod", plan.cmd)
                if (first is StalkerLinkResult.Link || !canTryFiles(first)) first
                else mintFromMovieFiles(acc, streamId, fallback = plan.fallback, previous = first, skipCmd = plan.cmd)
            }
            is StalkerVodCommandPolicy.Plan.FilesFirst -> mintFromMovieFiles(acc, streamId, plan.fallback, previous = null)
        }
    }

    private fun canTryFiles(r: StalkerLinkResult): Boolean =
        r !is StalkerLinkResult.Refused ||
            (r.reason != StalkerLinkRefusal.SESSION_LIMIT && r.reason != StalkerLinkRefusal.ACCESS_DENIED)

    private suspend fun mintFromMovieFiles(
        acc: XtreamAccount, streamId: Int, fallback: String?, previous: StalkerLinkResult?, skipCmd: String? = null,
    ): StalkerLinkResult {
        val fileCmd = movieFileCmd(acc, streamId)?.takeIf { it != skipCmd }
        val cmd = fileCmd ?: fallback
        return if (cmd != null) createLinkResult(acc, "vod", cmd) else previous ?: StalkerLinkResult.Refused(StalkerLinkRefusal.NO_LINK)
    }

    /** What the catalogue says about one movie row: the hot browse row, else the stored cmd, else the portal's search. */
    private suspend fun vodRowFacts(acc: XtreamAccount, streamId: Int, nameHint: String?): StalkerVodCommandPolicy.Row? =
        rowCache[rowKey(acc.id, "vod", streamId)]?.let { vodFactsOf(streamId, it) }
            // Cold start keeps only the cmd (no schema change): the policy reads a bare custom-URL cmd as
            // "look at the file rows first, the id cmd last", so a multi-file movie still resolves.
            ?: IptvContentDb.vodRow(acc.id, streamId)?.let { StalkerVodCommandPolicy.Row(streamId, it.cmd) }
            ?: row(acc, "vod", streamId, nameHint)?.let { vodFactsOf(streamId, it) }

    private fun vodFactsOf(streamId: Int, row: JsonObject) = StalkerVodCommandPolicy.Row(
        id = streamId,
        cmd = row.str("cmd"),
        rtspUrl = row.str("rtsp_url"),
        hasFiles = row.int("has_files"),
        isFile = row.flag("is_file") == true,
    )

    /**
     * The static play URL when [StalkerPlaybackLinkPolicy] rules create_link unnecessary for this
     * row, else null (mint as always).
     *
     * Evidence arrives two ways: live rows via [rememberLinkFlags] (can prove true OR false),
     * and stored lineup rows via [noteStoredFlags] (true only — see its note on why the boolean
     * columns cannot prove false). A row with no evidence mints; cold-start static playback for
     * known-false rows waits on a tri-state column.
     */
    private fun staticUrlOrNull(acc: XtreamAccount, type: String, id: Int, cmd: String, forceMint: Boolean): String? {
        if (forceMint) return null
        val flags = linkFlags[rowKey(acc.id, type, id)]
        val decision = StalkerPlaybackLinkPolicy.decide(
            useHttpTmpLink = flags?.useHttpTmpLink,
            useLoadBalancing = flags?.useLoadBalancing,
            cmd = cmd,
        )
        return (decision as? StalkerPlaybackLinkPolicy.Decision.Static)?.url
    }

    /** Keep a row's flag evidence — only when the row actually carries a flag key. */
    private fun rememberLinkFlags(accId: String, type: String, item: JsonObject, id: Int) =
        rememberLinkFlags(accId, type, id, LinkFlags(item.flag("use_http_tmp_link"), item.flag("use_load_balancing")))

    private fun rememberLinkFlags(accId: String, type: String, id: Int, flags: LinkFlags) {
        if (flags.useHttpTmpLink == null && flags.useLoadBalancing == null) return
        if (linkFlags.size > MAX_CACHED_ROWS) linkFlags.clear()   // same crude cap as rowCache
        linkFlags[rowKey(accId, type, id)] = flags
    }

    /**
     * Play one episode. The create_link cmd belongs to the SEASON row (it decodes to
     * `{"type":"series","series_id":536,"season_num":2}`), and the episode is passed as `series={n}` —
     * NOT the top-level series row, whose cmd is empty. [season] null = an old 2-part episode id from
     * before seasons were modelled; fall back to the first season we find.
     *
     * Episodes ALWAYS mint: the `series={n}` parameter is create_link's argument — the season cmd
     * is a container reference, not a playable address, so the static-cmd policy never applies.
     */
    suspend fun resolveEpisodeUrl(acc: XtreamAccount, seriesId: Int, season: Int?, episodeNum: Int): String? =
        (resolveEpisodeLink(acc, seriesId, season, episodeNum) as? StalkerLinkResult.Link)?.url

    /** Typed twin of [resolveEpisodeUrl]: the link, or why there is none (never a silent null). */
    suspend fun resolveEpisodeLink(acc: XtreamAccount, seriesId: Int, season: Int?, episodeNum: Int): StalkerLinkResult =
        mintEpisodeLink(acc, seriesId, season, episodeNum).also { if (it is StalkerLinkResult.Link) rememberStreamIdentity(acc) }

    private suspend fun mintEpisodeLink(acc: XtreamAccount, seriesId: Int, season: Int?, episodeNum: Int): StalkerLinkResult {
        // Season cmd resolution, cheapest first: this session's cache -> the write-through rows
        // (cold-start Continue Watching plays with ZERO portal requests before create_link) ->
        // the portal's season fetch.
        // XC caches first — only the XC tree ever fills them, so a hit is XC with zero extra requests.
        val cached = seasonMutex.withLock { seasonCache["${acc.id}:$seriesId"] }
            ?.let { s -> (season?.let { n -> s.firstOrNull { it.number == n } } ?: s.firstOrNull())?.cmd }
            ?: IptvContentDb.episodesFor(acc.id, seriesId)
                .let { rows -> (season?.let { n -> rows.firstOrNull { it.season == n } } ?: rows.firstOrNull())?.cmd }
        if (cached == null && seriesDialect(acc) == StalkerSeriesDialect.Dialect.MINISTRA) {
            return ministraEpisodeLink(acc, seriesId, season, episodeNum)
        }
        val cmd = cached
            ?: seasonsOf(acc, seriesId)
                .let { s -> (season?.let { n -> s.firstOrNull { it.number == n } } ?: s.firstOrNull())?.cmd }
            ?: return StalkerLinkResult.Refused(StalkerLinkRefusal.NO_LINK)
        return createLinkResult(acc, "vod", cmd, extraParams = mapOf("series" to episodeNum.toString()))
    }

    // --- genuine Ministra series (B02) ------------------------------------------------------

    private class MinistraEpisode(val node: StalkerSeriesDialect.Node, val title: String)

    /**
     * Series rows for a category or a search: `type=series` on XC-family portals; on genuine Ministra
     * the `vod` rows flagged `is_series` (the cap counts every row walked, so a category heavy on
     * movies shows fewer series — the same bound the Movies tab has).
     */
    private suspend fun seriesRows(acc: XtreamAccount, categoryId: String?, search: String?, maxItems: Int, failFast: Boolean = false): List<JsonObject> =
        if (seriesDialect(acc) == StalkerSeriesDialect.Dialect.MINISTRA) {
            orderedList(acc, "vod", categoryId, search = search, maxItems = maxItems, failFast = failFast).filter(StalkerSeriesDialect::isSeriesRow)
        } else {
            orderedList(acc, "series", categoryId, search = search, maxItems = maxItems, failFast = failFast)
        }

    /** Every episode of a Ministra series: seasons (`movie_id`), then each season's pages (`season_id`). */
    private suspend fun ministraSeriesInfo(acc: XtreamAccount, seriesId: Int): XtreamSeriesDetail? {
        val row = rowCache[rowKey(acc.id, "vod", seriesId)] ?: row(acc, "vod", seriesId)
        val legacyNumbers = row?.let(StalkerSeriesDialect::legacyEpisodeNumbers).orEmpty()
        val legacyCmd = row?.str("cmd")?.takeIf { it.isNotBlank() }
        if (legacyNumbers.isNotEmpty() && legacyCmd != null) {
            seasonMutex.withLock { seasonCache["${acc.id}:$seriesId"] = listOf(StalkerSeason(1, legacyCmd, legacyNumbers)) }
            return XtreamSeriesDetail(name = row?.str("name"), poster = row?.str("screenshot_uri")?.let { absolutize(acc, it) },
                tmdbId = null, plot = row?.str("description"), genres = emptyList(), rating = null, releaseDate = row?.str("year"),
                episodes = legacyNumbers.map { n -> XtreamEpisode("${seriesId}_1_$n", 1, n, "Episode $n", null, null, null) })
        }
        val db = if (row == null) IptvContentDb.seriesRow(acc.id, seriesId) else null
        val episodes = ministraSeasonsOf(acc, seriesId).flatMap { season ->
            ministraEpisodesOf(acc, seriesId, season.id).map { ep ->
                XtreamEpisode(
                    // Same "seriesId_season_episode" shape as XC — play re-walks the tree by NUMBER.
                    episodeId = "${seriesId}_${season.number}_${ep.node.number}",
                    season = season.number,
                    episodeNum = ep.node.number,
                    title = ep.title,
                    plot = null,
                    still = null,
                    containerExtension = null
                )
            }
        }
        if (row == null && db == null && episodes.isEmpty()) return null
        return XtreamSeriesDetail(
            name = row?.str("name") ?: db?.name,
            poster = (row?.str("screenshot_uri") ?: row?.str("cover") ?: db?.logo)?.takeIf { it.isNotBlank() }?.let { absolutize(acc, it) },
            tmdbId = null,
            plot = row?.str("description"),
            genres = emptyList(),
            rating = row?.str("rating_imdb") ?: row?.str("rating"),
            releaseDate = row?.str("year"),
            episodes = episodes
        )
    }

    /**
     * Ministra episode play: season by number -> episode by number -> its file rows; the first FILE row mints
     * `/media/file_<id>.mpg` ([StalkerVodCommandPolicy.fileRowCmd]) - a file row whose own `cmd` is a custom URL is
     * NOT create_link's input (B02). No `series=` argument: that is the XC season-container convention. Always
     * mints, like XC episodes.
     */
    private suspend fun ministraEpisodeLink(acc: XtreamAccount, seriesId: Int, season: Int?, episodeNum: Int): StalkerLinkResult {
        val none = StalkerLinkResult.Refused(StalkerLinkRefusal.NO_LINK)
        val parent = rowCache[rowKey(acc.id, "vod", seriesId)] ?: row(acc, "vod", seriesId)
        val legacy = parent?.let(StalkerSeriesDialect::legacyEpisodeNumbers).orEmpty()
        if (episodeNum in legacy && (season == null || season == 1)) {
            val cmd = parent?.str("cmd") ?: return none
            return createLinkResult(acc, "vod", cmd, extraParams = mapOf("series" to episodeNum.toString()))
        }
        val seasons = ministraSeasonsOf(acc, seriesId)
        val s = (season?.let { n -> seasons.firstOrNull { it.number == n } } ?: seasons.firstOrNull()) ?: return none
        val ep = ministraEpisodesOf(acc, seriesId, s.id).firstOrNull { it.node.number == episodeNum } ?: return none
        val files = runCatching { browse(acc, StalkerSeriesDialect.filesParams(seriesId, s.id, ep.node.id)) }.getOrNull()
        val cmd = ((files as? JsonObject)?.get("data") as? JsonArray)
            ?.mapNotNull { it as? JsonObject }
            ?.firstNotNullOfOrNull { f -> StalkerVodCommandPolicy.fileRowCmd(f.int("id"), f.str("cmd")) }
            ?: return none
        return createLinkResult(acc, "vod", cmd)
    }

    private suspend fun ministraSeasonsOf(acc: XtreamAccount, seriesId: Int): List<StalkerSeriesDialect.Node> {
        val key = "${acc.id}:$seriesId"
        ministraMutex.withLock { ministraSeasons[key] }?.let { return it }
        val seasons = ministraPages(acc) { page -> StalkerSeriesDialect.seasonsParams(seriesId, page) }
            .mapNotNull(StalkerSeriesDialect::season).distinctBy { it.number }.sortedBy { it.number }
        if (seasons.isNotEmpty()) ministraMutex.withLock { ministraSeasons[key] = seasons }
        return seasons
    }

    private suspend fun ministraEpisodesOf(acc: XtreamAccount, seriesId: Int, seasonId: Int): List<MinistraEpisode> {
        val key = "${acc.id}:$seasonId"
        ministraMutex.withLock { ministraEpisodes[key] }?.let { return it }
        val episodes = ministraPages(acc) { page -> StalkerSeriesDialect.episodesParams(seriesId, seasonId, page) }
            .mapNotNull { row ->
                StalkerSeriesDialect.episode(row)?.let { node ->
                    MinistraEpisode(node, row.str("name")?.takeIf { it.isNotBlank() } ?: "Episode ${node.number}")
                }
            }
            .distinctBy { it.node.number }.sortedBy { it.node.number }
        if (episodes.isNotEmpty()) ministraMutex.withLock { ministraEpisodes[key] = episodes }
        return episodes
    }

    /** One tree level, every page (`total_items` bounds it; [MINISTRA_TREE_PAGES] caps a runaway). */
    private suspend fun ministraPages(acc: XtreamAccount, params: (Int) -> Map<String, String>): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        var page = 1
        var total = Int.MAX_VALUE
        while (out.size < total && page <= MINISTRA_TREE_PAGES) {
            val obj = runCatching { browse(acc, params(page)) }.getOrNull() as? JsonObject ?: break
            total = obj.int("total_items") ?: out.size
            val data = (obj["data"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            if (data.isEmpty()) break
            out += data
            page++
        }
        return out
    }

    private class StalkerSeason(val number: Int, val cmd: String, val episodeNums: List<Int>)

    /**
     * The season rows for a series (`movie_id=<seriesId>`), each with its own create_link cmd and
     * episode numbers. One request, cached for the session — a series' seasons don't change mid-browse.
     */
    private suspend fun seasonsOf(acc: XtreamAccount, seriesId: Int): List<StalkerSeason> =
        seasonMutex.withLock {
            seasonCache["${acc.id}:$seriesId"]?.let { return@withLock it }
            val js = runCatching {
                browse(
                    acc,
                    mapOf("type" to "series", "action" to "get_ordered_list",
                        "movie_id" to seriesId.toString(), "p" to "1"),
                )
            }.getOrNull()
            val rows = ((js as? JsonObject)?.get("data") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            val seasons = rows.mapNotNull { r ->
                val cmd = r.str("cmd")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                // id is "<seriesId>:<season>"; the name ("Season 2") is the fallback.
                val num = r.str("id")?.substringAfter(':', "")?.trim()?.toIntOrNull()
                    ?: SEASON_NAME.find(r.str("name").orEmpty())?.groupValues?.get(1)?.toIntOrNull()
                    ?: return@mapNotNull null
                val eps = (r["series"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull() }
                    ?.sorted().orEmpty()
                StalkerSeason(num, cmd, eps)
            }.sortedBy { it.number }
            if (seasons.isNotEmpty()) {
                seasonCache["${acc.id}:$seriesId"] = seasons
                // Write-through (P6): each episode row carries its SEASON's cmd, so an episode in
                // Continue Watching resumes after a cold start with zero portal requests before
                // the create_link itself.
                val epRows = seasons.flatMap { s ->
                    s.episodeNums.map { n ->
                        IptvEpisodeRow(
                            seriesSid = seriesId,
                            episodeId = "${seriesId}_${s.number}_$n",
                            name = "Episode $n",
                            season = s.number,
                            episode = n,
                            logo = null,
                            url = "",
                            ext = null,
                            cmd = s.cmd,
                        )
                    }
                }
                runCatching { IptvContentDb.insertChunk(acc.id, channels = emptyList(), vod = emptyList(), series = emptyList(), episodes = epRows, categories = emptyList()) }
            }
            seasons
        }

    /** The first file row of a movie, as the create_link cmd built from its FILE id (B02). */
    private suspend fun movieFileCmd(acc: XtreamAccount, movieId: Int): String? {
        val reply = try { browse(acc, StalkerSeriesDialect.movieFilesParams(movieId)) }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { return null }
        val rows = (reply as? JsonObject)?.get("data") as? JsonArray ?: return null
        return rows.mapNotNull { it as? JsonObject }
            .filter { file ->
                val cmd = file.str("cmd").orEmpty()
                file.flag("is_file") == true || cmd.contains("/media/file_") || file["protocol"] != null || file["video_id"] != null
            }
            .firstNotNullOfOrNull { file -> StalkerVodCommandPolicy.fileRowCmd(file.int("id"), file.str("cmd")) }
    }

    private suspend fun createLink(
        acc: XtreamAccount,
        type: String,
        cmd: String,
        extraParams: Map<String, String> = emptyMap()
    ): String? = (createLinkResult(acc, type, cmd, extraParams) as? StalkerLinkResult.Link)?.url

    /**
     * One create_link, answered as a link or as a named refusal ([StalkerCreateLinkReply]): relative replies are
     * resolved against the portal, launcher prefixes stripped, and `js.error` (nothing_to_play / limit /
     * access_denied) is kept - a failure is never an unexplained null. A transport failure is
     * [StalkerLinkRefusal.REQUEST_FAILED], or [StalkerLinkRefusal.UNREACHABLE] when nothing answered. Cancellation propagates.
     */
    private suspend fun createLinkResult(
        acc: XtreamAccount,
        type: String,
        cmd: String,
        extraParams: Map<String, String> = emptyMap()
    ): StalkerLinkResult {
        val params = StalkerArchiveLink.createLinkParams(type, cmd, extraParams)
        // Playback: the ACTIVE portal only — a create_link failure never walks to a backup (Step 0.3).
        val js = try { playbackSession(acc).request(params) as? JsonObject }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) {
                // Never log the exception message: portal errors can echo credentials or play tokens.
                val status = (error as? com.nuvio.app.features.addons.HttpStatusException)?.status
                playbackLog.w { "create_link failed: ${error::class.simpleName}, HTTP=$status" }
                return StalkerLinkResult.Refused(StalkerCreateLinkReply.transportFailure(status))
            }
        if (js == null) {
            playbackLog.w { "create_link failed: invalid response shape" }
            return StalkerLinkResult.Refused(StalkerLinkRefusal.NO_LINK)
        }
        val result = StalkerCreateLinkReply.parse(js.str("cmd"), js.str("error"), StalkerProtocol.normalizePortalBase(acc.baseUrl))
        // Reason only: the raw answer can echo play tokens.
        if (result is StalkerLinkResult.Refused) playbackLog.w { "create_link refused: ${result.reason}" }
        return result
    }

    /**
     * The playback link of one archived programme, minted from the portal's own EPG [programmeId]
     * (`type=tv_archive`). Answers what came back - a link, or which refusal (the session cap, "nothing to
     * play", a link fault) - so the viewer is told the real reason. A transport failure THROWS: the caller runs
     * this under [com.nuvio.app.features.iptv.BoundedLoad], where a throw or a hang ends as "no answer", never
     * as "no recording". Like every create_link the result is single-use: never probe it, never re-open it,
     * and Retry mints a new one. The ACTIVE portal only - a create_link failure never walks to a backup.
     */
    suspend fun createArchiveLink(acc: XtreamAccount, programmeId: String): StalkerArchiveAnswer {
        val js = playbackSession(acc).request(StalkerArchiveLink.params(programmeId)) as? JsonObject
        val url = StalkerProtocol.extractStreamUrl(js?.str("cmd"))
        if (url != null) {
            rememberStreamIdentity(acc)
            return StalkerArchiveAnswer(url, StalkerArchiveLink.LinkError.NONE)
        }
        playbackLog.w { "create_link (archive) failed: no playable command" }
        // The raw answer is only read for the error field; it is never logged (it can echo play tokens).
        return StalkerArchiveAnswer(null, StalkerArchiveLink.linkErrorOf(js?.toString()))
    }

    // --- cmd lookup (browse-time cmd needed for create_link) ------------------

    private suspend fun liveCmd(acc: XtreamAccount, streamId: Int): String? {
        // The mirrored lineup carries every channel's cmd — playing a channel costs nothing but
        // the create_link itself, even on a cold start with the portal briefly unreachable.
        ensureLineup(acc)
        val stored = IptvContentDb.channelRow(acc.id, streamId)
        if (stored != null) noteStoredFlags(acc.id, "itv", streamId, stored.useHttpTmpLink, stored.useLoadBalancing)
        return stored?.cmd ?: row(acc, "itv", streamId)?.str("cmd")
    }

    /**
     * Cold-start evidence off a stored lineup row. The columns are plain booleans, so only TRUE
     * is evidence ("this panel flagged the row" — mint, protecting masked rows before any live
     * catalog fetch); false/false stays "no evidence" and mints anyway, because the store cannot
     * distinguish a panel that said false from a row written before the flags existed. Live
     * in-session evidence (rememberLinkFlags) is never overwritten — it can also prove false.
     */
    private fun noteStoredFlags(accId: String, type: String, id: Int, tmpLink: Boolean, loadBalancing: Boolean) {
        if (!tmpLink && !loadBalancing) return
        val key = rowKey(accId, type, id)
        if (linkFlags.containsKey(key)) return
        if (linkFlags.size > MAX_CACHED_ROWS) linkFlags.clear()
        linkFlags[key] = LinkFlags(tmpLink, loadBalancing)
    }

    private suspend fun vodCmd(acc: XtreamAccount, streamId: Int, nameHint: String? = null): String? =
        // Hot browse rows first, then the write-through store (anything EVER browsed on this
        // device — the cold-start Library play that used to fall into a hopeless 280-item scan),
        // then the portal's own search / bounded scan as the true cold miss.
        rowCache[rowKey(acc.id, "vod", streamId)]?.str("cmd")
            ?: IptvContentDb.vodRow(acc.id, streamId)?.cmd
            ?: row(acc, "vod", streamId, nameHint)?.str("cmd")

    private suspend fun seriesCmd(acc: XtreamAccount, seriesId: Int, nameHint: String? = null): String? =
        row(acc, "series", seriesId, nameHint)?.str("cmd")

    /**
     * The browse row for ONE item. `get_ordered_list` already returns each item's `cmd` (the
     * create_link input), so [orderedList] caches every row it sees and playing anything you browsed
     * or searched costs ZERO extra requests.
     *
     * This used to re-page the ENTIRE catalog (genre=*, up to [MAX_PAGES] requests) per lookup — one
     * tap = ~200 requests — which is what got a real portal's Cloudflare to block the whole IP. The
     * cold-start miss (play straight from Library/Continue Watching) still scans, but stops at the
     * match instead of slurping everything first.
     */
    private suspend fun row(acc: XtreamAccount, type: String, id: Int, nameHint: String? = null): JsonObject? =
        rowCache[rowKey(acc.id, type, id)]
            // Cold start (play straight from Library/Continue Watching): ask the PORTAL to find it by
            // name — 1-2 requests. Scanning is hopeless at 63k movies / 4,509 pages.
            ?: nameHint?.takeIf { it.isNotBlank() }?.let { name ->
                orderedList(acc, type, null, search = name, maxItems = SEARCH_ITEMS,
                    stopWhen = { it.int("id") == id }).firstOrNull { it.int("id") == id }
            }
            ?: orderedList(acc, type, null, maxItems = FALLBACK_SCAN_ITEMS,
                stopWhen = { it.int("id") == id }).firstOrNull { it.int("id") == id }

    private fun rowKey(accId: String, type: String, id: Int) = "$accId:$type:$id"

    private fun cacheRows(accId: String, type: String, rows: List<JsonObject>) {
        // ponytail: crude cap, not an LRU — a full catalog is ~26k rows and we only need what was
        // actually browsed. Swap in an LRU only if this ever shows up in a memory profile.
        if (rowCache.size > MAX_CACHED_ROWS) rowCache.clear()
        rows.forEach { r ->
            r.int("id")?.let {
                rowCache[rowKey(accId, type, it)] = r
                rememberLinkFlags(accId, type, r, it)
            }
        }
    }

    // --- request helpers ------------------------------------------------------

    private suspend fun categories(acc: XtreamAccount, type: String, action: String, lenient: Boolean = false): Result<List<XtreamCategory>> = runCatching {
        val js = browse(acc, mapOf("type" to type, "action" to action))
        if (lenient && js !is JsonArray) emptyList() else StalkerCategoryReply.parse(js)
    }

    /** Paginated get_ordered_list across pages (js.total_items bounds the loop), capped so an "All"
     *  fetch can't run away — categories are the real browse path. */
    private suspend fun orderedList(
        acc: XtreamAccount,
        type: String,
        categoryId: String?,
        search: String? = null,
        maxItems: Int = MAX_ITEMS,
        stopWhen: ((JsonObject) -> Boolean)? = null,
        /** F48: a failed FIRST page throws (the hub search shows Failed + Retry) instead of reading as an empty list. */
        failFast: Boolean = false,
        onPage: (() -> Unit)? = null,
        /** B294: stop paging once the rows read so far are enough (a series search that already has its hits). */
        enough: ((List<JsonObject>) -> Boolean)? = null,
    ): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        var page = 1
        var total = Int.MAX_VALUE
        while (out.size < total && out.size < maxItems && page <= MAX_PAGES) {
            val params = StalkerListParams.forPage(type, categoryId, search, page)
            val browsed = runCatching { browse(acc, params) }
            if (failFast && page == 1) browsed.exceptionOrNull()?.let { throw it }
            val obj = browsed.getOrNull() as? JsonObject ?: break
            total = obj.int("total_items") ?: obj.int("max_page_items")?.let { it * MAX_PAGES } ?: out.size
            val data = obj["data"] as? JsonArray ?: break
            if (data.isEmpty()) break
            val rows = data.mapNotNull { it as? JsonObject }
            // Every row carries its `cmd` — keep them so play/detail never re-pages to find one.
            cacheRows(acc.id, type, rows)
            out += rows
            onPage?.invoke()
            if (stopWhen != null && rows.any(stopWhen)) break   // found the target — stop paging
            if (enough != null && enough(out)) break
            page++
        }
        return out
    }

    /** Portal logos/screenshots may be relative — resolve against the portal base. */
    private fun absolutize(acc: XtreamAccount, path: String): String {
        if (path.startsWith("http://") || path.startsWith("https://")) return path
        val base = PlaylistServerFailover.activeAccount(acc).baseUrl.trimEnd('/')
        return if (path.startsWith("/")) "$base$path" else "$base/$path"
    }

    // --- lenient kotlinx JSON accessors (portals type fields inconsistently) --

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.int(key: String): Int? = str(key)?.trim()?.toIntOrNull()
    private fun JsonObject.long(key: String): Long? = str(key)?.trim()?.toLongOrNull()

    /** Portal flags arrive as booleans, numbers or quoted strings — like the tv_archive parse.
     *  Null = the key is absent (or unreadable), which callers treat as "no evidence". */
    private fun JsonObject.flag(key: String): Boolean? {
        val prim = this[key] as? JsonPrimitive ?: return null
        return when (val s = prim.contentOrNull?.trim()?.lowercase()) {
            null, "" -> null
            "true" -> true
            "false" -> false
            else -> s.toIntOrNull()?.let { it != 0 }
        }
    }

    private const val MAX_ITEMS = 8000
    private const val MAX_PAGES = 200
    /** Pages per Ministra season/episode level: 14 rows a page, so 20 = 280 episodes in a season. */
    private const val MINISTRA_TREE_PAGES = 20
    private const val SEARCH_ITEMS = 100  // name lookup for a cold-start play (stops at the match, see [row])
    // B294: portal search results. Two pages (28 rows) is what lands inside the hub search's 20 s deadline
    // behind the 2-slot session gate; 100 meant up to 8 sequential requests and an empty-looking search.
    private const val SEARCH_UI_ITEMS = 28
    private const val MAX_CACHED_ROWS = 10_000

    // A hub category is ONE horizontal poster row (no see-all), and this portal serves get_ordered_list
    // 14 rows a page — so paging a 5,000-movie category cost ~200 requests to fill a row nobody scrolls
    // to the end of. 70 items = 5 requests.
    // ponytail: fixed cap, not incremental paging. If a row ever needs to go deeper, page it on demand
    // as the row scrolls rather than raising this.
    private const val CATEGORY_ITEMS = 70

    // Last-resort scan when we know an id but have no cached row and no name to search by. Bounded
    // because it's near-useless at portal scale (63k movies / 14 per page = 4,509 pages): it can only
    // ever cover the first slice, so let it fail fast instead of firing 200 requests to still miss.
    private const val FALLBACK_SCAN_ITEMS = 280

    // get_epg_info window + how long the stored guide stays fresh. 3h covers now/next comfortably;
    // re-ingested every 30 min so "now" keeps up. EPG_FLUSH bounds ingest memory to one chunk.
    private const val EPG_PERIOD_HOURS = "3"
    private const val EPG_TTL_MS = 30 * 60 * 1000L
    private const val EPG_FLUSH = 2_000

    // How long the mirrored live lineup stays fresh. Refreshed ONLY from a foreground browse
    // (a background Stalker sync would evict the other device on a shared MAC); 12h matches the
    // M3U catalog's cadence.
    private val SEASON_NAME = Regex("""season\s*(\d+)""", RegexOption.IGNORE_CASE)
}

/**
 * B294: one `get_ordered_list` page of a hub row. [consumed] counts the RAW rows on the portal page (rows
 * hidden from [items], such as Ministra series on the Movies row, still occupy offsets), so the next
 * window starts at `offset + consumed`.
 */
internal class StalkerRowWindow<T>(val items: List<T>, val hasMore: Boolean, val consumed: Int)
