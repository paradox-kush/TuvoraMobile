package com.nuvio.app.features.library

import com.nuvio.app.features.library.sync.LibraryDeltaEvent
import com.nuvio.app.features.library.sync.LibrarySyncKey

internal data class LibrarySnapshotReconciliation(
    val itemsByKey: MutableMap<String, LibraryItem>,
    val pendingUpsertKeysByKey: MutableMap<String, LibrarySyncKey>,
    val pendingDeleteKeysByKey: MutableMap<String, LibrarySyncKey>,
    val preservedLocalItems: Boolean,
    val pendingStatusKeysByKey: MutableMap<String, LibrarySyncKey> = mutableMapOf(),
)

internal data class LibraryDeltaReconciliation(
    val itemsByKey: MutableMap<String, LibraryItem>,
    val changed: Boolean,
    val cursorEventId: Long,
    val pendingStatusKeysByKey: MutableMap<String, LibrarySyncKey> = mutableMapOf(),
)

internal fun reconcileLibrarySnapshot(
    serverItems: Collection<LibraryItem>,
    localItemsByKey: Map<String, LibraryItem>,
    pendingUpsertKeysByKey: Map<String, LibrarySyncKey>,
    pendingDeleteKeysByKey: Map<String, LibrarySyncKey>,
    pendingStatusKeysByKey: Map<String, LibrarySyncKey> = emptyMap(),
): LibrarySnapshotReconciliation {
    val pendingStatuses = mutableMapOf<String, LibrarySyncKey>()
    val serverItemsByKey = serverItems.associateTo(mutableMapOf()) { remote ->
        val key = libraryItemKey(remote.id, remote.type)
        val local = localItemsByKey[key]
        // A local status newer than the server's (e.g. only ever sent to a server that dropped
        // statuses) is kept and queued for the status-only RPC; it cannot resurrect anything.
        if (key !in pendingUpsertKeysByKey && LibraryStatusSyncPolicy.localStatusIsNewer(local, remote)) {
            pendingStatuses[key] = LibrarySyncKey(remote.id, remote.type)
        }
        key to LibraryStatusSyncPolicy.mergeStatus(local, remote)
    }
    val pendingUpserts = pendingUpsertKeysByKey.toMutableMap()
    val pendingDeletes = pendingDeleteKeysByKey.toMutableMap()
    pendingDeletes.keys.forEach(serverItemsByKey::remove)
    pendingUpserts.keys.forEach { key ->
        localItemsByKey[key]?.let { item -> serverItemsByKey[key] = item.withNewerStatusFrom(serverItemsByKey[key]) }
    }
    // A status-only change never beats a remote delete: if the server no longer has the item, the
    // change is dropped with it instead of re-creating the item.
    pendingStatusKeysByKey.forEach { (key, syncKey) ->
        if (key in serverItemsByKey && key !in pendingUpserts) pendingStatuses[key] = syncKey
    }
    pendingUpserts.keys.forEach(pendingStatuses::remove)
    pendingDeletes.keys.forEach(pendingStatuses::remove)

    return LibrarySnapshotReconciliation(
        itemsByKey = serverItemsByKey,
        pendingUpsertKeysByKey = pendingUpserts,
        pendingDeleteKeysByKey = pendingDeletes,
        preservedLocalItems = pendingUpserts.isNotEmpty() || pendingDeletes.isNotEmpty(),
        pendingStatusKeysByKey = pendingStatuses,
    )
}

internal fun reconcileLibraryDelta(
    events: Collection<LibraryDeltaEvent>,
    currentItemsByKey: Map<String, LibraryItem>,
    pendingUpsertKeysByKey: Map<String, LibrarySyncKey>,
    pendingDeleteKeysByKey: Map<String, LibrarySyncKey>,
    currentCursorEventId: Long,
    pendingStatusKeysByKey: Map<String, LibrarySyncKey> = emptyMap(),
): LibraryDeltaReconciliation {
    val items = currentItemsByKey.toMutableMap()
    val pendingStatuses = pendingStatusKeysByKey.toMutableMap()

    events.sortedBy(LibraryDeltaEvent::eventId).forEach { event ->
        val key = libraryItemKey(event.item.id, event.item.type)
        val operation = event.operation.trim().lowercase()
        if (key in pendingDeleteKeysByKey) return@forEach
        if (key in pendingUpsertKeysByKey) {
            if (operation == "upsert") items[key]?.let { item -> items[key] = item.withNewerStatusFrom(event.item) }
            return@forEach
        }
        if (key in pendingStatuses) {
            when (operation) {
                // Take the remote fields; the status stays the newer of the two.
                "upsert" -> items[key] = LibraryStatusSyncPolicy.mergeStatus(items[key], event.item)
                // Deleted on another device: the pending status-only change dies with the item.
                "delete" -> {
                    items.remove(key)
                    pendingStatuses.remove(key)
                }
            }
            return@forEach
        }

        when (operation) {
            "upsert" -> items[key] = LibraryStatusSyncPolicy.normalize(event.item.withPreservedLocalStatus(items[key]))
            "delete" -> items.remove(key)
        }
    }

    return LibraryDeltaReconciliation(
        itemsByKey = items,
        changed = items != currentItemsByKey,
        cursorEventId = maxOf(
            currentCursorEventId,
            events.maxOfOrNull(LibraryDeltaEvent::eventId) ?: currentCursorEventId,
        ),
        pendingStatusKeysByKey = pendingStatuses,
    )
}

/** An unset remote status (null, or the server's synthesized "plantowatch" at clock 0) keeps the local one. */
private fun LibraryItem.withPreservedLocalStatus(localItem: LibraryItem?): LibraryItem =
    if ((status == null || statusUpdatedAt == 0L) && localItem?.status != null) {
        copy(status = localItem.status, statusUpdatedAt = localItem.statusUpdatedAt)
    } else {
        this
    }

private fun LibraryItem.withNewerStatusFrom(remoteItem: LibraryItem?): LibraryItem {
    val remoteStatus = remoteItem?.status ?: return this
    return if (remoteItem.statusUpdatedAt > statusUpdatedAt) {
        copy(status = remoteStatus, statusUpdatedAt = remoteItem.statusUpdatedAt)
    } else {
        this
    }
}
