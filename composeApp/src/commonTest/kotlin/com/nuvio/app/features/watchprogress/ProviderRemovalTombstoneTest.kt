package com.nuvio.app.features.watchprogress

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** B325 cause 4: removing a Continue Watching row that came from Trakt/Simkl was lost on restart. */
class ProviderRemovalTombstoneTest {
    private val trakt = "trakt"

    @Test
    fun `a tracker re-import does not resurrect a tombstoned row`() {
        val pending = ProviderRemovalTombstonePolicy.record(
            emptyMap(), listOf(entry("a", lastUpdatedEpochMs = 100L)), trakt, nowEpochMs = 200L,
        )

        val visible = ProviderRemovalTombstonePolicy.suppress(
            listOf(entry("a", lastUpdatedEpochMs = 100L), entry("b", lastUpdatedEpochMs = 100L)),
            trakt,
            pending,
        )

        assertEquals(listOf("b"), visible.map { it.resolvedProgressKey() })
    }

    @Test
    fun `a row the tracker reports as watched after the removal is shown again`() {
        val pending = ProviderRemovalTombstonePolicy.record(
            emptyMap(), listOf(entry("a", lastUpdatedEpochMs = 100L)), trakt, nowEpochMs = 200L,
        )

        val newer = entry("a", lastUpdatedEpochMs = 300L)

        assertEquals(listOf(newer), ProviderRemovalTombstonePolicy.suppress(listOf(newer), trakt, pending))
        assertTrue(ProviderRemovalTombstonePolicy.reconcile(pending, trakt, listOf(newer)).isEmpty())
    }

    @Test
    fun `a tombstone survives until the tracker stops returning the row`() {
        val pending = ProviderRemovalTombstonePolicy.record(
            emptyMap(), listOf(entry("a", lastUpdatedEpochMs = 100L)), trakt, nowEpochMs = 200L,
        )

        val stillReturned = ProviderRemovalTombstonePolicy.reconcile(pending, trakt, listOf(entry("a", 100L)))
        assertEquals(1, stillReturned.size)

        val gone = ProviderRemovalTombstonePolicy.reconcile(pending, trakt, listOf(entry("other", 100L)))
        assertTrue(gone.isEmpty())
    }

    @Test
    fun `a tombstone belongs to its tracker and never suppresses Nuvio Sync rows`() {
        val tombstones = ProviderRemovalTombstonePolicy.record(
            emptyMap(), listOf(entry("a", lastUpdatedEpochMs = 100L)), trakt, nowEpochMs = 200L,
        )
        val nuvioRows = mapOf("a" to entry("a", lastUpdatedEpochMs = 100L))

        assertEquals(nuvioRows, PendingProgressDeletePolicy.suppress(nuvioRows, tombstones))
        assertTrue(PendingProgressDeletePolicy.nuvioOnly(tombstones).isEmpty())
        assertEquals(
            listOf("a"),
            ProviderRemovalTombstonePolicy
                .suppress(listOf(entry("a", 100L)), "simkl", tombstones)
                .map { it.resolvedProgressKey() },
        )
    }

    @Test
    fun `a tombstone the tracker still returns is retried a bounded number of times`() {
        var pending = ProviderRemovalTombstonePolicy.record(
            emptyMap(), listOf(entry("a", lastUpdatedEpochMs = 100L)), trakt, nowEpochMs = 200L,
        )
        val remote = listOf(entry("a", lastUpdatedEpochMs = 100L))
        val later = 200L + ProviderRemovalTombstonePolicy.MIN_RETRY_AGE_MS
        var retries = 0
        repeat(ProviderRemovalTombstonePolicy.MAX_REMOVAL_ATTEMPTS + 2) {
            val (next, toRetry) = ProviderRemovalTombstonePolicy.planRetry(pending, trakt, remote, later)
            pending = next
            retries += toRetry.size
        }

        assertEquals(ProviderRemovalTombstonePolicy.MAX_REMOVAL_ATTEMPTS, retries)
        assertEquals(1, pending.size, "an exhausted tombstone keeps hiding the row")
    }

    @Test
    fun `a row already gone from the tracker is not retried`() {
        val pending = ProviderRemovalTombstonePolicy.record(
            emptyMap(), listOf(entry("a", lastUpdatedEpochMs = 100L)), trakt, nowEpochMs = 200L,
        )

        val later = 200L + ProviderRemovalTombstonePolicy.MIN_RETRY_AGE_MS
        assertTrue(ProviderRemovalTombstonePolicy.planRetry(pending, trakt, emptyList(), later).second.isEmpty())
    }

    @Test
    fun `a removal still in flight is not retried`() {
        val pending = ProviderRemovalTombstonePolicy.record(
            emptyMap(), listOf(entry("a", lastUpdatedEpochMs = 100L)), trakt, nowEpochMs = 200L,
        )

        val (_, toRetry) = ProviderRemovalTombstonePolicy.planRetry(pending, trakt, listOf(entry("a", 100L)), 300L)

        assertTrue(toRetry.isEmpty())
    }

    @Test
    fun `watching the item again locally drops its tracker tombstone`() {
        val pending = ProviderRemovalTombstonePolicy.record(
            emptyMap(), listOf(entry("a", lastUpdatedEpochMs = 100L)), trakt, nowEpochMs = 200L,
        )

        assertFalse(PendingProgressDeletePolicy.onLocalUpsert(pending, "a").isNotEmpty())
    }

    @Test
    fun `tracker tombstones survive a save and load of the stored payload`() {
        val pending = ProviderRemovalTombstonePolicy.record(
            emptyMap(), listOf(entry("a", lastUpdatedEpochMs = 100L)), trakt, nowEpochMs = 200L,
        )
        val encoded = WatchProgressCodec.encodePayload(
            entries = emptyList(),
            lastSuccessfulPushEpochMs = 0L,
            deltaCursorEventId = 0L,
            deltaInitialized = false,
            pendingDeletes = pending.values.toList(),
        )

        val decoded = WatchProgressCodec.decodePayload(encoded).pendingDeletes.associateBy { it.pendingKey() }

        assertEquals(pending, decoded)
    }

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
