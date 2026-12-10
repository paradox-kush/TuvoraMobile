package com.nuvio.app.features.watchprogress

import kotlinx.serialization.Serializable

/**
 * A Continue Watching removal the server has not confirmed yet (B325).
 *
 * Removing an item deletes it locally and fires one delete RPC. If that RPC failed (offline,
 * session not pushable, app closed mid-call) the next snapshot pull brought the server row back,
 * so the item "came back when I reopened the app". The removal is now kept, on disk, until the
 * server accepts it; until then pulls must not resurrect it.
 */
@Serializable
internal data class PendingProgressDelete(
    val entry: WatchProgressEntry,
    val deletedAtEpochMs: Long,
    /**
     * Set when a tracker (Trakt, Simkl, MDBList) owned the row. Such a tombstone is never sent to Nuvio Sync:
     * it only hides the row until the tracker stops returning it (see [ProviderRemovalTombstonePolicy]).
     */
    val providerId: String? = null,
    /** Tracker-side removal retries already spent on this tombstone. */
    val removalAttempts: Int = 0,
)

/** Map key of a pending removal: the progress key, namespaced by tracker so the two kinds never collide. */
internal fun PendingProgressDelete.pendingKey(): String {
    val key = entry.resolvedProgressKey()
    return if (providerId == null) key else "$providerId|$key"
}

/** Pure decisions for pending removals; the repository owns the state and the I/O. */
internal object PendingProgressDeletePolicy {
    /** Oldest removals are dropped past this, so a never-signed-in device can't grow forever. */
    const val MAX_PENDING = 500

    fun record(
        pending: Map<String, PendingProgressDelete>,
        removed: Collection<WatchProgressEntry>,
        nowEpochMs: Long,
    ): Map<String, PendingProgressDelete> {
        if (removed.isEmpty()) return pending
        val next = LinkedHashMap(pending)
        removed.forEach { entry ->
            val key = entry.resolvedProgressKey()
            if (key.isNotBlank()) next[key] = PendingProgressDelete(entry, nowEpochMs)
        }
        return next.capNewest()
    }

    /** The removals Nuvio Sync owns: tracker tombstones are not the server's to hear about. */
    fun nuvioOnly(pending: Map<String, PendingProgressDelete>): List<PendingProgressDelete> =
        pending.values.filter { it.providerId == null }

    /**
     * Drops pulled entries the user removed here and the server hasn't deleted yet. A row that
     * was watched after the removal (on any device) is newer than the removal and stays.
     */
    fun suppress(
        entries: Map<String, WatchProgressEntry>,
        pending: Map<String, PendingProgressDelete>,
    ): Map<String, WatchProgressEntry> {
        if (pending.isEmpty()) return entries
        return entries.filter { (key, entry) -> !isSuppressed(key, entry, pending) }
    }

    fun isSuppressed(
        progressKey: String,
        entry: WatchProgressEntry,
        pending: Map<String, PendingProgressDelete>,
    ): Boolean {
        val removal = pending[progressKey] ?: return false
        return entry.lastUpdatedEpochMs <= removal.deletedAtEpochMs
    }

    /** The server accepted these removals; a newer removal of the same key stays pending. */
    fun acknowledge(
        pending: Map<String, PendingProgressDelete>,
        sent: Collection<PendingProgressDelete>,
    ): Map<String, PendingProgressDelete> {
        if (sent.isEmpty()) return pending
        val next = LinkedHashMap(pending)
        sent.forEach { delete ->
            val key = delete.pendingKey()
            if (next[key]?.deletedAtEpochMs == delete.deletedAtEpochMs) next.remove(key)
        }
        return next
    }

    /** Watching the item again here supersedes the removal. */
    fun onLocalUpsert(
        pending: Map<String, PendingProgressDelete>,
        progressKey: String,
    ): Map<String, PendingProgressDelete> =
        if (pending.values.none { it.entry.resolvedProgressKey() == progressKey }) {
            pending
        } else {
            pending.filterValues { it.entry.resolvedProgressKey() != progressKey }
        }

    private fun Map<String, PendingProgressDelete>.capNewest(): Map<String, PendingProgressDelete> {
        if (size <= MAX_PENDING) return this
        return entries
            .sortedByDescending { it.value.deletedAtEpochMs }
            .take(MAX_PENDING)
            .associateTo(LinkedHashMap()) { it.key to it.value }
    }
}

/**
 * Removing a Continue Watching row that came from a tracker (B325, cause 4).
 *
 * The removal used to be an optimistic in-memory hide plus a fire-and-forget DELETE whose failures were only
 * logged. The tracker still had the row, so after a restart (or the next refresh) it was imported again.
 * Now the removal is a tombstone kept on disk: it hides the row, wins over a tracker import of the same or an
 * older row, retries the tracker-side removal on later refreshes (bounded), and goes away only when the
 * tracker stops returning the row or the user watches the item again.
 */
internal object ProviderRemovalTombstonePolicy {
    /** Tracker-side removal retries per tombstone; after this it only keeps hiding the row. */
    const val MAX_REMOVAL_ATTEMPTS = 3

    /** A removal still in flight is not a failed one: no retry before this long after it was made. */
    const val MIN_RETRY_AGE_MS = 60_000L

    fun record(
        pending: Map<String, PendingProgressDelete>,
        removed: Collection<WatchProgressEntry>,
        providerId: String,
        nowEpochMs: Long,
    ): Map<String, PendingProgressDelete> {
        if (removed.isEmpty()) return pending
        val next = LinkedHashMap(pending)
        removed.forEach { entry ->
            if (entry.resolvedProgressKey().isBlank()) return@forEach
            val tombstone = PendingProgressDelete(entry, nowEpochMs, providerId = providerId)
            next[tombstone.pendingKey()] = tombstone
        }
        return capProviderTombstones(next)
    }

    /** Hides tracker rows the user removed, unless the tracker row is newer than the removal (watched again). */
    fun suppress(
        entries: List<WatchProgressEntry>,
        providerId: String,
        pending: Map<String, PendingProgressDelete>,
    ): List<WatchProgressEntry> {
        if (pending.isEmpty()) return entries
        return entries.filterNot { isSuppressed(it, providerId, pending) }
    }

    fun isSuppressed(
        entry: WatchProgressEntry,
        providerId: String,
        pending: Map<String, PendingProgressDelete>,
    ): Boolean {
        val tombstone = pending["$providerId|${entry.resolvedProgressKey()}"] ?: return false
        return entry.lastUpdatedEpochMs <= tombstone.deletedAtEpochMs
    }

    /**
     * Run only against a COMPLETE, error-free tracker refresh. A tombstone ends when the tracker no longer
     * returns the row (removal confirmed) or returns it newer than the removal (watched again elsewhere).
     * Anything else stays: a failed or partial refresh never ends one.
     */
    fun reconcile(
        pending: Map<String, PendingProgressDelete>,
        providerId: String,
        remoteEntries: List<WatchProgressEntry>,
    ): Map<String, PendingProgressDelete> {
        if (pending.values.none { it.providerId == providerId }) return pending
        val remoteByKey = remoteEntries.associateBy { it.resolvedProgressKey() }
        return pending.filterValues { tombstone ->
            if (tombstone.providerId != providerId) return@filterValues true
            val remote = remoteByKey[tombstone.entry.resolvedProgressKey()] ?: return@filterValues false
            remote.lastUpdatedEpochMs <= tombstone.deletedAtEpochMs
        }
    }

    /** Tombstones the tracker still returns and whose removal has retries left; bumps their attempt counter. */
    fun planRetry(
        pending: Map<String, PendingProgressDelete>,
        providerId: String,
        remoteEntries: List<WatchProgressEntry>,
        nowEpochMs: Long,
    ): Pair<Map<String, PendingProgressDelete>, List<WatchProgressEntry>> {
        val remoteKeys = remoteEntries.mapTo(HashSet()) { it.resolvedProgressKey() }
        val next = LinkedHashMap(pending)
        val toRetry = ArrayList<WatchProgressEntry>()
        pending.forEach { (mapKey, tombstone) ->
            if (tombstone.providerId != providerId) return@forEach
            if (tombstone.removalAttempts >= MAX_REMOVAL_ATTEMPTS) return@forEach
            if (nowEpochMs - tombstone.deletedAtEpochMs < MIN_RETRY_AGE_MS) return@forEach
            if (tombstone.entry.resolvedProgressKey() !in remoteKeys) return@forEach
            next[mapKey] = tombstone.copy(removalAttempts = tombstone.removalAttempts + 1)
            toRetry += tombstone.entry
        }
        return next to toRetry
    }

    private fun capProviderTombstones(map: Map<String, PendingProgressDelete>): Map<String, PendingProgressDelete> {
        if (map.size <= PendingProgressDeletePolicy.MAX_PENDING) return map
        return map.entries
            .sortedByDescending { it.value.deletedAtEpochMs }
            .take(PendingProgressDeletePolicy.MAX_PENDING)
            .associateTo(LinkedHashMap()) { it.key to it.value }
    }
}
