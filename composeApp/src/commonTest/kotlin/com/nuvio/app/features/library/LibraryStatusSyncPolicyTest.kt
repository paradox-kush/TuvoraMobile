package com.nuvio.app.features.library

import com.nuvio.app.features.library.sync.LibraryDeltaEvent
import com.nuvio.app.features.library.sync.LibrarySyncKey
import com.nuvio.app.features.library.sync.LibrarySyncItem
import com.nuvio.app.features.library.sync.toLibraryItem
import com.nuvio.app.features.library.sync.toSyncItem
import com.nuvio.app.features.tracking.TrackingListStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Library status sync contract (backend `20261218120000_library_item_status`), client rules 1 to 5. */
class LibraryStatusSyncPolicyTest {

    @Test
    fun `automatic status changes take the status-only path`() {
        val state = loadedState(listOf(item("show", status = TrackingListStatus.PLAN_TO_WATCH, statusUpdatedAt = 10L)))

        val snapshot = state.setStatuses(listOf(change("show", TrackingListStatus.WATCHING, 20L)), state.snapshot().token).snapshot

        assertEquals(listOf("show"), snapshot.pendingStatusKeys.map(LibrarySyncKey::contentId))
        assertTrue(snapshot.pendingUpsertKeys.isEmpty(), "never a full upsert for a status change")
        assertEquals(
            listOf(LibraryStatusChange("show", "series", TrackingListStatus.WATCHING, 20L)),
            snapshot.items.mapNotNull(LibraryItem::toStatusChange),
        )
    }

    @Test
    fun `a status change on an item whose add is still pending rides the upsert`() {
        val state = loadedState()
        state.upsert(item("show", savedAtEpochMs = 5L))

        val snapshot = state.setStatuses(listOf(change("show", TrackingListStatus.WATCHING, 20L))).snapshot

        assertEquals(listOf("show"), snapshot.pendingUpsertKeys.map(LibrarySyncKey::contentId))
        assertTrue(snapshot.pendingStatusKeys.isEmpty())
    }

    @Test
    fun `a pending status change never resurrects an item deleted remotely in a snapshot`() {
        val state = loadedState(listOf(item("show", status = TrackingListStatus.PLAN_TO_WATCH, statusUpdatedAt = 10L)))
        state.setStatuses(listOf(change("show", TrackingListStatus.WATCHING, 20L)))

        val synced = assertNotNull(
            state.applyServerItems(pullSnapshot = state.snapshot(), serverItems = emptyList(), cursorEventId = 4L),
        ).snapshot

        assertTrue(synced.items.isEmpty(), "the remote delete wins")
        assertTrue(synced.pendingStatusKeys.isEmpty(), "the status-only change is dropped")
        assertTrue(synced.pendingUpsertKeys.isEmpty())
    }

    @Test
    fun `a pending status change never resurrects an item deleted remotely in a delta`() {
        val local = item("show", status = TrackingListStatus.WATCHING, statusUpdatedAt = 20L)
        val pending = mapOf(key(local) to LibrarySyncKey(local.id, local.type))

        val merged = reconcileLibraryDelta(
            events = listOf(LibraryDeltaEvent(2L, "delete", item("show"))),
            currentItemsByKey = mapOf(key(local) to local),
            pendingUpsertKeysByKey = emptyMap(),
            pendingDeleteKeysByKey = emptyMap(),
            currentCursorEventId = 1L,
            pendingStatusKeysByKey = pending,
        )

        assertTrue(merged.itemsByKey.isEmpty())
        assertTrue(merged.pendingStatusKeysByKey.isEmpty())
    }

    @Test
    fun `a snapshot where every title has a status stops the full re-pull`() {
        val state = loadedState()
        val serverItems = listOf(
            item("show", status = TrackingListStatus.PLAN_TO_WATCH, statusUpdatedAt = 0L),
            // The server synthesizes "plantowatch" for channels too; it is stripped, and must not
            // hold the snapshot open.
            LibrarySyncItem(contentId = "iptv:1", contentType = "tv", name = "Channel", status = "plantowatch", statusUpdatedAt = 0L)
                .toLibraryItem(),
        )

        val synced = assertNotNull(state.applyServerItems(state.snapshot(), serverItems, cursorEventId = 9L)).snapshot

        assertEquals(LIBRARY_SNAPSHOT_VERSION, synced.snapshotVersion)
        assertFalse(synced.needsSnapshot)
        assertNull(synced.items.single { it.type == "tv" }.status)
    }

    @Test
    fun `plantowatch at clock 0 never overrides a real local status`() {
        val state = loadedState(listOf(item("show", status = TrackingListStatus.COMPLETED, statusUpdatedAt = 30L)))

        val synced = assertNotNull(
            state.applyServerItems(
                pullSnapshot = state.snapshot(),
                serverItems = listOf(item("show", status = TrackingListStatus.PLAN_TO_WATCH, statusUpdatedAt = 0L)),
                cursorEventId = 3L,
            ),
        ).snapshot

        assertEquals(TrackingListStatus.COMPLETED, synced.items.single().status)
        assertEquals(30L, synced.items.single().statusUpdatedAt)
        // The server is behind: the newer local status is queued for the status-only RPC.
        assertEquals(listOf("show"), synced.pendingStatusKeys.map(LibrarySyncKey::contentId))

        val delta = reconcileLibraryDelta(
            events = listOf(LibraryDeltaEvent(4L, "upsert", item("show", status = TrackingListStatus.PLAN_TO_WATCH, statusUpdatedAt = 0L))),
            currentItemsByKey = synced.items.associateBy { key(it) },
            pendingUpsertKeysByKey = emptyMap(),
            pendingDeleteKeysByKey = emptyMap(),
            currentCursorEventId = 3L,
        ).itemsByKey.values.single()
        assertEquals(TrackingListStatus.COMPLETED, delta.status)
    }

    @Test
    fun `a strictly newer remote status wins last writer wins`() {
        val local = item("show", status = TrackingListStatus.WATCHING, statusUpdatedAt = 20L)
        val remote = item("show", status = TrackingListStatus.DROPPED, statusUpdatedAt = 21L)
        val same = item("show", status = TrackingListStatus.DROPPED, statusUpdatedAt = 20L)

        assertEquals(TrackingListStatus.DROPPED, LibraryStatusSyncPolicy.mergeStatus(local, remote).status)
        assertEquals(TrackingListStatus.WATCHING, LibraryStatusSyncPolicy.mergeStatus(local, same).status)
    }

    @Test
    fun `a missing status RPC keeps the changes local without wedging the queue`() {
        assertTrue(LibraryStatusPushPolicy.isMissingRpc(code = "PGRST202", statusCode = 404))
        assertTrue(LibraryStatusPushPolicy.isMissingRpc(code = null, statusCode = 404))
        assertFalse(LibraryStatusPushPolicy.isMissingRpc(code = "42501", statusCode = 403))
        assertFalse(LibraryStatusPushPolicy.isMissingRpc(code = "P0001", statusCode = 400))
        assertFalse(LibraryStatusPushPolicy.clearsPendingStatuses(LibraryStatusPushOutcome.RpcMissing))
        assertTrue(LibraryStatusPushPolicy.clearsPendingStatuses(LibraryStatusPushOutcome.Sent))

        val state = loadedState(
            listOf(
                item("show", status = TrackingListStatus.PLAN_TO_WATCH, statusUpdatedAt = 10L),
                item("gone", status = TrackingListStatus.PLAN_TO_WATCH, statusUpdatedAt = 10L),
            ),
        )
        state.setStatuses(listOf(change("show", TrackingListStatus.WATCHING, 20L)))
        state.upsert(item("new", savedAtEpochMs = 5L))
        state.remove("gone", "series")
        val pushed = state.snapshot()

        val after = assertNotNull(state.markPushCompleted(pushed, statusesSent = false))

        assertTrue(after.pendingUpsertKeys.isEmpty(), "adds still complete")
        assertTrue(after.pendingDeleteKeys.isEmpty(), "deletes still complete")
        assertEquals(listOf("show"), after.pendingStatusKeys.map(LibrarySyncKey::contentId), "status kept for later")
        assertTrue(after.hasPendingPush)
        // Survives a restart.
        val stored = LibraryStoragePayloadCodec.decode(LibraryStoragePayloadCodec.encode(after))
        assertEquals(listOf("show"), stored.pendingStatusKeys.map(LibrarySyncKey::contentId))
    }

    @Test
    fun `a live channel never gets or sends a status`() {
        val state = loadedState()
        val channel = LibraryItem(id = "iptv:1", type = "tv", name = "Channel", savedAtEpochMs = 50L)

        val saved = state.toggle(channel).snapshot.items.single()
        assertNull(saved.status, "no Plan to Watch stamped on a channel")
        assertNull(state.upsert(channel.copy(savedAtEpochMs = 60L)).items.single().status)

        val changed = state.setStatuses(listOf(LibraryStatusChange("iptv:1", "tv", TrackingListStatus.WATCHING, 99L)))
        assertEquals(0, changed.affectedCount)
        assertTrue(changed.snapshot.pendingStatusKeys.isEmpty())

        val stamped = channel.copy(status = TrackingListStatus.PLAN_TO_WATCH, statusUpdatedAt = 50L)
        assertNull(stamped.toSyncItem().status)
        assertNull(stamped.toSyncItem().statusUpdatedAt)
        assertNull(stamped.toStatusChange())
        assertTrue(
            LibraryStatusRules.changes(listOf(stamped), emptyList(), emptyList(), emptySet()).isEmpty(),
            "automation never files a channel",
        )
        // An older build's stamped channel loses the status on load.
        assertNull(loadedState(listOf(stamped)).snapshot().items.single().status)
    }

    private fun loadedState(items: List<LibraryItem> = emptyList()): LibraryLocalState {
        val state = LibraryLocalState()
        val token = state.beginProfileLoad(profileId = 1).snapshot.token
        state.completeProfileLoad(token = token, activeProfileId = 1, items = items)
        return state
    }

    private fun item(
        id: String,
        savedAtEpochMs: Long = 1L,
        status: TrackingListStatus? = null,
        statusUpdatedAt: Long = 0L,
    ): LibraryItem = LibraryItem(
        id = id,
        type = "series",
        name = id,
        savedAtEpochMs = savedAtEpochMs,
        status = status,
        statusUpdatedAt = statusUpdatedAt,
    )

    private fun change(id: String, status: TrackingListStatus, at: Long) = LibraryStatusChange(id, "series", status, at)

    private fun key(item: LibraryItem): String = libraryItemKey(item.id, item.type)
}
