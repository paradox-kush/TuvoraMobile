package com.nuvio.app.features.library

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Sentry TUVORA-TVOS-7: a slow library write must not make the main thread wait for the library state. */
class LibraryPersisterTest {
    private val state = LibraryLocalState()

    private fun load(profileId: Int = 1): LibraryLocalSnapshot {
        val token = state.beginProfileLoad(profileId).snapshot.token
        return assertNotNull(state.completeProfileLoad(token, activeProfileId = profileId, items = emptyList()))
    }

    @Test
    fun `the state can be read while a write is in progress`() = runBlocking {
        val snapshot = load()
        val writing = CompletableDeferred<Unit>()
        val finishWrite = CompletableDeferred<Unit>()
        val persister = LibraryPersister(state) { _, _ ->
            writing.complete(Unit)
            runBlocking { finishWrite.await() }
        }
        val write = async(Dispatchers.Default) { persister.persist(snapshot, "payload") }
        writing.await()
        val reader = async(Dispatchers.Default) { state.snapshot() }
        val read = withTimeoutOrNull(3_000) { reader.await() }
        finishWrite.complete(Unit)
        write.await()
        reader.await()
        assertEquals(snapshot.revision, read?.revision, "isSaved must not wait for the disk write")
    }

    @Test
    fun `an older snapshot never replaces a newer one`() {
        val saved = mutableListOf<String>()
        val persister = LibraryPersister(state) { _, payload -> saved += payload }
        val older = load()
        val newer = load()
        persister.persist(newer, "newer")
        persister.persist(older, "older")
        persister.persist(newer, "newer again")
        assertEquals(listOf("newer"), saved)
    }

    @Test
    fun `a write that was on its way when the account was wiped is dropped`() {
        val saved = mutableListOf<String>()
        val persister = LibraryPersister(state) { _, payload -> saved += payload }
        val snapshot = load()
        state.reset()
        persister.wipe { saved.clear() }
        persister.persist(snapshot, "old account")
        assertEquals(emptyList(), saved)
    }
}
