package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.watching.sync.ProgressSyncRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** B325: a Continue Watching removal whose delete never reached the server came back on reopen. */
class PendingProgressDeletesTest {
    @Test
    fun `snapshot pull does not resurrect a removal the server has not accepted`() {
        val removed = entry(progressKey = "movie-key", lastUpdatedEpochMs = 100L)
        val pending = PendingProgressDeletePolicy.record(emptyMap(), listOf(removed), nowEpochMs = 200L)

        val merged = WatchProgressRepository.mergeWatchProgressEntriesPreservingUnsynced(
            serverEntries = listOf(
                record(progressKey = "movie-key", lastWatched = 100L),
                record(progressKey = "other-key", lastWatched = 150L),
            ),
            localEntries = emptyList(),
            dirtyProgressKeys = emptySet(),
            pendingDeletes = pending,
        )

        assertEquals(setOf("other-key"), merged.keys, "removed item must stay removed after a snapshot pull")
    }

    @Test
    fun `a watch after the removal wins over the pending removal`() {
        val pending = PendingProgressDeletePolicy.record(
            emptyMap(),
            listOf(entry(progressKey = "movie-key", lastUpdatedEpochMs = 100L)),
            nowEpochMs = 200L,
        )

        val merged = WatchProgressRepository.mergeWatchProgressEntriesPreservingUnsynced(
            serverEntries = listOf(record(progressKey = "movie-key", lastWatched = 300L)),
            localEntries = emptyList(),
            dirtyProgressKeys = emptySet(),
            pendingDeletes = pending,
        )

        assertEquals(setOf("movie-key"), merged.keys)
    }

    @Test
    fun `acknowledge clears only the removal that was sent`() {
        val first = PendingProgressDeletePolicy.record(
            emptyMap(),
            listOf(entry(progressKey = "k", lastUpdatedEpochMs = 1L)),
            nowEpochMs = 10L,
        )
        val sent = first.values.toList()
        val removedAgain = PendingProgressDeletePolicy.record(
            first,
            listOf(entry(progressKey = "k", lastUpdatedEpochMs = 15L)),
            nowEpochMs = 20L,
        )

        assertTrue(PendingProgressDeletePolicy.acknowledge(first, sent).isEmpty())
        assertEquals(20L, PendingProgressDeletePolicy.acknowledge(removedAgain, sent)["k"]?.deletedAtEpochMs)
    }

    @Test
    fun `watching again locally drops the pending removal`() {
        val pending = PendingProgressDeletePolicy.record(
            emptyMap(),
            listOf(entry(progressKey = "k")),
            nowEpochMs = 10L,
        )

        assertFalse("k" in PendingProgressDeletePolicy.onLocalUpsert(pending, "k"))
    }

    @Test
    fun `pending removals are capped to the newest`() {
        val removed = (1..(PendingProgressDeletePolicy.MAX_PENDING + 5)).map { i ->
            entry(progressKey = "k$i")
        }
        var pending = emptyMap<String, PendingProgressDelete>()
        removed.forEachIndexed { index, entry ->
            pending = PendingProgressDeletePolicy.record(pending, listOf(entry), nowEpochMs = index.toLong())
        }

        assertEquals(PendingProgressDeletePolicy.MAX_PENDING, pending.size)
        assertFalse("k1" in pending)
        assertTrue("k${removed.size}" in pending)
    }

    @Test
    fun `pending removals survive a save and load of the stored payload`() {
        val pending = PendingProgressDeletePolicy.record(
            emptyMap(),
            listOf(entry(progressKey = "movie-key")),
            nowEpochMs = 200L,
        )
        val encoded = WatchProgressCodec.encodePayload(
            entries = emptyList(),
            lastSuccessfulPushEpochMs = 0L,
            deltaCursorEventId = 0L,
            deltaInitialized = false,
            pendingDeletes = pending.values.toList(),
        )

        val decoded = WatchProgressCodec.decodePayload(encoded)

        assertEquals(listOf("movie-key"), decoded.pendingDeletes.map { it.entry.resolvedProgressKey() })
        assertEquals(200L, decoded.pendingDeletes.single().deletedAtEpochMs)
    }

    private fun record(progressKey: String, lastWatched: Long): ProgressSyncRecord =
        ProgressSyncRecord(
            contentId = "movie-$progressKey",
            contentType = "movie",
            videoId = "video-$progressKey",
            position = 100L,
            duration = 1_000L,
            lastWatched = lastWatched,
            progressKey = progressKey,
        )

    private fun entry(progressKey: String, lastUpdatedEpochMs: Long = 10L): WatchProgressEntry =
        WatchProgressEntry(
            contentType = "movie",
            parentMetaId = "movie-$progressKey",
            parentMetaType = "movie",
            videoId = "video-$progressKey",
            title = "Movie",
            lastPositionMs = 100L,
            durationMs = 1_000L,
            lastUpdatedEpochMs = lastUpdatedEpochMs,
            progressKey = progressKey,
        )
}
