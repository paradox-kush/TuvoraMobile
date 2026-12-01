package com.nuvio.app.features.iptv.match

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * B302 deadlock guard. The streaming ingest's `accept()` is non-suspend: a full chunk drains with
 * `runBlocking { flush() }` on the TRANSPORT's IO thread. Now that every store call hops to the store's own lane,
 * that parked transport thread must never be the thread the flush needs. A chunk-and-one of rows fed from a
 * non-gate thread must finish, and the rows must be durable.
 */
class XtreamIngestAcceptDeadlockGuardTest {

    private var original: (() -> androidx.sqlite.SQLiteConnection)? = null

    @BeforeTest
    fun setUp() = runBlocking {
        original = MatchDbDriver.openForTests
        MatchDbDriver.openForTests = { BundledSQLiteDriver().open(":memory:") }
        XtreamMatchIndex.resetForTests()
    }

    @AfterTest
    fun tearDown() = runBlocking {
        XtreamMatchIndex.resetForTests()
        MatchDbDriver.openForTests = original
    }

    @Test
    fun `feeding a full chunk plus one row from a transport thread completes and persists`() = runBlocking {
        val provider = "deadlock-guard"
        val session = XtreamMatchIndex.beginSync(provider, MatchKind.LIVE)

        val finished = withTimeoutOrNull(60_000) {
            withContext(Dispatchers.IO) {
                // FLUSH_CHUNK is 5_000: the 5_000th row triggers the blocking drain, the rest stays pending.
                for (sid in 1..5_001) {
                    session.accept(IndexedItem(sid = sid, name = "Channel $sid", year = null, tmdb = null, ext = null, categoryId = "1"))
                }
            }
            true
        }

        assertEquals(true, finished, "accept() parked the transport thread and the flush never ran (deadlock)")
        assertEquals(true, XtreamMatchIndex.hasItems(provider, MatchKind.LIVE), "the drained chunk was written")
    }
}
