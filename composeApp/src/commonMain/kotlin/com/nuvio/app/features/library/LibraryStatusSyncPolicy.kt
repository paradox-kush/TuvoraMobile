package com.nuvio.app.features.library

/**
 * Library watch statuses on the wire (backend contract `20261218120000_library_item_status`).
 *
 * - A live channel (type "tv", the IPTV favourite) has no watch status: never stamped, never sent,
 *   and a status the server synthesizes for it ("plantowatch" at clock 0) is dropped on the way in.
 * - Status-only changes (automation, or a user edit on an item already in the library) go through
 *   `sync_set_library_item_status`, which updates existing rows only, so they can never bring back an
 *   item another device deleted. A full upsert (`sync_push_library_items`) re-creates the row and is
 *   kept for adds and edits.
 * - Statuses merge last-writer-wins on `status_updated_at`: an unset server status (synthesized
 *   "plantowatch" at 0) never overrides a real local one.
 *
 * Pure, so every rule above is pinned by `LibraryStatusSyncPolicyTest` without the network.
 */
internal object LibraryStatusSyncPolicy {
    fun carriesStatus(type: String): Boolean =
        type.trim().lowercase() != LibraryChannelSections.CHANNEL_TYPE

    /** Strips any status from an item that cannot have one (a live channel). */
    fun normalize(item: LibraryItem): LibraryItem =
        if (carriesStatus(item.type) || (item.status == null && item.statusUpdatedAt == 0L)) {
            item
        } else {
            item.copy(status = null, statusUpdatedAt = 0L)
        }

    /**
     * The status a remote copy of [local] should end with: the remote one only when it is strictly
     * newer, or when the local copy has none.
     */
    fun mergeStatus(local: LibraryItem?, remote: LibraryItem): LibraryItem {
        if (!carriesStatus(remote.type)) return normalize(remote)
        val localStatus = local?.status ?: return remote
        val remoteStatus = remote.status
        return if (remoteStatus != null && remote.statusUpdatedAt > local.statusUpdatedAt) {
            remote
        } else {
            remote.copy(status = localStatus, statusUpdatedAt = local.statusUpdatedAt)
        }
    }

    /**
     * Whether a server snapshot came from a backend that returns statuses, which is what lets the
     * client stop pulling a full snapshot on every sync. Channels never carry one, so they do not count.
     */
    fun snapshotCarriesStatuses(serverItems: Collection<LibraryItem>): Boolean =
        serverItems.all { item -> item.status != null || !carriesStatus(item.type) }

    /**
     * Whether, after a snapshot, the local status is newer than the server's and should be sent with
     * the status-only RPC (e.g. it was only ever pushed to a server that dropped statuses).
     */
    fun localStatusIsNewer(local: LibraryItem?, remote: LibraryItem): Boolean {
        if (local?.status == null || !carriesStatus(remote.type)) return false
        return local.statusUpdatedAt > remote.statusUpdatedAt
    }
}

/** What happened to a status-only push. */
enum class LibraryStatusPushOutcome {
    Sent,

    /** The backend has no `sync_set_library_item_status` yet: keep the changes local, retry later. */
    RpcMissing,
}

internal object LibraryStatusPushPolicy {
    private const val MISSING_FUNCTION_CODE = "PGRST202"

    /**
     * A PostgREST refusal that means "this function does not exist here": `PGRST202`, or a bare 404
     * with no server code (the RPC path only 404s for a missing function). Anything else is a real
     * failure and fails the push like any other sync error.
     */
    fun isMissingRpc(code: String?, statusCode: Int?): Boolean {
        val serverCode = code?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
        return serverCode == MISSING_FUNCTION_CODE || (statusCode == 404 && serverCode == null)
    }

    /** Whether the status-only queue is cleared after a push. Never on RpcMissing; never a full-upsert fallback. */
    fun clearsPendingStatuses(outcome: LibraryStatusPushOutcome): Boolean = outcome == LibraryStatusPushOutcome.Sent
}

/** The status-only change to send for this item, or null when it cannot carry one (a channel, no status). */
internal fun LibraryItem.toStatusChange(): LibraryStatusChange? {
    val current = status ?: return null
    if (!LibraryStatusSyncPolicy.carriesStatus(type)) return null
    return LibraryStatusChange(contentId = id, contentType = type, status = current, statusUpdatedAt = statusUpdatedAt)
}
