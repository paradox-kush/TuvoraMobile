package com.nuvio.app.features.iptv.overlay

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.nuvio.app.core.db.DbGate

/**
 * On-disk store for the IPTV personalization overlay — the durable hide / pin / reorder / custom-group
 * edits, keyed on the canon-v1 identity so they survive a catalog rebuild and match the ids the website
 * wrote. Profile-scoped (the catalog is cross-profile shared, personalization is per-profile). Sparse:
 * only edited entities have rows. Every row carries `updated_at` (client LWW clock) + `deleted`
 * (tombstone) so the delta sync ([IptvOverlaySyncAdapter]) layers on without a schema change; local
 * reads ignore `deleted = 1`.
 *
 * Same idioms as [com.nuvio.app.features.iptv.match.XtreamMatchIndex]: one lazily-opened connection,
 * Gate-guarded (off the caller thread, see DbGate), WAL + synchronous=NORMAL (a torn write at worst loses an edit the next sync re-pulls).
 */
internal object IptvOverlayStore {

    internal val gate = DbGate("iptv_overlay")
    private var conn: SQLiteConnection? = null

    private fun connection(): SQLiteConnection = conn ?: OverlayDbDriver.openConnection().also {
        runCatching {
            it.prepare("PRAGMA journal_mode = WAL").use { st -> st.step() }
            it.execSQL("PRAGMA synchronous = NORMAL")
        }
        it.execSQL(
            "CREATE TABLE IF NOT EXISTS channel_overlay(profile_id INTEGER NOT NULL, entity_id TEXT NOT NULL, " +
                "playlist_id TEXT, hidden INTEGER NOT NULL DEFAULT 0, pinned INTEGER NOT NULL DEFAULT 0, " +
                "position INTEGER, rename TEXT, updated_at INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, " +
                "dirty INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(profile_id, entity_id)) WITHOUT ROWID",
        )
        it.execSQL("CREATE INDEX IF NOT EXISTS channel_overlay_pl ON channel_overlay(profile_id, playlist_id)")
        it.execSQL(
            "CREATE TABLE IF NOT EXISTS category_overlay(profile_id INTEGER NOT NULL, playlist_id TEXT NOT NULL, " +
                "content_type TEXT NOT NULL, category_key TEXT NOT NULL, hidden INTEGER NOT NULL DEFAULT 0, " +
                "pinned INTEGER NOT NULL DEFAULT 0, position INTEGER, rename TEXT, updated_at INTEGER NOT NULL DEFAULT 0, " +
                "deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(profile_id, playlist_id, content_type, category_key)) WITHOUT ROWID",
        )
        it.execSQL(
            "CREATE TABLE IF NOT EXISTS custom_group(profile_id INTEGER NOT NULL, group_id TEXT NOT NULL, " +
                "playlist_id TEXT, content_type TEXT NOT NULL, name TEXT NOT NULL, position INTEGER NOT NULL DEFAULT 0, " +
                "updated_at INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY(profile_id, group_id)) WITHOUT ROWID",
        )
        it.execSQL(
            "CREATE TABLE IF NOT EXISTS custom_group_member(profile_id INTEGER NOT NULL, group_id TEXT NOT NULL, " +
                "entity_id TEXT NOT NULL, position INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL DEFAULT 0, " +
                "deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(profile_id, group_id, entity_id)) WITHOUT ROWID",
        )
        // F14 (lane G): the user's manual guide-channel pick per channel. Synced as overlay kind "epg"
        // (okey = entity id, value {"guide_id","guide_name"}) — a NEW kind, so older clients skip it
        // and no backend schema change is needed. Same dirty/tombstone/LWW discipline as the rest.
        it.execSQL(
            "CREATE TABLE IF NOT EXISTS epg_override(profile_id INTEGER NOT NULL, entity_id TEXT NOT NULL, " +
                "playlist_id TEXT, guide_id TEXT, guide_name TEXT, updated_at INTEGER NOT NULL DEFAULT 0, " +
                "deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(profile_id, entity_id)) WITHOUT ROWID",
        )
        // F32/F3: the Live TV sort modes + quick filters, one row per profile+scope. Synced as overlay
        // kind "sort" (okey = scope, value = ChannelOrderPolicy.encode) — a NEW kind like "epg", so
        // older clients and the website skip it and no backend schema change is needed.
        it.execSQL(
            "CREATE TABLE IF NOT EXISTS list_prefs(profile_id INTEGER NOT NULL, scope TEXT NOT NULL, value TEXT NOT NULL, " +
                "updated_at INTEGER NOT NULL DEFAULT 0, deleted INTEGER NOT NULL DEFAULT 0, dirty INTEGER NOT NULL DEFAULT 0, " +
                "PRIMARY KEY(profile_id, scope)) WITHOUT ROWID",
        )
        it.execSQL(
            "CREATE TABLE IF NOT EXISTS overlay_cursor(profile_id INTEGER NOT NULL PRIMARY KEY, cursor INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID",
        )
        // v2: `dirty` marks locally-edited rows still to be pushed, so a push sends only the delta —
        // not the whole overlay set on every edit (the 2026-09-19 write-amplification incident). For
        // DBs created at v1 without the column, add it (existing rows default dirty=0: they were
        // already force-pushed by the old full-set path, so nothing to re-send).
        val ver = it.prepare("PRAGMA user_version").use { st -> if (st.step()) st.getLong(0) else 0L }
        if (ver < 2) {
            for (t in listOf("channel_overlay", "category_overlay", "custom_group", "custom_group_member")) {
                runCatching { it.execSQL("ALTER TABLE $t ADD COLUMN dirty INTEGER NOT NULL DEFAULT 0") }
            }
            it.execSQL("PRAGMA user_version = 2")
        }
        conn = it
    }

    // ---- delta-sync cursor + remote apply (used by IptvOverlaySyncAdapter) ------------------------

    suspend fun getCursor(profileId: Int): Long = gate.withLock {
        connection().prepare("SELECT cursor FROM overlay_cursor WHERE profile_id = ?").use { st ->
            st.bindLong(1, profileId.toLong()); if (st.step()) st.getLong(0) else 0L
        }
    }

    suspend fun setCursor(profileId: Int, cursor: Long): Unit = gate.withLock {
        connection().prepare("INSERT INTO overlay_cursor(profile_id, cursor) VALUES(?,?) ON CONFLICT(profile_id) DO UPDATE SET cursor=excluded.cursor").use { st ->
            st.bindLong(1, profileId.toLong()); st.bindLong(2, cursor); st.step()
        }
    }

    /** Apply a pulled channel event (deleted = the event was a 'delete'). Overwrites (LWW handled by the server order). */
    suspend fun applyRemoteChannel(profileId: Int, entityId: String, playlistId: String?, o: ChannelOverlay, updatedAt: Long, deleted: Boolean): Unit = gate.withLock {
        connection().prepare(
            "INSERT INTO channel_overlay(profile_id, entity_id, playlist_id, hidden, pinned, position, rename, updated_at, deleted) " +
                "VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(profile_id, entity_id) DO UPDATE SET playlist_id=excluded.playlist_id, " +
                "hidden=excluded.hidden, pinned=excluded.pinned, position=excluded.position, rename=excluded.rename, " +
                "updated_at=excluded.updated_at, deleted=excluded.deleted, dirty=0 WHERE excluded.updated_at >= channel_overlay.updated_at",
        ).use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, entityId)
            if (playlistId != null) st.bindText(3, playlistId) else st.bindNull(3)
            st.bindLong(4, if (o.hidden) 1 else 0); st.bindLong(5, if (o.pinned) 1 else 0)
            if (o.position != null) st.bindLong(6, o.position.toLong()) else st.bindNull(6)
            if (o.rename != null) st.bindText(7, o.rename) else st.bindNull(7)
            st.bindLong(8, updatedAt); st.bindLong(9, if (deleted) 1 else 0)
            st.step()
        }
    }

    suspend fun applyRemoteCategory(profileId: Int, playlistId: String, contentType: String, categoryKey: String, o: CategoryOverlay, updatedAt: Long, deleted: Boolean): Unit = gate.withLock {
        connection().prepare(
            "INSERT INTO category_overlay(profile_id, playlist_id, content_type, category_key, hidden, pinned, position, rename, updated_at, deleted) " +
                "VALUES(?,?,?,?,?,?,?,?,?,?) ON CONFLICT(profile_id, playlist_id, content_type, category_key) DO UPDATE SET " +
                "hidden=excluded.hidden, pinned=excluded.pinned, position=excluded.position, rename=excluded.rename, " +
                "updated_at=excluded.updated_at, deleted=excluded.deleted, dirty=0 WHERE excluded.updated_at >= category_overlay.updated_at",
        ).use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, playlistId); st.bindText(3, contentType); st.bindText(4, categoryKey)
            st.bindLong(5, if (o.hidden) 1 else 0); st.bindLong(6, if (o.pinned) 1 else 0)
            if (o.position != null) st.bindLong(7, o.position.toLong()) else st.bindNull(7)
            if (o.rename != null) st.bindText(8, o.rename) else st.bindNull(8)
            st.bindLong(9, updatedAt); st.bindLong(10, if (deleted) 1 else 0)
            st.step()
        }
    }

    suspend fun applyRemoteGroup(profileId: Int, groupId: String, playlistId: String?, contentType: String, name: String, position: Int, updatedAt: Long, deleted: Boolean): Unit = gate.withLock {
        connection().prepare(
            "INSERT INTO custom_group(profile_id, group_id, playlist_id, content_type, name, position, updated_at, deleted) " +
                "VALUES(?,?,?,?,?,?,?,?) ON CONFLICT(profile_id, group_id) DO UPDATE SET playlist_id=excluded.playlist_id, " +
                "content_type=excluded.content_type, name=excluded.name, position=excluded.position, updated_at=excluded.updated_at, deleted=excluded.deleted, dirty=0 WHERE excluded.updated_at >= custom_group.updated_at",
        ).use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, groupId)
            if (playlistId != null) st.bindText(3, playlistId) else st.bindNull(3)
            st.bindText(4, contentType); st.bindText(5, name); st.bindLong(6, position.toLong()); st.bindLong(7, updatedAt); st.bindLong(8, if (deleted) 1 else 0)
            st.step()
        }
    }

    suspend fun applyRemoteMember(profileId: Int, groupId: String, entityId: String, position: Int, updatedAt: Long, deleted: Boolean): Unit = gate.withLock {
        connection().prepare(
            "INSERT INTO custom_group_member(profile_id, group_id, entity_id, position, updated_at, deleted) VALUES(?,?,?,?,?,?) " +
                "ON CONFLICT(profile_id, group_id, entity_id) DO UPDATE SET position=excluded.position, updated_at=excluded.updated_at, deleted=excluded.deleted, dirty=0 WHERE excluded.updated_at >= custom_group_member.updated_at",
        ).use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, groupId); st.bindText(3, entityId); st.bindLong(4, position.toLong()); st.bindLong(5, updatedAt); st.bindLong(6, if (deleted) 1 else 0)
            st.step()
        }
    }

    /** Apply a pulled "epg" event (F14). LWW-guarded like every other kind. */
    suspend fun applyRemoteEpg(profileId: Int, entityId: String, playlistId: String?, guideId: String?, guideName: String?, updatedAt: Long, deleted: Boolean): Unit = gate.withLock {
        connection().prepare(
            "INSERT INTO epg_override(profile_id, entity_id, playlist_id, guide_id, guide_name, updated_at, deleted) VALUES(?,?,?,?,?,?,?) " +
                "ON CONFLICT(profile_id, entity_id) DO UPDATE SET playlist_id=excluded.playlist_id, guide_id=excluded.guide_id, " +
                "guide_name=excluded.guide_name, updated_at=excluded.updated_at, deleted=excluded.deleted, dirty=0 " +
                "WHERE excluded.updated_at >= epg_override.updated_at",
        ).use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, entityId)
            if (playlistId != null) st.bindText(3, playlistId) else st.bindNull(3)
            if (guideId != null) st.bindText(4, guideId) else st.bindNull(4)
            if (guideName != null) st.bindText(5, guideName) else st.bindNull(5)
            st.bindLong(6, updatedAt); st.bindLong(7, if (deleted || guideId.isNullOrBlank()) 1 else 0)
            st.step()
        }
    }

    /**
     * Apply a pulled "sort" event (F32). LWW-guarded: an older event never beats a newer local choice,
     * and a pulled row is never dirty (it came from the server).
     */
    suspend fun applyRemoteListPrefs(profileId: Int, scope: String, valueJson: String, updatedAt: Long, deleted: Boolean): Unit = gate.withLock {
        connection().prepare(
            "INSERT INTO list_prefs(profile_id, scope, value, updated_at, deleted) VALUES(?,?,?,?,?) " +
                "ON CONFLICT(profile_id, scope) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at, " +
                "deleted=excluded.deleted, dirty=0 WHERE excluded.updated_at >= list_prefs.updated_at",
        ).use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, scope); st.bindText(3, valueJson)
            st.bindLong(4, updatedAt); st.bindLong(5, if (deleted) 1 else 0)
            st.step()
        }
    }

    /** A local sort/filter choice (F32/F3): stored dirty, so the next push carries it. */
    suspend fun setListPrefs(profileId: Int, scope: String, prefs: LiveListPrefs, updatedAt: Long): Unit = gate.withLock {
        connection().prepare(
            "INSERT INTO list_prefs(profile_id, scope, value, updated_at, deleted, dirty) VALUES(?,?,?,?,0,1) " +
                "ON CONFLICT(profile_id, scope) DO UPDATE SET value=excluded.value, updated_at=excluded.updated_at, deleted=0, dirty=1",
        ).use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, scope); st.bindText(3, ChannelOrderPolicy.encode(prefs))
            st.bindLong(4, updatedAt)
            st.step()
        }
    }

    /** A local manual guide pick (F14); a null [guideId] clears it (tombstone, pushed as a delete). */
    suspend fun setEpgOverride(profileId: Int, entityId: String, playlistId: String?, guideId: String?, guideName: String?, updatedAt: Long): Unit = gate.withLock {
        connection().prepare(
            "INSERT INTO epg_override(profile_id, entity_id, playlist_id, guide_id, guide_name, updated_at, deleted, dirty) VALUES(?,?,?,?,?,?,?,1) " +
                "ON CONFLICT(profile_id, entity_id) DO UPDATE SET playlist_id=excluded.playlist_id, guide_id=excluded.guide_id, " +
                "guide_name=excluded.guide_name, updated_at=excluded.updated_at, deleted=excluded.deleted, dirty=1",
        ).use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, entityId)
            if (playlistId != null) st.bindText(3, playlistId) else st.bindNull(3)
            if (guideId != null) st.bindText(4, guideId) else st.bindNull(4)
            if (guideName != null) st.bindText(5, guideName) else st.bindNull(5)
            st.bindLong(6, updatedAt); st.bindLong(7, if (guideId.isNullOrBlank()) 1 else 0)
            st.step()
        }
    }

    /** One profile's manual guide picks for a playlist: entity id -> guide channel id (F14). */
    suspend fun epgOverrides(profileId: Int, playlistId: String): Map<String, String> = gate.withLock {
        connection().prepare("SELECT entity_id, guide_id FROM epg_override WHERE profile_id = ? AND playlist_id = ? AND deleted = 0 AND guide_id IS NOT NULL").use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, playlistId)
            val out = HashMap<String, String>()
            while (st.step()) out[st.getText(0)] = st.getText(1)
            out
        }
    }

    /** Every (entity id, guide id) pick ANY profile on this device made for a playlist (guide ids are what the ingest keeps). */
    suspend fun epgOverridePicks(playlistId: String): List<Pair<String, String>> = gate.withLock {
        connection().prepare("SELECT entity_id, guide_id FROM epg_override WHERE playlist_id = ? AND deleted = 0 AND guide_id IS NOT NULL").use { st ->
            st.bindText(1, playlistId)
            val out = ArrayList<Pair<String, String>>()
            while (st.step()) out.add(st.getText(0) to st.getText(1))
            out
        }
    }

    /**
     * Every guide id ANY profile on this device picked for a playlist — the ingest keeps those
     * channels' programmes (the guide store is shared across profiles; the pick is per profile).
     */
    suspend fun epgOverrideGuideIds(playlistId: String): Set<String> = gate.withLock {
        connection().prepare("SELECT DISTINCT guide_id FROM epg_override WHERE playlist_id = ? AND deleted = 0 AND guide_id IS NOT NULL").use { st ->
            st.bindText(1, playlistId)
            val out = HashSet<String>()
            while (st.step()) out.add(st.getText(0))
            out
        }
    }

    /**
     * Rows the local device still owes the server: only rows dirtied since the last successful push
     * (each edit sets dirty=1; [markChannelsPushed] clears it on ack). This is the delta — pushing
     * every row for the profile on each edit is what caused the 2026-09-19 write-amplification.
     */
    suspend fun rowsForPush(profileId: Int): List<OverlayPushRow> = gate.withLock {
        val c = connection()
        val out = ArrayList<OverlayPushRow>()
        c.prepare("SELECT entity_id, playlist_id, hidden, pinned, position, rename, updated_at, deleted FROM channel_overlay WHERE profile_id = ? AND dirty = 1").use { st ->
            st.bindLong(1, profileId.toLong())
            while (st.step()) {
                val v = buildString {
                    append("{\"hidden\":").append(st.getLong(2) != 0L)
                    append(",\"pinned\":").append(st.getLong(3) != 0L)
                    if (!st.isNull(4)) append(",\"position\":").append(st.getLong(4))
                    if (!st.isNull(5)) append(",\"rename\":").append(jsonStr(st.getText(5)))
                    append("}")
                }
                out.add(OverlayPushRow("channel", st.getText(0), if (st.isNull(1)) null else st.getText(1), v, st.getLong(6), st.getLong(7) != 0L))
            }
        }
        // Category edits made on this device (F02 "Hide group"): same delta, in the website's value
        // shape, which carries the content type the server's category row needs.
        c.prepare("SELECT category_key, playlist_id, content_type, hidden, pinned, position, rename, updated_at, deleted FROM category_overlay WHERE profile_id = ? AND dirty = 1").use { st ->
            st.bindLong(1, profileId.toLong())
            while (st.step()) {
                val v = buildString {
                    append("{\"content_type\":").append(jsonStr(st.getText(2)))
                    append(",\"hidden\":").append(st.getLong(3) != 0L)
                    append(",\"pinned\":").append(st.getLong(4) != 0L)
                    if (!st.isNull(5)) append(",\"position\":").append(st.getLong(5))
                    if (!st.isNull(6)) append(",\"rename\":").append(jsonStr(st.getText(6)))
                    append("}")
                }
                out.add(OverlayPushRow("category", st.getText(0), st.getText(1), v, st.getLong(7), st.getLong(8) != 0L))
            }
        }
        // F14 manual guide picks: same delta discipline (dirty rows only).
        c.prepare("SELECT entity_id, playlist_id, guide_id, guide_name, updated_at, deleted FROM epg_override WHERE profile_id = ? AND dirty = 1").use { st ->
            st.bindLong(1, profileId.toLong())
            while (st.step()) {
                val v = buildString {
                    append("{")
                    if (!st.isNull(2)) append("\"guide_id\":").append(jsonStr(st.getText(2)))
                    if (!st.isNull(3)) append(if (st.isNull(2)) "" else ",").append("\"guide_name\":").append(jsonStr(st.getText(3)))
                    append("}")
                }
                out.add(OverlayPushRow(EPG_KIND, st.getText(0), if (st.isNull(1)) null else st.getText(1), v, st.getLong(4), st.getLong(5) != 0L))
            }
        }
        // F32/F3 sort + filter choice: same delta discipline (dirty rows only).
        c.prepare("SELECT scope, value, updated_at, deleted FROM list_prefs WHERE profile_id = ? AND dirty = 1").use { st ->
            st.bindLong(1, profileId.toLong())
            while (st.step()) {
                out.add(OverlayPushRow(ChannelOrderPolicy.SORT_KIND, st.getText(0), null, st.getText(1), st.getLong(2), st.getLong(3) != 0L))
            }
        }
        out
    }

    /** Overlay kind of a manual guide pick (F14). */
    const val EPG_KIND = "epg"

    /**
     * Clear the dirty flag for exactly the channel and category rows the server just acked — matched by entity_id
     * AND the pushed updated_at, so a row edited again *during* the push (newer updated_at) stays
     * dirty and is re-sent next time instead of being silently dropped.
     */
    suspend fun markChannelsPushed(profileId: Int, rows: List<OverlayPushRow>): Unit = gate.withLock {
        if (rows.isEmpty()) return@withLock
        val c = connection()
        c.prepare("UPDATE channel_overlay SET dirty = 0 WHERE profile_id = ? AND entity_id = ? AND updated_at = ? AND dirty = 1").use { st ->
            for (r in rows) {
                if (r.kind != "channel") continue
                st.reset()
                st.bindLong(1, profileId.toLong()); st.bindText(2, r.okey); st.bindLong(3, r.updatedAt)
                st.step()
            }
        }
        c.prepare("UPDATE category_overlay SET dirty = 0 WHERE profile_id = ? AND category_key = ? AND updated_at = ? AND dirty = 1").use { st ->
            for (r in rows) {
                if (r.kind != "category") continue
                st.reset()
                st.bindLong(1, profileId.toLong()); st.bindText(2, r.okey); st.bindLong(3, r.updatedAt)
                st.step()
            }
        }
        c.prepare("UPDATE epg_override SET dirty = 0 WHERE profile_id = ? AND entity_id = ? AND updated_at = ? AND dirty = 1").use { st ->
            for (r in rows) {
                if (r.kind != EPG_KIND) continue
                st.reset()
                st.bindLong(1, profileId.toLong()); st.bindText(2, r.okey); st.bindLong(3, r.updatedAt)
                st.step()
            }
        }
        c.prepare("UPDATE list_prefs SET dirty = 0 WHERE profile_id = ? AND scope = ? AND updated_at = ? AND dirty = 1").use { st ->
            for (r in rows) {
                if (r.kind != ChannelOrderPolicy.SORT_KIND) continue
                st.reset()
                st.bindLong(1, profileId.toLong()); st.bindText(2, r.okey); st.bindLong(3, r.updatedAt)
                st.step()
            }
        }
    }

    private fun jsonStr(s: String): String {
        val sb = StringBuilder("\"")
        for (ch in s) when (ch) {
            '"' -> sb.append("\\\""); '\\' -> sb.append("\\\\"); '\n' -> sb.append("\\n"); '\r' -> sb.append("\\r"); '\t' -> sb.append("\\t")
            else -> sb.append(ch)
        }
        return sb.append("\"").toString()
    }

    /** Load the whole (sparse) overlay for a profile — the read layer consults this while composing. */
    suspend fun snapshot(profileId: Int): OverlaySnapshot = gate.withLock {
        val c = connection()
        val channels = HashMap<String, ChannelOverlay>()
        c.prepare("SELECT entity_id, hidden, pinned, position, rename FROM channel_overlay WHERE profile_id = ? AND deleted = 0").use { st ->
            st.bindLong(1, profileId.toLong())
            while (st.step()) {
                channels[st.getText(0)] = ChannelOverlay(
                    hidden = st.getLong(1) != 0L,
                    pinned = st.getLong(2) != 0L,
                    position = if (st.isNull(3)) null else st.getLong(3).toInt(),
                    rename = if (st.isNull(4)) null else st.getText(4),
                )
            }
        }
        val categories = HashMap<String, CategoryOverlay>()
        c.prepare("SELECT category_key, hidden, pinned, position, rename FROM category_overlay WHERE profile_id = ? AND deleted = 0").use { st ->
            st.bindLong(1, profileId.toLong())
            while (st.step()) {
                categories[st.getText(0)] = CategoryOverlay(
                    hidden = st.getLong(1) != 0L,
                    pinned = st.getLong(2) != 0L,
                    position = if (st.isNull(3)) null else st.getLong(3).toInt(),
                    rename = if (st.isNull(4)) null else st.getText(4),
                )
            }
        }
        val members = HashMap<String, MutableList<Pair<Int, String>>>() // groupId -> (position, entityId)
        c.prepare("SELECT group_id, entity_id, position FROM custom_group_member WHERE profile_id = ? AND deleted = 0").use { st ->
            st.bindLong(1, profileId.toLong())
            while (st.step()) {
                members.getOrPut(st.getText(0)) { mutableListOf() }.add(st.getLong(2).toInt() to st.getText(1))
            }
        }
        val groups = ArrayList<CustomGroup>()
        c.prepare("SELECT group_id, playlist_id, content_type, name, position FROM custom_group WHERE profile_id = ? AND deleted = 0").use { st ->
            st.bindLong(1, profileId.toLong())
            while (st.step()) {
                val gid = st.getText(0)
                groups.add(
                    CustomGroup(
                        id = gid,
                        playlistId = if (st.isNull(1)) null else st.getText(1),
                        contentType = st.getText(2),
                        name = st.getText(3),
                        position = st.getLong(4).toInt(),
                        memberEntityIds = members[gid]?.sortedBy { it.first }?.map { it.second } ?: emptyList(),
                    ),
                )
            }
        }
        val listPrefs = c.prepare("SELECT value FROM list_prefs WHERE profile_id = ? AND scope = ? AND deleted = 0").use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, ChannelOrderPolicy.LIVE_SCOPE)
            if (st.step()) ChannelOrderPolicy.decodeJson(st.getText(0)) else LiveListPrefs.DEFAULT
        }
        OverlaySnapshot(channels = channels, categories = categories, groups = groups, listPrefs = listPrefs)
    }

    /** Upsert a channel edit (or tombstone it when the edit is a no-op), stamping [updatedAt]. */
    suspend fun setChannel(profileId: Int, entityId: String, playlistId: String?, o: ChannelOverlay, updatedAt: Long): Unit = gate.withLock {
        val c = connection()
        c.prepare(
            "INSERT INTO channel_overlay(profile_id, entity_id, playlist_id, hidden, pinned, position, rename, updated_at, deleted, dirty) " +
                "VALUES(?,?,?,?,?,?,?,?,?,1) ON CONFLICT(profile_id, entity_id) DO UPDATE SET playlist_id=excluded.playlist_id, " +
                "hidden=excluded.hidden, pinned=excluded.pinned, position=excluded.position, rename=excluded.rename, " +
                "updated_at=excluded.updated_at, deleted=excluded.deleted, dirty=1",
        ).use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, entityId)
            if (playlistId != null) st.bindText(3, playlistId) else st.bindNull(3)
            st.bindLong(4, if (o.hidden) 1 else 0); st.bindLong(5, if (o.pinned) 1 else 0)
            if (o.position != null) st.bindLong(6, o.position.toLong()) else st.bindNull(6)
            if (o.rename != null) st.bindText(7, o.rename) else st.bindNull(7)
            st.bindLong(8, updatedAt); st.bindLong(9, if (o.isNoop) 1 else 0)
            st.step()
        }
    }

    suspend fun setCategory(profileId: Int, playlistId: String, contentType: String, categoryKey: String, o: CategoryOverlay, updatedAt: Long): Unit = gate.withLock {
        val c = connection()
        c.prepare(
            "INSERT INTO category_overlay(profile_id, playlist_id, content_type, category_key, hidden, pinned, position, rename, updated_at, deleted, dirty) " +
                "VALUES(?,?,?,?,?,?,?,?,?,?,1) ON CONFLICT(profile_id, playlist_id, content_type, category_key) DO UPDATE SET " +
                "hidden=excluded.hidden, pinned=excluded.pinned, position=excluded.position, rename=excluded.rename, " +
                "updated_at=excluded.updated_at, deleted=excluded.deleted, dirty=1",
        ).use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, playlistId); st.bindText(3, contentType); st.bindText(4, categoryKey)
            st.bindLong(5, if (o.hidden) 1 else 0); st.bindLong(6, if (o.pinned) 1 else 0)
            if (o.position != null) st.bindLong(7, o.position.toLong()) else st.bindNull(7)
            if (o.rename != null) st.bindText(8, o.rename) else st.bindNull(8)
            st.bindLong(9, updatedAt); st.bindLong(10, if (o.isNoop) 1 else 0)
            st.step()
        }
    }

    /** Create/replace a custom group and its ordered membership in one transaction. */
    suspend fun putGroup(profileId: Int, group: CustomGroup, updatedAt: Long): Unit = gate.withLock {
        val c = connection()
        c.execSQL("BEGIN IMMEDIATE")
        try {
            c.prepare(
                "INSERT INTO custom_group(profile_id, group_id, playlist_id, content_type, name, position, updated_at, deleted, dirty) " +
                    "VALUES(?,?,?,?,?,?,?,0,1) ON CONFLICT(profile_id, group_id) DO UPDATE SET playlist_id=excluded.playlist_id, " +
                    "content_type=excluded.content_type, name=excluded.name, position=excluded.position, updated_at=excluded.updated_at, deleted=0, dirty=1",
            ).use { st ->
                st.bindLong(1, profileId.toLong()); st.bindText(2, group.id)
                if (group.playlistId != null) st.bindText(3, group.playlistId) else st.bindNull(3)
                st.bindText(4, group.contentType); st.bindText(5, group.name); st.bindLong(6, group.position.toLong()); st.bindLong(7, updatedAt)
                st.step()
            }
            // Replace membership: tombstone existing, then upsert the new ordered set.
            c.prepare("UPDATE custom_group_member SET deleted = 1, updated_at = ?, dirty = 1 WHERE profile_id = ? AND group_id = ?").use { st ->
                st.bindLong(1, updatedAt); st.bindLong(2, profileId.toLong()); st.bindText(3, group.id); st.step()
            }
            c.prepare(
                "INSERT INTO custom_group_member(profile_id, group_id, entity_id, position, updated_at, deleted, dirty) VALUES(?,?,?,?,?,0,1) " +
                    "ON CONFLICT(profile_id, group_id, entity_id) DO UPDATE SET position=excluded.position, updated_at=excluded.updated_at, deleted=0, dirty=1",
            ).use { st ->
                group.memberEntityIds.forEachIndexed { i, entity ->
                    st.reset()
                    st.bindLong(1, profileId.toLong()); st.bindText(2, group.id); st.bindText(3, entity); st.bindLong(4, i.toLong()); st.bindLong(5, updatedAt)
                    st.step()
                }
            }
            c.execSQL("COMMIT")
        } catch (t: Throwable) {
            runCatching { c.execSQL("ROLLBACK") }
            throw t
        }
    }

    suspend fun deleteGroup(profileId: Int, groupId: String, updatedAt: Long): Unit = gate.withLock {
        val c = connection()
        c.prepare("UPDATE custom_group SET deleted = 1, updated_at = ?, dirty = 1 WHERE profile_id = ? AND group_id = ?").use { st ->
            st.bindLong(1, updatedAt); st.bindLong(2, profileId.toLong()); st.bindText(3, groupId); st.step()
        }
        c.prepare("UPDATE custom_group_member SET deleted = 1, updated_at = ?, dirty = 1 WHERE profile_id = ? AND group_id = ?").use { st ->
            st.bindLong(1, updatedAt); st.bindLong(2, profileId.toLong()); st.bindText(3, groupId); st.step()
        }
    }

    /** Drop a removed playlist's channel + category overlay (custom groups may span playlists — left alone). */
    suspend fun purgePlaylist(profileId: Int, playlistId: String): Unit = gate.withLock {
        val c = connection()
        c.prepare("DELETE FROM channel_overlay WHERE profile_id = ? AND playlist_id = ?").use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, playlistId); st.step()
        }
        c.prepare("DELETE FROM category_overlay WHERE profile_id = ? AND playlist_id = ?").use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, playlistId); st.step()
        }
        c.prepare("DELETE FROM epg_override WHERE profile_id = ? AND playlist_id = ?").use { st ->
            st.bindLong(1, profileId.toLong()); st.bindText(2, playlistId); st.step()
        }
    }

    /** Test hook: close so the next call re-opens (verifies persistence across reopen). */
    internal suspend fun closeForTests(): Unit = gate.withLock {
        conn?.close(); conn = null
    }
}
