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
)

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
            val key = delete.entry.resolvedProgressKey()
            if (next[key]?.deletedAtEpochMs == delete.deletedAtEpochMs) next.remove(key)
        }
        return next
    }

    /** Watching the item again here supersedes the removal. */
    fun onLocalUpsert(
        pending: Map<String, PendingProgressDelete>,
        progressKey: String,
    ): Map<String, PendingProgressDelete> =
        if (progressKey in pending) pending - progressKey else pending

    private fun Map<String, PendingProgressDelete>.capNewest(): Map<String, PendingProgressDelete> {
        if (size <= MAX_PENDING) return this
        return entries
            .sortedByDescending { it.value.deletedAtEpochMs }
            .take(MAX_PENDING)
            .associateTo(LinkedHashMap()) { it.key to it.value }
    }
}
