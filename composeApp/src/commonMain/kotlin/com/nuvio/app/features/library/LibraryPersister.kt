package com.nuvio.app.features.library

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Writes library snapshots to disk without holding [LibraryLocalState]'s lock (Sentry TUVORA-TVOS-7: the screen asks
 * `isSaved` on the main thread and waited on that lock for as long as a sync's disk write took).
 *
 * One storage lock orders every write, read and wipe, so:
 *  - an older snapshot never replaces a newer one (the revision check);
 *  - an account wipe, which resets the state first, is never undone by a write that was already on its way: that write
 *    either finishes before the wipe or finds its snapshot no longer current;
 *  - a profile reload never reads the payload a pending write is about to replace.
 *
 * Lock order: storage lock, then the state lock (briefly). Never the other way round.
 */
internal class LibraryPersister(
    private val state: LibraryLocalState,
    private val save: (profileId: Int, payload: String) -> Unit,
) {
    private val storageLock = SynchronizedObject()
    private val lastPersistedRevisionByProfile = mutableMapOf<Int, Long>()

    fun persist(snapshot: LibraryLocalSnapshot, payload: String) = synchronized(storageLock) {
        val profileId = snapshot.token.profileId
        val lastPersistedRevision = lastPersistedRevisionByProfile[profileId] ?: Long.MIN_VALUE
        if (snapshot.revision <= lastPersistedRevision || !state.isCurrent(snapshot)) return@synchronized
        save(profileId, payload)
        lastPersistedRevisionByProfile[profileId] = snapshot.revision
    }

    fun <T> read(block: () -> T): T = synchronized(storageLock) { block() }

    fun wipe(block: () -> Unit) = synchronized(storageLock) {
        try {
            block()
        } finally {
            lastPersistedRevisionByProfile.clear()
        }
    }
}
