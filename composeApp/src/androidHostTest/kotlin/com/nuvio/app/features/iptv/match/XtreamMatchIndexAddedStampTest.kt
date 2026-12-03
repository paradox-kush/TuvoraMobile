package com.nuvio.app.features.iptv.match

import androidx.sqlite.execSQL
import kotlinx.coroutines.runBlocking
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * F60: the provider's `added` stamp is stored with each catalog row, back-filled onto rows indexed before the app
 * read it (without re-indexing them), and read back newest-first for the hub's Recently-added row.
 */
class XtreamMatchIndexAddedStampTest {

    @BeforeTest
    fun setUpDb() = runBlocking {
        XtreamMatchIndex.resetForTests()
        MatchDbDriver.openForTests = { androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(":memory:") }
    }

    private fun row(sid: Int, added: Long? = null, adult: Boolean = false, cat: String = "1") =
        IndexedItem(sid = sid, name = "Movie $sid", year = 2020, tmdb = null, ext = "mp4", categoryId = cat, addedAtMs = added, adult = adult)

    @Test
    fun aRebuildStoresStampsAndReadsThemNewestFirst() = runBlocking {
        val p = "p-rebuild"
        XtreamMatchIndex.rebuild(p, MatchKind.MOVIE, listOf(row(1, 1_000), row(2, 3_000), row(3, null), row(4, 2_000, adult = true)))
        val rows = XtreamMatchIndex.addedBetween(p, MatchKind.MOVIE, 0, 10_000, 10)
        assertEquals(listOf(2, 4, 1), rows.map { it.sid })
        assertTrue(rows.first { it.sid == 4 }.adult)
        assertEquals(2, XtreamMatchIndex.addedCountBetween(p, MatchKind.MOVIE, 1_500, 10_000))
    }

    @Test
    fun aSyncBackfillsStampsOntoUnchangedRows() = runBlocking {
        val p = "p-sync"
        XtreamMatchIndex.rebuild(p, MatchKind.MOVIE, (1..10).map { row(it) })
        val stats = XtreamMatchIndex.sync(p, MatchKind.MOVIE, (1..10).map { row(it, added = it * 100L) })
        // Not a change in the catalog sense (no re-index), yet the stamps are now stored.
        assertEquals(0, stats.changed)
        assertEquals(10, XtreamMatchIndex.addedCountBetween(p, MatchKind.MOVIE, 0, 10_000))
        assertEquals(10, XtreamMatchIndex.addedBetween(p, MatchKind.MOVIE, 0, 10_000, 1).single().sid)
    }

    @Test
    fun aStreamedSyncBackfillsStampsToo() = runBlocking {
        val p = "p-stream"
        XtreamMatchIndex.rebuild(p, MatchKind.SERIES, (1..3).map { row(it) })
        val session = XtreamMatchIndex.beginSync(p, MatchKind.SERIES)
        (1..3).forEach { session.accept(row(it, added = 5_000L + it)) }
        val stats = session.finish()
        assertEquals(0, stats.changed)
        assertEquals(listOf(3, 2, 1), XtreamMatchIndex.addedBetween(p, MatchKind.SERIES, 0, 10_000, 10).map { it.sid })
    }

    @Test
    fun aV7StoreGainsTheColumnsInPlaceAndKeepsItsRows() = runBlocking {
        XtreamMatchIndex.resetForTests()
        MatchDbDriver.openForTests = {
            androidx.sqlite.driver.bundled.BundledSQLiteDriver().open(":memory:").also { c ->
                c.execSQL("CREATE TABLE items(provider TEXT NOT NULL, kind TEXT NOT NULL, sid INTEGER NOT NULL, name TEXT NOT NULL, year INTEGER, tmdb INTEGER, ext TEXT, poster TEXT, category_id TEXT, epg_id TEXT, tv_archive INTEGER NOT NULL DEFAULT 0, pos INTEGER NOT NULL DEFAULT 0, entity_id TEXT, PRIMARY KEY(provider, kind, sid)) WITHOUT ROWID")
                c.execSQL("INSERT INTO items(provider, kind, sid, name) VALUES('p-v7', 'movie', 1, 'Kept')")
                c.execSQL("PRAGMA user_version = 7")
            }
        }
        assertEquals("Kept", XtreamMatchIndex.item("p-v7", MatchKind.MOVIE, 1)?.name)
        assertEquals(0, XtreamMatchIndex.addedCountBetween("p-v7", MatchKind.MOVIE, 0, Long.MAX_VALUE))
    }

    @Test
    fun itemsBySidKeepsTheRequestedOrder() = runBlocking {
        val p = "p-bysid"
        XtreamMatchIndex.rebuild(p, MatchKind.MOVIE, (1..5).map { row(it) })
        assertEquals(listOf(4, 1, 3), XtreamMatchIndex.itemsBySid(p, MatchKind.MOVIE, listOf(4, 99, 1, 3)).map { it.sid })
    }
}
