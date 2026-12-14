package com.nuvio.app.features.iptv.content

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.execSQL
import com.nuvio.app.features.iptv.M3uCatchUpInfo
import com.nuvio.app.features.iptv.M3uCatchUpType
import com.nuvio.app.features.trakt.TraktPlatformClock
import com.nuvio.app.core.db.DbGate
import com.nuvio.app.core.db.openCacheDbRecovering

private inline fun <R> SQLiteStatement.use(block: (SQLiteStatement) -> R): R =
    try { block(this) } finally { close() }

/** The three catalog kinds an M3U playlist is split into, keyed per playlist. */
internal enum class IptvContentKind(val slug: String) { LIVE("live"), VOD("vod"), SERIES("series") }

internal data class IptvCategoryRow(val id: String, val name: String)

/**
 * A live channel or VOD movie row. [ext] = container extension (VOD only). [cmd] is the Stalker
 * create_link handle (P6): stable across sessions — unlike the play URL, which is single-use —
 * so persisting it is what makes a browsed Stalker item playable after a cold start. [hasArchive]
 * = Stalker tv_archive (timeshift); M3U rows leave both defaulted. [useHttpTmpLink] /
 * [useLoadBalancing] mirror the Xtream panel's per-channel flags (stream resolution consumes
 * them — this store only persists and returns them).
 */
internal data class IptvStreamRow(
    val sid: Int,
    val name: String,
    val logo: String?,
    val tvgId: String?,
    val categoryId: String?,
    val url: String,
    val ext: String?,
    val cmd: String? = null,
    val hasArchive: Boolean = false,
    val useHttpTmpLink: Boolean = false,
    val useLoadBalancing: Boolean = false,
    /** An M3U live channel's own catch-up (`catchup-*` attributes); null = none. Stored as three nullable columns. */
    val catchUp: M3uCatchUpInfo? = null,
    /** A Stalker portal's archive depth in days (0 = not stated); stored in `catchup_days` with no catch-up type. */
    val archiveDays: Int = 0,
    /**
     * An M3U channel's own request headers ([com.nuvio.app.features.iptv.M3uStreamHeaders]: User-Agent / Referer /
     * Origin only), stored as a JSON object in `stream_headers`. Empty for most channels. Never logged.
     */
    val streamHeaders: Map<String, String> = emptyMap(),
)

/** A series row (one per distinct series within a playlist). */
internal data class IptvSeriesRow(
    val sid: Int,
    val name: String,
    val logo: String?,
    val categoryId: String?,
)

/** One episode belonging to a series (grouped by [seriesSid]). [cmd] = the SEASON's create_link
 *  handle for Stalker (episodes play as season-cmd + series=<n>; the top-level series row's own
 *  cmd is empty on real portals), denormalized per episode row. */
internal data class IptvEpisodeRow(
    val seriesSid: Int,
    val episodeId: String,
    val name: String,
    val season: Int,
    val episode: Int,
    val logo: String?,
    val url: String,
    val ext: String?,
    val cmd: String? = null,
)

internal data class IngestMeta(
    val builtAtMs: Long,
    val liveCount: Int,
    val vodCount: Int,
    val seriesCount: Int,
    /** The M3U `url-tvg` / `x-tvg-url` header captured at ingest (EPG source when no explicit epgUrl). */
    val epgUrl: String? = null,
    /** B64: the item-id scheme the catalog was built with (1 = raw-URL ids, 2 = login-free + D2 series). */
    val idScheme: Int = 1,
)

/** One catalog episode as the B64 re-key reads it (url → old/new ids, series it now belongs to). */
internal data class IptvEpisodeRef(val url: String, val seriesSid: Int, val season: Int, val episode: Int, val seriesName: String)

/** EPG freshness marker for a playlist — non-null once XMLTV has been ingested at least once. */
internal data class EpgMeta(val builtAtMs: Long, val programmeCount: Int)

/** One guide `<channel>` the playlist's sources offer — what the manual-assign picker lists (F14). */
internal data class EpgGuideChannelRow(val guideKey: String, val guideId: String, val name: String, val sourceIndex: Int)

/**
 * B10/F14 — the result of matching a playlist's lineup onto its guide sources, written in the SAME
 * transaction as the programme swap so a reader never joins new keys against old rows.
 * [assignments] = stream id → (stored programme key, tier slug).
 */
internal data class EpgMappingWrite(
    val assignments: Map<Int, Pair<String, String>>,
    val guideChannels: List<EpgGuideChannelRow>,
    val census: EpgCensusRow,
)

/** Per-playlist coverage census (B10): what the playlist screen shows. Counts, no names. */
internal data class EpgCensusRow(
    val lineup: Int,
    val eligible: Int,
    val manual: Int,
    val byId: Int,
    val byName: Int,
    val fuzzy: Int,
    val sources: Int,
    val sourcesFailed: Int,
    val builtAtMs: Long,
) {
    val matched: Int get() = manual + byId + byName + fuzzy
}

/** One EPG programme row (already channel-filtered + UTC-normalized). [hasArchive] = the
 *  programme is inside the provider's replay window (catch-up). Windowed reads truncate
 *  [desc] to 600 chars — [IptvContentDb.epgFullDesc] fetches the whole text on demand. */
internal data class EpgProgrammeRow(
    val channelId: String,
    val startMs: Long,
    val endMs: Long,
    val title: String,
    val desc: String?,
    val hasArchive: Boolean = false,
    /** The portal's own programme id (Stalker); null elsewhere and on rows stored before it was kept. */
    val programmeId: String? = null,
)

/**
 * On-disk store for parsed M3U catalogs. One row-set per `playlist_id` (the M3U account id). Mirrors
 * [com.nuvio.app.features.iptv.match.XtreamMatchIndex]: a single lazily-opened connection, all access
 * DbGate-guarded (serial, off the caller thread), schema tracked via `PRAGMA user_version`, and full rebuilds done as chunked
 * transactions with the meta row written LAST so a crashed ingest reads as "never ingested" rather
 * than "complete but partial".
 *
 * Every lookup is a single indexed SELECT — sub-ms even against a 611k-episode series table.
 */
internal object IptvContentDb {

    private const val STORE_NAME = "iptv_content"
    internal val gate = DbGate(STORE_NAME)
    private var conn: SQLiteConnection? = null

    /** The generation an in-flight M3U ingest (begin → chunks → finish) is writing, per playlist. */
    private val pendingGeneration = HashMap<String, Long>()

    /** The catalog tables that carry a `generation` column. */
    private val CATALOG_TABLES = listOf("channels", "vod", "series", "episodes", "categories")

    /**
     * SQL predicate selecting the generation readers see — the last COMPLETE build's (0 before any
     * build, which is also where Stalker's write-through rows live). Binds the playlist id a second
     * time: every query using it binds the id at index 1 AND 2.
     */
    private const val GEN = "generation = COALESCE((SELECT active_generation FROM ingest_meta WHERE playlist_id = ?), 0)"

    private val CATCHUP_COLUMNS = listOf("catchup_type" to "TEXT", "catchup_source" to "TEXT", "catchup_days" to "INTEGER")

    /** Test seam: drops the cached connection so the next call reopens (and re-migrates) the database. */
    internal suspend fun closeForTests() = gate.withLock { conn?.close(); conn = null }

    /** Staging table for the EPG generation swap ([beginEpg]→[insertEpgChunk]→[finishEpg]); holds
     *  only the in-flight refresh's rows, never what readers are serving. */
    private const val EPG_SHADOW = "epg_programmes_shadow"

    /**
     * Suffix of the partition a Stalker playlist's XMLTV guide is stored under. Stalker's own bulk
     * `get_epg_info` swaps the playlist's main partition; without a separate one, an explicit EPG
     * URL on a Stalker playlist and the portal's bulk guide wiped each other on every refresh.
     */
    const val XMLTV_PARTITION_SUFFIX = "#xmltv"

    /** B10/F14 mapping tables, replaced together with the programmes. */
    private val EPG_MAP_TABLES = listOf("epg_channel_map", "epg_guide_channels", "epg_census")

    private fun activeGeneration(c: SQLiteConnection, playlistId: String): Long =
        c.prepare("SELECT active_generation FROM ingest_meta WHERE playlist_id = ?").use { st ->
            st.bindText(1, playlistId)
            if (st.step()) st.getLong(0) else 0L
        }

    /**
     * TUVORA-DESKTOP-4: the first open + schema setup recovers instead of throwing. Every table here is a rebuildable
     * cache, so a damaged or unusable file (Desktop 1.23.1 crashed the whole app on `disk I/O error` 1546 here) is
     * deleted and re-created once, and if the disk still refuses, the session runs on an in-memory database
     * ([com.nuvio.app.core.db.CacheDbOpenRecoveryPolicy]). After a reset `ingestMeta` reads null, which is "never ingested": the next
     * catalog load re-ingests. Only a programmer error (our own SQL) still throws.
     */
    private fun connection(): SQLiteConnection = conn ?: openCacheDbRecovering(
        store = STORE_NAME,
        openFile = IptvContentDbDriver::openConnection,
        deleteFiles = IptvContentDbDriver::deleteDatabaseFiles,
        openInMemory = IptvContentDbDriver::openInMemory,
        initialise = ::initialise,
    ).also { conn = it }

    private fun initialise(connection: SQLiteConnection): Unit = connection.let {
        // Stated, not inherited (same as XtreamMatchIndex): the journal mode was whatever the platform decided and
        // `synchronous` defaulted to FULL, so every COMMIT of a chunked ingest fsynced. Every table here is a
        // rebuildable cache (the catalog re-ingests, the guide re-fetches), so a torn write at worst costs the
        // refresh that is already the recovery path. `:memory:` ignores the pragma, hence runCatching.
        runCatching {
            it.prepare("PRAGMA journal_mode = WAL").use { st -> st.step() }
            it.execSQL("PRAGMA synchronous = NORMAL")
        }
        val version = it.prepare("PRAGMA user_version").use { st -> if (st.step()) st.getLong(0) else 0L }
        // v5 (Overlay Build Spec v1.3.3 §5, the generation swap): every catalog table gains a
        // `generation` column and it joins the primary key, so a refresh builds generation N+1 BESIDE
        // the generation still being served and flips in one transaction (finishIngest). A crash
        // before the flip therefore leaves the previous, complete catalog serving — the old
        // clear-first ingest left it empty. A primary-key change means recreate; these tables are a
        // rebuildable cache (the M3U re-ingests once, Stalker re-mirrors), the same policy
        // XtreamMatchIndex and the TV twin apply. The EPG tables are untouched. Every pre-v5 shape
        // (v1's clear, v2's epg_url, v3/v4's Stalker + panel flags) collapses into this recreate, so
        // the base CREATEs below carry the FULL column set and no ALTER is guessed at.
        if (version < 5) {
            for (table in CATALOG_TABLES + "ingest_meta") it.execSQL("DROP TABLE IF EXISTS $table")
        }
        it.execSQL("CREATE TABLE IF NOT EXISTS channels(playlist_id TEXT NOT NULL, generation INTEGER NOT NULL DEFAULT 0, sid INTEGER NOT NULL, category_id TEXT, name TEXT NOT NULL, logo TEXT, tvg_id TEXT, url TEXT NOT NULL, cmd TEXT, tv_archive INTEGER, use_http_tmp_link INTEGER, use_load_balancing INTEGER, PRIMARY KEY(playlist_id, generation, sid)) WITHOUT ROWID")
        it.execSQL("CREATE INDEX IF NOT EXISTS channels_cat ON channels(playlist_id, generation, category_id)")
        it.execSQL("CREATE TABLE IF NOT EXISTS vod(playlist_id TEXT NOT NULL, generation INTEGER NOT NULL DEFAULT 0, sid INTEGER NOT NULL, category_id TEXT, name TEXT NOT NULL, logo TEXT, url TEXT NOT NULL, ext TEXT, cmd TEXT, PRIMARY KEY(playlist_id, generation, sid)) WITHOUT ROWID")
        it.execSQL("CREATE INDEX IF NOT EXISTS vod_cat ON vod(playlist_id, generation, category_id)")
        it.execSQL("CREATE TABLE IF NOT EXISTS series(playlist_id TEXT NOT NULL, generation INTEGER NOT NULL DEFAULT 0, sid INTEGER NOT NULL, category_id TEXT, name TEXT NOT NULL, logo TEXT, PRIMARY KEY(playlist_id, generation, sid)) WITHOUT ROWID")
        it.execSQL("CREATE INDEX IF NOT EXISTS series_cat ON series(playlist_id, generation, category_id)")
        it.execSQL("CREATE TABLE IF NOT EXISTS episodes(playlist_id TEXT NOT NULL, generation INTEGER NOT NULL DEFAULT 0, series_sid INTEGER NOT NULL, episode_id TEXT NOT NULL, name TEXT NOT NULL, season INTEGER NOT NULL, episode INTEGER NOT NULL, logo TEXT, url TEXT NOT NULL, ext TEXT, cmd TEXT, PRIMARY KEY(playlist_id, generation, episode_id)) WITHOUT ROWID")
        it.execSQL("CREATE INDEX IF NOT EXISTS episodes_series ON episodes(playlist_id, generation, series_sid)")
        it.execSQL("CREATE TABLE IF NOT EXISTS categories(playlist_id TEXT NOT NULL, generation INTEGER NOT NULL DEFAULT 0, type TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, PRIMARY KEY(playlist_id, generation, type, id)) WITHOUT ROWID")
        it.execSQL("CREATE TABLE IF NOT EXISTS ingest_meta(playlist_id TEXT NOT NULL PRIMARY KEY, built_at INTEGER NOT NULL, live_count INTEGER NOT NULL, vod_count INTEGER NOT NULL, series_count INTEGER NOT NULL, epg_url TEXT, active_generation INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID")
        // v2 (P2 XMLTV EPG): programme rows per playlist+channel. Pre-v2 EPG tables are dropped once.
        if (version < 2) {
            it.execSQL("DROP TABLE IF EXISTS epg_programmes")
            it.execSQL("DROP TABLE IF EXISTS epg_meta")
        }
        it.execSQL("CREATE TABLE IF NOT EXISTS epg_programmes(playlist_id TEXT NOT NULL, channel_id TEXT NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, title TEXT NOT NULL, desc TEXT, has_archive INTEGER NOT NULL DEFAULT 0)")
        it.execSQL("CREATE INDEX IF NOT EXISTS epg_lookup ON epg_programmes(playlist_id, channel_id, start_ms)")
        // pruneEpg deletes `WHERE playlist_id = ? AND end_ms < ?`; epg_lookup cannot serve end_ms, so without this
        // every prune scanned the whole programme table. IF NOT EXISTS = no version bump (self-healing, like the other EPG objects).
        it.execSQL("CREATE INDEX IF NOT EXISTS epg_prune ON epg_programmes(playlist_id, end_ms)")
        // Staging table for the EPG generation swap ([beginEpg]/[insertEpgChunk] fill it; [finishEpg]
        // flips it into the live table). A failed/cancelled/empty refresh never touches the live guide.
        it.execSQL("CREATE TABLE IF NOT EXISTS $EPG_SHADOW(playlist_id TEXT NOT NULL, channel_id TEXT NOT NULL, start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, title TEXT NOT NULL, desc TEXT, has_archive INTEGER NOT NULL DEFAULT 0)")
        // Per-playlist EPG freshness marker (kept separate from the catalog's ingest_meta so an EPG
        // refresh doesn't touch the catalog row, and vice-versa).
        it.execSQL("CREATE TABLE IF NOT EXISTS epg_meta(playlist_id TEXT NOT NULL PRIMARY KEY, built_at INTEGER NOT NULL, programme_count INTEGER NOT NULL) WITHOUT ROWID")
        // v4 added the per-programme catch-up flag to an epg_programmes table that already existed.
        // Introspect and add only if absent; a real failure propagates (see SqliteSchema).
        it.ensureColumn("epg_programmes", "has_archive", "has_archive INTEGER NOT NULL DEFAULT 0")
        // Stalker's own programme id, which an archive create_link names. NULLABLE and added in place (additive only,
        // no version bump): rows stored before read null, and the guide shows them without a replay route until the
        // next guide refresh rewrites them. The shadow table is created before this runs on a fresh install and
        // altered here on an existing one.
        it.ensureColumn("epg_programmes", "programme_id", "programme_id TEXT")
        it.ensureColumn(EPG_SHADOW, "programme_id", "programme_id TEXT")
        // B64: which item-id scheme built the catalog. A missing column/row reads as 1 (pre-B64), so an
        // M3U catalog re-ingests once under the login-free ids; no version bump (that drops every catalog).
        it.ensureColumn("ingest_meta", "id_scheme", "id_scheme INTEGER NOT NULL DEFAULT 1")
        // M3U catch-up per live channel (catchup-type / -source / -days). Added in place like id_scheme: a
        // version bump drops every cached catalog. NULL on rows ingested before this reads as "no catch-up"
        // until the playlist's next refresh writes it.
        for ((column, type) in CATCHUP_COLUMNS) it.ensureColumn("channels", column, "$column $type")
        // Per-channel playlist headers (#EXTVLCOPT / #EXTHTTP / http-user-agent): added in place like catch-up. NULL on
        // a catalog ingested before reads as "no headers" until the playlist's next refresh writes them.
        it.ensureColumn("channels", "stream_headers", "stream_headers TEXT")
        if (version < 5) it.execSQL("PRAGMA user_version = 5")
        // Per-(playlist, channel) EPG fetch stamp — the guide's lazy-fetch gate (v4, but created
        // unconditionally like the other epg tables: IF NOT EXISTS is self-healing).
        it.execSQL("CREATE TABLE IF NOT EXISTS epg_channel_fetch(playlist_id TEXT NOT NULL, channel_id TEXT NOT NULL, fetched_at INTEGER NOT NULL, PRIMARY KEY(playlist_id, channel_id)) WITHOUT ROWID")
        // B10/F14: which guide channel each lineup channel reads (stream id -> stored programme key),
        // the guide's own channel list (the manual picker), and the coverage census. All three are
        // rewritten with the programme swap ([finishEpg]); IF NOT EXISTS = no version bump needed,
        // and an empty map simply means "fall back to the provider id" (pre-B10 behaviour).
        it.execSQL("CREATE TABLE IF NOT EXISTS epg_channel_map(playlist_id TEXT NOT NULL, sid INTEGER NOT NULL, guide_key TEXT NOT NULL, tier TEXT NOT NULL, PRIMARY KEY(playlist_id, sid)) WITHOUT ROWID")
        it.execSQL("CREATE TABLE IF NOT EXISTS epg_guide_channels(playlist_id TEXT NOT NULL, guide_key TEXT NOT NULL, guide_id TEXT NOT NULL, name TEXT NOT NULL, source_idx INTEGER NOT NULL, PRIMARY KEY(playlist_id, guide_key)) WITHOUT ROWID")
        it.execSQL("CREATE INDEX IF NOT EXISTS epg_guide_channels_id ON epg_guide_channels(playlist_id, guide_id)")
        it.execSQL("CREATE TABLE IF NOT EXISTS epg_census(playlist_id TEXT NOT NULL PRIMARY KEY, lineup INTEGER NOT NULL, eligible INTEGER NOT NULL, manual INTEGER NOT NULL, by_id INTEGER NOT NULL, by_name INTEGER NOT NULL, fuzzy INTEGER NOT NULL, sources INTEGER NOT NULL, sources_failed INTEGER NOT NULL, built_at INTEGER NOT NULL) WITHOUT ROWID")
    }

    private fun now(): Long = TraktPlatformClock.nowEpochMs()

    /** Non-null when a playlist has a completed ingest — the "already ingested" gate. */
    suspend fun ingestMeta(playlistId: String): IngestMeta? = gate.withLock {
        connection().prepare("SELECT built_at, live_count, vod_count, series_count, epg_url, id_scheme FROM ingest_meta WHERE playlist_id = ?").use { st ->
            st.bindText(1, playlistId)
            if (st.step()) IngestMeta(
                builtAtMs = st.getLong(0),
                liveCount = st.getLong(1).toInt(),
                vodCount = st.getLong(2).toInt(),
                seriesCount = st.getLong(3).toInt(),
                epgUrl = if (st.isNull(4)) null else st.getText(4),
                idScheme = st.getLong(5).toInt(),
            ) else null
        }
    }

    // --- ingest (transactional, chunked, meta-last) ------------------------------

    /**
     * Opens a generation for a fresh ingest of [playlistId]. Nothing being served is touched: the
     * new rows land at `active_generation + 1` while readers keep the last complete build, and
     * [finishIngest] flips them in one transaction. Rows a previous attempt left at a non-active
     * generation (a crash before its flip) are purged here. Then stream [insertChunk] calls; then
     * [finishIngest].
     */
    suspend fun beginIngest(playlistId: String) = gate.withLock {
        val c = connection()
        c.execSQL("BEGIN IMMEDIATE")
        try {
            val active = activeGeneration(c, playlistId)
            for (table in CATALOG_TABLES) {
                c.prepare("DELETE FROM $table WHERE playlist_id = ? AND generation <> ?").use { st ->
                    st.bindText(1, playlistId); st.bindLong(2, active); st.step()
                }
            }
            pendingGeneration[playlistId] = active + 1
            c.execSQL("COMMIT")
        } catch (t: Throwable) {
            c.execSQL("ROLLBACK"); throw t
        }
    }

    /**
     * Inserts one bounded batch of parsed rows in a single transaction (the caller flushes every
     * ~5k entries so the write lock stays short and RAM stays flat). Categories are upserted so a
     * category seen across many chunks is stored once.
     */
    suspend fun insertChunk(
        playlistId: String,
        channels: List<IptvStreamRow>,
        vod: List<IptvStreamRow>,
        series: List<IptvSeriesRow>,
        episodes: List<IptvEpisodeRow>,
        categories: List<Triple<String, String, String>>, // (type, id, name)
    ) = gate.withLock {
        val c = connection()
        c.execSQL("BEGIN IMMEDIATE")
        try {
            // Inside an ingest the chunk belongs to the generation being built; outside one (the
            // Stalker write-through, which never calls beginIngest) it joins the served generation.
            val gen = pendingGeneration[playlistId] ?: activeGeneration(c, playlistId)
            if (channels.isNotEmpty()) c.prepare("INSERT OR REPLACE INTO channels(playlist_id, generation, sid, category_id, name, logo, tvg_id, url, cmd, tv_archive, use_http_tmp_link, use_load_balancing, catchup_type, catchup_source, catchup_days, stream_headers) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)").use { st ->
                for (r in channels) {
                    st.reset()
                    st.bindText(1, playlistId); st.bindLong(2, gen); st.bindLong(3, r.sid.toLong())
                    if (r.categoryId != null) st.bindText(4, r.categoryId) else st.bindNull(4)
                    st.bindText(5, r.name)
                    if (r.logo != null) st.bindText(6, r.logo) else st.bindNull(6)
                    if (r.tvgId != null) st.bindText(7, r.tvgId) else st.bindNull(7)
                    st.bindText(8, r.url)
                    if (r.cmd != null) st.bindText(9, r.cmd) else st.bindNull(9)
                    st.bindLong(10, if (r.hasArchive) 1L else 0L)
                    st.bindLong(11, if (r.useHttpTmpLink) 1L else 0L)
                    st.bindLong(12, if (r.useLoadBalancing) 1L else 0L)
                    bindCatchUp(st, 13, r.catchUp, r.archiveDays)
                    com.nuvio.app.features.iptv.M3uStreamHeaders.encode(r.streamHeaders)?.let { st.bindText(16, it) } ?: st.bindNull(16)
                    st.step()
                }
            }
            if (vod.isNotEmpty()) c.prepare("INSERT OR REPLACE INTO vod(playlist_id, generation, sid, category_id, name, logo, url, ext, cmd) VALUES(?,?,?,?,?,?,?,?,?)").use { st ->
                for (r in vod) {
                    st.reset()
                    st.bindText(1, playlistId); st.bindLong(2, gen); st.bindLong(3, r.sid.toLong())
                    if (r.categoryId != null) st.bindText(4, r.categoryId) else st.bindNull(4)
                    st.bindText(5, r.name)
                    if (r.logo != null) st.bindText(6, r.logo) else st.bindNull(6)
                    st.bindText(7, r.url)
                    if (r.ext != null) st.bindText(8, r.ext) else st.bindNull(8)
                    if (r.cmd != null) st.bindText(9, r.cmd) else st.bindNull(9)
                    st.step()
                }
            }
            if (series.isNotEmpty()) c.prepare("INSERT OR REPLACE INTO series(playlist_id, generation, sid, category_id, name, logo) VALUES(?,?,?,?,?,?)").use { st ->
                for (r in series) {
                    st.reset()
                    st.bindText(1, playlistId); st.bindLong(2, gen); st.bindLong(3, r.sid.toLong())
                    if (r.categoryId != null) st.bindText(4, r.categoryId) else st.bindNull(4)
                    st.bindText(5, r.name)
                    if (r.logo != null) st.bindText(6, r.logo) else st.bindNull(6)
                    st.step()
                }
            }
            if (episodes.isNotEmpty()) c.prepare("INSERT OR REPLACE INTO episodes(playlist_id, generation, series_sid, episode_id, name, season, episode, logo, url, ext, cmd) VALUES(?,?,?,?,?,?,?,?,?,?,?)").use { st ->
                for (r in episodes) {
                    st.reset()
                    st.bindText(1, playlistId); st.bindLong(2, gen); st.bindLong(3, r.seriesSid.toLong()); st.bindText(4, r.episodeId)
                    st.bindText(5, r.name); st.bindLong(6, r.season.toLong()); st.bindLong(7, r.episode.toLong())
                    if (r.logo != null) st.bindText(8, r.logo) else st.bindNull(8)
                    st.bindText(9, r.url)
                    if (r.ext != null) st.bindText(10, r.ext) else st.bindNull(10)
                    if (r.cmd != null) st.bindText(11, r.cmd) else st.bindNull(11)
                    st.step()
                }
            }
            if (categories.isNotEmpty()) c.prepare("INSERT OR REPLACE INTO categories(playlist_id, generation, type, id, name) VALUES(?,?,?,?,?)").use { st ->
                for ((type, id, name) in categories) {
                    st.reset()
                    st.bindText(1, playlistId); st.bindLong(2, gen); st.bindText(3, type); st.bindText(4, id); st.bindText(5, name)
                    st.step()
                }
            }
            c.execSQL("COMMIT")
        } catch (t: Throwable) {
            c.execSQL("ROLLBACK"); throw t
        }
    }

    /**
     * The flip: in ONE transaction, the meta row points readers at the generation this ingest
     * built, every other generation's rows are dropped, and the EPG state derived from the old
     * catalog is reset (it was reset at the START of an ingest before — which briefly showed a
     * guide with no catalog under it). Its presence is still the "ingest complete" signal.
     * [epgUrl] = the M3U `url-tvg`.
     */
    suspend fun finishIngest(playlistId: String, liveCount: Int, vodCount: Int, seriesCount: Int, epgUrl: String? = null, idScheme: Int = 1) = gate.withLock {
        val c = connection()
        c.execSQL("BEGIN IMMEDIATE")
        try {
            val gen = pendingGeneration[playlistId] ?: activeGeneration(c, playlistId)
            c.prepare("INSERT OR REPLACE INTO ingest_meta(playlist_id, built_at, live_count, vod_count, series_count, epg_url, active_generation, id_scheme) VALUES(?,?,?,?,?,?,?,?)").use { st ->
                st.bindText(1, playlistId); st.bindLong(2, now())
                st.bindLong(3, liveCount.toLong()); st.bindLong(4, vodCount.toLong()); st.bindLong(5, seriesCount.toLong())
                if (epgUrl != null) st.bindText(6, epgUrl) else st.bindNull(6)
                st.bindLong(7, gen)
                st.bindLong(8, idScheme.toLong())
                st.step()
            }
            for (table in CATALOG_TABLES) {
                c.prepare("DELETE FROM $table WHERE playlist_id = ? AND generation <> ?").use { st ->
                    st.bindText(1, playlistId); st.bindLong(2, gen); st.step()
                }
            }
            for (table in listOf("epg_programmes", "epg_meta", "epg_channel_fetch")) {
                c.prepare("DELETE FROM $table WHERE playlist_id = ?").use { st -> st.bindText(1, playlistId); st.step() }
            }
            c.execSQL("COMMIT")
            pendingGeneration.remove(playlistId)
        } catch (t: Throwable) {
            c.execSQL("ROLLBACK"); throw t
        }
    }

    // --- EPG (XMLTV) -------------------------------------------------------------

    /** EPG freshness marker — non-null once XMLTV was ingested for this playlist. */
    suspend fun epgMeta(playlistId: String): EpgMeta? = gate.withLock {
        connection().prepare("SELECT built_at, programme_count FROM epg_meta WHERE playlist_id = ?").use { st ->
            st.bindText(1, playlistId)
            if (st.step()) EpgMeta(st.getLong(0), st.getLong(1).toInt()) else null
        }
    }

    /**
     * The distinct, non-blank tvg-ids of a playlist's live channels — the allow-set the XMLTV parse
     * filters programmes against (so a 50-100 MB guide only stores rows for channels we actually have).
     */
    suspend fun distinctTvgIds(playlistId: String): List<String> = gate.withLock {
        connection().prepare("SELECT DISTINCT tvg_id FROM channels WHERE playlist_id = ? AND $GEN AND tvg_id IS NOT NULL AND tvg_id <> ''").use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId)
            val out = ArrayList<String>()
            while (st.step()) if (!st.isNull(0)) out.add(st.getText(0))
            out
        }
    }

    /**
     * Arms a fresh EPG refresh by clearing the SHADOW staging table for a playlist — NOT the live
     * guide. Call once before the streaming [insertEpgChunk] calls; [finishEpg] swaps the shadow into
     * the live table only once the fill completes. A refresh that fails or is cancelled between here
     * and [finishEpg] therefore leaves the previous complete guide serving (the old approach cleared
     * the live rows up front, so any failure left the guide empty until a later refresh succeeded).
     */
    suspend fun beginEpg(playlistId: String) = gate.withLock {
        val c = connection()
        c.execSQL("BEGIN IMMEDIATE")
        try {
            // Drop rows a previously aborted attempt may have staged for this playlist.
            c.prepare("DELETE FROM $EPG_SHADOW WHERE playlist_id = ?").use { st -> st.bindText(1, playlistId); st.step() }
            c.execSQL("COMMIT")
        } catch (t: Throwable) {
            c.execSQL("ROLLBACK"); throw t
        }
    }

    /** Inserts one bounded batch of EPG programmes into the SHADOW (caller flushes every ~5k to keep
     *  RAM flat); [finishEpg] promotes the shadow to the live guide. */
    suspend fun insertEpgChunk(playlistId: String, programmes: List<EpgProgrammeRow>) = gate.withLock {
        if (programmes.isEmpty()) return@withLock
        val c = connection()
        c.execSQL("BEGIN IMMEDIATE")
        try {
            c.prepare("INSERT INTO $EPG_SHADOW(playlist_id, channel_id, start_ms, end_ms, title, desc, has_archive, programme_id) VALUES(?,?,?,?,?,?,?,?)").use { st ->
                for (r in programmes) {
                    st.reset()
                    st.bindText(1, playlistId); st.bindText(2, r.channelId)
                    st.bindLong(3, r.startMs); st.bindLong(4, r.endMs)
                    st.bindText(5, r.title)
                    if (r.desc != null) st.bindText(6, r.desc) else st.bindNull(6)
                    st.bindLong(7, if (r.hasArchive) 1L else 0L)
                    if (r.programmeId != null) st.bindText(8, r.programmeId) else st.bindNull(8)
                    st.step()
                }
            }
            c.execSQL("COMMIT")
        } catch (t: Throwable) {
            c.execSQL("ROLLBACK"); throw t
        }
    }

    /**
     * Atomic per-channel EPG refill: the channel's old rows are DELETEd in the SAME transaction
     * as the new batch's insert, and the (playlist, channel) fetch stamp is written with them —
     * a reader never sees an empty channel mid-refill and a crash leaves the old rows intact.
     * Rows are stored under [channelId] regardless of what their own field says: the refill is
     * per-channel by contract. An empty [programmes] still stamps [fetchedAtMs] so the guide's
     * lazy-fetch gate stops re-asking a channel the provider has no guide for.
     */
    suspend fun refillChannelEpg(
        playlistId: String,
        channelId: String,
        programmes: List<EpgProgrammeRow>,
        fetchedAtMs: Long,
    ) = gate.withLock {
        val c = connection()
        c.execSQL("BEGIN IMMEDIATE")
        try {
            c.prepare("DELETE FROM epg_programmes WHERE playlist_id = ? AND channel_id = ?").use { st ->
                st.bindText(1, playlistId); st.bindText(2, channelId); st.step()
            }
            if (programmes.isNotEmpty()) {
                c.prepare("INSERT INTO epg_programmes(playlist_id, channel_id, start_ms, end_ms, title, desc, has_archive) VALUES(?,?,?,?,?,?,?)").use { st ->
                    for (r in programmes) {
                        st.reset()
                        st.bindText(1, playlistId); st.bindText(2, channelId)
                        st.bindLong(3, r.startMs); st.bindLong(4, r.endMs)
                        st.bindText(5, r.title)
                        if (r.desc != null) st.bindText(6, r.desc) else st.bindNull(6)
                        st.bindLong(7, if (r.hasArchive) 1L else 0L)
                        st.step()
                    }
                }
            }
            c.prepare("INSERT OR REPLACE INTO epg_channel_fetch(playlist_id, channel_id, fetched_at) VALUES(?,?,?)").use { st ->
                st.bindText(1, playlistId); st.bindText(2, channelId); st.bindLong(3, fetchedAtMs)
                st.step()
            }
            c.execSQL("COMMIT")
        } catch (t: Throwable) {
            c.execSQL("ROLLBACK"); throw t
        }
    }

    /** When this channel's EPG was last refilled (null = never — the lazy-fetch gate opens). */
    suspend fun epgChannelFetchedAt(playlistId: String, channelId: String): Long? = gate.withLock {
        connection().prepare("SELECT fetched_at FROM epg_channel_fetch WHERE playlist_id = ? AND channel_id = ?").use { st ->
            st.bindText(1, playlistId); st.bindText(2, channelId)
            if (st.step()) st.getLong(0) else null
        }
    }

    /** Drops programmes that ended before [cutoffMs] — the guide never reads that far back. */
    suspend fun pruneEpg(playlistId: String, cutoffMs: Long) = gate.withLock {
        connection().prepare("DELETE FROM epg_programmes WHERE playlist_id = ? AND end_ms < ?").use { st ->
            st.bindText(1, playlistId); st.bindLong(2, cutoffMs)
            st.step()
        }
    }

    /**
     * Forgets when this playlist's channels were last refilled, WITHOUT touching their rows.
     *
     * The guide-offset setting (fix 2) needs this: stored programmes were corrected under the OLD
     * offset, and the six-hour fetch gate would otherwise keep showing them long after the user
     * changed the setting to fix exactly what they are looking at. Open stamps make the next focus
     * refetch-and-replace per channel; the stale rows stay readable until then.
     */
    suspend fun resetEpgFetchStamps(playlistId: String) = gate.withLock {
        connection().prepare("DELETE FROM epg_channel_fetch WHERE playlist_id = ?").use { st ->
            st.bindText(1, playlistId)
            st.step()
        }
    }

    /**
     * Windowed guide read: programmes overlapping [fromMs, toMs) for one channel, ordered by
     * start, desc truncated to its first 600 chars (SUBSTR runs in SQLite, so a feed's 4KB
     * synopsis never lands in the heap — [epgFullDesc] fetches the whole text on demand).
     * [limit] keeps a corrupt feed from materializing thousands of rows.
     */
    suspend fun epgWindow(
        playlistId: String,
        channelId: String,
        fromMs: Long,
        toMs: Long,
        limit: Int = 200,
    ): List<EpgProgrammeRow> = gate.withLock {
        connection().prepare(
            "SELECT channel_id, start_ms, end_ms, title, SUBSTR(desc, 1, 600), has_archive, programme_id FROM epg_programmes " +
                "WHERE playlist_id = ? AND channel_id = ? AND start_ms < ? AND end_ms > ? ORDER BY start_ms LIMIT ?"
        ).use { st ->
            st.bindText(1, playlistId); st.bindText(2, channelId)
            st.bindLong(3, toMs); st.bindLong(4, fromMs); st.bindLong(5, limit.toLong())
            val out = ArrayList<EpgProgrammeRow>()
            while (st.step()) out.add(
                EpgProgrammeRow(
                    channelId = st.getText(0),
                    startMs = st.getLong(1),
                    endMs = st.getLong(2),
                    title = st.getText(3),
                    desc = if (st.isNull(4)) null else st.getText(4),
                    hasArchive = st.getLong(5) > 0,
                    programmeId = if (st.isNull(6)) null else st.getText(6),
                )
            )
            out
        }
    }

    /** The FULL description of one programme (keyed by its start) — the details sheet's lazy read. */
    suspend fun epgFullDesc(playlistId: String, channelId: String, startMs: Long): String? = gate.withLock {
        connection().prepare(
            "SELECT desc FROM epg_programmes WHERE playlist_id = ? AND channel_id = ? AND start_ms = ? LIMIT 1"
        ).use { st ->
            st.bindText(1, playlistId); st.bindText(2, channelId); st.bindLong(3, startMs)
            if (st.step() && !st.isNull(0)) st.getText(0) else null
        }
    }

    /**
     * Completes an EPG refresh by SWAPPING the staged (shadow) rows into the live guide in ONE
     * transaction, then writing the meta row LAST. A refresh that failed or was cancelled never
     * reaches here, so the previous complete guide keeps serving.
     *
     * [keepPriorIfEmpty] governs a fetch that COMPLETED but produced zero programmes: a real fetch
     * passes true (a bad/empty/truncated body must not blank a good guide), an explicit clear passes
     * false (empty the guide). The throttle (built_at) always advances so an empty provider isn't
     * refetched on every browse; on a kept-prior empty result the meta count reports what is actually
     * live so callers gating on programmeCount stay consistent with [epgAround].
     */
    suspend fun finishEpg(
        playlistId: String,
        programmeCount: Int,
        keepPriorIfEmpty: Boolean = false,
        mapping: EpgMappingWrite? = null,
    ) = gate.withLock {
        val c = connection()
        c.execSQL("BEGIN IMMEDIATE")
        try {
            val swap = programmeCount > 0
            // The channel map rides the same swap: new keys appear exactly when the rows they point
            // at do. An empty fetch that keeps the prior guide keeps the prior map with it.
            if (mapping != null && (swap || !keepPriorIfEmpty)) writeMapping(c, playlistId, mapping)
            if (swap || !keepPriorIfEmpty) {
                // B231: a channel with a fetch stamp owns its rows (Xtream per-channel catch-up history,
                // written by refillChannelEpg). A swap replaces everything else but keeps those rows and
                // their stamps, so the past cells don't blank until a re-focus re-downloads them. An
                // explicit clear (empty + !keepPrior) still empties the whole guide, stamps included.
                val keepOwned = swap
                val owned = "SELECT channel_id FROM epg_channel_fetch WHERE playlist_id = ?"
                c.prepare("DELETE FROM epg_programmes WHERE playlist_id = ?" + if (keepOwned) " AND channel_id NOT IN ($owned)" else "").use { st ->
                    st.bindText(1, playlistId); if (keepOwned) st.bindText(2, playlistId); st.step()
                }
                if (!keepOwned) c.prepare("DELETE FROM epg_channel_fetch WHERE playlist_id = ?").use { st -> st.bindText(1, playlistId); st.step() }
            }
            if (swap) {
                c.prepare(
                    "INSERT INTO epg_programmes(playlist_id, channel_id, start_ms, end_ms, title, desc, has_archive, programme_id) " +
                        "SELECT playlist_id, channel_id, start_ms, end_ms, title, desc, has_archive, programme_id FROM $EPG_SHADOW " +
                        "WHERE playlist_id = ? AND channel_id NOT IN (SELECT channel_id FROM epg_channel_fetch WHERE playlist_id = ?)",
                ).use { st -> st.bindText(1, playlistId); st.bindText(2, playlistId); st.step() }
            }
            // Always clear this playlist's shadow rows (swapped in, or discarded).
            c.prepare("DELETE FROM $EPG_SHADOW WHERE playlist_id = ?").use { st -> st.bindText(1, playlistId); st.step() }
            // Meta LAST — the "ingest complete" signal. On a kept-prior empty result, report the count
            // still live so ensureEpg's `programmeCount > 0` gate matches what epgAround will return.
            val metaCount = if (swap) programmeCount else {
                c.prepare("SELECT COUNT(*) FROM epg_programmes WHERE playlist_id = ?").use { st ->
                    st.bindText(1, playlistId); if (st.step()) st.getLong(0).toInt() else 0
                }
            }
            c.prepare("INSERT OR REPLACE INTO epg_meta(playlist_id, built_at, programme_count) VALUES(?,?,?)").use { st ->
                st.bindText(1, playlistId); st.bindLong(2, now()); st.bindLong(3, metaCount.toLong())
                st.step()
            }
            c.execSQL("COMMIT")
        } catch (t: Throwable) {
            c.execSQL("ROLLBACK"); throw t
        }
    }

    private fun writeMapping(c: SQLiteConnection, playlistId: String, m: EpgMappingWrite) {
        for (table in EPG_MAP_TABLES) {
            c.prepare("DELETE FROM $table WHERE playlist_id = ?").use { st -> st.bindText(1, playlistId); st.step() }
        }
        c.prepare("INSERT OR REPLACE INTO epg_channel_map(playlist_id, sid, guide_key, tier) VALUES(?,?,?,?)").use { st ->
            for ((sid, keyTier) in m.assignments) {
                st.reset()
                st.bindText(1, playlistId); st.bindLong(2, sid.toLong()); st.bindText(3, keyTier.first); st.bindText(4, keyTier.second)
                st.step()
            }
        }
        c.prepare("INSERT OR IGNORE INTO epg_guide_channels(playlist_id, guide_key, guide_id, name, source_idx) VALUES(?,?,?,?,?)").use { st ->
            for (g in m.guideChannels) {
                st.reset()
                st.bindText(1, playlistId); st.bindText(2, g.guideKey); st.bindText(3, g.guideId); st.bindText(4, g.name)
                st.bindLong(5, g.sourceIndex.toLong())
                st.step()
            }
        }
        val k = m.census
        c.prepare("INSERT OR REPLACE INTO epg_census(playlist_id, lineup, eligible, manual, by_id, by_name, fuzzy, sources, sources_failed, built_at) VALUES(?,?,?,?,?,?,?,?,?,?)").use { st ->
            st.bindText(1, playlistId)
            st.bindLong(2, k.lineup.toLong()); st.bindLong(3, k.eligible.toLong()); st.bindLong(4, k.manual.toLong())
            st.bindLong(5, k.byId.toLong()); st.bindLong(6, k.byName.toLong()); st.bindLong(7, k.fuzzy.toLong())
            st.bindLong(8, k.sources.toLong()); st.bindLong(9, k.sourcesFailed.toLong()); st.bindLong(10, k.builtAtMs)
            st.step()
        }
    }

    /** The stored programme key a lineup channel reads (B10), or null when the map has no row for it. */
    suspend fun epgGuideKey(playlistId: String, sid: Int): String? = gate.withLock {
        connection().prepare("SELECT guide_key FROM epg_channel_map WHERE playlist_id = ? AND sid = ?").use { st ->
            st.bindText(1, playlistId); st.bindLong(2, sid.toLong())
            if (st.step()) st.getText(0) else null
        }
    }

    /** The stored key for a guide channel id (a manual pick), highest-priority source first. */
    suspend fun epgGuideKeyForGuideId(playlistId: String, guideId: String): String? = gate.withLock {
        connection().prepare("SELECT guide_key FROM epg_guide_channels WHERE playlist_id = ? AND guide_id = ? ORDER BY source_idx LIMIT 1").use { st ->
            st.bindText(1, playlistId); st.bindText(2, guideId)
            if (st.step()) st.getText(0) else null
        }
    }

    /** Whether this playlist has been matched at least once (a census row exists). */
    suspend fun epgCensus(playlistId: String): EpgCensusRow? = gate.withLock {
        connection().prepare("SELECT lineup, eligible, manual, by_id, by_name, fuzzy, sources, sources_failed, built_at FROM epg_census WHERE playlist_id = ?").use { st ->
            st.bindText(1, playlistId)
            if (!st.step()) null else EpgCensusRow(
                lineup = st.getLong(0).toInt(), eligible = st.getLong(1).toInt(), manual = st.getLong(2).toInt(),
                byId = st.getLong(3).toInt(), byName = st.getLong(4).toInt(), fuzzy = st.getLong(5).toInt(),
                sources = st.getLong(6).toInt(), sourcesFailed = st.getLong(7).toInt(), builtAtMs = st.getLong(8),
            )
        }
    }

    /**
     * The guide channels this playlist's sources offer, for the manual-assign picker (F14): name
     * contains [query] (case-insensitive), priority source first, capped at [limit].
     */
    suspend fun epgGuideChannels(playlistId: String, query: String, limit: Int = 200): List<EpgGuideChannelRow> = gate.withLock {
        val q = "%" + query.trim().lowercase() + "%"
        connection().prepare(
            "SELECT guide_key, guide_id, name, source_idx FROM epg_guide_channels WHERE playlist_id = ? " +
                "AND (lower(name) LIKE ? OR guide_id LIKE ?) ORDER BY source_idx, name LIMIT ?",
        ).use { st ->
            st.bindText(1, playlistId); st.bindText(2, q); st.bindText(3, q); st.bindLong(4, limit.toLong())
            val out = ArrayList<EpgGuideChannelRow>()
            while (st.step()) out.add(EpgGuideChannelRow(st.getText(0), st.getText(1), st.getText(2), st.getLong(3).toInt()))
            out
        }
    }

    /** The live lineup of an M3U / Stalker playlist as (sid, name, tvg-id) — the matcher's input. */
    suspend fun liveLineup(playlistId: String): List<Triple<Int, String, String?>> = gate.withLock {
        connection().prepare("SELECT sid, name, tvg_id FROM channels WHERE playlist_id = ? AND $GEN").use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId)
            val out = ArrayList<Triple<Int, String, String?>>()
            while (st.step()) out.add(Triple(st.getLong(0).toInt(), st.getText(1), if (st.isNull(2)) null else st.getText(2)))
            out
        }
    }

    /**
     * The programmes airing at/after [atMs] for one channel, ordered by start — the caller takes the
     * first (now) + second (next). A tiny bounded read: the covering index makes it a range scan.
     */
    /**
     * Programmes in a time window whose title or description mentions any of [tokens].
     *
     * The provider's own guide, searched in BULK — the counterpart to the EPG mirror's
     * programmesInWindow. Sports matching had no way to ask "which of my channels is showing
     * this match?" of the provider's EPG: the only entry point was per-channel, so the matcher
     * fell back to a network call per channel and had to gate that behind a channel-NAME
     * filter to stay affordable. A channel whose name says nothing useful was therefore never
     * asked, even when this table already knew it was airing the fixture.
     *
     * Bounded by the window (a few hours), so the scan stays small even on a huge panel.
     */
    suspend fun epgSearch(
        playlistId: String,
        tokens: List<String>,
        fromMs: Long,
        toMs: Long,
        limit: Int = 400,
    ): List<EpgProgrammeRow> = gate.withLock {
        if (tokens.isEmpty()) return@withLock emptyList()
        val terms = tokens.take(8).map { "%${it.lowercase()}%" }
        val where = terms.joinToString(" OR ") { "(lower(title) LIKE ? OR lower(coalesce(desc,'')) LIKE ?)" }
        connection().prepare(
            "SELECT channel_id, start_ms, end_ms, title, desc, has_archive FROM epg_programmes " +
                "WHERE playlist_id = ? AND start_ms < ? AND end_ms > ? AND ($where) " +
                "ORDER BY start_ms LIMIT ?"
        ).use { st ->
            var i = 1
            st.bindText(i++, playlistId); st.bindLong(i++, toMs); st.bindLong(i++, fromMs)
            terms.forEach { t -> st.bindText(i++, t); st.bindText(i++, t) }
            st.bindLong(i, limit.toLong())
            val out = ArrayList<EpgProgrammeRow>()
            while (st.step()) out.add(
                EpgProgrammeRow(
                    channelId = st.getText(0),
                    startMs = st.getLong(1),
                    endMs = st.getLong(2),
                    title = st.getText(3),
                    desc = if (st.isNull(4)) null else st.getText(4),
                    hasArchive = st.getLong(5) > 0,
                )
            )
            out
        }
    }

    /**
     * F5 "Shows in the guide": stored programmes in [fromMs, toMs) whose TITLE contains every one of [tokens]
     * (lower-cased words). Title only — a synopsis mentioning a show is not an airing of it. Bounded by [limit];
     * the caller ([com.nuvio.app.features.livetv.GuideProgrammeSearchPolicy]) re-checks the match and groups.
     */
    suspend fun epgTitleSearch(
        playlistId: String,
        tokens: List<String>,
        fromMs: Long,
        toMs: Long,
        limit: Int,
    ): List<EpgProgrammeRow> = gate.withLock {
        if (tokens.isEmpty()) return@withLock emptyList()
        val terms = tokens.take(8).map { "%${it.lowercase()}%" }
        val where = terms.joinToString(" AND ") { "lower(title) LIKE ?" }
        connection().prepare(
            "SELECT channel_id, start_ms, end_ms, title, has_archive FROM epg_programmes " +
                "WHERE playlist_id = ? AND start_ms < ? AND end_ms > ? AND $where ORDER BY start_ms LIMIT ?"
        ).use { st ->
            var i = 1
            st.bindText(i++, playlistId); st.bindLong(i++, toMs); st.bindLong(i++, fromMs)
            terms.forEach { st.bindText(i++, it) }
            st.bindLong(i, limit.toLong())
            val out = ArrayList<EpgProgrammeRow>()
            while (st.step()) out.add(
                EpgProgrammeRow(
                    channelId = st.getText(0),
                    startMs = st.getLong(1),
                    endMs = st.getLong(2),
                    title = st.getText(3),
                    desc = null,
                    hasArchive = st.getLong(4) > 0,
                )
            )
            out
        }
    }

    /**
     * F3 "Has guide": the stored guide keys that still have a programme ending after [nowMs], in one
     * read over the `epg_prune (playlist_id, end_ms)` index. Empty = no stored guide for this partition.
     */
    suspend fun epgKeysWithListings(playlistId: String, nowMs: Long): Set<String> = gate.withLock {
        connection().prepare("SELECT DISTINCT channel_id FROM epg_programmes WHERE playlist_id = ? AND end_ms > ?").use { st ->
            st.bindText(1, playlistId); st.bindLong(2, nowMs)
            val out = HashSet<String>()
            while (st.step()) out.add(st.getText(0))
            out
        }
    }

    /** Every lineup channel's stored guide key for one playlist (sid → key), in one read. */
    suspend fun epgChannelMap(playlistId: String): Map<Int, String> = gate.withLock {
        connection().prepare("SELECT sid, guide_key FROM epg_channel_map WHERE playlist_id = ?").use { st ->
            st.bindText(1, playlistId)
            val out = HashMap<Int, String>()
            while (st.step()) out[st.getLong(0).toInt()] = st.getText(1)
            out
        }
    }

    suspend fun epgAround(playlistId: String, channelId: String, atMs: Long, limit: Int): List<EpgProgrammeRow> = gate.withLock {
        // Grab the currently-airing programme (start <= now < end) plus the upcoming ones. Union keeps
        // it a single indexed pass without pulling the channel's whole day.
        connection().prepare(
            "SELECT channel_id, start_ms, end_ms, title, desc, has_archive FROM epg_programmes " +
                "WHERE playlist_id = ? AND channel_id = ? AND end_ms > ? ORDER BY start_ms LIMIT ?"
        ).use { st ->
            st.bindText(1, playlistId); st.bindText(2, channelId); st.bindLong(3, atMs); st.bindLong(4, limit.toLong())
            val out = ArrayList<EpgProgrammeRow>()
            while (st.step()) out.add(
                EpgProgrammeRow(
                    channelId = st.getText(0),
                    startMs = st.getLong(1),
                    endMs = st.getLong(2),
                    title = st.getText(3),
                    desc = if (st.isNull(4)) null else st.getText(4),
                    hasArchive = st.getLong(5) > 0,
                )
            )
            out
        }
    }

    /**
     * Drops every row for a playlist (used when a playlist is removed, or an M3U account is edited to a
     * new URL) — including the EPG shadow a refresh in flight at that moment had staged, which would
     * otherwise sit on disk until the same id is re-added.
     */
    suspend fun clear(playlistId: String) = gate.withLock {
        val c = connection()
        c.execSQL("BEGIN IMMEDIATE")
        try {
            for (table in listOf("channels", "vod", "series", "episodes", "categories", "ingest_meta", "epg_programmes", "epg_meta", "epg_channel_fetch", EPG_SHADOW) + EPG_MAP_TABLES) {
                c.prepare("DELETE FROM $table WHERE playlist_id = ?").use { st -> st.bindText(1, playlistId); st.step() }
            }
            // A Stalker playlist's XMLTV lane lives in its own partition (see XmltvClient.partitionOf).
            val xmltv = playlistId + XMLTV_PARTITION_SUFFIX
            for (table in listOf("epg_programmes", "epg_meta", EPG_SHADOW) + EPG_MAP_TABLES) {
                c.prepare("DELETE FROM $table WHERE playlist_id = ?").use { st -> st.bindText(1, xmltv); st.step() }
            }
            c.execSQL("COMMIT")
            pendingGeneration.remove(playlistId)
        } catch (t: Throwable) {
            c.execSQL("ROLLBACK"); throw t
        }
    }

    // --- queries (all single indexed SELECTs, pinned to the served generation) ------

    suspend fun categoriesFor(playlistId: String, kind: IptvContentKind): List<IptvCategoryRow> = gate.withLock {
        connection().prepare("SELECT id, name FROM categories WHERE playlist_id = ? AND $GEN AND type = ? ORDER BY name").use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId); st.bindText(3, kind.slug)
            val out = ArrayList<IptvCategoryRow>()
            while (st.step()) out.add(IptvCategoryRow(st.getText(0), st.getText(1)))
            out
        }
    }

    /**
     * Windowed reads (item 5): [limit] rows from [offset], name-ordered — the hub loads a first
     * window and appends on row-end instead of materializing a 10k-row category as one List
     * (which is how "M3U has a DB" still bloated the heap: storage without paging).
     */
    suspend fun pageChannels(playlistId: String, categoryId: String?, offset: Int, limit: Int): List<IptvStreamRow> = gate.withLock {
        pagedStreamRows("channels", playlistId, categoryId, hasExt = false, offset = offset, limit = limit)
    }

    suspend fun pageVod(playlistId: String, categoryId: String?, offset: Int, limit: Int): List<IptvStreamRow> = gate.withLock {
        pagedStreamRows("vod", playlistId, categoryId, hasExt = true, offset = offset, limit = limit)
    }

    suspend fun pageSeries(playlistId: String, categoryId: String?, offset: Int, limit: Int): List<IptvSeriesRow> = gate.withLock {
        val sql = if (categoryId == null)
            "SELECT sid, name, logo, category_id FROM series WHERE playlist_id = ? AND $GEN ORDER BY name, sid LIMIT ? OFFSET ?"
        else
            "SELECT sid, name, logo, category_id FROM series WHERE playlist_id = ? AND $GEN AND category_id = ? ORDER BY name, sid LIMIT ? OFFSET ?"
        connection().prepare(sql).use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId)
            var i = 3
            if (categoryId != null) st.bindText(i++, categoryId)
            st.bindLong(i++, limit.toLong()); st.bindLong(i, offset.toLong())
            val out = ArrayList<IptvSeriesRow>()
            while (st.step()) out.add(
                IptvSeriesRow(
                    sid = st.getLong(0).toInt(),
                    name = st.getText(1),
                    logo = if (st.isNull(2)) null else st.getText(2),
                    categoryId = if (st.isNull(3)) null else st.getText(3),
                )
            )
            out
        }
    }

    private fun pagedStreamRows(table: String, playlistId: String, categoryId: String?, hasExt: Boolean, offset: Int, limit: Int): List<IptvStreamRow> {
        val extCol = if (hasExt) "ext" else "NULL"
        val tvgCol = if (table == "channels") "tvg_id" else "NULL"
        val archiveCol = if (table == "channels") "tv_archive" else "NULL"
        val tmpLinkCol = if (table == "channels") "use_http_tmp_link" else "NULL"
        val lbCol = if (table == "channels") "use_load_balancing" else "NULL"
        val cuTypeCol = if (table == "channels") "catchup_type" else "NULL"
        val cuSourceCol = if (table == "channels") "catchup_source" else "NULL"
        val cuDaysCol = if (table == "channels") "catchup_days" else "NULL"
        val hdrCol = if (table == "channels") "stream_headers" else "NULL"
        val sql = if (categoryId == null)
            "SELECT sid, name, logo, $tvgCol, category_id, url, $extCol, cmd, $archiveCol, $tmpLinkCol, $lbCol, $cuTypeCol, $cuSourceCol, $cuDaysCol, $hdrCol FROM $table WHERE playlist_id = ? AND $GEN ORDER BY name, sid LIMIT ? OFFSET ?"
        else
            "SELECT sid, name, logo, $tvgCol, category_id, url, $extCol, cmd, $archiveCol, $tmpLinkCol, $lbCol, $cuTypeCol, $cuSourceCol, $cuDaysCol, $hdrCol FROM $table WHERE playlist_id = ? AND $GEN AND category_id = ? ORDER BY name, sid LIMIT ? OFFSET ?"
        return connection().prepare(sql).use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId)
            var i = 3
            if (categoryId != null) st.bindText(i++, categoryId)
            st.bindLong(i++, limit.toLong()); st.bindLong(i, offset.toLong())
            val out = ArrayList<IptvStreamRow>()
            while (st.step()) out.add(
                IptvStreamRow(
                    sid = st.getLong(0).toInt(),
                    name = st.getText(1),
                    logo = if (st.isNull(2)) null else st.getText(2),
                    tvgId = if (st.isNull(3)) null else st.getText(3),
                    categoryId = if (st.isNull(4)) null else st.getText(4),
                    url = st.getText(5),
                    ext = if (st.isNull(6)) null else st.getText(6),
                    cmd = if (st.isNull(7)) null else st.getText(7),
                    hasArchive = !st.isNull(8) && st.getLong(8) > 0,
                    useHttpTmpLink = !st.isNull(9) && st.getLong(9) > 0,
                    useLoadBalancing = !st.isNull(10) && st.getLong(10) > 0,
                    catchUp = readCatchUp(st, 11),
                    archiveDays = readArchiveDays(st, 11),
                    streamHeaders = readStreamHeaders(st, 14),
                )
            )
            out
        }
    }

    /**
     * One keyset page of the playlist's live lineup: rows with sid > [afterSid], sid-ascending, at most [limit],
     * every column the channel needs. [com.nuvio.app.features.iptv.IptvStoredLineup] walks the lineup page by page,
     * so it never exists in heap as one list and the gate is released between pages.
     */
    suspend fun channelRowsAfter(playlistId: String, afterSid: Long, limit: Int): List<IptvStreamRow> = gate.withLock {
        fullChannelRows(playlistId, "AND sid > ? ORDER BY sid LIMIT ?") { st, i ->
            st.bindLong(i, afterSid); st.bindLong(i + 1, limit.toLong())
        }
    }

    /**
     * Live channels whose name contains [probe] (SQLite LIKE: ASCII case-insensitive), at most [limit], every column
     * the channel needs — live search's read: it never builds the whole lineup (IptvLiveSearchSourcePolicy).
     */
    suspend fun searchChannelRows(playlistId: String, probe: String, limit: Int): List<IptvStreamRow> = gate.withLock {
        fullChannelRows(playlistId, "AND name LIKE '%' || ? || '%' LIMIT ?") { st, i ->
            st.bindText(i, probe); st.bindLong(i + 1, limit.toLong())
        }
    }

    private fun fullChannelRows(playlistId: String, tail: String, bind: (SQLiteStatement, Int) -> Unit): List<IptvStreamRow> =
        connection().prepare(
            "SELECT sid, name, logo, tvg_id, category_id, url, NULL, cmd, tv_archive, use_http_tmp_link, use_load_balancing, catchup_type, catchup_source, catchup_days, stream_headers FROM channels WHERE playlist_id = ? AND $GEN $tail"
        ).use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId)
            bind(st, 3)
            val out = ArrayList<IptvStreamRow>()
            while (st.step()) out.add(
                IptvStreamRow(
                    sid = st.getLong(0).toInt(),
                    name = st.getText(1),
                    logo = if (st.isNull(2)) null else st.getText(2),
                    tvgId = if (st.isNull(3)) null else st.getText(3),
                    categoryId = if (st.isNull(4)) null else st.getText(4),
                    url = st.getText(5),
                    ext = null,
                    cmd = if (st.isNull(7)) null else st.getText(7),
                    hasArchive = !st.isNull(8) && st.getLong(8) > 0,
                    useHttpTmpLink = !st.isNull(9) && st.getLong(9) > 0,
                    useLoadBalancing = !st.isNull(10) && st.getLong(10) > 0,
                    catchUp = readCatchUp(st, 11),
                    archiveDays = readArchiveDays(st, 11),
                    streamHeaders = readStreamHeaders(st, 14),
                )
            )
            out
        }

    suspend fun channelsFor(playlistId: String, categoryId: String?): List<IptvStreamRow> = gate.withLock {
        streamRows("channels", playlistId, categoryId, hasExt = false)
    }

    suspend fun vodFor(playlistId: String, categoryId: String?): List<IptvStreamRow> = gate.withLock {
        streamRows("vod", playlistId, categoryId, hasExt = true)
    }

    private fun streamRows(table: String, playlistId: String, categoryId: String?, hasExt: Boolean): List<IptvStreamRow> {
        val extCol = if (hasExt) "ext" else "NULL"
        val tvgCol = if (table == "channels") "tvg_id" else "NULL"
        val archiveCol = if (table == "channels") "tv_archive" else "NULL"
        val tmpLinkCol = if (table == "channels") "use_http_tmp_link" else "NULL"
        val lbCol = if (table == "channels") "use_load_balancing" else "NULL"
        val cuTypeCol = if (table == "channels") "catchup_type" else "NULL"
        val cuSourceCol = if (table == "channels") "catchup_source" else "NULL"
        val cuDaysCol = if (table == "channels") "catchup_days" else "NULL"
        val hdrCol = if (table == "channels") "stream_headers" else "NULL"
        val sql = if (categoryId == null)
            "SELECT sid, name, logo, $tvgCol, category_id, url, $extCol, cmd, $archiveCol, $tmpLinkCol, $lbCol, $cuTypeCol, $cuSourceCol, $cuDaysCol, $hdrCol FROM $table WHERE playlist_id = ? AND $GEN ORDER BY name"
        else
            "SELECT sid, name, logo, $tvgCol, category_id, url, $extCol, cmd, $archiveCol, $tmpLinkCol, $lbCol, $cuTypeCol, $cuSourceCol, $cuDaysCol, $hdrCol FROM $table WHERE playlist_id = ? AND $GEN AND category_id = ? ORDER BY name"
        return connection().prepare(sql).use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId)
            if (categoryId != null) st.bindText(3, categoryId)
            val out = ArrayList<IptvStreamRow>()
            while (st.step()) out.add(
                IptvStreamRow(
                    sid = st.getLong(0).toInt(),
                    name = st.getText(1),
                    logo = if (st.isNull(2)) null else st.getText(2),
                    tvgId = if (st.isNull(3)) null else st.getText(3),
                    categoryId = if (st.isNull(4)) null else st.getText(4),
                    url = st.getText(5),
                    ext = if (st.isNull(6)) null else st.getText(6),
                    cmd = if (st.isNull(7)) null else st.getText(7),
                    hasArchive = !st.isNull(8) && st.getLong(8) > 0,
                    useHttpTmpLink = !st.isNull(9) && st.getLong(9) > 0,
                    useLoadBalancing = !st.isNull(10) && st.getLong(10) > 0,
                    catchUp = readCatchUp(st, 11),
                    archiveDays = readArchiveDays(st, 11),
                    streamHeaders = readStreamHeaders(st, 14),
                )
            )
            out
        }
    }

    suspend fun seriesFor(playlistId: String, categoryId: String?): List<IptvSeriesRow> = gate.withLock {
        val sql = if (categoryId == null)
            "SELECT sid, name, logo, category_id FROM series WHERE playlist_id = ? AND $GEN ORDER BY name"
        else
            "SELECT sid, name, logo, category_id FROM series WHERE playlist_id = ? AND $GEN AND category_id = ? ORDER BY name"
        connection().prepare(sql).use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId)
            if (categoryId != null) st.bindText(3, categoryId)
            val out = ArrayList<IptvSeriesRow>()
            while (st.step()) out.add(
                IptvSeriesRow(
                    sid = st.getLong(0).toInt(),
                    name = st.getText(1),
                    logo = if (st.isNull(2)) null else st.getText(2),
                    categoryId = if (st.isNull(3)) null else st.getText(3),
                )
            )
            out
        }
    }

    /** B64 re-key: [limit] channel / movie URLs of the served catalog from [offset] (insertion-agnostic order). */
    suspend fun pageUrls(playlistId: String, table: String, offset: Int, limit: Int): List<String> = gate.withLock {
        require(table == "channels" || table == "vod")
        connection().prepare("SELECT url FROM $table WHERE playlist_id = ? AND $GEN ORDER BY sid LIMIT ? OFFSET ?").use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId); st.bindLong(3, limit.toLong()); st.bindLong(4, offset.toLong())
            val out = ArrayList<String>()
            while (st.step()) out.add(st.getText(0))
            out
        }
    }

    /** B64 re-key: [limit] episodes of the served catalog from [offset], with their series' name. */
    suspend fun pageEpisodeRefs(playlistId: String, offset: Int, limit: Int): List<IptvEpisodeRef> = gate.withLock {
        connection().prepare(
            "SELECT e.url, e.series_sid, e.season, e.episode, COALESCE(s.name, '') FROM episodes e " +
                "LEFT JOIN series s ON s.playlist_id = e.playlist_id AND s.generation = e.generation AND s.sid = e.series_sid " +
                "WHERE e.playlist_id = ? AND e.$GEN ORDER BY e.episode_id LIMIT ? OFFSET ?"
        ).use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId); st.bindLong(3, limit.toLong()); st.bindLong(4, offset.toLong())
            val out = ArrayList<IptvEpisodeRef>()
            while (st.step()) out.add(IptvEpisodeRef(st.getText(0), st.getLong(1).toInt(), st.getLong(2).toInt(), st.getLong(3).toInt(), st.getText(4)))
            out
        }
    }

    /** All episodes of one series, ordered season→episode — backs synthetic get_series_info. */
    suspend fun episodesFor(playlistId: String, seriesSid: Int): List<IptvEpisodeRow> = gate.withLock {
        connection().prepare("SELECT series_sid, episode_id, name, season, episode, logo, url, ext, cmd FROM episodes WHERE playlist_id = ? AND $GEN AND series_sid = ? ORDER BY season, episode").use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId); st.bindLong(3, seriesSid.toLong())
            val out = ArrayList<IptvEpisodeRow>()
            while (st.step()) out.add(
                IptvEpisodeRow(
                    seriesSid = st.getLong(0).toInt(),
                    episodeId = st.getText(1),
                    name = st.getText(2),
                    season = st.getLong(3).toInt(),
                    episode = st.getLong(4).toInt(),
                    logo = if (st.isNull(5)) null else st.getText(5),
                    url = st.getText(6),
                    ext = if (st.isNull(7)) null else st.getText(7),
                    cmd = if (st.isNull(8)) null else st.getText(8),
                )
            )
            out
        }
    }

    /**
     * Replaces one playlist's LIVE lineup + live categories in a single transaction, leaving the
     * VOD/series write-through rows and the EPG untouched — the Stalker mirror path (P6): the
     * whole lineup arrives in one get_all_channels, so it refreshes wholesale, while VOD can only
     * ever accumulate page by page. The ingest_meta row doubles as the lineup freshness marker
     * (Stalker playlists never run the M3U ingest, so there is no collision).
     */
    suspend fun replaceLiveLineup(
        playlistId: String,
        channels: List<IptvStreamRow>,
        categories: List<Pair<String, String>>, // (id, name), type = live
    ) = gate.withLock {
        // B179: every row is stored (a saved id must keep resolving); the count is what the lists will SHOW.
        val shownCount = channels.count { !com.nuvio.app.features.iptv.ChannelSeparatorPolicy.isSeparator(it.name, it.tvgId, it.hasArchive) }
        val c = connection()
        c.execSQL("BEGIN IMMEDIATE")
        try {
            // The Stalker lineup lives at the served generation and is replaced in place — this
            // transaction is already atomic, so no generation flip is needed here.
            val gen = activeGeneration(c, playlistId)
            c.prepare("DELETE FROM channels WHERE playlist_id = ? AND generation = ?").use { st -> st.bindText(1, playlistId); st.bindLong(2, gen); st.step() }
            c.prepare("DELETE FROM categories WHERE playlist_id = ? AND generation = ? AND type = ?").use { st ->
                st.bindText(1, playlistId); st.bindLong(2, gen); st.bindText(3, IptvContentKind.LIVE.slug); st.step()
            }
            c.prepare("INSERT OR REPLACE INTO channels(playlist_id, generation, sid, category_id, name, logo, tvg_id, url, cmd, tv_archive, use_http_tmp_link, use_load_balancing, catchup_type, catchup_source, catchup_days, stream_headers) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)").use { st ->
                for (r in channels) {
                    st.reset()
                    st.bindText(1, playlistId); st.bindLong(2, gen); st.bindLong(3, r.sid.toLong())
                    if (r.categoryId != null) st.bindText(4, r.categoryId) else st.bindNull(4)
                    st.bindText(5, r.name)
                    if (r.logo != null) st.bindText(6, r.logo) else st.bindNull(6)
                    if (r.tvgId != null) st.bindText(7, r.tvgId) else st.bindNull(7)
                    st.bindText(8, r.url)
                    if (r.cmd != null) st.bindText(9, r.cmd) else st.bindNull(9)
                    st.bindLong(10, if (r.hasArchive) 1L else 0L)
                    st.bindLong(11, if (r.useHttpTmpLink) 1L else 0L)
                    st.bindLong(12, if (r.useLoadBalancing) 1L else 0L)
                    bindCatchUp(st, 13, null, r.archiveDays)   // a Stalker row's archive depth rides in catchup_days
                    st.bindNull(16)   // a Stalker channel's headers come from its portal identity, never the row
                    st.step()
                }
            }
            c.prepare("INSERT OR REPLACE INTO categories(playlist_id, generation, type, id, name) VALUES(?,?,?,?,?)").use { st ->
                for ((id, name) in categories) {
                    st.reset()
                    st.bindText(1, playlistId); st.bindLong(2, gen); st.bindText(3, IptvContentKind.LIVE.slug)
                    st.bindText(4, id); st.bindText(5, name)
                    st.step()
                }
            }
            // Freshness marker LAST, inside the same transaction: present+fresh = lineup usable.
            // active_generation is written back explicitly — INSERT OR REPLACE would otherwise reset it.
            c.prepare("INSERT OR REPLACE INTO ingest_meta(playlist_id, built_at, live_count, vod_count, series_count, epg_url, active_generation) VALUES(?,?,?,0,0,NULL,?)").use { st ->
                st.bindText(1, playlistId); st.bindLong(2, now()); st.bindLong(3, shownCount.toLong()); st.bindLong(4, gen)
                st.step()
            }
            c.execSQL("COMMIT")
        } catch (t: Throwable) {
            c.execSQL("ROLLBACK"); throw t
        }
    }

    /** One episode's stored stream URL (+ ext) by its string id — for building the play stream. */
    suspend fun episodeUrl(playlistId: String, episodeId: String): Pair<String, String?>? = gate.withLock {
        connection().prepare("SELECT url, ext FROM episodes WHERE playlist_id = ? AND $GEN AND episode_id = ?").use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId); st.bindText(3, episodeId)
            if (st.step()) st.getText(0) to (if (st.isNull(1)) null else st.getText(1)) else null
        }
    }

    /** The single series row for a sid (series-name lookup when building meta). */
    suspend fun seriesRow(playlistId: String, seriesSid: Int): IptvSeriesRow? = gate.withLock {
        connection().prepare("SELECT sid, name, logo, category_id FROM series WHERE playlist_id = ? AND $GEN AND sid = ?").use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId); st.bindLong(3, seriesSid.toLong())
            if (st.step()) IptvSeriesRow(
                sid = st.getLong(0).toInt(),
                name = st.getText(1),
                logo = if (st.isNull(2)) null else st.getText(2),
                categoryId = if (st.isNull(3)) null else st.getText(3),
            ) else null
        }
    }

    /** A single VOD row by sid — rebuilds a movie's stream URL (or Stalker cmd) after a cold launch. */
    suspend fun vodRow(playlistId: String, sid: Int): IptvStreamRow? = gate.withLock {
        connection().prepare("SELECT sid, name, logo, NULL, category_id, url, ext, cmd FROM vod WHERE playlist_id = ? AND $GEN AND sid = ?").use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId); st.bindLong(3, sid.toLong())
            if (st.step()) IptvStreamRow(
                sid = st.getLong(0).toInt(),
                name = st.getText(1),
                logo = if (st.isNull(2)) null else st.getText(2),
                tvgId = null,
                categoryId = if (st.isNull(4)) null else st.getText(4),
                url = st.getText(5),
                ext = if (st.isNull(6)) null else st.getText(6),
                cmd = if (st.isNull(7)) null else st.getText(7),
            ) else null
        }
    }

    /** A single channel row by sid — rebuilds a favorited channel's URL (or Stalker cmd) after a cold launch. */
    suspend fun channelRow(playlistId: String, sid: Int): IptvStreamRow? = gate.withLock {
        connection().prepare("SELECT sid, name, logo, tvg_id, category_id, url, NULL, cmd, tv_archive, use_http_tmp_link, use_load_balancing, catchup_type, catchup_source, catchup_days, stream_headers FROM channels WHERE playlist_id = ? AND $GEN AND sid = ?").use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId); st.bindLong(3, sid.toLong())
            if (st.step()) IptvStreamRow(
                sid = st.getLong(0).toInt(),
                name = st.getText(1),
                logo = if (st.isNull(2)) null else st.getText(2),
                tvgId = if (st.isNull(3)) null else st.getText(3),
                categoryId = if (st.isNull(4)) null else st.getText(4),
                url = st.getText(5),
                ext = null,
                cmd = if (st.isNull(7)) null else st.getText(7),
                hasArchive = !st.isNull(8) && st.getLong(8) > 0,
                useHttpTmpLink = !st.isNull(9) && st.getLong(9) > 0,
                useLoadBalancing = !st.isNull(10) && st.getLong(10) > 0,
                catchUp = readCatchUp(st, 11),
                    archiveDays = readArchiveDays(st, 11),
                streamHeaders = readStreamHeaders(st, 14),
            ) else null
        }
    }

    /** Stream id -> archive days for the playlist's M3U channels that carry catch-up (the guide's history depth). */
    suspend fun liveCatchUpDays(playlistId: String): Map<Int, Int> = gate.withLock {
        connection().prepare("SELECT sid, catchup_days FROM channels WHERE playlist_id = ? AND $GEN AND catchup_type IS NOT NULL").use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId)
            val out = HashMap<Int, Int>()
            while (st.step()) out[st.getLong(0).toInt()] = if (st.isNull(1)) 1 else st.getLong(1).toInt().coerceAtLeast(1)
            out
        }
    }

    private fun bindCatchUp(st: SQLiteStatement, index: Int, info: M3uCatchUpInfo?, archiveDays: Int = 0) {
        if (info == null) {
            st.bindNull(index); st.bindNull(index + 1)
            if (archiveDays > 0) st.bindLong(index + 2, archiveDays.toLong()) else st.bindNull(index + 2)
        } else {
            st.bindText(index, info.type.name)
            if (info.source != null) st.bindText(index + 1, info.source) else st.bindNull(index + 1)
            st.bindLong(index + 2, info.days.toLong())
        }
    }

    /** A stored triple back to its settings; an unknown type (a future dialect) or none at all reads as no catch-up. */
    /** A Stalker channel's archive depth: `catchup_days` with no `catchup_type` (an M3U row has a type, and its days live in [M3uCatchUpInfo]). */
    private fun readArchiveDays(st: SQLiteStatement, index: Int): Int =
        if (st.isNull(index) && !st.isNull(index + 2)) st.getLong(index + 2).toInt().coerceAtLeast(0) else 0

    private fun readStreamHeaders(st: SQLiteStatement, index: Int): Map<String, String> =
        if (st.isNull(index)) emptyMap() else com.nuvio.app.features.iptv.M3uStreamHeaders.decode(st.getText(index))

    private fun readCatchUp(st: SQLiteStatement, index: Int): M3uCatchUpInfo? {
        if (st.isNull(index)) return null
        val type = M3uCatchUpType.entries.firstOrNull { it.name == st.getText(index) } ?: return null
        val source = if (st.isNull(index + 1)) null else st.getText(index + 1)
        val days = if (st.isNull(index + 2)) 1 else st.getLong(index + 2).toInt().coerceAtLeast(1)
        return M3uCatchUpInfo(type, source, days)
    }

    /** Substring name search within one playlist + kind — backs the IPTV rows in Search. */
    suspend fun searchByName(playlistId: String, kind: IptvContentKind, query: String, limit: Int): List<IptvStreamRow> = gate.withLock {
        when (kind) {
            IptvContentKind.LIVE -> searchStreams("channels", playlistId, query, limit, hasExt = false, hasTvg = true)
            IptvContentKind.VOD -> searchStreams("vod", playlistId, query, limit, hasExt = true, hasTvg = false)
            IptvContentKind.SERIES -> searchSeries(playlistId, query, limit)
        }
    }

    private fun searchStreams(table: String, playlistId: String, query: String, limit: Int, hasExt: Boolean, hasTvg: Boolean): List<IptvStreamRow> {
        val extCol = if (hasExt) "ext" else "NULL"
        val tvgCol = if (hasTvg) "tvg_id" else "NULL"
        return connection().prepare(
            "SELECT sid, name, logo, $tvgCol, category_id, url, $extCol FROM $table WHERE playlist_id = ? AND $GEN AND name LIKE '%' || ? || '%' LIMIT ?"
        ).use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId); st.bindText(3, query); st.bindLong(4, limit.toLong())
            val out = ArrayList<IptvStreamRow>()
            while (st.step()) out.add(
                IptvStreamRow(
                    sid = st.getLong(0).toInt(),
                    name = st.getText(1),
                    logo = if (st.isNull(2)) null else st.getText(2),
                    tvgId = if (st.isNull(3)) null else st.getText(3),
                    categoryId = if (st.isNull(4)) null else st.getText(4),
                    url = st.getText(5),
                    ext = if (st.isNull(6)) null else st.getText(6),
                )
            )
            out
        }
    }

    /** Series search returns stream rows with the series sid so callers register + link them. */
    private fun searchSeries(playlistId: String, query: String, limit: Int): List<IptvStreamRow> =
        connection().prepare("SELECT sid, name, logo, category_id FROM series WHERE playlist_id = ? AND $GEN AND name LIKE '%' || ? || '%' LIMIT ?").use { st ->
            st.bindText(1, playlistId); st.bindText(2, playlistId); st.bindText(3, query); st.bindLong(4, limit.toLong())
            val out = ArrayList<IptvStreamRow>()
            while (st.step()) out.add(
                IptvStreamRow(
                    sid = st.getLong(0).toInt(),
                    name = st.getText(1),
                    logo = if (st.isNull(2)) null else st.getText(2),
                    tvgId = null,
                    categoryId = if (st.isNull(3)) null else st.getText(3),
                    url = "",
                    ext = null,
                )
            )
            out
        }
}
