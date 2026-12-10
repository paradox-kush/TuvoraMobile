package com.nuvio.app.features.iptv

import com.nuvio.app.core.memory.AppMemory
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * The lineup the docked guide's channel column DRAWS: one playlist's whole live lineup, in the provider's own order.
 *
 * The column is a flat, fully-materialized list of one playlist (its overlay, sort and per-category pins are applied
 * across it), so it does need the lineup while it is open. What it no longer does is share it: it used to read the
 * process-wide pool in XtreamSearchIndex, which search, the EPG mapping, the Sports matcher, custom groups and the
 * hidden-items list also filled (up to 40k channels across playlists for the process lifetime). Those now stream the
 * stored lineup from SQLite ([IptvStoredLineup]); this holds ONE playlist — the one being guided — so re-opening the
 * guide or an overlay change does not refetch it, and drops it under memory pressure.
 *
 * An unreadable lineup throws, so the guide shows Failed with Retry, never "no channels"; a failed or empty fetch is
 * never cached.
 */
internal object IptvGuideLineup {

    /** Guarded by [lock] (B213): a SynchronizedObject, because [reset] is called from plain non-suspending code. */
    private var held: Pair<String, List<XtreamChannel>>? = null
    private val lock = SynchronizedObject()

    /** One playlist's lineup (~57k channels x ~300 B at p90 is ~17 MB worst case; usually far less). */
    private const val APPROX_BYTES = 57_000L * 300L

    init {
        AppMemory.registry.register("iptv_guide_lineup", APPROX_BYTES, priority = 1) { reset() }
    }

    /** [account]'s lineup for the guide column; throws when it cannot be read. */
    suspend fun channelsOrThrow(account: XtreamAccount): List<XtreamChannel> {
        synchronized(lock) { held }?.takeIf { it.first == account.id }?.second?.let { return it }
        val channels = IptvClient.forAccount(account).liveChannels(account).getOrThrow()
        if (channels.isNotEmpty()) synchronized(lock) { held = account.id to channels }
        return channels
    }

    /** Drops [accountId]'s lineup (refreshed, edited or removed): the next guide open reads it fresh. */
    fun evict(accountId: String) {
        synchronized(lock) { if (held?.first == accountId) held = null }
    }

    fun reset() {
        synchronized(lock) { held = null }
    }

    /** Test seam (B213): put [channels] in the holder as a finished guide fetch would. */
    internal fun seedForTest(accountId: String, channels: List<XtreamChannel>) {
        synchronized(lock) { held = accountId to channels }
    }

    /** Test seam (B213): the held lineup of [accountId], read under the lock. */
    internal fun heldForTest(accountId: String): List<XtreamChannel>? =
        synchronized(lock) { held?.takeIf { it.first == accountId }?.second }

    /** Test seam (B213): runs [block] holding the lock, as a guide fetch does when it lands. */
    internal fun <T> underLockForTest(block: () -> T): T = synchronized(lock) { block() }
}
