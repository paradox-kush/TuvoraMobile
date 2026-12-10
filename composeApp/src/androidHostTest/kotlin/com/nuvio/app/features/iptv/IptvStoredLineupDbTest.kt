package com.nuvio.app.features.iptv

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.nuvio.app.features.iptv.content.IptvContentDb
import com.nuvio.app.features.iptv.content.IptvContentDbDriver
import com.nuvio.app.features.iptv.content.IptvStreamRow
import com.nuvio.app.features.iptv.match.IndexedItem
import com.nuvio.app.features.iptv.match.MatchDbDriver
import com.nuvio.app.features.iptv.match.MatchKind
import com.nuvio.app.features.iptv.match.XtreamMatchIndex
import com.nuvio.app.features.iptv.match.XtreamTmdbResolver
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The stored lineup is read from SQLite only (Xtream's live match index, M3U's ingest, Stalker's mirror) and a playlist
 * with nothing stored yet answers null ("not known"), never an empty lineup — the EPG mapping's contract. [forEach]
 * never asks the provider anything.
 */
class IptvStoredLineupDbTest {

    private val asks = AtomicInteger()
    private val provider = object : IptvTransport {
        override suspend fun getText(url: String, dnsProvider: String?): String {
            asks.incrementAndGet()
            throw java.io.IOException("the stored lineup must never reach the provider")
        }

        override suspend fun streamLines(url: String, userAgent: String?, dnsProvider: String?, onLine: (String) -> Unit) {
            asks.incrementAndGet()
            throw java.io.IOException("the stored lineup must never reach the provider")
        }
    }

    private fun account(sourceType: String) = XtreamAccount(
        id = "stored-${sourceType}-${kotlin.random.Random.nextLong()}", name = "P", baseUrl = "http://panel.test",
        username = "u", password = "p", sourceType = sourceType,
    )

    private fun item(sid: Int, name: String, epg: String? = null) = IndexedItem(
        sid = sid, name = name, year = null, tmdb = null, ext = null, categoryId = "uk", epgId = epg,
    )

    private fun row(sid: Int, name: String) = IptvStreamRow(
        sid = sid, name = name, logo = null, tvgId = null, categoryId = "uk", url = "", ext = null,
    )

    @BeforeTest
    fun setUp() {
        runBlocking { XtreamTmdbResolver.resetForTests(); XtreamMatchIndex.resetForTests() }
        IptvTransport.current = provider
        IptvContentDbDriver.openForTests = { BundledSQLiteDriver().open(":memory:") }
        MatchDbDriver.openForTests = { BundledSQLiteDriver().open(":memory:") }
    }

    @AfterTest
    fun tearDown() {
        runBlocking { XtreamTmdbResolver.resetForTests(); XtreamMatchIndex.resetForTests() }
        IptvTransport.current = IptvTransport.Platform
    }

    @Test
    fun `Xtream streams the live index rows and skips divider rows`() = runBlocking {
        val acc = account(SOURCE_TYPE_XTREAM)
        XtreamMatchIndex.rebuild(acc.id, MatchKind.LIVE, listOf(item(1, "BBC One", "bbc1.uk"), item(2, "==== UK ===="), item(3, "ITV")))
        val seen = ArrayList<String>()

        val n = IptvStoredLineup.forEach(acc) { seen += it.name }

        assertEquals(2, n, "channels delivered")
        assertEquals(listOf("BBC One", "ITV"), seen, "divider dropped")
        assertEquals(0, asks.get(), "nothing fetched")
    }

    @Test
    fun `Stalker and M3U stream the content db rows`() = runBlocking {
        for (type in listOf(SOURCE_TYPE_STALKER, SOURCE_TYPE_M3U_URL)) {
            val acc = account(type)
            IptvContentDb.replaceLiveLineup(acc.id, listOf(row(1, "BBC One"), row(2, "*** UK ***"), row(3, "ITV")), emptyList())
            val seen = ArrayList<Int>()

            val n = IptvStoredLineup.forEach(acc) { seen += it.streamId }

            assertEquals(2, n, "$type channels delivered")
            assertEquals(listOf(1, 3), seen, "$type divider dropped")
        }
        assertEquals(0, asks.get(), "nothing fetched")
    }

    @Test
    fun `nothing stored yet is null and not an empty lineup and nothing is fetched`() = runBlocking {
        for (type in listOf(SOURCE_TYPE_XTREAM, SOURCE_TYPE_STALKER, SOURCE_TYPE_M3U_URL)) {
            var called = false
            assertNull(IptvStoredLineup.forEach(account(type)) { called = true }, "$type never stored")
            assertEquals(false, called, "$type delivered nothing")
        }
        assertEquals(0, asks.get(), "a background reader never starts a fetch or a Stalker handshake")
    }

    @Test
    fun `search reads only the rows matching the probe`() = runBlocking {
        val acc = account(SOURCE_TYPE_XTREAM)
        XtreamMatchIndex.rebuild(acc.id, MatchKind.LIVE, listOf(item(7, "Sky Sports"), item(8, "BBC One"), item(9, "#### SPORTS ####")))

        val hits = IptvStoredLineup.search(acc, "sports", 1_000)

        assertNotNull(hits, "a built index answers")
        assertEquals(listOf("Sky Sports"), hits.map { it.name }, "the matching channel with the divider dropped")
        assertNull(IptvStoredLineup.search(account(SOURCE_TYPE_XTREAM), "sports", 1_000), "no index yet: null and not no matches")
        assertEquals(0, asks.get(), "nothing fetched")
    }
}
