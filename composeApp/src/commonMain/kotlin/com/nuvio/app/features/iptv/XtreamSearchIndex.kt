package com.nuvio.app.features.iptv

import com.nuvio.app.features.catalog.CatalogTarget
import com.nuvio.app.features.home.HomeCatalogSection
import com.nuvio.app.features.home.MetaPreview
import com.nuvio.app.features.iptv.content.IptvContentDb
import com.nuvio.app.features.iptv.content.IptvContentKind
import com.nuvio.app.features.iptv.identity.IptvIdentity
import com.nuvio.app.features.iptv.match.IptvSourceCategoryPolicy
import com.nuvio.app.features.iptv.match.MatchKind
import com.nuvio.app.features.iptv.match.XtreamMatchIndex
import com.nuvio.app.features.iptv.match.XtreamTmdbResolver
import com.nuvio.app.features.iptv.overlay.CategoryOverlay
import com.nuvio.app.features.iptv.overlay.IptvHiddenItems
import com.nuvio.app.features.iptv.overlay.IptvHiddenItemsPolicy
import com.nuvio.app.features.iptv.overlay.IptvOverlayRepository
import com.nuvio.app.features.iptv.overlay.OverlaySnapshot
import com.nuvio.app.features.iptv.stalker.StalkerClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import com.nuvio.app.core.memory.AppMemory
import com.nuvio.app.core.memory.BoundedLruCache
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Xtream has no search API. Movies + series are served from the persistent SQLite match
 * index (the same one TMDB->stream matching builds: full catalog, 24h TTL, survives
 * restarts) — no re-downloading 50k+ item lists into RAM per session. Live channels
 * aren't in that index, so they keep the fetch-once-per-session RAM path.
 */
object XtreamSearchIndex {

    // B319 follow-up: the FULL live lineup per account sat in an uncapped map for the process lifetime. Now a
    // weighted LRU (weight = channels held, across accounts). An evicted lineup is re-fetched by the next
    // search (see [ensureChannels]); the trim hook drops it under memory pressure. The newest lineup always
    // survives its own insert. [channelJobs] holds only the in-flight/finished fetch handle, never the list.
    private val channelCache = BoundedLruCache<String, List<XtreamChannel>>(LIVE_CACHE_MAX_CHANNELS) { it.size.coerceAtLeast(1) }
    private val channelJobs = mutableMapOf<String, Deferred<Unit>>()
    /** "accountId|type" -> category names, read only when the overlay hides some category (F01). */
    private val categoryNameCache = mutableMapOf<String, List<IptvHiddenItemsPolicy.NamedCategory>>()
    /**
     * Guards the three caches above. B213: a SynchronizedObject, not a coroutine Mutex — every critical
     * section is a few map operations that never suspend, and [resetForProfile] (called from plain,
     * non-suspending code on whichever thread saved a playlist edit) must take the same lock as the
     * lineup fetch landing on another worker. It used to clear the maps with no lock at all: two threads
     * mutating one HashMap, which Kotlin/Native turns into an abort.
     */
    private val cacheLock = SynchronizedObject()
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // a cold index build (huge catalogs) shouldn't stall a keystroke forever; an already
    // built index responds instantly, a building one fills in on a later keystroke
    private const val INDEX_WAIT_MS = 12_000L

    /** Total channels held across account lineups (~40k x ~300 B is ~12 MB worst case). */
    internal const val LIVE_CACHE_MAX_CHANNELS = 40_000
    private const val APPROX_CHANNEL_BYTES = 300L

    init {
        AppMemory.registry.register("xtream_live_lineups", LIVE_CACHE_MAX_CHANNELS * APPROX_CHANNEL_BYTES, priority = 1) {
            synchronized(cacheLock) {
                channelCache.clear()
                categoryNameCache.clear()
            }
        }
    }

    suspend fun search(query: String): List<HomeCatalogSection> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        XtreamRepository.ensureLoaded()
        val accounts = XtreamRepository.uiState.value.accounts.filter { it.availableOnDevice }
        if (accounts.isEmpty()) return emptyList()
        IptvOverlayRepository.ensureLoaded()
        val overlay = IptvOverlayRepository.uiState.value

        val channels = mutableListOf<MetaPreview>()
        val series = mutableListOf<MetaPreview>()
        val movies = mutableListOf<MetaPreview>()
        for (account in accounts) {
            // B19: each hit honours the playlist's in-app settings — content-type toggles and the
            // per-type category include list — filtered BEFORE the per-type cap (every row carries
            // its categoryId: live, match-index, Stalker and M3U alike). F01: what the viewer hid (a
            // channel, or a whole group, on any device or the website) is left out too.
            // UX44: live dividers are dropped inside IptvChannelSearchPolicy.search.
            if (account.searchIncludesType(CONTENT_TYPE_LIVE)) channels += channelsFor(account, q, overlay, PER_TYPE_CAP)

            if (account.searchIncludesType(CONTENT_TYPE_MOVIES)) movies += moviesFor(account, q, overlay, PER_TYPE_CAP)

            if (account.searchIncludesType(CONTENT_TYPE_SERIES)) series += seriesFor(account, q, overlay, PER_TYPE_CAP)
        }
        return listOfNotNull(
            section(SECTION_KEY_CHANNELS, "IPTV Channels", "tv", channels),
            section(SECTION_KEY_MOVIES, "IPTV Movies", "movie", movies),
            section(SECTION_KEY_SERIES, "IPTV Series", "series", series),
        )
    }

    /**
     * IPTV-hub search: [type] ([CONTENT_TYPE_LIVE], [CONTENT_TYPE_MOVIES] or [CONTENT_TYPE_SERIES]) titles of ONE playlist matching
     * [query], honouring the playlist's content settings and the viewer's hidden groups. Wider than global search
     * ([HUB_RESULT_CAP]) because the viewer is browsing a single playlist. Throws on a failed fetch so the caller
     * can show Failed + Retry instead of "no matches".
     */
    suspend fun searchPlaylist(account: XtreamAccount, type: String, query: String): List<MetaPreview> {
        val q = query.trim()
        if (q.length < 2 || !account.searchIncludesType(type)) return emptyList()
        IptvOverlayRepository.ensureLoaded()
        val overlay = IptvOverlayRepository.uiState.value
        return when (type) {
            CONTENT_TYPE_LIVE -> channelsFor(account, q, overlay, HUB_RESULT_CAP, strict = true)
            CONTENT_TYPE_MOVIES -> moviesFor(account, q, overlay, HUB_RESULT_CAP, strict = true)
            CONTENT_TYPE_SERIES -> seriesFor(account, q, overlay, HUB_RESULT_CAP, strict = true)
            else -> emptyList()
        }
    }

    internal const val HUB_RESULT_CAP = 120

    /** Movies of [account] matching [q] — the persistent match index, M3U content DB or Stalker portal — with the
     *  playlist's in-app settings and the viewer's hidden groups applied. Shared by global search and the IPTV hub. */
    private suspend fun moviesFor(account: XtreamAccount, q: String, overlay: OverlaySnapshot, cap: Int, strict: Boolean = false): List<MetaPreview> {
        val out = mutableListOf<MetaPreview>()
        val hits: List<XtreamMovie> = if (account.sourceType.isM3u()) {
            // M3U catalog lives in the content DB (no TMDB match index) — substring the stored rows.
            val ingested = M3UClient.ensureIngested(account)
            if (strict) IptvSearchReadiness.require(if (ingested) 1L else null, "Catalog of ${account.name}")
            IptvContentDb.searchByName(account.id, IptvContentKind.VOD, q, IptvSourceCategoryPolicy.scanLimit(account, CONTENT_TYPE_MOVIES, cap))
                .map { row -> XtreamMovie(row.sid, row.name, row.logo, row.categoryId, null, row.url, null, row.ext) }
        } else if (account.sourceType == SOURCE_TYPE_STALKER) {
            // Stalker never enters the match index (its player_api builds fail into backoff,
            // mirroring NuvioTV) — search the portal directly via get_ordered_list&search=.
            if (strict) StalkerClient.searchMoviesOrThrow(account, q) else StalkerClient.searchMovies(account, q)
        } else {
            withTimeoutOrNull(INDEX_WAIT_MS) { XtreamTmdbResolver.ensureIndexed(account, MatchKind.MOVIE) }
            if (strict) IptvSearchReadiness.require(XtreamMatchIndex.builtAt(account.id, MatchKind.MOVIE), "Movies index of ${account.name}")
            XtreamMatchIndex.searchByName(account.id, MatchKind.MOVIE, q, IptvSourceCategoryPolicy.scanLimit(account, CONTENT_TYPE_MOVIES, cap)).map { item ->
                XtreamMovie(
                    streamId = item.sid,
                    name = item.name,
                    poster = item.poster,
                    categoryId = item.categoryId,
                    rating = null,
                    streamUrl = XtreamClient.movieStreamUrl(account, item.sid, item.ext ?: "mp4"),
                    tmdb = item.tmdb,
                    containerExtension = item.ext,
                )
            }
        }
        // UX44: provider heading rows are not titles — drop them before the per-type cap.
        val shownMovies = withoutHiddenGroups(
            account, CONTENT_TYPE_MOVIES, overlay.categories,
            IptvSearchRowFilter.withoutDividers(hits) { it.name },
        ) { it.categoryId }
        IptvSourceCategoryPolicy.keepCapped(account, CONTENT_TYPE_MOVIES, shownMovies, cap) { it.categoryId }.forEach { movie ->
            XtreamItemRegistry.registerMovie(account.id, movie)
            out += movie.toMetaPreview(account.id)
        }
    
        return out
    }

    /** Series counterpart of [moviesFor]. */
    private suspend fun seriesFor(account: XtreamAccount, q: String, overlay: OverlaySnapshot, cap: Int, strict: Boolean = false): List<MetaPreview> {
        val out = mutableListOf<MetaPreview>()
        val hits: List<XtreamSeriesItem> = if (account.sourceType.isM3u()) {
            val ingested = M3UClient.ensureIngested(account)
            if (strict) IptvSearchReadiness.require(if (ingested) 1L else null, "Catalog of ${account.name}")
            IptvContentDb.searchByName(account.id, IptvContentKind.SERIES, q, IptvSourceCategoryPolicy.scanLimit(account, CONTENT_TYPE_SERIES, cap))
                .map { row -> XtreamSeriesItem(row.sid, row.name, row.logo, row.categoryId, null, null, null, null) }
        } else if (account.sourceType == SOURCE_TYPE_STALKER) {
            if (strict) StalkerClient.searchSeriesOrThrow(account, q) else StalkerClient.searchSeries(account, q)
        } else {
            withTimeoutOrNull(INDEX_WAIT_MS) { XtreamTmdbResolver.ensureIndexed(account, MatchKind.SERIES) }
            if (strict) IptvSearchReadiness.require(XtreamMatchIndex.builtAt(account.id, MatchKind.SERIES), "Series index of ${account.name}")
            XtreamMatchIndex.searchByName(account.id, MatchKind.SERIES, q, IptvSourceCategoryPolicy.scanLimit(account, CONTENT_TYPE_SERIES, cap)).map { item ->
                XtreamSeriesItem(
                    seriesId = item.sid,
                    name = item.name,
                    poster = item.poster,
                    categoryId = item.categoryId,
                    plot = null,
                    rating = null,
                    tmdb = item.tmdb,
                    year = item.year,
                )
            }
        }
        val shownSeries = withoutHiddenGroups(
            account, CONTENT_TYPE_SERIES, overlay.categories,
            IptvSearchRowFilter.withoutDividers(hits) { it.name },
        ) { it.categoryId }
        IptvSourceCategoryPolicy.keepCapped(account, CONTENT_TYPE_SERIES, shownSeries, cap) { it.categoryId }.forEach { seriesItem ->
            XtreamItemRegistry.registerSeries(account.id, seriesItem)
            out += seriesItem.toMetaPreview(account.id)
        }
    
        return out
    }

    /**
     * Live channels of [account] matching [q]: word-matched and ranked (UX44: provider divider rows never hit), with the
     * viewer's hidden channels and groups and the playlist's category settings applied BEFORE the cap. Shared by global
     * search and the IPTV hub. [strict] (hub only): an unreadable lineup throws instead of reading as "no channels".
     */
    private suspend fun channelsFor(account: XtreamAccount, q: String, overlay: OverlaySnapshot, cap: Int, strict: Boolean = false): List<MetaPreview> {
        val all = if (strict) ensureChannelsStrict(account) else ensureChannels(account)
        val matched = IptvChannelSearchPolicy.search(all, q) { it.name }
        val visible = IptvHiddenItemsPolicy.visibleHits(
            matched,
            hiddenCategoryIds(account, CONTENT_TYPE_LIVE, overlay.categories),
            overlay.channels,
            categoryOf = { it.categoryId },
            entityOf = { IptvIdentity.entityId(account.id, it.name, it.epgChannelId) },
        )
        val out = mutableListOf<MetaPreview>()
        IptvSourceCategoryPolicy.keepCapped(account, CONTENT_TYPE_LIVE, visible, cap) { it.categoryId }.forEach {
            XtreamItemRegistry.registerChannel(account.id, it)
            out += it.toMetaPreview(account.id)
        }
        return out
    }

    /**
     * The lineup for the hub's strict search. [ensureChannels] caches an EMPTY list when its fetch fails (so a dead
     * playlist would read as "no channels"); this one trusts only a non-empty cache and otherwise asks again, throwing.
     */
    private suspend fun ensureChannelsStrict(account: XtreamAccount): List<XtreamChannel> {
        synchronized(cacheLock) { channelCache[account.id] }?.takeIf { it.isNotEmpty() }?.let { return it }
        val channels = IptvClient.forAccount(account).liveChannels(account).getOrThrow()
        if (channels.isNotEmpty()) synchronized(cacheLock) { channelCache[account.id] = channels }
        return channels
    }

    /** F01: hits whose group the viewer hid are left out of search. */
    private suspend fun <T> withoutHiddenGroups(
        account: XtreamAccount,
        type: String,
        overlay: Map<String, CategoryOverlay>,
        hits: List<T>,
        categoryOf: (T) -> String?,
    ): List<T> {
        if (hits.isEmpty()) return hits
        val hidden = hiddenCategoryIds(account, type, overlay)
        if (hidden.isEmpty()) return hits
        return hits.filter { val c = categoryOf(it); c == null || c !in hidden }
    }

    /** Category ids of [type] the overlay hides for [account]; names are fetched once per session. */
    private suspend fun hiddenCategoryIds(account: XtreamAccount, type: String, overlay: Map<String, CategoryOverlay>): Set<String> {
        if (overlay.values.none { it.hidden }) return emptySet()
        val key = "${account.id}|$type"
        val names = synchronized(cacheLock) { categoryNameCache[key] }
            ?: IptvHiddenItems.categoryNames(account, type).also { fetched ->
                if (fetched.isNotEmpty()) synchronized(cacheLock) { categoryNameCache[key] = fetched }
            }
        return IptvHiddenItemsPolicy.hiddenCategoryIds(account.id, type, names, overlay)
    }

    /** Hits a playlist may show for [type]: category-filtered first, then capped (B19). */
    internal fun <T> offeredHits(account: XtreamAccount, type: String, items: List<T>, categoryOf: (T) -> String?): List<T> =
        IptvSourceCategoryPolicy.keepCapped(account, type, items, PER_TYPE_CAP, categoryOf)

    /** Rows a capped local query reads: wider under a partial selection, so filtering precedes the cap. */
    internal fun scanLimit(account: XtreamAccount, type: String): Int =
        IptvSourceCategoryPolicy.scanLimit(account, type, PER_TYPE_CAP)

    internal const val PER_TYPE_CAP = 30

    /** Keys of the three search rows. features/search/IptvSearchScope mirrors them (it may not import iptv); a test pins the pair. */
    internal const val SECTION_KEY_CHANNELS = "xtream_channels"
    internal const val SECTION_KEY_MOVIES = "xtream_movies"
    internal const val SECTION_KEY_SERIES = "xtream_series"

    private fun section(key: String, title: String, type: String, items: List<MetaPreview>): HomeCatalogSection? {
        if (items.isEmpty()) return null
        return HomeCatalogSection(
            key = key,
            title = title,
            subtitle = "IPTV",
            addonName = "IPTV",
            target = CatalogTarget.Library(contentType = type, sectionType = "xtream"),
            items = items,
            availableItemCount = items.size,
            hasMore = false,
        )
    }

    /**
     * Live channels once per account per session, in [bgScope] so a keystroke that cancels
     * the search job can't abort the fetch.
     */
    private suspend fun ensureChannels(account: XtreamAccount): List<XtreamChannel> {
        // Two passes: a finished job whose lineup the bounded cache has since evicted is stale, so drop it and
        // fetch again once. (The job result is Unit; the lineup is read from the cache, never held by the job.)
        repeat(2) {
            val job = synchronized(cacheLock) {
                channelJobs.getOrPut(account.id) {
                    bgScope.async {
                        val result = IptvClient.forAccount(account).liveChannels(account)
                        // Legit fallback: this lineup feeds global search and the Sports matcher, where an unreadable
                        // playlist just contributes no hits. Screens that draw the lineup use [liveChannelsOrThrow].
                        val channels = result.getOrDefault(emptyList())
                        synchronized(cacheLock) {
                            channelCache[account.id] = channels
                            // A FAILED fetch must not poison the whole session ("live search dead
                            // until restart") — drop the job so a later search retries. A
                            // successful-but-empty list stays cached.
                            if (result.isFailure) channelJobs.remove(account.id)
                        }
                        Unit
                    }
                }
            }
            job.await()
            synchronized(cacheLock) { channelCache[account.id] }?.let { return it }
            synchronized(cacheLock) { if (channelJobs[account.id] === job) channelJobs.remove(account.id) }
        }
        return emptyList()
    }

    /** All live channels of one account from the session cache (fetching on first use) — the
     *  Sports Centre channel matcher's candidate pool. */
    suspend fun liveChannelsFor(account: XtreamAccount): List<XtreamChannel> = ensureChannels(account)

    /**
     * The lineup for a screen that DRAWS it (the docked guide's channel column, the hidden-items list): an
     * unreadable lineup throws, so the screen shows Failed with Retry instead of "no channels". Shares the cache.
     */
    suspend fun liveChannelsOrThrow(account: XtreamAccount): List<XtreamChannel> = ensureChannelsStrict(account)

    fun resetForProfile() {
        synchronized(cacheLock) {
            channelCache.clear()
            channelJobs.clear()
            categoryNameCache.clear()
        }
    }

    /** Test seam (B213): put [channels] in the session cache as a finished lineup fetch would. */
    internal fun seedChannelsForTest(accountId: String, channels: List<XtreamChannel>) {
        synchronized(cacheLock) { channelCache[accountId] = channels }
    }

    /** Test seam (B213): the cached lineup of [accountId], read under the cache lock. */
    internal fun cachedChannelsForTest(accountId: String): List<XtreamChannel>? =
        synchronized(cacheLock) { channelCache[accountId] }

    /** Test seam (B213): runs [block] holding the cache lock, as an in-flight lineup fetch does when it lands. */
    internal fun <T> underCacheLockForTest(block: () -> T): T = synchronized(cacheLock) { block() }

    /**
     * Drops one account's cached channel list so the next search re-fetches it fresh. Used by the P3
     * auto-refresh for Xtream playlists (which are API-on-demand — there's no catalog to re-ingest, so
     * "refreshing" just means invalidating the session cache + re-warming it).
     */
    suspend fun invalidate(accountId: String) {
        synchronized(cacheLock) {
            channelCache.remove(accountId)
            channelJobs.remove(accountId)?.cancel()
            categoryNameCache.keys.removeAll { it.startsWith("$accountId|") }
        }
    }
}

/**
 * Whether search should return [type] for this playlist at all: the type is switched on and its
 * category selection is not the explicit empty "none". Per-item category filtering then happens in
 * [XtreamSearchIndex.offeredHits].
 */
internal fun XtreamAccount.searchIncludesType(type: String): Boolean = IptvSourceCategoryPolicy.offers(this, type)
